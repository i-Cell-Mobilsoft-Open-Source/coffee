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

import org.junit.jupiter.api.Assertions;

import com.google.protobuf.Any;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.rpc.ErrorInfo;
import com.google.rpc.LocalizedMessage;

import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.protobuf.StatusProto;

/**
 * Client-side view of a failed call.
 *
 * @param status
 *            status
 * @param trailers
 *            trailers
 * @param details
 *            rich error details ({@code grpc-status-details-bin}), empty if none
 * @author Coffee
 * @since 4.0.0
 */
public record StatusAssert(Status status, Metadata trailers, List<Any> details) {

    /** Runs the call and returns its failure. */
    public static StatusAssert failure(Runnable call) {
        StatusRuntimeException e = Assertions.assertThrows(StatusRuntimeException.class, call::run);
        com.google.rpc.Status rich = StatusProto.fromThrowable(e);
        return new StatusAssert(e.getStatus(), e.getTrailers(), rich == null ? List.of() : rich.getDetailsList());
    }

    /** Asserts the code and that the sentinel is nowhere in the description, the trailers and the details. */
    public StatusAssert assertCode(Status.Code code, String context) {
        Assertions.assertEquals(code, status.getCode(), context + " -> " + status);
        String all = status.getDescription() + " " + trailers + " " + details;
        Assertions.assertFalse(all.contains(EchoService.SECRET), context + " leaked: " + all);
        return this;
    }

    /**
     * The status has no description text ({@code null}, or empty: a mapped {@code com.google.rpc.Status} without message reaches the client with an
     * empty description).
     */
    public StatusAssert assertNoDescription(String context) {
        Assertions.assertTrue(status.getDescription() == null || status.getDescription().isEmpty(), context + " description: " + status);
        return this;
    }

    /**
     * Error info detail, if any.
     *
     * @return error info or {@code null}
     */
    public ErrorInfo errorInfo() {
        return unpack(ErrorInfo.class);
    }

    /**
     * Localized message detail, if any.
     *
     * @return localized message or {@code null}
     */
    public LocalizedMessage localizedMessage() {
        return unpack(LocalizedMessage.class);
    }

    private <T extends com.google.protobuf.Message> T unpack(Class<T> type) {
        for (Any any : details) {
            if (any.is(type)) {
                try {
                    return any.unpack(type);
                } catch (InvalidProtocolBufferException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
        return null;
    }
}
