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

import org.apache.commons.lang3.StringUtils;

import hu.icellmobilsoft.coffee.rest.log.annotation.LogSpecifier;

/**
 * Collects the logged payload parts of one call with the hidden / truncated / unlimited semantics.
 * <ul>
 * <li>limit {@code 0} ({@link LogSpecifier#NO_LOG}): hidden. The message is <b>not</b> converted to a string, it is only counted.</li>
 * <li>positive limit: at most this many characters are collected, then {@value #TRUNCATED} is appended.</li>
 * <li>limit {@code -1} ({@link LogSpecifier#UNLIMIT}): everything is collected.</li>
 * </ul>
 * The budget of a truncated buffer is consumed by the {@code [#n#]} part headers too. A buffer created by {@link #fragmentsOnly(int)} returns the
 * same parts but does not keep the collected text: it holds only the message count and the used budget, so its {@link #render()} is not
 * available. The client log interceptors use it, because they log each part as it arrives and never the aggregate.
 * <p>
 * Thread safe: the response parts may be added from the threads of the service.
 *
 * @author Coffee
 * @since 4.0.0
 */
public final class PayloadLogBuffer {

    /**
     * Text logged instead of a hidden payload.
     */
    public static final String HIDDEN = "[hidden]";

    /**
     * Suffix of a truncated payload.
     */
    public static final String TRUNCATED = "...<truncated>";

    private final int limit;
    /** The collected text, {@code null} for a {@link #fragmentsOnly(int)} buffer. */
    private final StringBuilder text;
    /** Length of the collected text (also counted when the text is not kept); not counted when unlimited. */
    private long length;
    private int count;

    /**
     * Creates the buffer.
     *
     * @param limit
     *            {@code 0} hidden, positive truncated, {@code -1} unlimited; any other negative value is hidden
     */
    public PayloadLogBuffer(int limit) {
        this(limit, true);
    }

    private PayloadLogBuffer(int limit, boolean keepText) {
        this.limit = limit < LogSpecifier.UNLIMIT ? LogSpecifier.NO_LOG : limit;
        this.text = keepText ? new StringBuilder() : null;
    }

    /**
     * Creates a buffer that returns the same parts from {@link #append(Object)} as {@link #PayloadLogBuffer(int)}, but does not keep the collected
     * text: only the message count and the used budget. {@link #render()} is not available.
     *
     * @param limit
     *            {@code 0} hidden, positive truncated, {@code -1} unlimited; any other negative value is hidden
     * @return the buffer
     */
    public static PayloadLogBuffer fragmentsOnly(int limit) {
        return new PayloadLogBuffer(limit, false);
    }

    /**
     * Adds a message.
     *
     * @param message
     *            protobuf message (or any object); converted to a string only if it will be logged
     * @return the text of this message that was collected (possibly truncated), or {@code null} if nothing was collected (hidden, or the limit was
     *         already reached)
     */
    public synchronized String append(Object message) {
        count++;
        if (limit == LogSpecifier.NO_LOG) {
            return null;
        }
        if (limit == LogSpecifier.UNLIMIT) {
            String full = String.valueOf(message);
            if (text != null) {
                text.append(partHeader()).append(full);
            }
            return full;
        }
        if (length >= limit) {
            return null;
        }
        String bounded = StringUtils.truncate(String.valueOf(message), (int) (limit - length));
        collect(partHeader());
        collect(bounded);
        if (length >= limit) {
            collect(TRUNCATED);
            return bounded + TRUNCATED;
        }
        return bounded;
    }

    private String partHeader() {
        return "[#" + count + "#]\n";
    }

    private void collect(String value) {
        length += value.length();
        if (text != null) {
            text.append(value);
        }
    }

    /**
     * Number of messages added.
     *
     * @return message count
     */
    public synchronized int count() {
        return count;
    }

    /**
     * The collected text.
     *
     * @return {@value #HIDDEN} if hidden, otherwise the collected parts
     * @throws IllegalStateException
     *             if the buffer was created by {@link #fragmentsOnly(int)}
     */
    public synchronized String render() {
        if (text == null) {
            throw new IllegalStateException("a fragments-only buffer does not keep the collected text");
        }
        return limit == LogSpecifier.NO_LOG ? HIDDEN : text.toString();
    }
}
