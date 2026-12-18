/*-
 * #%L
 * Coffee
 * %%
 * Copyright (C) 2020 - 2024 i-Cell Mobilsoft Zrt.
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
package hu.icellmobilsoft.coffee.grpc.core.exception.mapper;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.AmbiguousResolutionException;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.UnsatisfiedResolutionException;
import jakarta.inject.Inject;

import com.google.rpc.LocalizedMessage;
import com.google.rpc.LocalizedMessage.Builder;

/**
 * Default implementation for translating exceptions to status.
 * <p>
 * Overridable: a project {@link IGrpcExceptionTranslator} bean (also a subclass of this class) is used by the Coffee mappers instead of this one,
 * without {@code @Alternative} or {@code @Priority}. More than one project translator bean is an error at the first mapping.
 *
 * @author Imre Scheffer
 * @since 2.7.0
 */
@ApplicationScoped
public class DefaultGrpcExceptionTranslator implements IGrpcExceptionTranslator {

    /**
     * Default Locale for Grpc message translation
     */
    public static final Locale DEFAULT_LOCALE = Locale.ENGLISH;

    @Inject
    private hu.icellmobilsoft.coffee.module.localization.LocalizedMessage localizedMessage;

    /**
     * Default constructor, constructs a new object.
     */
    public DefaultGrpcExceptionTranslator() {
        super();
    }

    /**
     * Selects the translator of the Coffee mappers: the only {@link IGrpcExceptionTranslator} bean that is not this default one, otherwise this
     * default one.
     *
     * @param translators
     *            the {@link IGrpcExceptionTranslator} beans
     * @return the selected translator
     * @throws AmbiguousResolutionException
     *             if there is more than one project translator
     * @throws UnsatisfiedResolutionException
     *             if there is no translator at all
     * @since 4.0.0
     */
    static IGrpcExceptionTranslator select(Instance<IGrpcExceptionTranslator> translators) {
        Instance.Handle<IGrpcExceptionTranslator> defaultTranslator = null;
        List<Instance.Handle<IGrpcExceptionTranslator>> projectTranslators = new ArrayList<>();
        for (Instance.Handle<IGrpcExceptionTranslator> handle : translators.handles()) {
            if (handle.getBean().getBeanClass() == DefaultGrpcExceptionTranslator.class) {
                defaultTranslator = handle;
            } else {
                projectTranslators.add(handle);
            }
        }
        if (projectTranslators.size() > 1) {
            throw new AmbiguousResolutionException("More than one project IGrpcExceptionTranslator bean: "
                    + projectTranslators.stream().map(h -> h.getBean().getBeanClass().getName()).toList());
        }
        if (projectTranslators.size() == 1) {
            return projectTranslators.get(0).get();
        }
        if (defaultTranslator == null) {
            throw new UnsatisfiedResolutionException("No IGrpcExceptionTranslator bean");
        }
        return defaultTranslator.get();
    }

    @Override
    public Builder toLocalizedMessage(Locale locale, Enum<?> faultType, Serializable... messageArguments) {
        LocalizedMessage.Builder lmBuilder = LocalizedMessage.newBuilder();
        if (faultType != null) {
            Locale returnLocale = locale == null ? DEFAULT_LOCALE : locale;
            // localizedMessage.message(faultType, messageArguments) Currently not suitable because
            // it reads the language key from the REST header and there is no request scope here.
            String translatedMessage = localizedMessage.messageByLanguage(returnLocale.getLanguage(),
                    "{" + faultType.getClass().getName() + "." + faultType.name() + "}", messageArguments);
            lmBuilder.setLocale(returnLocale.toString()).setMessage(translatedMessage);
        }
        return lmBuilder;
    }
}
