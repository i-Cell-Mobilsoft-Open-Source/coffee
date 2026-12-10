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
package hu.icellmobilsoft.coffee.quarkus.extension.grpc.interceptor;

import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@code grpc-timeout} parsing of the {@link QuarkusInboundDeadlineServerInterceptor} (gRPC over HTTP/2 {@code TimeoutValue TimeoutUnit}).
 *
 * @author Coffee
 * @since 4.0.0
 */
class QuarkusInboundDeadlineServerInterceptorTest {

    @Test
    void units() {
        Assertions.assertEquals(TimeUnit.HOURS.toNanos(2), QuarkusInboundDeadlineServerInterceptor.timeoutNanos("2H"));
        Assertions.assertEquals(TimeUnit.MINUTES.toNanos(3), QuarkusInboundDeadlineServerInterceptor.timeoutNanos("3M"));
        Assertions.assertEquals(TimeUnit.SECONDS.toNanos(4), QuarkusInboundDeadlineServerInterceptor.timeoutNanos("4S"));
        Assertions.assertEquals(TimeUnit.MILLISECONDS.toNanos(999), QuarkusInboundDeadlineServerInterceptor.timeoutNanos("999m"));
        Assertions.assertEquals(TimeUnit.MICROSECONDS.toNanos(5), QuarkusInboundDeadlineServerInterceptor.timeoutNanos("5u"));
        Assertions.assertEquals(7L, QuarkusInboundDeadlineServerInterceptor.timeoutNanos("7n"));
        Assertions.assertEquals(0L, QuarkusInboundDeadlineServerInterceptor.timeoutNanos("0m"));
        Assertions.assertEquals(TimeUnit.HOURS.toNanos(99_999_999), QuarkusInboundDeadlineServerInterceptor.timeoutNanos("99999999H"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "m", "5", "-5m", "5x", "5 m", "1.5S", "123456789m", "5mm", "+5m" })
    void invalidValueMeansNoDeadline(String value) {
        Assertions.assertNull(QuarkusInboundDeadlineServerInterceptor.timeoutNanos(value));
    }

    @Test
    void absentHeaderMeansNoDeadline() {
        Assertions.assertNull(QuarkusInboundDeadlineServerInterceptor.timeoutNanos(null));
    }
}
