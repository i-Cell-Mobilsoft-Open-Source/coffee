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
package hu.icellmobilsoft.coffee.quarkus.extension.grpc.test;

import java.util.List;
import java.util.Set;
import java.util.logging.LogRecord;
import java.util.stream.Collectors;

import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Default;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.inject.Inject;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import hu.icellmobilsoft.coffee.dto.common.LogConstants;
import hu.icellmobilsoft.coffee.grpc.core.interceptor.CoffeeErrorServerInterceptor;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.interceptor.QuarkusCoffeeContextServerInterceptor;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.interceptor.QuarkusCoffeeErrorServerInterceptor;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.interceptor.QuarkusCoffeeServerRequestLogInterceptor;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.interceptor.QuarkusCoffeeServerResponseLogInterceptor;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.interceptor.QuarkusInboundDeadlineServerInterceptor;
import hu.icellmobilsoft.coffee.se.logging.mdc.MDC;
import io.grpc.Channel;
import io.grpc.ClientInterceptor;
import io.grpc.ServerInterceptor;
import io.quarkus.arc.Arc;
import io.quarkus.grpc.GrpcClient;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * Registration of the Coffee adapters and of application {@code @GrpcGlobalInterceptor} beans on the real extension: qualifier, single invocation,
 * effective order on the server stack, client asymmetry, Quarkus unused-interceptor warning.
 *
 * @author Coffee
 * @since 4.0.0
 */
class RegistrationTest {

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(EchoGrpc.SERVICE_CLASSES)
                    .addClasses(GrpcGlobalInterceptorLiteral.class, RecordingServerInterceptor.class, DualServerInterceptor.class,
                            QualifierOnlyClientInterceptor.class, GlobalClientInterceptor.class))
            .overrideConfigKey("quarkus.grpc.server.use-separate-server", "false")
            .overrideConfigKey("quarkus.http.test-port", String.valueOf(EchoGrpc.HTTP_PORT))
            .overrideConfigKey("quarkus.grpc.clients.echo.host", "localhost")
            .overrideConfigKey("quarkus.grpc.clients.echo.port", String.valueOf(EchoGrpc.HTTP_PORT))
            .overrideConfigKey("quarkus.grpc.clients.echo.test-port", String.valueOf(EchoGrpc.HTTP_PORT))
            .setLogRecordPredicate(record -> record.getMessage() != null && record.getMessage().contains("unused"))
            .assertLogRecords(RegistrationTest::assertUnusedInterceptorWarning);

    @Inject
    @GrpcClient("echo")
    Channel channel;

    @BeforeEach
    void reset() {
        InterceptorFrames.reset();
    }

    @Test
    void applicationInterceptorsAreQualifiedNotDefault() {
        BeanManager beanManager = Arc.container().beanManager();
        Set<Class<?>> qualified = beanClasses(beanManager.getBeans(ServerInterceptor.class, GrpcGlobalInterceptorLiteral.INSTANCE));
        Assertions.assertEquals(Set.of(RecordingServerInterceptor.class, DualServerInterceptor.class), qualified);
        Assertions.assertTrue(beanClasses(beanManager.getBeans(ServerInterceptor.class, Any.Literal.INSTANCE)).containsAll(qualified));
        Set<Class<?>> defaults = beanClasses(beanManager.getBeans(ServerInterceptor.class));
        Assertions.assertFalse(defaults.contains(RecordingServerInterceptor.class), "accidentally @Default: " + defaults);
        Assertions.assertFalse(defaults.contains(DualServerInterceptor.class), "accidentally @Default: " + defaults);
        for (Bean<?> bean : beanManager.getBeans(ServerInterceptor.class, GrpcGlobalInterceptorLiteral.INSTANCE)) {
            Assertions.assertFalse(bean.getQualifiers().contains(Default.Literal.INSTANCE), bean + " " + bean.getQualifiers());
        }
        Assertions.assertEquals(Set.of(QualifierOnlyClientInterceptor.class, GlobalClientInterceptor.class),
                beanClasses(beanManager.getBeans(ClientInterceptor.class, GrpcGlobalInterceptorLiteral.INSTANCE)));
    }

    @Test
    void serverInterceptorsRunOnceInPriorityOrder() {
        String response = EchoGrpc.call(channel, EchoGrpc.CALL, "throw:ok", null);
        Assertions.assertTrue(response.startsWith("sid="), response);
        Assertions.assertEquals(1, InterceptorFrames.invocations("RecordingServerInterceptor"));
        Assertions.assertEquals(1, InterceptorFrames.invocations("DualServerInterceptor"));

        List<String> stack = InterceptorFrames.lastStack();
        // the duplicated-context interceptor (MAX-5) continues on another dispatch, its frame is not on this stack
        // the inbound deadline is read outside the blocking dispatch, on the event loop
        assertOrdered(stack, "io.quarkus.grpc.runtime.supports.context.GrpcRequestContextGrpcInterceptor",
                QuarkusInboundDeadlineServerInterceptor.class.getName(), "io.quarkus.grpc.runtime.supports.blocking.BlockingServerInterceptor", QuarkusCoffeeContextServerInterceptor.class.getName(),
                QuarkusCoffeeServerRequestLogInterceptor.class.getName(), QuarkusCoffeeServerResponseLogInterceptor.class.getName(),
                "io.quarkus.grpc.runtime.supports.exc.ExceptionInterceptor",
                DualServerInterceptor.class.getName(), RecordingServerInterceptor.class.getName(), QuarkusCoffeeErrorServerInterceptor.class.getName(),
                CoffeeErrorServerInterceptor.class.getName());
        for (String name : List.of(QuarkusInboundDeadlineServerInterceptor.class.getName(), QuarkusCoffeeContextServerInterceptor.class.getName(),
                QuarkusCoffeeErrorServerInterceptor.class.getName(),
                RecordingServerInterceptor.class.getName(), DualServerInterceptor.class.getName())) {
            Assertions.assertEquals(1, stack.stream().filter(name::equals).count(), name + " in " + stack);
        }
    }

    @Test
    void clientInterceptorsNeedTheQuarkusAnnotation() {
        MDC.put(LogConstants.LOG_SESSION_ID, "client-sid-1");
        try {
            String response = EchoGrpc.call(channel, EchoGrpc.CALL, "throw:ok", null);
            // the Coffee context client adapter put the MDC session id on the outgoing call
            Assertions.assertTrue(response.startsWith("sid=client-sid-1,"), response);
        } finally {
            MDC.remove(LogConstants.LOG_SESSION_ID);
        }
        Assertions.assertEquals(0, InterceptorFrames.invocations("QualifierOnlyClientInterceptor"));
        Assertions.assertEquals(1, InterceptorFrames.invocations("GlobalClientInterceptor"));
    }

    private static void assertUnusedInterceptorWarning(List<LogRecord> records) {
        String warnings = records.stream()
                .map(record -> record.getParameters() == null ? record.getMessage() : String.format(record.getMessage(), record.getParameters()))
                .collect(Collectors.joining("\n"));
        Assertions.assertTrue(warnings.contains(CoffeeErrorServerInterceptor.class.getName()), warnings);
    }

    private static void assertOrdered(List<String> stack, String... outerToInner) {
        int previous = -1;
        for (String name : outerToInner) {
            int index = stack.indexOf(name);
            Assertions.assertTrue(index > previous, name + " out of order in " + stack);
            previous = index;
        }
    }

    private static Set<Class<?>> beanClasses(Set<Bean<?>> beans) {
        return beans.stream().map(Bean::getBeanClass).collect(Collectors.toSet());
    }
}
