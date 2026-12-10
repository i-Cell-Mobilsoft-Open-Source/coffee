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
package hu.icellmobilsoft.coffee.grpc.core.context;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.enterprise.inject.spi.Prioritized;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.grpc.Context;
import io.grpc.Metadata;

/**
 * {@link GrpcContextAttacher} and the {@link Scope} contract: priority order, reverse close, isolation, owned-key restoration, nesting, rollback of a
 * failing propagator, fatal errors.
 *
 * @since 4.0.0
 */
class GrpcContextAttacherTest {

    /** Stand-in for a thread-bound MDC. */
    static final ThreadLocal<Map<String, String>> MDC = ThreadLocal.withInitial(HashMap::new);

    static final Context.Key<String> VALUE = Context.key("test-value");

    static final List<String> EVENTS = new ArrayList<>();

    @AfterEach
    void cleanup() {
        MDC.remove();
        EVENTS.clear();
    }

    /** Owns one MDC key; its scope restores only that key. */
    static class KeyPropagator implements GrpcContextPropagator, Prioritized {
        final String key;
        final int priority;

        KeyPropagator(String key, int priority) {
            this.key = key;
            this.priority = priority;
        }

        @Override
        public Context extract(Metadata incoming, Context current) {
            return current;
        }

        @Override
        public Scope attach(Context ctx) {
            Map<String, String> mdc = MDC.get();
            boolean had = mdc.containsKey(key);
            String previous = mdc.get(key);
            mdc.put(key, key + "=" + VALUE.get(ctx));
            EVENTS.add("attach:" + key);
            return () -> {
                EVENTS.add("close:" + key);
                if (had) {
                    mdc.put(key, previous);
                } else {
                    mdc.remove(key);
                }
            };
        }

        @Override
        public void inject(Metadata outgoing) {
            // client side not used here
        }

        @Override
        public int getPriority() {
            return priority;
        }
    }

    /** Mutates two keys, fails in the middle and rolls back its own partial change before throwing (SPI contract). */
    static class RollbackOnFailurePropagator extends KeyPropagator {
        RollbackOnFailurePropagator() {
            super("rb", 50);
        }

        @Override
        public Scope attach(Context ctx) {
            Map<String, String> mdc = MDC.get();
            String previous = mdc.get("rb");
            mdc.put("rb", "partial");
            try {
                throw new IllegalStateException("attach failure after partial change");
            } catch (IllegalStateException e) {
                if (previous == null) {
                    mdc.remove("rb");
                } else {
                    mdc.put("rb", previous);
                }
                throw e;
            }
        }
    }

    static class CloseFailingPropagator extends KeyPropagator {
        CloseFailingPropagator(String key, int priority) {
            super(key, priority);
        }

        @Override
        public Scope attach(Context ctx) {
            Scope inner = super.attach(ctx);
            return () -> {
                inner.close();
                throw new IllegalStateException("close failure");
            };
        }
    }

    private static Context ctx(String value) {
        return Context.ROOT.withValue(VALUE, value);
    }

    @Test
    @DisplayName("attach in descending priority, close in reverse order, equal priority by class name")
    void orderAttachAndReverseClose() {
        List<GrpcContextPropagator> props = List.of(new KeyPropagator("low", 1), new KeyPropagator("high", 100), new KeyPropagator("mid", 10));
        try (Scope s = GrpcContextAttacher.attach(props, ctx("v"))) {
            Assertions.assertEquals("high=v", MDC.get().get("high"));
        }
        Assertions.assertEquals(List.of("attach:high", "attach:mid", "attach:low", "close:low", "close:mid", "close:high"), EVENTS);
        Assertions.assertTrue(MDC.get().isEmpty());
    }

    @Test
    @DisplayName("only owned keys are restored; a foreign key set before stays untouched; previous own value is restored")
    void foreignKeyPreservedOwnKeyRestored() {
        MDC.get().put("traceId", "foreign");
        MDC.get().put("own", "before");
        try (Scope s = GrpcContextAttacher.attach(List.of(new KeyPropagator("own", 0)), ctx("x"))) {
            Assertions.assertEquals("own=x", MDC.get().get("own"));
            MDC.get().put("traceId", "changed-by-someone-else");
        }
        Assertions.assertEquals("before", MDC.get().get("own"));
        Assertions.assertEquals("changed-by-someone-else", MDC.get().get("traceId"), "the scope must not restore a key it does not own");
    }

    @Test
    @DisplayName("a failing attach is skipped (its own rollback leaves no partial change), the others attach and close")
    void failingAttachIsolated() {
        List<GrpcContextPropagator> props = List.of(new KeyPropagator("a", 100), new RollbackOnFailurePropagator(), new KeyPropagator("c", 1));
        Scope s = Assertions.assertDoesNotThrow(() -> GrpcContextAttacher.attach(props, ctx("v")));
        Assertions.assertEquals("a=v", MDC.get().get("a"));
        Assertions.assertEquals("c=v", MDC.get().get("c"));
        Assertions.assertFalse(MDC.get().containsKey("rb"), "rolled back by the propagator itself");
        s.close();
        Assertions.assertTrue(MDC.get().isEmpty());
    }

    @Test
    @DisplayName("a failing close is isolated: the other scopes still close and nothing is rethrown")
    void failingCloseIsolated() {
        List<GrpcContextPropagator> props = List.of(new KeyPropagator("a", 100), new CloseFailingPropagator("b", 50), new KeyPropagator("c", 1));
        Scope s = GrpcContextAttacher.attach(props, ctx("v"));
        Assertions.assertDoesNotThrow(s::close);
        Assertions.assertEquals(List.of("attach:a", "attach:b", "attach:c", "close:c", "close:b", "close:a"), EVENTS);
        Assertions.assertTrue(MDC.get().isEmpty());
    }

    @Test
    @DisplayName("a fatal JVM error in attach is rethrown after the already opened scopes are closed")
    void fatalErrorNotSwallowed() {
        GrpcContextPropagator fatal = new KeyPropagator("fatal", 50) {
            @Override
            public Scope attach(Context ctx) {
                throw new OutOfMemoryError("simulated");
            }
        };
        List<GrpcContextPropagator> props = List.of(new KeyPropagator("a", 100), fatal, new KeyPropagator("c", 1));
        Assertions.assertThrows(OutOfMemoryError.class, () -> GrpcContextAttacher.attach(props, ctx("v")));
        Assertions.assertEquals(List.of("attach:a", "close:a"), EVENTS);
        Assertions.assertTrue(MDC.get().isEmpty());
    }
}
