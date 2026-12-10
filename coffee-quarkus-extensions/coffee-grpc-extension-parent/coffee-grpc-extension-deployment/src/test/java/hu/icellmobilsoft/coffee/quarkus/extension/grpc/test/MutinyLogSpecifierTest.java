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
import java.util.logging.LogRecord;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import hu.icellmobilsoft.coffee.quarkus.extension.grpc.mutinylog.MutinyLogGrpc;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.mutinylog.Note;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * {@code @LogSpecifier} on a Quarkus generated Mutiny service (the service class is wrapped in a generated bean): the annotated service builds, and
 * with the global request/response logging unlimited the plain method logs its payload, {@code noLog} writes no entry and the size limit cuts the
 * payload.
 *
 * @author Coffee
 * @since 4.0.0
 */
class MutinyLogSpecifierTest {

    private static final int PORT = 8202;

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(MutinyLogService.class).addPackage(Note.class.getPackage()))
            .overrideConfigKey("quarkus.grpc.server.use-separate-server", "false")
            .overrideConfigKey("quarkus.http.test-port", String.valueOf(PORT))
            .overrideConfigKey("coffee.grpc.log.server.request-size", "-1")
            .overrideConfigKey("coffee.grpc.log.server.response-size", "-1")
            .setLogRecordPredicate(record -> record.getMessage() != null && record.getMessage().contains("Call [coffee.test.mutinylog"))
            .assertLogRecords(MutinyLogSpecifierTest::assertLogs);

    @Test
    void logsFollowTheMethodAnnotations() throws InterruptedException {
        ManagedChannel channel = ManagedChannelBuilder.forAddress("localhost", PORT).usePlaintext().build();
        try {
            MutinyLogGrpc.MutinyLogBlockingStub stub = MutinyLogGrpc.newBlockingStub(channel);
            stub.plain(note("PLAIN-SENTINEL"));
            stub.secret(note("SECRET-SENTINEL"));
            stub.limited(note("LIMITED-HEAD-" + "x".repeat(60) + "-LIMITED-TAIL"));
        } finally {
            channel.shutdownNow();
            channel.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    private static Note note(String text) {
        return Note.newBuilder().setText(text).build();
    }

    private static void assertLogs(List<LogRecord> records) {
        String all = records.stream().map(r -> String.valueOf(r.getParameters() != null && r.getParameters().length > 0
                ? java.text.MessageFormat.format(r.getMessage(), r.getParameters()) : r.getMessage())).reduce("", String::concat);
        Assertions.assertTrue(all.contains("PLAIN-SENTINEL"), "plain payload logged (positive control)");
        Assertions.assertFalse(all.contains("[Secret]"), "noLog writes no entry");
        Assertions.assertFalse(all.contains("SECRET-SENTINEL"), "noLog payload");
        Assertions.assertTrue(all.contains("LIMITED-HEAD-"), "limited payload logged up to the limit");
        Assertions.assertFalse(all.contains("LIMITED-TAIL"), "payload beyond the limit");
    }
}
