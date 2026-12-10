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
package hu.icellmobilsoft.coffee.grpc.wildfly.client.extension;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.spi.InjectionPoint;
import jakarta.inject.Inject;

import hu.icellmobilsoft.coffee.grpc.wildfly.client.GrpcClient;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.config.GrpcClientConfig;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.interceptor.GrpcClientInterceptorRegistry;
import hu.icellmobilsoft.coffee.se.logging.Logger;
import hu.icellmobilsoft.coffee.tool.utils.annotation.AnnotationUtil;
import io.grpc.ChannelCredentials;
import io.grpc.InsecureChannelCredentials;
import io.grpc.ManagedChannel;
import io.grpc.TlsChannelCredentials;
import io.grpc.netty.NettyChannelBuilder;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.util.concurrent.DefaultThreadFactory;
import io.netty.util.concurrent.GlobalEventExecutor;

/**
 * Owns the lazily created gRPC channels, one per {@link GrpcClient#configKey()}, and closes all of them when the container destroys this bean
 * (application stop or undeploy).
 * <p>
 * Channel creation does no network I/O (grpc-java connects on the first call), so the cache is guarded by one plain monitor: a failed creation
 * leaves nothing behind and the next call retries, and no channel can be handed out after {@link #close()} started. The channels are shared
 * with the injection points, callers must not shut them down. The channels use the Netty transport with an event loop group owned here (not
 * grpc-java's shared default group), so {@link #close()} can wait, bounded, for the transport threads to end.
 *
 * @since 4.0.0
 */
@ApplicationScoped
public class ManagedChannelProducer {

    private static final long GRACEFUL_TERMINATION_SECONDS = 5;
    private static final long FORCED_TERMINATION_SECONDS = 5;

    @Inject
    private Logger log;

    @Inject
    private GrpcClientConfig clientConfig;

    @Inject
    private GrpcClientInterceptorRegistry interceptorRegistry;

    private final Map<String, ManagedChannel> channels = new HashMap<>();
    private final Set<String> creating = new HashSet<>();
    private EventLoopGroup eventLoopGroup;
    private boolean closed;

    /**
     * Default constructor, constructs a new object.
     */
    public ManagedChannelProducer() {
        super();
    }

    /**
     * Producer of the shared channel of the injection point's {@link GrpcClient#configKey()}.
     *
     * @param injectionPoint
     *            the injection point
     * @return the channel
     */
    @Produces
    @Dependent
    @GrpcClient(configKey = "")
    public ManagedChannel produceManagedChannel(InjectionPoint injectionPoint) {
        String configKey = AnnotationUtil.getAnnotation(injectionPoint, GrpcClient.class).map(GrpcClient::configKey).orElse(null);
        return channel(configKey);
    }

    /**
     * The channel of the given key, created on the first call.
     *
     * @param configKey
     *            client config key
     * @return the shared channel
     * @throws IllegalStateException
     *             if the configuration is invalid or the application is already stopping
     */
    public synchronized ManagedChannel channel(String configKey) {
        if (closed) {
            throw new IllegalStateException("gRPC client channels are closed, no channel is created for configKey [" + configKey + "]");
        }
        ManagedChannel channel = channels.get(configKey);
        if (channel == null) {
            if (!creating.add(configKey)) {
                throw new IllegalStateException("gRPC client channel [" + configKey + "] is requested while it is being created: a global client "
                        + "interceptor must not inject a @GrpcClient stub or channel eagerly, look it up lazily with Instance or Provider");
            }
            try {
                channel = create(configKey);
            } finally {
                creating.remove(configKey);
            }
            channels.put(configKey, channel);
        }
        return channel;
    }

    private ManagedChannel create(String configKey) {
        GrpcClientConfig.Settings settings = clientConfig.settings(configKey);
        log.info("Creating ManagedChannel for configKey:[{0}], host:[{1}], port:[{2}], plainText:[{3}]", configKey, settings.host(),
                settings.port(), settings.plainText());
        NettyChannelBuilder builder;
        try {
            builder = NettyChannelBuilder.forAddress(settings.host(), settings.port(), credentials(configKey, settings))
                    .maxInboundMetadataSize(settings.maxInboundMetadataSize()).intercept(interceptorRegistry.interceptors(configKey, settings.deadline()));
        } catch (IllegalArgumentException e) {
            // grpc-java parses the trust certificates here, nothing is built yet and nothing is cached
            throw new IllegalStateException("Could not create the gRPC client channel of configKey [" + configKey + "]: " + e.getMessage(), e);
        }
        if (settings.authority() != null) {
            builder.overrideAuthority(settings.authority());
        }
        return builder.eventLoopGroup(eventLoopGroup()).channelType(NioSocketChannel.class).build();
    }

    /**
     * The event loop group of all channels of this application, created with the first channel. It replaces grpc-java's shared default group,
     * which is released asynchronously about 1 s after the last channel terminated, so its threads outlived the undeploy and failed on the
     * closed deployment class loader ({@code NoClassDefFoundError}). An own group can be terminated in {@link #close()}.
     */
    private EventLoopGroup eventLoopGroup() {
        if (eventLoopGroup == null) {
            eventLoopGroup = new NioEventLoopGroup(0, new DefaultThreadFactory("coffee-grpc-client", true));
        }
        return eventLoopGroup;
    }

    private static ChannelCredentials credentials(String configKey, GrpcClientConfig.Settings settings) {
        if (settings.plainText()) {
            return InsecureChannelCredentials.create();
        }
        try {
            TlsChannelCredentials.Builder tls = TlsChannelCredentials.newBuilder();
            if (settings.trustCert() != null) {
                tls.trustManager(settings.trustCert().toFile());
            }
            return tls.build();
        } catch (IOException e) {
            throw new IllegalStateException("Could not load the TLS trust certificates of gRPC client configKey [" + configKey + "]", e);
        }
    }

    /**
     * Shuts down every channel owned here: graceful shutdown with a bounded wait, then a bounded forced shutdown, then the bounded termination of
     * the event loop group and the wait for Netty's {@link GlobalEventExecutor} thread (it delivers the event loop termination notifications). The
     * intent is that no client transport thread outlives the application class loader; every wait is bounded, so a channel, the event loop group or
     * the notifier thread that has not terminated within its limit is logged and not waited for further. An interrupt skips the remaining waits
     * but still requests every shutdown, and is preserved.
     */
    @PreDestroy
    void close() {
        List<ManagedChannel> owned;
        EventLoopGroup group;
        synchronized (this) {
            closed = true;
            owned = new ArrayList<>(channels.values());
            channels.clear();
            group = eventLoopGroup;
            eventLoopGroup = null;
        }
        owned.forEach(ManagedChannel::shutdown);
        boolean completed = awaitAll(owned, GRACEFUL_TERMINATION_SECONDS);
        owned.stream().filter(channel -> !channel.isTerminated()).forEach(ManagedChannel::shutdownNow);
        if (completed) {
            completed = awaitAll(owned, FORCED_TERMINATION_SECONDS);
        }
        if (group != null) {
            group.shutdownGracefully(0, FORCED_TERMINATION_SECONDS, TimeUnit.SECONDS);
            if (completed) {
                completed = awaitEventLoopTermination(group);
            }
        }
        if (!completed) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Waits for the event loop threads and then for the notifier thread of their termination.
     *
     * @return {@code false} if the thread was interrupted
     */
    private boolean awaitEventLoopTermination(EventLoopGroup group) {
        try {
            if (!group.terminationFuture().await(FORCED_TERMINATION_SECONDS, TimeUnit.SECONDS)) {
                log.warn("gRPC client event loop group not terminated within [{0}] s", FORCED_TERMINATION_SECONDS);
            }
            if (!GlobalEventExecutor.INSTANCE.awaitInactivity(FORCED_TERMINATION_SECONDS, TimeUnit.SECONDS)) {
                log.warn("Netty GlobalEventExecutor thread still active after [{0}] s", FORCED_TERMINATION_SECONDS);
            }
            return true;
        } catch (IllegalStateException notStarted) {
            // the notifier thread was never started: nothing to wait for
            return true;
        } catch (InterruptedException e) {
            return false;
        }
    }

    /**
     * Waits for all channels within one common time budget.
     *
     * @return {@code false} if the thread was interrupted
     */
    private boolean awaitAll(List<ManagedChannel> owned, long seconds) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        for (ManagedChannel channel : owned) {
            try {
                if (!channel.awaitTermination(Math.max(0, end - System.nanoTime()), TimeUnit.NANOSECONDS)) {
                    log.warn("gRPC client channel did not terminate within [{0}] s", seconds);
                }
            } catch (InterruptedException e) {
                return false;
            }
        }
        return true;
    }
}
