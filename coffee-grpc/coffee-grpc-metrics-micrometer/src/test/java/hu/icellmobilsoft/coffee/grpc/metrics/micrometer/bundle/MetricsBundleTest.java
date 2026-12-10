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
package hu.icellmobilsoft.coffee.grpc.metrics.micrometer.bundle;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.grpc.Status.Code;
import io.micrometer.core.instrument.MockClock;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * Duration recording of {@link MetricsBundle}.
 *
 * @since 4.0.0
 */
class MetricsBundleTest {

    private final MockClock clock = new MockClock();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry(SimpleConfig.DEFAULT, clock);

    @Test
    @DisplayName("with a timer sample: the registry clock elapsed time on the timer of the given status")
    void sample() {
        MetricsBundle bundle = bundle();
        bundle.setTimerSample(Timer.start(registry));
        clock.add(Duration.ofMillis(42));

        bundle.recordDuration(Code.ABORTED);

        Timer timer = registry.get("t").tag("status", "ABORTED").timer();
        Assertions.assertEquals(1, timer.count());
        Assertions.assertEquals(42, timer.totalTime(TimeUnit.MILLISECONDS));
        Assertions.assertTrue(registry.find("t").tag("status", "OK").timers().isEmpty());
    }

    @Test
    @DisplayName("without a timer sample (bundle built by older code): falls back to the deprecated wall-clock start time")
    @SuppressWarnings("deprecation")
    void fallback() {
        MetricsBundle bundle = bundle();
        bundle.setStartTime(LocalDateTime.now().minusSeconds(5));

        bundle.recordDuration(Code.OK);

        Timer timer = registry.get("t").tag("status", "OK").timer();
        Assertions.assertEquals(1, timer.count());
        Assertions.assertTrue(timer.totalTime(TimeUnit.SECONDS) >= 5, "duration: " + timer.totalTime(TimeUnit.SECONDS));
    }

    private MetricsBundle bundle() {
        MetricsBundle bundle = new MetricsBundle();
        bundle.setTimerCodeFunction(code -> Timer.builder("t").tag("status", code.name()).register(registry));
        return bundle;
    }
}
