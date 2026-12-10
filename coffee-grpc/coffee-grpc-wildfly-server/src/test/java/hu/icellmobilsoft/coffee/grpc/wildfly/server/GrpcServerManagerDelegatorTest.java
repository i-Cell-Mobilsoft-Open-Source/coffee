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
import java.lang.reflect.Proxy;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Hashtable;
import java.util.Map;

import javax.naming.Context;
import javax.naming.spi.InitialContextFactory;

import jakarta.enterprise.concurrent.ManagedExecutorService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.spi.InjectionPoint;

import org.eclipse.microprofile.config.Config;
import org.jboss.weld.environment.se.Weld;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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
 * A service whose delegator has no usable constructor fails the application start through the real {@link GrpcServerManager} observer
 * (before 4.0 the service was skipped with a warning and the server started without it).
 *
 * @since 4.0.0
 */
class GrpcServerManagerDelegatorTest {

    private static int port;

    @Test
    @DisplayName("delegator without a constructor taking the service: application start fails, no listener on the port")
    void missingDelegatorConstructorFailsStart() throws IOException {
        try (ServerSocket probe = new ServerSocket(0)) {
            port = probe.getLocalPort();
        }
        Weld weld = new Weld("d4d").disableDiscovery()
                .addBeanClasses(GrpcServerManager.class, GrpcInterceptorRegistry.class, ExceptionHandler.class, GrpcPropagationConfig.class,
                        GrpcLogConfig.class, Producers.class, NoConstructorService.class);
        String previousFactory = System.setProperty(Context.INITIAL_CONTEXT_FACTORY, ExecutorContextFactory.class.getName());
        RuntimeException failure;
        try {
            // only the start may throw; a warn-and-skip start returns a running container and the assertion fails
            failure = Assertions.assertThrows(RuntimeException.class, weld::initialize);
        } finally {
            // outside the assertion: shuts down a container that did start, no-op after a failed start (Weld discards it)
            weld.shutdown();
            if (previousFactory == null) {
                System.clearProperty(Context.INITIAL_CONTEXT_FACTORY);
            } else {
                System.setProperty(Context.INITIAL_CONTEXT_FACTORY, previousFactory);
            }
        }

        IllegalStateException cause = rootIllegalState(failure);
        Assertions.assertTrue(cause.getMessage().contains(NoConstructorService.class.getName()), cause.getMessage());
        Assertions.assertTrue(cause.getMessage().contains("must have a public constructor with one parameter assignable from the service class"),
                cause.getMessage());
        Assertions.assertThrows(ConnectException.class, () -> new Socket(InetAddress.getLoopbackAddress(), port).close());
    }

    private static IllegalStateException rootIllegalState(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof IllegalStateException e && e.getMessage() != null && e.getMessage().startsWith("gRPC service [")) {
                return e;
            }
        }
        return Assertions.fail("no service binding IllegalStateException in the cause chain", failure);
    }

    /** Service whose delegator only has a no-arg constructor. */
    @ApplicationScoped
    public static class NoConstructorService implements IGrpcService {
        @Override
        public Class<? extends BindableService> bindableDelegator() {
            return NoArgDelegator.class;
        }
    }

    /** Delegator that cannot take the service. */
    public static class NoArgDelegator implements BindableService {
        @Override
        public ServerServiceDefinition bindService() {
            return ServerServiceDefinition.builder("test.Broken").build();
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

    /** JNDI stand-in for the application-defined managed executor, so the start reaches the service binding. */
    public static class ExecutorContextFactory implements InitialContextFactory {
        @Override
        public Context getInitialContext(Hashtable<?, ?> environment) {
            Object executor = Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { ManagedExecutorService.class }, (p, m, a) -> {
                throw new UnsupportedOperationException(m.getName());
            });
            return (Context) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Context.class },
                    (p, m, a) -> switch (m.getName()) {
                    case "lookup" -> GrpcServerManager.EXECUTOR_NAME.equals(String.valueOf(a[0])) ? executor : null;
                    case "close" -> null;
                    default -> throw new UnsupportedOperationException(m.getName());
                    });
        }
    }
}
