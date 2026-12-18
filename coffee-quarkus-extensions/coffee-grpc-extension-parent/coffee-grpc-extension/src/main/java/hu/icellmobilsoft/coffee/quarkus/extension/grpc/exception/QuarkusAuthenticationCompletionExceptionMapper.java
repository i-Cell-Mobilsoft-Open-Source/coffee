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
package hu.icellmobilsoft.coffee.quarkus.extension.grpc.exception;

import jakarta.enterprise.context.ApplicationScoped;

import com.google.rpc.Code;
import com.google.rpc.Status;

import hu.icellmobilsoft.coffee.grpc.base.exception.ExceptionMapper;
import io.grpc.Metadata;
import io.quarkus.security.AuthenticationCompletionException;

/**
 * Maps {@link AuthenticationCompletionException} to {@code UNAUTHENTICATED} without status description.
 * <p>
 * A separate mapper because the exception is not a {@link SecurityException} (it is a {@link RuntimeException} implementing
 * {@link io.quarkus.security.AuthenticationException}), so {@link QuarkusSecurityExceptionMapper} never resolves for it and it would be
 * {@code INTERNAL}. This mapping is intended Coffee behavior.
 *
 * @author Coffee
 * @since 4.0.0
 */
@ApplicationScoped
public class QuarkusAuthenticationCompletionExceptionMapper implements ExceptionMapper<AuthenticationCompletionException> {

    /**
     * Default constructor, constructs a new object.
     */
    public QuarkusAuthenticationCompletionExceptionMapper() {
        super();
    }

    @Override
    public Status toStatus(Metadata requestHeaders, AuthenticationCompletionException e) {
        return QuarkusSecurityExceptionMapper.status(Code.UNAUTHENTICATED);
    }
}
