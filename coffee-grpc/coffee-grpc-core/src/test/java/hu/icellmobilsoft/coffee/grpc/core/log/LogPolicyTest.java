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
package hu.icellmobilsoft.coffee.grpc.core.log;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import hu.icellmobilsoft.coffee.rest.log.annotation.LogSpecifier;
import hu.icellmobilsoft.coffee.rest.log.annotation.enumeration.LogSpecifierTarget;
import io.grpc.MethodDescriptor;

/**
 * Log policy resolution and payload buffer semantics: hidden, truncated, unlimited, annotation override, proto package different
 * from the Java package, unresolved and ambiguous methods.
 */
class LogPolicyTest {

    /** Java service bean: the methods are in a Java package that has nothing to do with the proto package used below. */
    public static class Svc {

        @LogSpecifier(target = LogSpecifierTarget.REQUEST, maxEntityLogSize = LogSpecifier.UNLIMIT)
        public void openRequest() {
        }

        @LogSpecifier(target = { LogSpecifierTarget.REQUEST, LogSpecifierTarget.RESPONSE }, maxEntityLogSize = 10)
        public void truncated() {
        }

        @LogSpecifier(target = LogSpecifierTarget.RESPONSE, maxEntityLogSize = LogSpecifier.NO_LOG)
        public void hideResponse() {
        }

        @LogSpecifier(target = LogSpecifierTarget.REQUEST, maxEntityLogSize = 5)
        @LogSpecifier(target = LogSpecifierTarget.RESPONSE, maxEntityLogSize = 7)
        public void repeated() {
        }

        public void plain() {
        }

        @LogSpecifier
        public void mixedCaseName() {
        }

        public void overloaded(String s) {
        }

        public void overloaded(int i) {
        }

        @LogSpecifier(target = LogSpecifierTarget.RESPONSE, noLog = true, maxEntityLogSize = 30)
        public void noLogResponse() {
        }

        @LogSpecifier(maxEntityLogSize = Integer.MIN_VALUE)
        public void belowUnlimit() {
        }
    }

    /** Service base class: the real annotated methods. */
    public static class BaseSvc {

        @LogSpecifier(target = LogSpecifierTarget.RESPONSE, noLog = true)
        public void secret() {
        }

        @LogSpecifier(target = LogSpecifierTarget.REQUEST, maxEntityLogSize = 5)
        public void sized() {
        }
    }

    /** Subclass overriding the methods: no annotation on {@code secret}, a size on the override of the noLog-free {@code sized}. */
    public static class OverridingSvc extends BaseSvc {

        @Override
        public void secret() {
        }

        @Override
        @LogSpecifier(target = LogSpecifierTarget.REQUEST, maxEntityLogSize = 7)
        public void sized() {
        }
    }

    /** Subclass whose override sets a size, while the overridden method has noLog. */
    public static class SizedOverrideSvc extends BaseSvc {

        @Override
        @LogSpecifier(target = LogSpecifierTarget.RESPONSE, maxEntityLogSize = LogSpecifier.UNLIMIT)
        public void secret() {
        }
    }

    static final String PROTO_SERVICE = "some.other.proto.pkg.OtherName";

    private static MethodDescriptor<String, String> method(String service, String name) {
        return MethodDescriptor.<String, String> newBuilder()
                .setType(MethodDescriptor.MethodType.UNARY)
                .setFullMethodName(MethodDescriptor.generateFullMethodName(service, name))
                .setRequestMarshaller(new Marshaller())
                .setResponseMarshaller(new Marshaller())
                .build();
    }

    private static RegisteredServiceMethodLogPolicy policy(int defaultRequest, int defaultResponse) {
        RegisteredServiceMethodLogPolicy policy = new RegisteredServiceMethodLogPolicy(() -> defaultRequest, () -> defaultResponse);
        policy.register(PROTO_SERVICE, Svc.class);
        return policy;
    }

    static Stream<Arguments> resolutionTable() {
        int unlimit = LogSpecifier.UNLIMIT;
        int hidden = LogSpecifier.NO_LOG;
        int disabled = ServiceMethodLogPolicy.LOG_DISABLED;
        return Stream.of(
                // label, default request, default response, service, method, expected request (null: not asserted), expected response
                Arguments.of("global configuration opens an unannotated method", unlimit, 50, PROTO_SERVICE, "Plain", unlimit, 50),
                Arguments.of("annotation: request opened, response takes the default", 0, unlimit, PROTO_SERVICE, "OpenRequest", unlimit, unlimit),
                Arguments.of("annotation: truncated both directions", 0, unlimit, PROTO_SERVICE, "Truncated", 10, 10),
                Arguments.of("annotation hides what the default would open", 0, unlimit, PROTO_SERVICE, "HideResponse", null, 0),
                Arguments.of("annotation: repeated per direction", 0, unlimit, PROTO_SERVICE, "Repeated", 5, 7),
                Arguments.of("method name is case insensitive", 0, unlimit, PROTO_SERVICE, "MIXEDcasename", unlimit, null),
                Arguments.of("unregistered service stays hidden", unlimit, unlimit, "not.registered.Service", "Plain", 0, 0),
                Arguments.of("unknown method stays hidden", unlimit, unlimit, PROTO_SERVICE, "NoSuchMethod", 0, 0),
                Arguments.of("noLog disables its target, beats maxEntityLogSize; request takes the global default", unlimit, unlimit, PROTO_SERVICE,
                        "NoLogResponse", unlimit, disabled),
                Arguments.of("a size below UNLIMIT is hidden, never disabled", unlimit, unlimit, PROTO_SERVICE, "BelowUnlimit", hidden, hidden),
                Arguments.of("overloaded Java method is ambiguous and stays hidden", unlimit, unlimit, PROTO_SERVICE, "Overloaded", 0, 0));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("resolutionTable")
    void resolution(String label, int defaultRequest, int defaultResponse, String service, String method, Integer expectedRequest,
            Integer expectedResponse) {
        RegisteredServiceMethodLogPolicy policy = policy(defaultRequest, defaultResponse);
        if (expectedRequest != null) {
            Assertions.assertEquals(expectedRequest, policy.requestLogSize(method(service, method)), label + " (request)");
        }
        if (expectedResponse != null) {
            Assertions.assertEquals(expectedResponse, policy.responseLogSize(method(service, method)), label + " (response)");
        }
    }

    @Test
    @DisplayName("the disabled marker is distinct from the hidden 0 / NO_LOG")
    void disabledDiffersFromHidden() {
        Assertions.assertNotEquals(LogSpecifier.NO_LOG, ServiceMethodLogPolicy.LOG_DISABLED);
    }

    @Test
    @DisplayName("overrides up the hierarchy: a noLog on any same-signature method wins; otherwise the most specific annotation gives the size")
    void noLogWinsAcrossOverrides() {
        RegisteredServiceMethodLogPolicy policy = new RegisteredServiceMethodLogPolicy(() -> LogSpecifier.UNLIMIT, () -> LogSpecifier.UNLIMIT);
        policy.register("proto.Overriding", OverridingSvc.class);
        policy.register("proto.SizedOverride", SizedOverrideSvc.class);
        Assertions.assertEquals(ServiceMethodLogPolicy.LOG_DISABLED, policy.responseLogSize(method("proto.Overriding", "Secret")),
                "an unannotated override must not hide the noLog of the overridden method");
        Assertions.assertEquals(ServiceMethodLogPolicy.LOG_DISABLED, policy.responseLogSize(method("proto.SizedOverride", "Secret")),
                "a size on the override must not open what the overridden method disables");
        Assertions.assertEquals(LogSpecifier.UNLIMIT, policy.requestLogSize(method("proto.Overriding", "Secret")));
        Assertions.assertEquals(7, policy.requestLogSize(method("proto.Overriding", "Sized")), "most specific annotation");
    }

    @Test
    @DisplayName("the lookup is lazy: a service registered after the policy was created (and used) is resolved")
    void lazyRegistration() {
        RegisteredServiceMethodLogPolicy policy = new RegisteredServiceMethodLogPolicy(() -> 0, () -> 0);
        Assertions.assertEquals(0, policy.requestLogSize(method(PROTO_SERVICE, "OpenRequest")));
        policy.register(PROTO_SERVICE, Svc.class);
        Assertions.assertEquals(LogSpecifier.UNLIMIT, policy.requestLogSize(method(PROTO_SERVICE, "OpenRequest")));
    }

    @Test
    @DisplayName("PayloadLogBuffer: hidden counts but never stringifies; unlimited keeps everything; truncated stops at the limit")
    void bufferSemantics() {
        AtomicInteger conversions = new AtomicInteger();
        Object probe = new Object() {
            @Override
            public String toString() {
                conversions.incrementAndGet();
                return "SENTINEL-PAYLOAD-" + "x".repeat(100);
            }
        };

        PayloadLogBuffer hidden = new PayloadLogBuffer(0);
        Assertions.assertNull(hidden.append(probe));
        Assertions.assertNull(hidden.append(probe));
        Assertions.assertEquals(0, conversions.get(), "hidden mode must not convert the message to a string");
        Assertions.assertEquals(2, hidden.count());
        Assertions.assertEquals(PayloadLogBuffer.HIDDEN, hidden.render());
        Assertions.assertFalse(hidden.render().contains("SENTINEL"));

        PayloadLogBuffer unlimited = new PayloadLogBuffer(LogSpecifier.UNLIMIT);
        unlimited.append(probe);
        Assertions.assertEquals(1, conversions.get());
        Assertions.assertTrue(unlimited.render().contains("x".repeat(100)));
        Assertions.assertFalse(unlimited.render().contains(PayloadLogBuffer.TRUNCATED));

        PayloadLogBuffer truncated = new PayloadLogBuffer(20);
        String part = truncated.append(probe);
        Assertions.assertTrue(truncated.render().contains("SENTINEL-"));
        Assertions.assertFalse(truncated.render().contains("x".repeat(20)), "text beyond the limit is cut");
        Assertions.assertTrue(truncated.render().endsWith(PayloadLogBuffer.TRUNCATED));
        Assertions.assertTrue(part.endsWith(PayloadLogBuffer.TRUNCATED));
        int conversionsBefore = conversions.get();
        Assertions.assertNull(truncated.append(probe), "limit reached: nothing more is collected");
        Assertions.assertEquals(conversionsBefore, conversions.get(), "limit reached: no further conversion");
        Assertions.assertEquals(2, truncated.count());

        PayloadLogBuffer invalid = new PayloadLogBuffer(-5);
        Assertions.assertEquals(PayloadLogBuffer.HIDDEN, invalid.render(), "an invalid negative limit is hidden, not unlimited");
    }

    @Test
    @DisplayName("PayloadLogBuffer: the part header is counted before the message budget; the marker is added only if text was cut")
    void bufferHeaderBudget() {
        String header = "[#1#]\n";
        String fits = "a".repeat(20 - header.length());
        PayloadLogBuffer exact = new PayloadLogBuffer(20);
        Assertions.assertEquals(fits, exact.append(fits));
        Assertions.assertEquals(header + fits, exact.render(), "nothing cut: no marker");
        Assertions.assertNull(exact.append("next"), "budget used up: the next part is not collected");
        Assertions.assertEquals(header + fits + PayloadLogBuffer.TRUNCATED, exact.render(), "the dropped part is marked");

        PayloadLogBuffer shortMessage = new PayloadLogBuffer(30);
        String eighteen = "b".repeat(18);
        Assertions.assertEquals(eighteen, shortMessage.append(eighteen));
        Assertions.assertFalse(shortMessage.render().contains(PayloadLogBuffer.TRUNCATED));

        PayloadLogBuffer cut = new PayloadLogBuffer(20);
        String fourteen = "b".repeat(14);
        Assertions.assertEquals(fourteen + PayloadLogBuffer.TRUNCATED, cut.append(fourteen + "cccc"), "18 characters with a 14 character budget");
        Assertions.assertEquals(header + fourteen + PayloadLogBuffer.TRUNCATED, cut.render());

        PayloadLogBuffer headerOnly = new PayloadLogBuffer(3);
        Assertions.assertNull(headerOnly.append("x"));
        Assertions.assertEquals(PayloadLogBuffer.TRUNCATED, headerOnly.render());
    }

    @Test
    @DisplayName("PayloadLogBuffer: unlimited returns every message in full but caps the collected aggregate at UNLIMITED_AGGREGATE_CAP")
    void unlimitedAggregateCapped() {
        String big = "y".repeat(PayloadLogBuffer.UNLIMITED_AGGREGATE_CAP / 2);
        PayloadLogBuffer unlimited = new PayloadLogBuffer(LogSpecifier.UNLIMIT);
        for (int i = 0; i < 5; i++) {
            Assertions.assertEquals(big, unlimited.append(big), "the part itself is not cut");
        }
        String rendered = unlimited.render();
        Assertions.assertTrue(rendered.length() <= PayloadLogBuffer.UNLIMITED_AGGREGATE_CAP + PayloadLogBuffer.TRUNCATED.length(),
                "aggregate length " + rendered.length());
        Assertions.assertTrue(rendered.endsWith(PayloadLogBuffer.TRUNCATED));
        Assertions.assertEquals(1, rendered.split(java.util.regex.Pattern.quote(PayloadLogBuffer.TRUNCATED), -1).length - 1, "one marker");
        Assertions.assertEquals(5, unlimited.count());

        PayloadLogBuffer fragments = PayloadLogBuffer.fragmentsOnly(LogSpecifier.UNLIMIT);
        for (int i = 0; i < 5; i++) {
            Assertions.assertEquals(big, fragments.append(big));
        }
    }

    private static final class Marshaller implements MethodDescriptor.Marshaller<String> {

        @Override
        public InputStream stream(String value) {
            return new ByteArrayInputStream(value.getBytes());
        }

        @Override
        public String parse(InputStream stream) {
            return "";
        }
    }
}
