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

import jakarta.enterprise.context.Dependent;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.inject.Provider;

import org.jboss.weld.environment.se.WeldContainer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcGlobalInterceptor;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.GrpcClient;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.TestSupport;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.TestSupport.EchoGrpc.EchoBlockingStub;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.config.GrpcClientConfig;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ManagedChannel;
import io.grpc.MethodDescriptor;
import io.grpc.Server;
import io.grpc.netty.NettyServerBuilder;

/**
 * A global client interceptor that injects a {@link GrpcClient} stub is created while its own channel is being created: that must be a clear
 * error, not a StackOverflowError; looking the stub up lazily is the supported way.
 */
class GrpcClientInterceptorReentryTest {

    private WeldContainer container;

    @AfterEach
    void tearDown() {
        ClientTestConfigSource.clear();
        if (container != null && container.isRunning()) {
            container.shutdown();
        }
    }

    @GrpcGlobalInterceptor
    @Dependent
    public static class EagerInterceptor implements ClientInterceptor {
        @Inject
        @GrpcClient(configKey = "other")
        EchoBlockingStub stub;

        @Override
        public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(MethodDescriptor<ReqT, RespT> method, CallOptions callOptions, Channel next) {
            return next.newCall(method, callOptions);
        }
    }

    static final AtomicReference<Channel> LOOKED_UP_CHANNEL = new AtomicReference<>();

    @GrpcGlobalInterceptor
    @Dependent
    public static class LazyInterceptor implements ClientInterceptor {
        @Inject
        @GrpcClient(configKey = "other")
        Instance<EchoBlockingStub> stub;

        @Override
        public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(MethodDescriptor<ReqT, RespT> method, CallOptions callOptions, Channel next) {
            LOOKED_UP_CHANNEL.compareAndSet(null, stub.get().getChannel());
            return next.newCall(method, callOptions);
        }
    }

    @Dependent
    public static class App {
        @Inject
        @GrpcClient(configKey = "good")
        EchoBlockingStub stub;

        @Inject
        @GrpcClient(configKey = "other")
        EchoBlockingStub other;
    }

    @Dependent
    public static class ProviderApp {
        @Inject
        @GrpcClient(configKey = "good")
        Provider<EchoBlockingStub> stub;

        @Inject
        @GrpcClient(configKey = "other")
        ManagedChannel other;
    }

    private static void plain(String key, int port) {
        for (String[] kv : new String[][] { { GrpcClientConfig.HOST, "127.0.0.1" }, { GrpcClientConfig.PORT, String.valueOf(port) },
                { GrpcClientConfig.PLAIN_TEXT, "true" } }) {
            ClientTestConfigSource.set(String.join(".", GrpcClientConfig.GRPC_CLIENT_PREFIX, key, kv[0]), kv[1]);
        }
    }

    @Test
    @DisplayName("an interceptor that injects a stub eagerly gets a clear IllegalStateException on channel creation, no recursion")
    void eagerInjectionFailsClearly() throws Exception {
        Server server = NettyServerBuilder.forPort(0).addService(TestSupport.echoService(r -> r)).build().start();
        try {
            plain("good", server.getPort());
            plain("other", server.getPort());
            container = TestSupport.weld(true, EagerInterceptor.class, App.class).initialize();
            Throwable failure = Assertions.assertThrows(Throwable.class, () -> container.select(App.class).get());
            Assertions.assertFalse(failure instanceof StackOverflowError, "recursion");
            String chain = "";
            for (Throwable t = failure; t != null; t = t.getCause()) {
                Assertions.assertFalse(t instanceof StackOverflowError, "recursion");
                chain += t.getMessage() + "\n";
            }
            Assertions.assertTrue(chain.contains("while it is being created") && chain.contains("Instance"), chain);
        } finally {
            server.shutdownNow();
        }
    }

    @Test
    @DisplayName("an interceptor that looks the stub up lazily (Instance) works: only Provider users, a real call passes through, the lookup returns the stub of the other key")
    void lazyLookupIsSupported() throws Exception {
        LOOKED_UP_CHANNEL.set(null);
        Server server = NettyServerBuilder.forPort(0).addService(TestSupport.echoService(r -> "echo:" + r)).build().start();
        try {
            plain("good", server.getPort());
            plain("other", server.getPort());
            container = TestSupport.weld(true, LazyInterceptor.class, ProviderApp.class).initialize();
            ProviderApp app = container.select(ProviderApp.class).get();
            Assertions.assertEquals("echo:lazy", app.stub.get().say("lazy"));
            Assertions.assertNotNull(LOOKED_UP_CHANNEL.get(), "the interceptor did the lazy lookup during the call");
            Assertions.assertSame(app.other, LOOKED_UP_CHANNEL.get(), "the lazily looked up stub uses the shared channel of its key");
        } finally {
            server.shutdownNow();
        }
    }
}
