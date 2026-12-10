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
package hu.icellmobilsoft.coffee.grpc.wildfly.server.health;

import java.lang.reflect.Field;
import java.util.Optional;

import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.HealthCheckResponseBuilder;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import hu.icellmobilsoft.coffee.dto.exception.InvalidParameterException;
import hu.icellmobilsoft.coffee.grpc.wildfly.server.GrpcServerManager;

/**
 * Readiness answer of {@link GrpcHealth}: the builder name is mandatory, the status follows the server manager and an exception means DOWN.
 *
 * @since 4.0.0
 */
class GrpcHealthTest {

    /** Minimal MicroProfile Health builder, so no health implementation is needed on the test classpath. */
    private static final class SimpleBuilder extends HealthCheckResponseBuilder {
        private String name;
        private HealthCheckResponse.Status status = HealthCheckResponse.Status.UP;

        @Override
        public HealthCheckResponseBuilder name(String name) {
            this.name = name;
            return this;
        }

        @Override
        public HealthCheckResponseBuilder withData(String key, String value) {
            return this;
        }

        @Override
        public HealthCheckResponseBuilder withData(String key, long value) {
            return this;
        }

        @Override
        public HealthCheckResponseBuilder withData(String key, boolean value) {
            return this;
        }

        @Override
        public HealthCheckResponseBuilder up() {
            status = HealthCheckResponse.Status.UP;
            return this;
        }

        @Override
        public HealthCheckResponseBuilder down() {
            status = HealthCheckResponse.Status.DOWN;
            return this;
        }

        @Override
        public HealthCheckResponseBuilder status(boolean up) {
            return up ? up() : down();
        }

        @Override
        public HealthCheckResponse build() {
            return new HealthCheckResponse(name, status, Optional.empty());
        }
    }

    @BeforeAll
    static void healthProvider() {
        HealthCheckResponse.setResponseProvider(SimpleBuilder::new);
    }

    private static GrpcHealth health(GrpcServerManager manager) throws ReflectiveOperationException {
        GrpcHealth health = new GrpcHealth();
        Field field = GrpcHealth.class.getDeclaredField("grpcServerManager");
        field.setAccessible(true);
        field.set(health, manager);
        return health;
    }

    private static GrpcServerManager manager(boolean started, RuntimeException failure) {
        return new GrpcServerManager() {
            @Override
            public boolean isStarted() {
                if (failure != null) {
                    throw failure;
                }
                return started;
            }
        };
    }

    @ParameterizedTest
    @ValueSource(strings = { "", " ", "\t" })
    @DisplayName("a blank builder name is an InvalidParameterException")
    void blankNameIsRejected(String name) throws Exception {
        GrpcHealth health = health(manager(true, null));
        Assertions.assertThrows(InvalidParameterException.class, () -> health.check(name));
    }

    @Test
    @DisplayName("a missing builder name is an InvalidParameterException")
    void nullNameIsRejected() throws Exception {
        GrpcHealth health = health(manager(true, null));
        Assertions.assertThrows(InvalidParameterException.class, () -> health.check(null));
    }

    @Test
    @DisplayName("a started server is UP, a stopped one is DOWN, both carry the requested name")
    void statusFollowsTheServer() throws Exception {
        HealthCheckResponse up = health(manager(true, null)).check("grpc");
        Assertions.assertEquals(HealthCheckResponse.Status.UP, up.getStatus());
        Assertions.assertEquals("grpc", up.getName());
        HealthCheckResponse down = health(manager(false, null)).check("grpc-down");
        Assertions.assertEquals(HealthCheckResponse.Status.DOWN, down.getStatus());
        Assertions.assertEquals("grpc-down", down.getName());
    }

    @Test
    @DisplayName("an exception of the status query is DOWN, not an error")
    void exceptionIsDown() throws Exception {
        HealthCheckResponse response = health(manager(true, new IllegalStateException("boom"))).check("grpc");
        Assertions.assertEquals(HealthCheckResponse.Status.DOWN, response.getStatus());
        Assertions.assertEquals("grpc", response.getName());
    }
}
