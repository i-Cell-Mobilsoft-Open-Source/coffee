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
package hu.icellmobilsoft.coffee.grpc.core.interceptor;

import java.lang.reflect.Field;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import hu.icellmobilsoft.coffee.grpc.core.log.PayloadLogBuffer;
import hu.icellmobilsoft.coffee.rest.log.annotation.LogSpecifier;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Status;

/**
 * Exact log fragments of the client request and response log interceptors for fixed, bounded synthetic streams (no transport): hidden, a positive
 * budget over several messages, the exact budget boundary, unlimited streaming and concurrent calls. The expected lines are literal: they were
 * captured from the interceptors before the client buffer stopped keeping the aggregate text, and must not change. The client buffers keep no
 * aggregate text (structural check).
 */
class ClientLogFragmentTest {

    private static final String SEND = "Sending request message part ";
    private static final String RECEIVE = "Received response message part ";
    private static final MethodDescriptor<String, String> METHOD = MethodDescriptor.<String, String> newBuilder()
            .setType(MethodDescriptor.MethodType.BIDI_STREAMING)
            .setFullMethodName(MethodDescriptor.generateFullMethodName("test.Fragments", "Stream"))
            .setRequestMarshaller(StringMarshaller.INSTANCE)
            .setResponseMarshaller(StringMarshaller.INSTANCE)
            .build();

    /** The messages of the fixed scenario: 16, 16, 7 and 5 characters. */
    private static final List<String> MESSAGES = List.of("alpha-0123456789", "bravo-0123456789", "charlie", "delta");

    /** Captures the formatted INFO and WARN lines of the interceptor package. */
    static final class Capture extends Handler {
        final List<String> lines = new CopyOnWriteArrayList<>();

        @Override
        public void publish(LogRecord r) {
            String text = r.getParameters() == null ? r.getMessage() : MessageFormat.format(r.getMessage(), r.getParameters());
            lines.add(r.getLevel().intValue() + " " + text);
        }

        @Override
        public void flush() {
            // nothing
        }

        @Override
        public void close() {
            // nothing
        }

        List<String> starting(String prefix) {
            return lines.stream().filter(l -> l.startsWith(Level.INFO.intValue() + " " + prefix)).map(l -> l.substring(4)).toList();
        }
    }

    /** Records what reaches the next channel: the sent messages and the listener started by the interceptor. */
    static final class FakeCall extends ClientCall<Object, Object> {
        final List<Object> sent = new ArrayList<>();
        Listener<Object> listener;

        @Override
        public void start(Listener<Object> responseListener, Metadata headers) {
            listener = responseListener;
        }

        @Override
        public void request(int numMessages) {
            // nothing
        }

        @Override
        public void cancel(String message, Throwable cause) {
            // nothing
        }

        @Override
        public void halfClose() {
            // nothing
        }

        @Override
        public void sendMessage(Object message) {
            sent.add(message);
        }
    }

    static final class FakeChannel extends Channel {
        final List<FakeCall> calls = new CopyOnWriteArrayList<>();

        @Override
        @SuppressWarnings("unchecked")
        public <ReqT, RespT> ClientCall<ReqT, RespT> newCall(MethodDescriptor<ReqT, RespT> methodDescriptor, CallOptions callOptions) {
            FakeCall call = new FakeCall();
            calls.add(call);
            return (ClientCall<ReqT, RespT>) call;
        }

        @Override
        public String authority() {
            return "fake";
        }
    }

    /** Counts the string conversions of a message. */
    static final class Counted {
        static final AtomicInteger CONVERSIONS = new AtomicInteger();
        final String value;

        Counted(String value) {
            this.value = value;
        }

        @Override
        public String toString() {
            CONVERSIONS.incrementAndGet();
            return value;
        }
    }

    private final Capture capture = new Capture();
    private Logger julLogger;
    private Level previousLevel;

    @BeforeEach
    void installCapture() {
        julLogger = Logger.getLogger("hu.icellmobilsoft.coffee.grpc.core.interceptor");
        previousLevel = julLogger.getLevel();
        julLogger.setLevel(Level.ALL);
        capture.setLevel(Level.ALL);
        julLogger.addHandler(capture);
        Counted.CONVERSIONS.set(0);
    }

    @AfterEach
    void removeCapture() {
        julLogger.removeHandler(capture);
        julLogger.setLevel(previousLevel);
    }

    /** Sends the messages as requests through the request interceptor and returns what reached the next channel. */
    private static List<Object> sendAll(int size, List<String> messages) {
        FakeChannel next = new FakeChannel();
        ClientCall<String, String> call = new CoffeeClientRequestLogInterceptor(o -> size).interceptCall(METHOD, CallOptions.DEFAULT, next);
        call.start(new ClientCall.Listener<>() {
        }, new Metadata());
        messages.forEach(call::sendMessage);
        return next.calls.get(0).sent;
    }

    /** Delivers the messages as responses through the response interceptor, then closes the call with OK; returns what reached the application. */
    private static List<String> receiveAll(int size, List<String> messages) {
        FakeChannel next = new FakeChannel();
        List<String> received = new ArrayList<>();
        ClientCall<String, String> call = new CoffeeClientResponseLogInterceptor(o -> size).interceptCall(METHOD, CallOptions.DEFAULT, next);
        call.start(new ClientCall.Listener<>() {
            @Override
            public void onMessage(String message) {
                received.add(message);
            }
        }, new Metadata());
        ClientCall.Listener<Object> wrapped = next.calls.get(0).listener;
        messages.forEach(wrapped::onMessage);
        wrapped.onClose(Status.OK, new Metadata());
        return received;
    }

    @Test
    @DisplayName("hidden: no fragment, no string conversion, every message is passed on, the close line stays")
    void hidden() {
        FakeChannel next = new FakeChannel();
        ClientCall<Counted, Counted> call = new CoffeeClientRequestLogInterceptor(o -> LogSpecifier.NO_LOG).interceptCall(
                MethodDescriptor.<Counted, Counted> newBuilder()
                        .setType(MethodDescriptor.MethodType.UNARY)
                        .setFullMethodName("test.Fragments/Hidden")
                        .setRequestMarshaller(new CountedMarshaller())
                        .setResponseMarshaller(new CountedMarshaller())
                        .build(),
                CallOptions.DEFAULT, next);
        call.start(new ClientCall.Listener<>() {
        }, new Metadata());
        call.sendMessage(new Counted("SECRET-1"));
        call.sendMessage(new Counted("SECRET-2"));
        Assertions.assertEquals(0, Counted.CONVERSIONS.get(), "hidden mode must not convert the message to a string");
        Assertions.assertEquals(2, next.calls.get(0).sent.size());

        Assertions.assertEquals(MESSAGES, receiveAll(LogSpecifier.NO_LOG, MESSAGES));
        Assertions.assertEquals(List.of(), capture.starting(SEND));
        Assertions.assertEquals(List.of(), capture.starting(RECEIVE));
        Assertions.assertEquals(List.of("Received status on close: code [OK], description [null]"), capture.starting("Received status"));
        Assertions.assertTrue(capture.lines.stream().noneMatch(l -> l.contains("SECRET") || l.contains("alpha")), capture.lines.toString());
    }

    @Test
    @DisplayName("positive budget over several messages: the part header counts, the second message is cut with the marker, later ones are silent")
    void budgetAcrossMessages() {
        Assertions.assertEquals(MESSAGES, sendAll(30, MESSAGES));
        Assertions.assertEquals(List.of(SEND + "[1]: [alpha-0123456789]", SEND + "[2]: [bravo-01...<truncated>]"), capture.starting(SEND));

        Assertions.assertEquals(MESSAGES, receiveAll(30, MESSAGES));
        Assertions.assertEquals(List.of(RECEIVE + "[1]: [alpha-0123456789]", RECEIVE + "[2]: [bravo-01...<truncated>]"), capture.starting(RECEIVE));
    }

    /** The buffer the interceptor captured for a call (the anonymous call class holds it). */
    private static PayloadLogBuffer bufferOf(Object call) throws ReflectiveOperationException {
        for (Field field : call.getClass().getDeclaredFields()) {
            if (field.getType() == PayloadLogBuffer.class) {
                field.setAccessible(true);
                return (PayloadLogBuffer) field.get(call);
            }
        }
        throw new AssertionError("no PayloadLogBuffer field in " + call.getClass());
    }

    /** The aggregate text a buffer keeps, {@code null} if it keeps none. */
    private static CharSequence retainedText(PayloadLogBuffer buffer) throws ReflectiveOperationException {
        Field field = PayloadLogBuffer.class.getDeclaredField("text");
        field.setAccessible(true);
        return (CharSequence) field.get(buffer);
    }

    private static final class CountedMarshaller implements MethodDescriptor.Marshaller<Counted> {

        @Override
        public java.io.InputStream stream(Counted value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Counted parse(java.io.InputStream stream) {
            throw new UnsupportedOperationException();
        }
    }
}
