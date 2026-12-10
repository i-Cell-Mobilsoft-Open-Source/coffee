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
package hu.icellmobilsoft.coffee.grpc.wildfly.client;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.function.Function;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.spi.InjectionPoint;

import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigProvider;
import org.jboss.weld.environment.se.Weld;

import hu.icellmobilsoft.coffee.grpc.core.config.GrpcLogConfig;
import hu.icellmobilsoft.coffee.grpc.core.config.GrpcPropagationConfig;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.config.GrpcClientConfig;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.extension.GrpcClientExtension;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.extension.GrpcClientProducerFactory;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.extension.ManagedChannelProducer;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.interceptor.GrpcClientInterceptorRegistry;
import hu.icellmobilsoft.coffee.se.logging.Logger;
import io.grpc.Channel;
import io.grpc.MethodDescriptor;
import io.grpc.ServerServiceDefinition;
import io.grpc.stub.AbstractBlockingStub;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.ServerCalls;

/**
 * Shared test fixtures: the CDI beans the client needs from the container, an echo method with a String marshaller and a hand-written stub
 * shaped like a generated {@code *Grpc.newBlockingStub}.
 */
public final class TestSupport {

    /** Full name of the echo service. */
    public static final String SERVICE = "test.Echo";

    /** Unary echo method. */
    public static final MethodDescriptor<String, String> ECHO = MethodDescriptor.<String, String> newBuilder()
            .setType(MethodDescriptor.MethodType.UNARY).setFullMethodName(MethodDescriptor.generateFullMethodName(SERVICE, "Say"))
            .setRequestMarshaller(StringMarshaller.INSTANCE).setResponseMarshaller(StringMarshaller.INSTANCE).build();

    private TestSupport() {
    }

    /**
     * Weld container with the client beans, optionally with the extension.
     *
     * @param withExtension
     *            register {@link GrpcClientExtension}
     * @param beans
     *            further bean classes
     * @return the configured, not yet started container
     */
    public static Weld weld(boolean withExtension, Class<?>... beans) {
        Weld weld = new Weld().disableDiscovery().addBeanClasses(ManagedChannelProducer.class, GrpcClientProducerFactory.class, GrpcClientConfig.class,
                GrpcClientInterceptorRegistry.class, GrpcPropagationConfig.class, GrpcLogConfig.class, LoggerProducer.class, ConfigBean.class)
                .addBeanClasses(beans);
        if (withExtension) {
            weld.addExtension(new GrpcClientExtension());
        }
        return weld;
    }

    /** Echo service: replies with the request prefixed by the given function. */
    public static ServerServiceDefinition echoService(Function<String, String> reply) {
        return ServerServiceDefinition.builder(SERVICE).addMethod(ECHO, ServerCalls.asyncUnaryCall((request, observer) -> {
            observer.onNext(reply.apply(request));
            observer.onCompleted();
        })).build();
    }

    /** Generated-code shaped container of the test stub. */
    public static final class EchoGrpc {

        private EchoGrpc() {
        }

        /** Same factory name and shape as the generated code. */
        public static EchoBlockingStub newBlockingStub(Channel channel) {
            return new EchoBlockingStub(channel, io.grpc.CallOptions.DEFAULT);
        }

        /** Blocking stub. */
        public static final class EchoBlockingStub extends AbstractBlockingStub<EchoBlockingStub> {

            private EchoBlockingStub(Channel channel, io.grpc.CallOptions callOptions) {
                super(channel, callOptions);
            }

            @Override
            protected EchoBlockingStub build(Channel channel, io.grpc.CallOptions callOptions) {
                return new EchoBlockingStub(channel, callOptions);
            }

            /** Echo call. */
            public String say(String request) {
                return ClientCalls.blockingUnaryCall(getChannel(), ECHO, getCallOptions(), request);
            }
        }
    }

    /** Logger producer as the Coffee CDI module has it. */
    @ApplicationScoped
    public static class LoggerProducer {

        /**
         * @param ip
         *            injection point
         * @return logger of the injecting class
         */
        @Produces
        @Dependent
        public Logger logger(InjectionPoint ip) {
            return Logger.getLogger(ip.getMember().getDeclaringClass());
        }
    }

    /** Config producer as the MicroProfile Config CDI integration has it. */
    @ApplicationScoped
    public static class ConfigBean {

        /**
         * @return the config
         */
        @Produces
        @Dependent
        public Config config() {
            return ConfigProvider.getConfig();
        }
    }

    private enum StringMarshaller implements MethodDescriptor.Marshaller<String> {
        INSTANCE;

        @Override
        public InputStream stream(String value) {
            return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public String parse(InputStream stream) {
            try {
                return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
