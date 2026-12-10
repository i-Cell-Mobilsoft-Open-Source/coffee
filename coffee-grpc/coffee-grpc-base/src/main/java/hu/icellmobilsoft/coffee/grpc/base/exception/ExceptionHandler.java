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
package hu.icellmobilsoft.coffee.grpc.base.exception;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.context.spi.CreationalContext;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.CDI;
import jakarta.enterprise.inject.spi.Prioritized;
import jakarta.inject.Inject;

import com.google.rpc.Code;
import com.google.rpc.ErrorInfo;
import com.google.rpc.Status;

import hu.icellmobilsoft.coffee.grpc.api.metadata.IGrpcHeader;
import hu.icellmobilsoft.coffee.grpc.base.context.GrpcContextKeys;
import hu.icellmobilsoft.coffee.rest.projectstage.ProjectStage;
import hu.icellmobilsoft.coffee.se.api.exception.BaseException;
import hu.icellmobilsoft.coffee.se.api.exception.wrapper.IBaseExceptionWrapper;
import hu.icellmobilsoft.coffee.se.logging.Logger;
import io.grpc.Context;
import io.grpc.Metadata;
import io.grpc.StatusException;
import io.grpc.StatusRuntimeException;

/**
 * Maps exceptions of gRPC services to a {@link StatusResponse} with {@link ExceptionMapper} CDI beans, similar to JAX-RS exception mappers.
 * <p>
 * Order of handling:
 * <ol>
 * <li>Unwrapping (bounded): {@link GrpcRuntimeExceptionWrapper} (the generated service delegator wraps every exception in it), then
 * {@link IBaseExceptionWrapper} implementations (the wrapped {@link BaseException} is mapped).</li>
 * <li>Pass-through: a {@link StatusRuntimeException} or {@link StatusException} is not mapped; its status is handled by
 * {@link #passThrough(io.grpc.Status, Metadata)}: in the {@code PRODUCTION} project stage (also when the stage is not configured) the status code
 * is kept, the description is replaced by {@link #GENERIC_STATUS_DESCRIPTION} and no trailer is forwarded; outside production the status and its
 * trailers are returned unchanged.</li>
 * <li>Mapping: mappers of the exact exception class are tried first, then those of its superclass, and so on (hierarchy level first). Within one
 * level, mappers are ordered by ascending {@link Priority} value (lower value first, mappers without {@link Priority} last), then by bean class
 * name. The first mapper that returns a non-null status wins; a mapper that returns {@code null} or throws is skipped. Consequence: an
 * {@code ExceptionMapper<Exception>} with {@code @Priority(0)} does not precede an {@code ExceptionMapper<BaseException>}; to override a mapper,
 * write one for the same exception type with a lower priority value.</li>
 * <li>Fallback: if no mapper produced a status, or the handling itself failed, the result is {@link Code#INTERNAL}. In the
 * {@code PRODUCTION} project stage (also when the stage is not configured) its description is {@link #GENERIC_INTERNAL_DESCRIPTION} and it
 * contains neither the exception message nor its class name. Outside production it carries the exception message and an {@link ErrorInfo}
 * with the reason and the exception class name.</li>
 * </ol>
 * Mapper discovery: the {@link ExceptionMapper} beans with the {@code @Default} qualifier; a mapper bean with another qualifier is ignored. The
 * {@link Priority} of a mapper is read from a bean that implements {@link Prioritized}, otherwise from the bean class if that class is itself an
 * {@link ExceptionMapper} (a managed mapper bean). A producer method or field mapper has no priority (neither its own {@link Priority} annotation
 * nor the one of the declaring class is read); such mappers are ordered after the prioritized ones of the same level.
 * <p>
 * The handler is an {@link ApplicationScoped} CDI bean; its resolution cache lives as long as the container.
 *
 * @author mark.petrenyi
 * @see ExceptionMapper
 * @see Priority
 * @see com.google.rpc.Status
 * @since 2.1.0
 */
@ApplicationScoped
public class ExceptionHandler {

    /**
     * Status description of a technical {@link Code#INTERNAL} error in production: no message, no class name.
     */
    public static final String GENERIC_INTERNAL_DESCRIPTION = "Internal server error";

    /**
     * Status description of a passed-through status in production: the original description is not forwarded.
     *
     * @since 4.0.0
     */
    public static final String GENERIC_STATUS_DESCRIPTION = "Request failed";

    /**
     * Maximum number of wrapper levels unwrapped before mapping.
     */
    static final int MAX_UNWRAP_DEPTH = 16;

    private static final Logger LOG = Logger.getLogger(ExceptionHandler.class);

    private static final Comparator<MapperBean> LEVEL_ORDER = Comparator
            .comparing((MapperBean m) -> m.priority, Comparator.nullsLast(Comparator.<Integer> naturalOrder()))
            .thenComparing(m -> m.bean.getBeanClass().getName());

    @Inject
    private BeanManager beanManager;

    @Inject
    private Instance<ExceptionMapper<?>> exceptionMappers;

    @Inject
    private Instance<ProjectStage> projectStage;

    private final Map<Class<?>, List<MapperBean>> resolvedMappers = new ConcurrentHashMap<>();

    private volatile List<MapperBean> allMappers;

    /**
     * Default constructor, constructs a new object.
     */
    public ExceptionHandler() {
        super();
    }

    /**
     * Returns the CDI managed instance, for callers that cannot use injection.
     *
     * @return the {@link ExceptionHandler} bean
     * @deprecated inject {@link ExceptionHandler} instead
     */
    @Deprecated(forRemoval = true)
    public static ExceptionHandler getInstance() {
        return CDI.current().select(ExceptionHandler.class).get();
    }

    /**
     * Handles the given exception: unwraps known wrappers, passes status exceptions through, otherwise maps it with the matching
     * {@link ExceptionMapper} beans.
     *
     * @param <E>
     *            Generic type of the exception
     * @param requestHeaders
     *            gRPC request metadata (the language source of the mappers), may be {@code null}
     * @param t
     *            the exception to be handled
     * @return the corresponding {@link StatusResponse}, never {@code null}
     */
    public <E extends Throwable> StatusResponse handle(Metadata requestHeaders, E t) {
        return handle(null, requestHeaders, t);
    }

    /**
     * Handles the given exception with the call context captured at call start.
     * <p>
     * Language source: the {@link GrpcContextKeys#LANGUAGE} of the captured {@link GrpcContextKeys#CALL_CONTEXT} if present, otherwise the captured
     * request metadata. The ambient MDC of the current thread is never used.
     *
     * @param capturedContext
     *            the {@link Context} captured at call start, may be {@code null}
     * @param requestHeaders
     *            the captured request metadata, may be {@code null}
     * @param t
     *            the exception to be handled
     * @return the corresponding {@link StatusResponse}, never {@code null}
     * @since 4.0.0
     */
    public StatusResponse handle(Context capturedContext, Metadata requestHeaders, Throwable t) {
        Throwable target = t;
        try {
            target = unwrap(t);
            if (target instanceof StatusRuntimeException sre) {
                return passThrough(sre.getStatus(), sre.getTrailers());
            }
            if (target instanceof StatusException se) {
                return passThrough(se.getStatus(), se.getTrailers());
            }
            if (target == null) {
                return buildInternalErrorStatus(null, "Exception to handle is null");
            }
            Metadata headers = effectiveHeaders(capturedContext, requestHeaders);
            for (MapperBean mapperBean : getExceptionMapperBeans(target.getClass())) {
                Status status = handleByBean(headers, target, mapperBean);
                // not null: answer; null: next mapper by priority, then mappers of the superclass
                if (status != null) {
                    return StatusResponse.of(status, target);
                }
            }
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Throwable e) {
            LOG.error("Error occurred in ExceptionHandler", e);
            return buildInternalErrorStatus(target, "Error occurred in ExceptionHandler");
        }
        String reason = MessageFormat.format("Could not find {0} CDI implementation for [{1}]", ExceptionMapper.class.getName(), target.getClass());
        LOG.error(reason, target);
        return buildInternalErrorStatus(target, reason);
    }

    /**
     * Applies the pass-through rule to a status that is not produced by an {@link ExceptionMapper} (a status exception of the service or of a
     * downstream call, or a status the service closed the call with).
     * <p>
     * An {@code OK} status is returned unchanged. Otherwise the pass-through is logged at WARN level with its status code. In the {@code PRODUCTION}
     * project stage (also when the stage is not configured) the result keeps the status code only: its description is
     * {@link #GENERIC_STATUS_DESCRIPTION}, it has no cause and no trailers (neither {@code grpc-status-details-bin} with its rich details nor any other
     * trailer is forwarded), and the log contains neither the original description nor the trailers. Outside production the status and its trailers
     * are returned unchanged.
     *
     * @param status
     *            the status to pass through, not null
     * @param trailers
     *            the trailers of the status, may be {@code null}
     * @return the status and trailers to send, never {@code null}
     * @since 4.0.0
     */
    public StatusResponse passThrough(io.grpc.Status status, Metadata trailers) {
        Objects.requireNonNull(status, "status");
        if (status.isOk()) {
            return StatusResponse.of(status, trailers);
        }
        if (isProductionStage()) {
            LOG.warn("gRPC status [{0}] passed through, description and trailers removed", status.getCode());
            return StatusResponse.of(io.grpc.Status.fromCode(status.getCode()).withDescription(GENERIC_STATUS_DESCRIPTION), new Metadata());
        }
        LOG.warn("gRPC status [{0}] passed through unchanged: [{1}]", status.getCode(), status.getDescription());
        return StatusResponse.of(status, trailers);
    }

    /**
     * Unwraps {@link GrpcRuntimeExceptionWrapper} and {@link IBaseExceptionWrapper} levels, at most {@link #MAX_UNWRAP_DEPTH} levels and never into
     * an already visited exception (cycle safe).
     *
     * @param t
     *            exception
     * @return innermost known wrapped exception, or {@code t}
     */
    static Throwable unwrap(Throwable t) {
        Throwable current = t;
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int depth = 0; depth < MAX_UNWRAP_DEPTH && current != null && visited.add(current); depth++) {
            Throwable next = null;
            if (current instanceof GrpcRuntimeExceptionWrapper wrapper) {
                next = wrapper.getWrapped();
            } else if (current instanceof IBaseExceptionWrapper<?> baseWrapper) {
                try {
                    next = baseWrapper.getWrappedBaseException();
                } catch (RuntimeException e) {
                    LOG.warn("IBaseExceptionWrapper.getWrappedBaseException() failed, the wrapper itself is mapped", e);
                    return current;
                }
            }
            if (next == null || visited.contains(next)) {
                return current;
            }
            current = next;
        }
        return current;
    }

    private Metadata effectiveHeaders(Context capturedContext, Metadata requestHeaders) {
        Context callContext = capturedContext == null ? null : GrpcContextKeys.CALL_CONTEXT.get(capturedContext);
        String language = callContext == null ? null : GrpcContextKeys.LANGUAGE.get(callContext);
        if (language == null || language.isBlank()) {
            return requestHeaders == null ? new Metadata() : requestHeaders;
        }
        Metadata headers = new Metadata();
        if (requestHeaders != null) {
            headers.merge(requestHeaders);
        }
        headers.discardAll(IGrpcHeader.HEADER_LANGUAGE);
        headers.put(IGrpcHeader.HEADER_LANGUAGE, language);
        return headers;
    }

    @SuppressWarnings({ "rawtypes", "unchecked" })
    private Status handleByBean(Metadata requestHeaders, Throwable t, MapperBean mapperBean) {
        Bean<?> bean = mapperBean.bean;
        CreationalContext<?> creationalContext = beanManager.createCreationalContext(bean);
        try {
            ExceptionMapper exceptionMapper = (ExceptionMapper) beanManager.getReference(bean, mapperBean.type, creationalContext);
            return exceptionMapper.toStatus(requestHeaders, t);
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Throwable e) {
            LOG.error(MessageFormat.format("Unknown error occurred while calling exceptionMapper of class: [{0}]", bean.getBeanClass()), e);
            return null;
        } finally {
            if (Dependent.class == bean.getScope()) {
                creationalContext.release();
            }
        }
    }

    private List<MapperBean> getExceptionMapperBeans(Class<?> exceptionClass) {
        return resolvedMappers.computeIfAbsent(exceptionClass, this::resolveByHierarchy);
    }

    private List<MapperBean> resolveByHierarchy(Class<?> exceptionClass) {
        List<MapperBean> all = allMappers();
        List<MapperBean> result = new ArrayList<>();
        for (Class<?> level = exceptionClass; level != null && level != Object.class; level = level.getSuperclass()) {
            List<MapperBean> levelMappers = new ArrayList<>();
            for (MapperBean m : all) {
                if (m.exceptionType == level) {
                    levelMappers.add(m);
                }
            }
            levelMappers.sort(LEVEL_ORDER);
            result.addAll(levelMappers);
        }
        return List.copyOf(result);
    }

    private List<MapperBean> allMappers() {
        List<MapperBean> mappers = allMappers;
        if (mappers == null) {
            List<MapperBean> found = new ArrayList<>();
            for (Instance.Handle<ExceptionMapper<?>> handle : exceptionMappers.handles()) {
                MapperBean m = MapperBean.of(handle.getBean());
                if (m != null) {
                    found.add(m);
                } else {
                    LOG.warn("ExceptionMapper bean [{0}] has no resolvable exception type parameter, ignored", handle.getBean().getBeanClass());
                }
            }
            mappers = List.copyOf(found);
            allMappers = mappers;
        }
        return mappers;
    }

    private boolean isProductionStage() {
        try {
            if (projectStage == null || !projectStage.isResolvable()) {
                return true;
            }
            ProjectStage stage = projectStage.get();
            return stage == null || stage.isProductionStage();
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Throwable e) {
            // fail closed
            return true;
        }
    }

    private StatusResponse buildInternalErrorStatus(Throwable throwableNotHandled, String reason) {
        Status.Builder statusBuilder = Status.newBuilder();
        statusBuilder.setCode(Code.INTERNAL.getNumber());
        if (isProductionStage()) {
            // technical INTERNAL in production: generic description, no message, no class name, no debug info
            statusBuilder.setMessage(GENERIC_INTERNAL_DESCRIPTION);
        } else {
            String message = throwableNotHandled == null ? null : throwableNotHandled.getMessage();
            statusBuilder.setMessage(Objects.requireNonNullElse(message, GENERIC_INTERNAL_DESCRIPTION));
            ErrorInfo.Builder errorInfo = ErrorInfo.newBuilder().setReason(Objects.requireNonNullElse(reason, ""));
            if (throwableNotHandled != null) {
                errorInfo.setDomain(throwableNotHandled.getClass().getName());
            }
            statusBuilder.addDetails(com.google.protobuf.Any.pack(errorInfo.build()));
        }
        return StatusResponse.of(statusBuilder.build(), throwableNotHandled);
    }

    /**
     * Mapper bean metadata: bean, its {@code ExceptionMapper<X>} bean type, X, and its {@link Priority} value.
     */
    private static final class MapperBean {
        private final Bean<?> bean;
        private final Type type;
        private final Class<?> exceptionType;
        private final Integer priority;

        private MapperBean(Bean<?> bean, Type type, Class<?> exceptionType, Integer priority) {
            this.bean = bean;
            this.type = type;
            this.exceptionType = exceptionType;
            this.priority = priority;
        }

        static MapperBean of(Bean<?> bean) {
            for (Type type : bean.getTypes()) {
                if (type instanceof ParameterizedType pt && pt.getRawType() == ExceptionMapper.class && pt.getActualTypeArguments().length == 1
                        && pt.getActualTypeArguments()[0] instanceof Class<?> exceptionType) {
                    return new MapperBean(bean, type, exceptionType, priorityOf(bean));
                }
            }
            return null;
        }

        private static Integer priorityOf(Bean<?> bean) {
            if (bean instanceof Prioritized prioritized) {
                return prioritized.getPriority();
            }
            // the bean class of a producer bean is its declaring class: its annotation does not belong to the mapper
            if (!ExceptionMapper.class.isAssignableFrom(bean.getBeanClass())) {
                return null;
            }
            Priority priority = bean.getBeanClass().getAnnotation(Priority.class);
            return priority == null ? null : priority.value();
        }
    }
}
