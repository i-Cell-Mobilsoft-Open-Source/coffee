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
package hu.icellmobilsoft.coffee.grpc.core.testsupport;

import java.io.Serializable;
import java.util.Locale;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.spi.InjectionPoint;

import com.google.rpc.LocalizedMessage;

import hu.icellmobilsoft.coffee.grpc.core.exception.mapper.IGrpcExceptionTranslator;
import hu.icellmobilsoft.coffee.se.logging.Logger;

/**
 * Small CDI beans for Weld tests of the core: a Coffee {@link Logger} producer and a translator that does not need the localization module.
 *
 * @since 4.0.0
 */
public final class TestBeans {

    private TestBeans() {
        super();
    }

    /**
     * Coffee logger producer of the tests.
     */
    @ApplicationScoped
    public static class LoggerProducer {
        /**
         * @param ip
         *            injection point
         * @return logger of the declaring class
         */
        @Produces
        @Dependent
        public Logger logger(InjectionPoint ip) {
            return Logger.getLogger(ip.getMember().getDeclaringClass());
        }
    }

    /**
     * Translator returning {@code translated:<fault>} with the requested locale.
     */
    @ApplicationScoped
    public static class StubTranslator implements IGrpcExceptionTranslator {
        @Override
        public LocalizedMessage.Builder toLocalizedMessage(Locale locale, Enum<?> faultType, Serializable... messageArguments) {
            LocalizedMessage.Builder b = LocalizedMessage.newBuilder();
            if (faultType != null) {
                b.setLocale(locale == null ? "en" : locale.toString()).setMessage("translated:" + faultType.name());
            }
            return b;
        }
    }
}
