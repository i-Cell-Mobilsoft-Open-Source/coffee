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
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

import org.jboss.weld.environment.se.Weld;
import org.jboss.weld.environment.se.WeldContainer;
import org.jboss.weld.exceptions.DeploymentException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import hu.icellmobilsoft.coffee.grpc.wildfly.client.GrpcClient;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.TestSupport;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.TestSupport.EchoGrpc.EchoBlockingStub;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.config.GrpcClientConfig;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.netty.NettyServerBuilder;

/**
 * Deployment validation of every {@link GrpcClient} config key (any injection type, channel not created yet) and the stub injection.
 */
class GrpcClientExtensionTest {

    private WeldContainer container;

    @AfterEach
    void tearDown() {
        ClientTestConfigSource.clear();
        if (container != null && container.isRunning()) {
            container.shutdown();
        }
    }

    private static void set(String key, String name, String value) {
        ClientTestConfigSource.set(String.join(".", GrpcClientConfig.GRPC_CLIENT_PREFIX, key, name), value);
    }

    private String deploymentFailure(Weld weld) {
        DeploymentException e = Assertions.assertThrows(DeploymentException.class, weld::initialize);
        StringBuilder text = new StringBuilder();
        for (Throwable t = e; t != null; t = t.getCause()) {
            text.append(t.getMessage()).append('\n');
        }
        return text.toString();
    }

    @Dependent
    public static class ChannelUser {
        @Inject
        @GrpcClient(configKey = "channel-bad")
        ManagedChannel channel;
    }

    @Dependent
    public static class StubUser {
        @Inject
        @GrpcClient(configKey = "stub-bad")
        EchoBlockingStub stub;
    }

    @Dependent
    public static class NoPlainTextUser {
        @Inject
        @GrpcClient(configKey = "no-plain-text")
        ManagedChannel channel;
    }

    @Dependent
    public static class LazyAnyUser {
        @Inject
        @GrpcClient(configKey = "any-bad")
        Instance<String> unsupportedType;
    }

    @Dependent
    public static class LookupUser {
        @Inject
        @GrpcClient(configKey = "good")
        Instance<EchoBlockingStub> stubs;
    }

    @Dependent
    public static class GoodUser {
        @Inject
        @GrpcClient(configKey = "good")
        EchoBlockingStub stub;

        @Inject
        @GrpcClient(configKey = "good")
        ManagedChannel channel;
    }

    @Test
    @DisplayName("an invalid key (also a key without plain-text, named in the message) fails the deployment for a ManagedChannel, a stub and any other injection type, although no channel exists yet; an explicit plain-text=false deploys")
    void invalidConfigFailsDeployment() {
        set("channel-bad", GrpcClientConfig.PORT, "0");
        set("stub-bad", "requestLogSize", "5");
        set("any-bad", GrpcClientConfig.DEADLINE, "-PT1S");
        set("no-plain-text", GrpcClientConfig.PORT, "8199");
        String failure = deploymentFailure(TestSupport.weld(true, ChannelUser.class, StubUser.class, LazyAnyUser.class, NoPlainTextUser.class));
        Assertions.assertTrue(failure.contains("coffee.grpc.client.channel-bad.port"), failure);
        Assertions.assertTrue(failure.contains("use [coffee.grpc.client.stub-bad.request-log-size]"), failure);
        Assertions.assertTrue(failure.contains("coffee.grpc.client.any-bad.deadline"), failure);
        Assertions.assertTrue(failure.contains("[coffee.grpc.client.no-plain-text.plain-text] must be set explicitly"), failure);
        set("good", GrpcClientConfig.PORT, "8199");
        set("good", GrpcClientConfig.PLAIN_TEXT, "false");
        container = TestSupport.weld(true, GoodUser.class).initialize();
        Assertions.assertTrue(container.isRunning());
    }

    @Dependent
    public static class BlankUser {
        @Inject
        @GrpcClient(configKey = " ")
        ManagedChannel channel;
    }

    @Test
    @DisplayName("a key without any injection point is not validated, a valid key deploys, the injected stub calls the real server and the channel is closed with the container")
    void validConfigDeploysAndCalls() throws Exception {
        set("unused", "maxInboundMetadataSize", "1");
        Server server = NettyServerBuilder.forPort(0).addService(TestSupport.echoService(r -> "echo:" + r)).build().start();
        try {
            set("good", GrpcClientConfig.PORT, String.valueOf(server.getPort()));
            set("good", GrpcClientConfig.HOST, "127.0.0.1");
            set("good", GrpcClientConfig.PLAIN_TEXT, "true");
            container = TestSupport.weld(true, GoodUser.class, LookupUser.class).initialize();
            GoodUser user = container.select(GoodUser.class).get();
            Assertions.assertEquals("echo:hi", user.stub.say("hi"));
            Assertions.assertFalse(user.channel.isShutdown());
            Assertions.assertSame(user.channel, container.select(GoodUser.class).get().channel, "one shared channel per key");
            LookupUser lookup = container.select(LookupUser.class).get();
            Assertions.assertEquals("echo:lazy", lookup.stubs.get().say("lazy"), "a stub looked up through Instance is supported too");
            Assertions.assertSame(user.channel, lookup.stubs.get().getChannel());
            container.shutdown();
            Assertions.assertTrue(user.channel.isTerminated(), "the Coffee-owned channel is closed on shutdown");
        } finally {
            server.shutdownNow();
        }
    }
}
