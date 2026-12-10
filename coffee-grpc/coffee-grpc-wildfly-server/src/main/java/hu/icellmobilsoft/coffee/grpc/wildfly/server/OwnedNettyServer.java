/*-
 * #%L
 * Coffee
 * %%
 * Copyright (C) 2020 - 2026 i-Cell Mobilsoft Zrt.
 * %%
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * #L%
 */
package hu.icellmobilsoft.coffee.grpc.wildfly.server;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

import hu.icellmobilsoft.coffee.grpc.wildfly.server.config.GrpcServerConfig;
import hu.icellmobilsoft.coffee.se.logging.DefaultLogger;
import hu.icellmobilsoft.coffee.se.logging.Logger;
import io.grpc.InsecureServerCredentials;
import io.grpc.Server;
import io.grpc.ServerCredentials;
import io.grpc.ServerInterceptor;
import io.grpc.ServerServiceDefinition;
import io.grpc.TlsServerCredentials;
import io.grpc.netty.NettyServerBuilder;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.util.concurrent.DefaultThreadFactory;
import io.netty.util.concurrent.GlobalEventExecutor;

/**
 * The gRPC server with every resource it owns: the {@link Server} and its Netty boss and worker event loop groups. The executor is not owned
 * (the container manages it) and is never shut down here.
 * <p>
 * {@link #start()} either leaves a listening server or releases everything it allocated and rethrows. {@link #stop()} is bounded: graceful
 * server shutdown, forced shutdown, event loop termination, then the wait for Netty's {@link GlobalEventExecutor} thread (it delivers the event
 * loop termination notifications). The intent is that no Coffee-owned transport thread outlives the deployment class loader, but this is not
 * guaranteed: every wait is bounded, and a step that does not finish within its limit is only logged as a warning and the stop goes on, so the
 * return of {@code stop()} is not proof that every transport thread has ended. An interrupt skips the remaining waits but still requests every shutdown, and the interrupt flag is restored.
 *
 * @since 4.0.0
 */
final class OwnedNettyServer {

    /** Graceful server shutdown wait: running calls may finish. */
    static final Duration GRACE = Duration.ofSeconds(5);
    /** Wait after the forced server shutdown, and for each Netty termination step. */
    static final Duration FORCED_WAIT = Duration.ofSeconds(5);

    private static final Logger LOGGER = DefaultLogger.getLogger(OwnedNettyServer.class);

    private final GrpcServerConfig config;
    private final Executor executor;
    private final List<ServerServiceDefinition> services;
    private final List<ServerInterceptor> interceptors;

    private EventLoopGroup bossGroup;
    private EventLoopGroup workerGroup;
    private volatile Server server;

    /**
     * @param config
     *            validated server configuration
     * @param executor
     *            executor of the service calls, not owned
     * @param services
     *            service definitions
     * @param interceptors
     *            server interceptors in ascending priority order (the last one is the outermost)
     */
    OwnedNettyServer(GrpcServerConfig config, Executor executor, List<ServerServiceDefinition> services, List<ServerInterceptor> interceptors) {
        this.config = config;
        this.executor = executor;
        this.services = List.copyOf(services);
        this.interceptors = List.copyOf(interceptors);
    }

    /**
     * Allocates the event loops, builds and starts the server. On any failure every allocated resource is released before the exception is
     * rethrown.
     *
     * @throws IOException
     *             if the port cannot be bound or a TLS file cannot be read
     */
    synchronized void start() throws IOException {
        if (bossGroup != null) {
            throw new IllegalStateException("gRPC server already started");
        }
        try {
            bossGroup = new NioEventLoopGroup(1, new DefaultThreadFactory("coffee-grpc-boss"));
            workerGroup = new NioEventLoopGroup(0, new DefaultThreadFactory("coffee-grpc-worker"));
            NettyServerBuilder builder = NettyServerBuilder.forAddress(new InetSocketAddress(config.getPort()), credentials())
                    .bossEventLoopGroup(bossGroup)
                    .workerEventLoopGroup(workerGroup)
                    .channelType(NioServerSocketChannel.class)
                    .executor(executor);
            configure(builder);
            interceptors.forEach(builder::intercept);
            services.forEach(builder::addService);
            server = builder.build().start();
        } catch (IOException | RuntimeException | Error e) {
            try {
                stop();
            } catch (RuntimeException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
    }

    private ServerCredentials credentials() throws IOException {
        if (config.getTls().isEmpty()) {
            return InsecureServerCredentials.create();
        }
        GrpcServerConfig.Tls tls = config.getTls().get();
        TlsServerCredentials.Builder builder = TlsServerCredentials.newBuilder()
                .keyManager(tls.certChain().toFile(), tls.privateKey().toFile())
                .clientAuth(tls.clientAuth());
        if (tls.trustCert().isPresent()) {
            builder.trustManager(tls.trustCert().get().toFile());
        }
        return builder.build();
    }

    private void configure(NettyServerBuilder builder) {
        config.getMaxConnectionAge().ifPresent(d -> builder.maxConnectionAge(d.toNanos(), TimeUnit.NANOSECONDS));
        config.getMaxConnectionAgeGrace().ifPresent(d -> builder.maxConnectionAgeGrace(d.toNanos(), TimeUnit.NANOSECONDS));
        config.getMaxConnectionIdle().ifPresent(d -> builder.maxConnectionIdle(d.toNanos(), TimeUnit.NANOSECONDS));
        builder.keepAliveTime(config.getKeepAliveTime().toNanos(), TimeUnit.NANOSECONDS);
        builder.keepAliveTimeout(config.getKeepAliveTimeout().toNanos(), TimeUnit.NANOSECONDS);
        builder.permitKeepAliveTime(config.getPermitKeepAliveTime().toNanos(), TimeUnit.NANOSECONDS);
        builder.permitKeepAliveWithoutCalls(config.isPermitKeepAliveWithoutCalls());
        builder.maxInboundMessageSize(config.getMaxInboundMessageSize());
        builder.maxInboundMetadataSize(config.getMaxInboundMetadataSize());
        builder.maxConcurrentCallsPerConnection(config.getMaxConcurrentCallsPerConnection());
    }

    /**
     * Bounded release of the server and the event loops; safe to call more than once and after a failed start.
     */
    synchronized void stop() {
        boolean interrupted = false;
        if (server != null) {
            server.shutdown();
            try {
                if (!server.awaitTermination(GRACE.toMillis(), TimeUnit.MILLISECONDS)) {
                    LOGGER.warn("gRPC server calls still running after [{0}], forcing shutdown", GRACE);
                    server.shutdownNow();
                    if (!server.awaitTermination(FORCED_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
                        LOGGER.warn("gRPC server not terminated [{0}] after the forced shutdown", FORCED_WAIT);
                    }
                }
            } catch (InterruptedException e) {
                interrupted = true;
                server.shutdownNow();
            }
            server = null;
        }
        interrupted |= shutdown("worker", workerGroup, interrupted);
        interrupted |= shutdown("boss", bossGroup, interrupted);
        if (bossGroup != null && !interrupted) {
            interrupted = awaitGlobalEventExecutor();
        }
        workerGroup = null;
        bossGroup = null;
        if (interrupted) {
            LOGGER.warn("Interrupted while stopping the gRPC server; remaining waits skipped");
            Thread.currentThread().interrupt();
        }
    }

    private static boolean shutdown(String name, EventLoopGroup group, boolean skipWait) {
        if (group == null) {
            return false;
        }
        group.shutdownGracefully(0, FORCED_WAIT.toMillis(), TimeUnit.MILLISECONDS);
        if (skipWait) {
            return false;
        }
        try {
            if (!group.terminationFuture().await(FORCED_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
                LOGGER.warn("gRPC Netty {0} event loop group not terminated after [{1}]", name, FORCED_WAIT);
            }
            return false;
        } catch (InterruptedException e) {
            return true;
        }
    }

    private static boolean awaitGlobalEventExecutor() {
        try {
            if (!GlobalEventExecutor.INSTANCE.awaitInactivity(FORCED_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
                LOGGER.warn("Netty GlobalEventExecutor thread still active after [{0}]", FORCED_WAIT);
            }
            return false;
        } catch (IllegalStateException notStarted) {
            // the thread was never started: nothing to wait for
            return false;
        } catch (InterruptedException e) {
            return true;
        }
    }

    /**
     * Returns the whether the server is started and not shut down.
     *
     * @return whether the server is started and not shut down
     */
    boolean isRunning() {
        Server current = server;
        return current != null && !current.isShutdown();
    }

    /**
     * Returns the the bound port.
     *
     * @return the bound port, for an ephemeral port the actual one
     */
    int getPort() {
        Server current = server;
        if (current == null) {
            throw new IllegalStateException("gRPC server not running");
        }
        return current.getPort();
    }
}
