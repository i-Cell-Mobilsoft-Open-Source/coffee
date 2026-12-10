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

import java.text.MessageFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import hu.icellmobilsoft.coffee.quarkus.extension.grpc.mutinylog.MutinyLogGrpc;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.mutinylog.Note;
import io.grpc.BindableService;
import io.grpc.CallOptions;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.MethodDescriptor;
import io.grpc.ServerServiceDefinition;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.ServerCalls;
import io.quarkus.grpc.GrpcService;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A service that the log policy cannot register (its {@code bindService()} fails when the policy is built) is skipped with one warning naming
 * it: its calls still succeed with the payload hidden, the other services keep their log policy and the policy is built only once.
 *
 * @author Coffee
 * @since 4.0.0
 */
class LogPolicyRegistrationFailureTest {

    private static final int PORT = 8203;

    private static final MethodDescriptor<String, String> PING = MethodDescriptor.<String, String> newBuilder()
            .setType(MethodDescriptor.MethodType.UNARY)
            .setFullMethodName(MethodDescriptor.generateFullMethodName(BindFailureService.SERVICE, "Ping"))
            .setRequestMarshaller(EchoGrpc.StringMarshaller.INSTANCE)
            .setResponseMarshaller(EchoGrpc.StringMarshaller.INSTANCE)
            .build();

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(MutinyLogService.class, BindFailureService.class, EchoGrpc.StringMarshaller.class,
                    EchoGrpc.PayloadStream.class).addPackage(Note.class.getPackage()))
            .overrideConfigKey("quarkus.grpc.server.use-separate-server", "false")
            .overrideConfigKey("quarkus.http.test-port", String.valueOf(PORT))
            .overrideConfigKey("coffee.grpc.log.server.request-size", "-1")
            .overrideConfigKey("coffee.grpc.log.server.response-size", "-1")
            .setLogRecordPredicate(record -> record.getMessage() != null
                    && (text(record).contains("gRPC log policy") || text(record).contains("SENTINEL")))
            .assertLogRecords(LogPolicyRegistrationFailureTest::assertLogs);

    @Test
    void failingServiceIsSkipped() throws InterruptedException {
        BindFailureService.failBind = true;
        ManagedChannel channel = ManagedChannelBuilder.forAddress("localhost", PORT).usePlaintext().build();
        try {
            for (int i = 0; i < 2; i++) {
                Assertions.assertEquals("pong", ClientCalls.blockingUnaryCall(channel, PING, CallOptions.DEFAULT, "PING-SENTINEL"));
                Assertions.assertNotNull(MutinyLogGrpc.newBlockingStub(channel).plain(Note.newBuilder().setText("PLAIN-SENTINEL").build()));
            }
        } finally {
            BindFailureService.failBind = false;
            channel.shutdownNow();
            channel.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    private static void assertLogs(List<LogRecord> records) {
        List<LogRecord> skipped = records.stream().filter(r -> text(r).contains("gRPC log policy")).toList();
        Assertions.assertEquals(1, skipped.size(),
                "one warning, the policy is built once: " + skipped.stream().map(LogPolicyRegistrationFailureTest::text).toList());
        LogRecord warning = skipped.get(0);
        Assertions.assertEquals(Level.WARNING, warning.getLevel());
        Assertions.assertTrue(text(warning).contains(BindFailureService.class.getName()), text(warning));
        Assertions.assertTrue(warning.getThrown() instanceof IllegalStateException, String.valueOf(warning.getThrown()));
        Assertions.assertTrue(records.stream().anyMatch(r -> text(r).contains("PLAIN-SENTINEL")), "the other service keeps its log policy");
        Assertions.assertTrue(records.stream().noneMatch(r -> text(r).contains("PING-SENTINEL")), "skipped service payload is hidden");
    }

    private static String text(LogRecord record) {
        return record.getParameters() != null && record.getParameters().length > 0 ? MessageFormat.format(record.getMessage(), record.getParameters())
                : record.getMessage();
    }

    /**
     * Service whose {@code bindService()} fails once {@link #failBind} is set, after the server has bound it at startup.
     */
    @GrpcService
    public static class BindFailureService implements BindableService {

        static final String SERVICE = "coffee.test.BindFailure";

        static volatile boolean failBind;

        @Override
        public ServerServiceDefinition bindService() {
            if (failBind) {
                throw new IllegalStateException("bindService failure");
            }
            return ServerServiceDefinition.builder(SERVICE)
                    .addMethod(PING, ServerCalls.asyncUnaryCall((String request, io.grpc.stub.StreamObserver<String> observer) -> {
                        observer.onNext("pong");
                        observer.onCompleted();
                    }))
                    .build();
        }
    }
}
