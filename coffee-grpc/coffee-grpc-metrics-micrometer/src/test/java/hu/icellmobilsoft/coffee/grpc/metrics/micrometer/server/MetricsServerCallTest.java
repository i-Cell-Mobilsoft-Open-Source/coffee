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
package hu.icellmobilsoft.coffee.grpc.metrics.micrometer.server;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import hu.icellmobilsoft.coffee.grpc.metrics.micrometer.bundle.MetricsBundle;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.ServerCall;
import io.grpc.Status;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * Response message counting of {@link MetricsServerCall} against a recording delegate.
 *
 * @since 4.0.0
 */
class MetricsServerCallTest {

    private final Counter responses = Counter.builder("responses").register(new SimpleMeterRegistry());
    private final RecordingCall delegate = new RecordingCall();
    private final MetricsServerCall<String, String> call = new MetricsServerCall<>(delegate, bundle());

    @Test
    @DisplayName("each message the delegate accepts counts once; close adds nothing and records the final status code")
    void countsMessagesNotClose() {
        call.sendMessage("a");
        call.sendMessage("b");
        call.sendMessage("c");
        Assertions.assertEquals(3, responses.count());

        call.close(Status.INTERNAL, new Metadata());
        Assertions.assertEquals(3, responses.count());
        Assertions.assertEquals(Status.Code.INTERNAL, call.getResponseCode());
        Assertions.assertEquals(List.of("a", "b", "c"), delegate.sent);
    }

    @Test
    @DisplayName("a repeated terminal close does not count anything")
    void repeatedClose() {
        call.sendMessage("a");
        call.close(Status.OK, new Metadata());
        call.close(Status.CANCELLED, new Metadata());
        Assertions.assertEquals(1, responses.count());
        Assertions.assertEquals(2, delegate.closes);
    }

    @Test
    @DisplayName("a message the delegate rejects is not counted and the exception reaches the caller")
    void rejectedMessage() {
        delegate.reject = true;
        IllegalStateException e = Assertions.assertThrows(IllegalStateException.class, () -> call.sendMessage("a"));
        Assertions.assertEquals("rejected", e.getMessage());
        Assertions.assertEquals(0, responses.count());
    }

    @Test
    @DisplayName("close without any message: zero responses")
    void closeWithoutMessage() {
        call.close(Status.FAILED_PRECONDITION, new Metadata());
        Assertions.assertEquals(0, responses.count());
    }

    private MetricsBundle bundle() {
        MetricsBundle bundle = new MetricsBundle();
        bundle.setResponseCounter(responses);
        return bundle;
    }

    private static final class RecordingCall extends ServerCall<String, String> {
        private final List<String> sent = new ArrayList<>();
        private int closes;
        private boolean reject;

        @Override
        public void request(int numMessages) {
            // not used
        }

        @Override
        public void sendHeaders(Metadata headers) {
            // not used
        }

        @Override
        public void sendMessage(String message) {
            if (reject) {
                throw new IllegalStateException("rejected");
            }
            sent.add(message);
        }

        @Override
        public void close(Status status, Metadata trailers) {
            closes++;
        }

        @Override
        public boolean isCancelled() {
            return false;
        }

        @Override
        public MethodDescriptor<String, String> getMethodDescriptor() {
            return null;
        }
    }
}
