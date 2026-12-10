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

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.spi.Prioritized;

import org.apache.commons.lang3.StringUtils;

import hu.icellmobilsoft.coffee.grpc.api.metadata.IGrpcHeader;
import hu.icellmobilsoft.coffee.grpc.base.context.GrpcContextKeys;
import hu.icellmobilsoft.coffee.se.logging.mdc.MDC;
import io.grpc.Context;
import io.grpc.Metadata;

/**
 * Built-in propagator of the language ({@code X-LANGUAGE} header, {@value #MDC_KEY} MDC key).
 * <ul>
 * <li>{@link #extract}: the header value under {@link GrpcContextKeys#LANGUAGE}; a missing or blank header leaves the context unchanged (no
 * default language is invented).</li>
 * <li>{@link #attach}: sets the MDC key of the call if the call has a language; the returned {@link Scope} restores the previous value of this key
 * only.</li>
 * <li>{@link #inject}: writes the header, if it is not present yet; the source is the {@link GrpcContextKeys#LANGUAGE} of the current gRPC
 * {@link Context}, and if that is absent the MDC key.</li>
 * </ul>
 *
 * @author Coffee
 * @since 4.0.0
 */
@ApplicationScoped
public class LanguagePropagator implements GrpcContextPropagator, Prioritized {

    /**
     * MDC key holding the language of the call.
     */
    public static final String MDC_KEY = "extLanguage";

    /**
     * Priority of the built-in propagator, right after {@link SessionIdPropagator#PRIORITY}.
     */
    public static final int PRIORITY = Integer.MAX_VALUE - 91;

    /**
     * Default constructor, constructs a new object.
     */
    public LanguagePropagator() {
        super();
    }

    @Override
    public int getPriority() {
        return PRIORITY;
    }

    @Override
    public Context extract(Metadata incoming, Context current) {
        String language = incoming == null ? null : incoming.get(IGrpcHeader.HEADER_LANGUAGE);
        return StringUtils.isNotBlank(language) ? current.withValue(GrpcContextKeys.LANGUAGE, language) : current;
    }

    @Override
    public Scope attach(Context ctx) {
        String language = ctx == null ? null : GrpcContextKeys.LANGUAGE.get(ctx);
        if (language == null) {
            return Scope.NOOP;
        }
        return MdcScopes.set(MDC_KEY, language);
    }

    @Override
    public void inject(Metadata outgoing) {
        if (outgoing.containsKey(IGrpcHeader.HEADER_LANGUAGE)) {
            return;
        }
        String language = GrpcContextKeys.LANGUAGE.get();
        if (StringUtils.isBlank(language)) {
            language = MDC.get(MDC_KEY);
        }
        if (StringUtils.isNotBlank(language)) {
            outgoing.put(IGrpcHeader.HEADER_LANGUAGE, language);
        }
    }
}
