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

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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

    @Test
    @DisplayName("hidden by default: a resolved method without annotation takes the global default 0")
    void hiddenByDefault() {
        RegisteredServiceMethodLogPolicy policy = policy(0, 0);
        Assertions.assertEquals(0, policy.requestLogSize(method(PROTO_SERVICE, "Plain")));
        Assertions.assertEquals(0, policy.responseLogSize(method(PROTO_SERVICE, "Plain")));
    }

    @Test
    @DisplayName("explicit global configuration opens the resolved methods without annotation")
    void globalConfigurationOpens() {
        RegisteredServiceMethodLogPolicy policy = policy(LogSpecifier.UNLIMIT, 50);
        Assertions.assertEquals(LogSpecifier.UNLIMIT, policy.requestLogSize(method(PROTO_SERVICE, "Plain")));
        Assertions.assertEquals(50, policy.responseLogSize(method(PROTO_SERVICE, "Plain")));
    }

    @Test
    @DisplayName("annotation overrides the global default per direction; proto package differs from the Java package; method name is case insensitive")
    void annotationOverride() {
        RegisteredServiceMethodLogPolicy policy = policy(0, LogSpecifier.UNLIMIT);
        Assertions.assertEquals(LogSpecifier.UNLIMIT, policy.requestLogSize(method(PROTO_SERVICE, "OpenRequest")));
        Assertions.assertEquals(LogSpecifier.UNLIMIT, policy.responseLogSize(method(PROTO_SERVICE, "OpenRequest")), "no RESPONSE annotation: default");
        Assertions.assertEquals(10, policy.requestLogSize(method(PROTO_SERVICE, "Truncated")));
        Assertions.assertEquals(10, policy.responseLogSize(method(PROTO_SERVICE, "Truncated")));
        Assertions.assertEquals(0, policy.responseLogSize(method(PROTO_SERVICE, "HideResponse")), "annotation hides what the default would open");
        Assertions.assertEquals(5, policy.requestLogSize(method(PROTO_SERVICE, "Repeated")));
        Assertions.assertEquals(7, policy.responseLogSize(method(PROTO_SERVICE, "Repeated")));
        Assertions.assertEquals(LogSpecifier.UNLIMIT, policy.requestLogSize(method(PROTO_SERVICE, "MIXEDcasename")));
    }

    @Test
    @DisplayName("unresolved service or method stays hidden, even if the global default is unlimited")
    void unresolvedStaysHidden() {
        RegisteredServiceMethodLogPolicy policy = policy(LogSpecifier.UNLIMIT, LogSpecifier.UNLIMIT);
        Assertions.assertEquals(0, policy.requestLogSize(method("not.registered.Service", "Plain")));
        Assertions.assertEquals(0, policy.responseLogSize(method("not.registered.Service", "Plain")));
        Assertions.assertEquals(0, policy.requestLogSize(method(PROTO_SERVICE, "NoSuchMethod")));
        Assertions.assertEquals(0, policy.responseLogSize(method(PROTO_SERVICE, "NoSuchMethod")));
    }

    @Test
    @DisplayName("noLog = true disables its target (distinct from hidden 0), beats maxEntityLogSize; a size below UNLIMIT is hidden, never disabled")
    void noLogDisablesItsTarget() {
        RegisteredServiceMethodLogPolicy policy = policy(LogSpecifier.UNLIMIT, LogSpecifier.UNLIMIT);
        Assertions.assertEquals(ServiceMethodLogPolicy.LOG_DISABLED, policy.responseLogSize(method(PROTO_SERVICE, "NoLogResponse")));
        Assertions.assertNotEquals(LogSpecifier.NO_LOG, ServiceMethodLogPolicy.LOG_DISABLED);
        Assertions.assertEquals(LogSpecifier.UNLIMIT, policy.requestLogSize(method(PROTO_SERVICE, "NoLogResponse")), "request: global default");
        Assertions.assertEquals(LogSpecifier.NO_LOG, policy.requestLogSize(method(PROTO_SERVICE, "BelowUnlimit")));
        Assertions.assertEquals(LogSpecifier.NO_LOG, policy.responseLogSize(method(PROTO_SERVICE, "BelowUnlimit")));
    }

    @Test
    @DisplayName("an overloaded Java method is ambiguous and stays hidden")
    void overloadedStaysHidden() {
        RegisteredServiceMethodLogPolicy policy = policy(LogSpecifier.UNLIMIT, LogSpecifier.UNLIMIT);
        Assertions.assertEquals(0, policy.requestLogSize(method(PROTO_SERVICE, "Overloaded")));
        Assertions.assertEquals(0, policy.responseLogSize(method(PROTO_SERVICE, "Overloaded")));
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
        Assertions.assertTrue(truncated.render().contains("SENTINEL-PAYLOAD-"));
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

    private static Object counting(String value, AtomicInteger conversions) {
        return new Object() {
            @Override
            public String toString() {
                conversions.incrementAndGet();
                return value;
            }
        };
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
