/*-
 * #%L
 * Coffee
 * %%
 * Copyright (C) 2020 i-Cell Mobilsoft Zrt.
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
package hu.icellmobilsoft.coffee.module.mp.restclient.provider;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map.Entry;

import jakarta.annotation.Priority;
import jakarta.enterprise.context.Dependent;
import jakarta.inject.Inject;
import jakarta.ws.rs.client.ClientRequestContext;
import jakarta.ws.rs.client.ClientRequestFilter;
import jakarta.ws.rs.core.Cookie;
import jakarta.ws.rs.core.MediaType;

import hu.icellmobilsoft.coffee.cdi.logger.AppLogger;
import hu.icellmobilsoft.coffee.cdi.logger.LogProducer;
import hu.icellmobilsoft.coffee.module.mp.restclient.RestClientPriority;
import hu.icellmobilsoft.coffee.rest.log.RequestResponseLogger;
import hu.icellmobilsoft.coffee.rest.log.annotation.enumeration.LogSpecifierTarget;
import hu.icellmobilsoft.coffee.rest.utils.RestLoggerUtil;
import hu.icellmobilsoft.coffee.tool.utils.stream.OutputStreamCopier;
import hu.icellmobilsoft.coffee.tool.utils.string.StringHelper;

/**
 * Rest Client default request logger filter
 *
 * @author imre.scheffer
 * @since 1.0.0
 */
@Priority(value = RestClientPriority.REQUEST_LOG)
@Dependent
public class DefaultLoggerClientRequestFilter implements ClientRequestFilter {

    @Inject
    private RequestResponseLogger requestResponseLogger;

    /**
     * Default constructor, constructs a new object.
     */
    public DefaultLoggerClientRequestFilter() {
        super();
    }

    /** {@inheritDoc} */
    @Override
    public void filter(ClientRequestContext requestContext) throws IOException {
        if (RestLoggerUtil.logDisabled(requestContext, LogSpecifierTarget.CLIENT_REQUEST)) {
            return;
        }
        String msg = ">> " + getClass().getName() + " request ->\n" + //
                logUrl(requestContext) + //
                logHeader(requestContext) + //
                logEntity(requestContext);
        LogProducer.logToAppLogger((AppLogger appLogger) -> appLogger.info(msg), DefaultLoggerClientRequestFilter.class);
    }

    /**
     * Logs HTTP method and URL.
     *
     * @param requestContext
     *            context
     * @return HTTP method and URL {@link String}
     * @throws IOException
     *             exception
     */
    protected String logUrl(ClientRequestContext requestContext) throws IOException {
        return "> url: [" + requestContext.getMethod() + " " + requestContext.getUri() + "]\n";
    }

    /**
     * Logs HTTP header data.
     *
     * @param requestContext
     *            context
     * @return header {@link String}
     * @throws IOException
     *             exception
     */
    protected String logHeader(ClientRequestContext requestContext) throws IOException {
        StringBuilder msg = new StringBuilder(32);
        msg.append("> headers: [");
        for (Entry<String, List<Object>> header : requestContext.getHeaders().entrySet()) {
            msg.append("\n>    ").append(header.getKey()).append(":").append(StringHelper.maskPropertyValue(header.getKey(), header.getValue()));
        }
        msg.append("]\n");
        msg.append("> cookies: [");
        for (Entry<String, Cookie> cookie : requestContext.getCookies().entrySet()) {
            msg.append("\n>    ").append(cookie.getKey()).append(":").append(StringHelper.maskPropertyValue(cookie.getKey(), cookie.getValue()));
        }
        msg.append("]\n");
        return msg.toString();
    }

    /**
     * Logs entity, trimmed according to {@link LogSpecifierTarget#CLIENT_REQUEST}.
     *
     * @param requestContext
     *            context
     * @return entity {@link String}
     * @throws IOException
     *             exception
     */
    protected String logEntity(ClientRequestContext requestContext) throws IOException {
        Object entity = requestContext.getEntity();
        MediaType mediaType = requestContext.getMediaType();
        if (entity != null) {
            return requestResponseLogger.printEntity(
                    entity,
                    RestLoggerUtil.getMaxEntityLogSize(requestContext, LogSpecifierTarget.CLIENT_REQUEST),
                    RequestResponseLogger.REQUEST_PREFIX,
                    true,
                    mediaType);
        } else {
            OutputStreamCopier osc = new OutputStreamCopier(requestContext.getEntityStream());
            requestContext.setEntityStream(osc);
            String requestText = new String(osc.getCopy(), StandardCharsets.UTF_8);
            return requestResponseLogger.printEntity(
                    requestText,
                    RestLoggerUtil.getMaxEntityLogSize(requestContext, LogSpecifierTarget.CLIENT_REQUEST),
                    RequestResponseLogger.REQUEST_PREFIX,
                    true,
                    mediaType);
        }
    }
}
