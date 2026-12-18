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
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import javax.naming.Context;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.spi.InjectionPoint;

import org.eclipse.microprofile.config.Config;
import org.jboss.weld.environment.se.Weld;
import org.jboss.weld.environment.se.WeldContainer;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import hu.icellmobilsoft.coffee.grpc.api.service.IGrpcService;
import hu.icellmobilsoft.coffee.grpc.base.exception.ExceptionHandler;
import hu.icellmobilsoft.coffee.grpc.core.config.GrpcLogConfig;
import hu.icellmobilsoft.coffee.grpc.core.config.GrpcPropagationConfig;
import hu.icellmobilsoft.coffee.grpc.wildfly.server.config.GrpcServerConfig;
import hu.icellmobilsoft.coffee.grpc.wildfly.server.config.GrpcServerConfigTest;
import hu.icellmobilsoft.coffee.grpc.wildfly.server.interceptor.GrpcInterceptorRegistry;
import hu.icellmobilsoft.coffee.se.logging.Logger;
import io.grpc.BindableService;
import io.grpc.ServerServiceDefinition;

/**
 * The service instances obtained by the real {@link GrpcServerManager} at start are released when the server stops.
 *
 * @since 4.0.0
 */
class GrpcServerManagerLifecycleTest {

    private static final AtomicInteger DESTROYED = new AtomicInteger();

    private static int port;

    @Test
    @DisplayName("a @Dependent service bound at start gets its @PreDestroy when the server stops")
    void dependentServiceIsDestroyedOnStop() throws IOException {
        try (ServerSocket probe = new ServerSocket(0)) {
            port = probe.getLocalPort();
        }
        DESTROYED.set(0);
        Weld weld = new Weld("lifecycle").disableDiscovery()
                .addBeanClasses(GrpcServerManager.class, GrpcInterceptorRegistry.class, ExceptionHandler.class, GrpcPropagationConfig.class,
                        GrpcLogConfig.class, Producers.class, DependentService.class);
        String previousFactory = System.setProperty(Context.INITIAL_CONTEXT_FACTORY,
                GrpcServerManagerDelegatorTest.ExecutorContextFactory.class.getName());
        WeldContainer container = null;
        try {
            container = weld.initialize();
            Assertions.assertTrue(container.select(GrpcServerManager.class).get().isStarted());
            Assertions.assertEquals(0, DESTROYED.get(), "the bound service lives while the server runs");
            container.shutdown();
            Assertions.assertEquals(1, DESTROYED.get(), "the bound service is destroyed when the server stops");
        } finally {
            if (container != null && container.isRunning()) {
                container.shutdown();
            }
            if (previousFactory == null) {
                System.clearProperty(Context.INITIAL_CONTEXT_FACTORY);
            } else {
                System.setProperty(Context.INITIAL_CONTEXT_FACTORY, previousFactory);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "beforeDestroyedObserver", "preDestroy" })
    @DisplayName("each stop path alone (BeforeDestroyed observer, PreDestroy) stops the server: isStarted is false, the port is closed, the bound service is released")
    void everyStopPathStopsTheServer(String path) throws IOException {
        try (ServerSocket probe = new ServerSocket(0)) {
            port = probe.getLocalPort();
        }
        DESTROYED.set(0);
        Weld weld = new Weld("lifecycle-" + path).disableDiscovery()
                .addBeanClasses(GrpcServerManager.class, GrpcInterceptorRegistry.class, ExceptionHandler.class, GrpcPropagationConfig.class,
                        GrpcLogConfig.class, Producers.class, DependentService.class);
        String previousFactory = System.setProperty(Context.INITIAL_CONTEXT_FACTORY,
                GrpcServerManagerDelegatorTest.ExecutorContextFactory.class.getName());
        WeldContainer container = null;
        try {
            container = weld.initialize();
            GrpcServerManager manager = container.select(GrpcServerManager.class).get();
            Assertions.assertTrue(manager.isStarted());
            new Socket(InetAddress.getLoopbackAddress(), port).close();
            if ("preDestroy".equals(path)) {
                manager.preDestroy();
            } else {
                manager.stop(new Object());
            }
            Assertions.assertFalse(manager.isStarted(), "the server is stopped by " + path);
            Assertions.assertThrows(ConnectException.class, () -> new Socket(InetAddress.getLoopbackAddress(), port).close());
            Assertions.assertEquals(1, DESTROYED.get(), "the bound service is released by " + path);
            container.shutdown();
            Assertions.assertEquals(1, DESTROYED.get(), "the later container shutdown does not release the service again");
        } finally {
            if (container != null && container.isRunning()) {
                container.shutdown();
            }
            if (previousFactory == null) {
                System.clearProperty(Context.INITIAL_CONTEXT_FACTORY);
            } else {
                System.setProperty(Context.INITIAL_CONTEXT_FACTORY, previousFactory);
            }
        }
    }

    /** {@code @Dependent} service counting its destruction. */
    @Dependent
    public static class DependentService implements IGrpcService {
        @Override
        public Class<? extends BindableService> bindableDelegator() {
            return Delegator.class;
        }

        @PreDestroy
        void destroy() {
            DESTROYED.incrementAndGet();
        }
    }

    /** Delegator taking the service. */
    public static class Delegator implements BindableService {
        /**
         * Creates the delegator.
         *
         * @param service
         *            the service
         */
        public Delegator(DependentService service) {
            super();
        }

        @Override
        public ServerServiceDefinition bindService() {
            return ServerServiceDefinition.builder("test.Lifecycle").build();
        }
    }

    /** Logger and Config as the container provides them; the port is a free one. */
    @ApplicationScoped
    public static class Producers {
        @Produces
        @Dependent
        Logger logger(InjectionPoint ip) {
            return Logger.getLogger(ip.getMember().getDeclaringClass());
        }

        @Produces
        @Dependent
        Config config() {
            return GrpcServerConfigTest.config(Map.of(GrpcServerConfig.PORT, String.valueOf(port)));
        }
    }
}
