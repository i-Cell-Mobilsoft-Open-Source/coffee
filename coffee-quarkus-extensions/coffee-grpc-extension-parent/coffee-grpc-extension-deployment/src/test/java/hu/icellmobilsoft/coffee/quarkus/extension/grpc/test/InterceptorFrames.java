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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Test observations: the server interceptor stack seen by the service and invocation counters of the test interceptors.
 *
 * @author Coffee
 * @since 4.0.0
 */
public final class InterceptorFrames {

    private static volatile List<String> lastStack = List.of();

    private static final Map<String, AtomicInteger> COUNTERS = new ConcurrentHashMap<>();

    private InterceptorFrames() {
    }

    /** Records the classes of the {@code interceptCall} frames on the current stack, outermost first. */
    static void captureStack() {
        List<String> frames = new ArrayList<>();
        for (StackTraceElement element : Thread.currentThread().getStackTrace()) {
            if ("interceptCall".equals(element.getMethodName())) {
                frames.add(element.getClassName());
            }
        }
        Collections.reverse(frames);
        lastStack = List.copyOf(frames);
    }

    /**
     * @return interceptor classes of the last captured stack, outermost first
     */
    public static List<String> lastStack() {
        return lastStack;
    }

    /** Counts an invocation. */
    public static void count(String name) {
        COUNTERS.computeIfAbsent(name, k -> new AtomicInteger()).incrementAndGet();
    }

    /**
     * @param name
     *            counter name
     * @return invocations so far
     */
    public static int invocations(String name) {
        AtomicInteger counter = COUNTERS.get(name);
        return counter == null ? 0 : counter.get();
    }

    /** Resets the counters. */
    public static void reset() {
        COUNTERS.clear();
        lastStack = List.of();
    }
}
