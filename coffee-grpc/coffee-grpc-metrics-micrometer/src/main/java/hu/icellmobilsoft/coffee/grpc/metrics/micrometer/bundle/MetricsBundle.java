/*-
 * #%L
 * Coffee
 * %%
 * Copyright (C) 2020 - 2023 i-Cell Mobilsoft Zrt.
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
import java.util.function.Function;

import io.grpc.Status.Code;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Timer;

/**
 * Container for metrics data.
 * 
 * @author czenczl
 * @author Imre Scheffer
 * @since 2.5.0
 */
public class MetricsBundle {

    private Counter requestCounter;
    private Counter responseCounter;
    private Function<Code, Timer> timerCodeFunction;

    private LocalDateTime startTime;

    private Timer.Sample timerSample;

    /**
     * Default constructor, constructs a new object.
     */
    public MetricsBundle() {
        super();
    }

    /**
     * Gets counter that counts requests.
     * 
     * @return counter for request metric
     */
    public Counter getRequestCounter() {
        return requestCounter;
    }

    /**
     * Sets counter that counts requests.
     * 
     * @param requestCounter
     *            counter that counts requests
     */
    public void setRequestCounter(Counter requestCounter) {
        this.requestCounter = requestCounter;
    }

    /**
     * Gets counter that counts response.
     * 
     * @return counter for response metric
     */
    public Counter getResponseCounter() {
        return responseCounter;
    }

    /**
     * Sets counter that counts response.
     * 
     * @param responseCounter
     *            counter that counts response
     */
    public void setResponseCounter(Counter responseCounter) {
        this.responseCounter = responseCounter;
    }

    /**
     * Gets the function that representing process duration
     * 
     * @return function for duration and status code
     */
    public Function<Code, Timer> getTimerCodeFunction() {
        return timerCodeFunction;
    }

    /**
     * Gets the function that representing process duration
     * 
     * @param timerCodeFunction
     *            function that representing process duration and status code
     */
    public void setTimerCodeFunction(Function<Code, Timer> timerCodeFunction) {
        this.timerCodeFunction = timerCodeFunction;
    }

    /**
     * Gets the start time of the process
     *
     * @return process start time
     * @deprecated wall-clock time; since 4.0.0 the duration is measured by {@link #getTimerSample()}
     */
    @Deprecated(since = "4.0.0")
    public LocalDateTime getStartTime() {
        return startTime;
    }

    /**
     * Sets the start time of the process
     *
     * @param startTime
     *            metric timer start time
     * @deprecated wall-clock time; since 4.0.0 it is used to measure the duration only if no {@link #setTimerSample(Timer.Sample) timer
     *             sample} is set
     */
    @Deprecated(since = "4.0.0")
    public void setStartTime(LocalDateTime startTime) {
        this.startTime = startTime;
    }

    /**
     * Gets the timer sample started when the call started. It measures the process duration with the monotonic clock of the meter registry.
     *
     * @return started timer sample, or {@code null} if not set
     * @since 4.0.0
     */
    public Timer.Sample getTimerSample() {
        return timerSample;
    }

    /**
     * Sets the timer sample started when the call started.
     *
     * @param timerSample
     *            timer sample started on the meter registry, e.g. {@code Timer.start(meterRegistry)}
     * @since 4.0.0
     */
    public void setTimerSample(Timer.Sample timerSample) {
        this.timerSample = timerSample;
    }

    /**
     * Records the process duration on the timer of the given status code. The duration is measured by the {@link #getTimerSample() timer
     * sample} (monotonic clock of the meter registry); without a sample it falls back to the deprecated wall-clock start time.
     *
     * @param code
     *            final status code of the call, the status tag of the timer
     * @since 4.0.0
     */
    public void recordDuration(Code code) {
        Timer timer = timerCodeFunction.apply(code);
        if (timerSample != null) {
            timerSample.stop(timer);
        } else {
            timer.record(Duration.between(startTime, LocalDateTime.now()));
        }
    }

}
