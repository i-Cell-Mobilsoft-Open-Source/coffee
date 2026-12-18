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
package hu.icellmobilsoft.coffee.grpc.wildfly.client.extension;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.microprofile.config.spi.ConfigSource;

/**
 * Mutable MicroProfile config source of the client extension tests (registered with the service loader). Values are read live.
 *
 * @since 4.0.0
 */
public class ClientTestConfigSource implements ConfigSource {

    private static final Map<String, String> VALUES = new ConcurrentHashMap<>();

    /**
     * Sets a key; {@code null} removes it.
     *
     * @param key
     *            config key
     * @param value
     *            value or {@code null}
     */
    public static void set(String key, String value) {
        if (value == null) {
            VALUES.remove(key);
        } else {
            VALUES.put(key, value);
        }
    }

    /** Removes every key. */
    public static void clear() {
        VALUES.clear();
    }

    @Override
    public Set<String> getPropertyNames() {
        return VALUES.keySet();
    }

    @Override
    public String getValue(String propertyName) {
        return VALUES.get(propertyName);
    }

    @Override
    public String getName() {
        return "coffee-grpc-client-extension-test";
    }

    @Override
    public int getOrdinal() {
        return 500;
    }
}
