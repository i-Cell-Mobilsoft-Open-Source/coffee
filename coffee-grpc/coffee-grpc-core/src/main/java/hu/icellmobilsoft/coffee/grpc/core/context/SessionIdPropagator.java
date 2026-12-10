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

import hu.icellmobilsoft.coffee.dto.common.LogConstants;
import hu.icellmobilsoft.coffee.grpc.api.metadata.IGrpcHeader;
import hu.icellmobilsoft.coffee.grpc.base.context.GrpcContextKeys;
import hu.icellmobilsoft.coffee.se.logging.mdc.MDC;
import hu.icellmobilsoft.coffee.tool.utils.string.RandomUtil;
import io.grpc.Context;
import io.grpc.Metadata;

/**
 * Built-in propagator of the session id ({@code X-SID} header, {@link LogConstants#LOG_SESSION_ID} MDC key).
 * <ul>
 * <li>{@link #extract}: the header value, or a newly generated id if the header is missing or blank (the established Coffee behaviour); stored
 * under {@link GrpcContextKeys#SESSION_ID}.</li>
 * <li>{@link #attach}: sets the MDC key of the call; the returned {@link Scope} restores the previous value of this key only (or removes the key
 * if there was none).</li>
 * <li>{@link #inject}: writes the header, if it is not present yet; the source is the {@link GrpcContextKeys#SESSION_ID} of the current gRPC
 * {@link Context}, and if that is absent the MDC key.</li>
 * </ul>
 *
 * @author Coffee
 * @since 4.0.0
 */
@ApplicationScoped
public class SessionIdPropagator implements GrpcContextPropagator, Prioritized {

    /**
     * Priority of the built-in propagator: attached first, closed last, among the platform values (see
     * {@link hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcInterceptorOrder#RESERVED_MIN}).
     */
    public static final int PRIORITY = Integer.MAX_VALUE - 90;

    /**
     * Default constructor, constructs a new object.
     */
    public SessionIdPropagator() {
        super();
    }

    @Override
    public int getPriority() {
        return PRIORITY;
    }

    @Override
    public Context extract(Metadata incoming, Context current) {
        String sid = incoming == null ? null : incoming.get(IGrpcHeader.HEADER_SID);
        return current.withValue(GrpcContextKeys.SESSION_ID, StringUtils.isNotBlank(sid) ? sid : RandomUtil.generateId());
    }

    @Override
    public Scope attach(Context ctx) {
        String sid = ctx == null ? null : GrpcContextKeys.SESSION_ID.get(ctx);
        if (sid == null) {
            return Scope.NOOP;
        }
        return MdcScopes.set(LogConstants.LOG_SESSION_ID, sid);
    }

    @Override
    public void inject(Metadata outgoing) {
        if (outgoing.containsKey(IGrpcHeader.HEADER_SID)) {
            return;
        }
        String sid = GrpcContextKeys.SESSION_ID.get();
        if (StringUtils.isBlank(sid)) {
            sid = MDC.get(LogConstants.LOG_SESSION_ID);
        }
        if (StringUtils.isNotBlank(sid)) {
            outgoing.put(IGrpcHeader.HEADER_SID, sid);
        }
    }
}
