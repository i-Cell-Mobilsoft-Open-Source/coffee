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
import io.quarkus.security.AuthenticationFailedException;
import io.quarkus.security.ForbiddenException;
import io.quarkus.security.UnauthorizedException;

/**
 * Maps the Quarkus security exceptions thrown inside the service call (for example by a {@code @RolesAllowed} service method) with the same
 * status code as the native Quarkus gRPC security handling, without status description.
 * <p>
 * Explicit table: {@link AuthenticationFailedException} {@code UNAUTHENTICATED}; {@link UnauthorizedException} (anonymous caller) and
 * {@link ForbiddenException} {@code PERMISSION_DENIED}. Any other {@link SecurityException} is not mapped here ({@code null}), it falls through
 * to the general Coffee mapper. Keyed to {@link SecurityException} because the Coffee mapper resolution follows superclasses only, not
 * interfaces such as {@link io.quarkus.security.AuthenticationException}.
 *
 * @author Coffee
 * @since 4.0.0
 */
@ApplicationScoped
public class QuarkusSecurityExceptionMapper implements ExceptionMapper<SecurityException> {

    /**
     * Default constructor, constructs a new object.
     */
    public QuarkusSecurityExceptionMapper() {
        super();
    }

    @Override
    public Status toStatus(Metadata requestHeaders, SecurityException e) {
        if (e instanceof AuthenticationFailedException) {
            return status(Code.UNAUTHENTICATED);
        }
        if (e instanceof UnauthorizedException || e instanceof ForbiddenException) {
            return status(Code.PERMISSION_DENIED);
        }
        return null;
    }

    static Status status(Code code) {
        return Status.newBuilder().setCode(code.getNumber()).build();
    }
}
