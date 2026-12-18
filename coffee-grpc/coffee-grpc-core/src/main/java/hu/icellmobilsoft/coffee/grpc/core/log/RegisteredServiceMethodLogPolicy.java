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

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;

import hu.icellmobilsoft.coffee.rest.log.annotation.LogSpecifier;
import hu.icellmobilsoft.coffee.rest.log.annotation.enumeration.LogSpecifierTarget;
import hu.icellmobilsoft.coffee.se.logging.Logger;
import io.grpc.MethodDescriptor;

/**
 * Runtime-neutral {@link ServiceMethodLogPolicy}: resolves the log size from the registered services, never from a class name.
 * <p>
 * The runtime integration registers every service it adds to the server: the proto service name (the name of the
 * {@code ServiceDescriptor}, {@code MethodDescriptor#getServiceName()}) together with the Java service bean class. A proto package that differs from
 * the Java package is therefore irrelevant. The lookup is lazy: it happens at the first call of a method, after all registrations.
 * <p>
 * Resolution of a call: the service is looked up by its proto name; the Java method is the one whose name equals the bare proto method name ignoring
 * case (the bean class, then its super classes; bridge and synthetic methods are skipped). The {@link LogSpecifier} of that method with the matching
 * {@link LogSpecifierTarget} gives the size ({@link #LOG_DISABLED} if its {@code noLog} is set: no log entry for that direction); without such
 * annotation the global default applies. An overriding method and the methods it overrides up the class hierarchy (same name and parameter types)
 * count as one method: a {@code noLog} on any of them disables the entry, otherwise the annotation of the most specific annotated one gives the
 * size. The class level annotation is not read. The bare proto method name is compared as it is: a generated Java
 * method whose name differs from it by more than case (for example {@code getSecretData} for the RPC {@code Get_Secret_Data}) is not found, so its
 * annotation is not read and the call is hidden.
 * <p>
 * Safe defaults: an unregistered service, a method without a Java counterpart and an ambiguous (overloaded) method are <b>hidden</b>, whatever the
 * global default is. Only the annotation results are cached, one entry per registered service method; the global defaults are read at every call.
 *
 * @author Coffee
 * @since 4.0.0
 */
public class RegisteredServiceMethodLogPolicy implements ServiceMethodLogPolicy {

    private static final Logger LOG = Logger.getLogger(RegisteredServiceMethodLogPolicy.class);

    private static final Resolution UNRESOLVED = new Resolution(false, null, null);

    private final IntSupplier defaultRequestSize;
    private final IntSupplier defaultResponseSize;
    private final Map<String, Class<?>> services = new ConcurrentHashMap<>();
    private final Map<String, Resolution> resolutions = new ConcurrentHashMap<>();

    /**
     * Creates the policy.
     * <p>
     * A default below {@link LogSpecifier#UNLIMIT} (including {@link #LOG_DISABLED}) is hidden: only a {@code noLog} annotation disables an entry.
     *
     * @param defaultRequestSize
     *            global default request size for resolved methods without annotation
     * @param defaultResponseSize
     *            global default response size for resolved methods without annotation
     */
    public RegisteredServiceMethodLogPolicy(IntSupplier defaultRequestSize, IntSupplier defaultResponseSize) {
        this.defaultRequestSize = Objects.requireNonNull(defaultRequestSize, "defaultRequestSize");
        this.defaultResponseSize = Objects.requireNonNull(defaultResponseSize, "defaultResponseSize");
    }

    /**
     * Registers a service.
     *
     * @param protoServiceName
     *            full proto service name, as in {@code ServiceDescriptor#getName()}
     * @param serviceClass
     *            Java class of the service bean (the class that declares the service methods)
     */
    public void register(String protoServiceName, Class<?> serviceClass) {
        services.put(Objects.requireNonNull(protoServiceName, "protoServiceName"), Objects.requireNonNull(serviceClass, "serviceClass"));
        resolutions.keySet().removeIf(key -> key.startsWith(protoServiceName + "/"));
    }

    @Override
    public int requestLogSize(MethodDescriptor<?, ?> method) {
        Resolution resolution = resolve(method);
        return resolution.resolved() ? resolution.requestOr(defaultRequestSize) : LogSpecifier.NO_LOG;
    }

    @Override
    public int responseLogSize(MethodDescriptor<?, ?> method) {
        Resolution resolution = resolve(method);
        return resolution.resolved() ? resolution.responseOr(defaultResponseSize) : LogSpecifier.NO_LOG;
    }

    private Resolution resolve(MethodDescriptor<?, ?> method) {
        String serviceName = method.getServiceName();
        Class<?> serviceClass = serviceName == null ? null : services.get(serviceName);
        if (serviceClass == null) {
            return UNRESOLVED;
        }
        return resolutions.computeIfAbsent(method.getFullMethodName(), key -> resolve(serviceClass, method.getBareMethodName()));
    }

    private static Resolution resolve(Class<?> serviceClass, String bareMethodName) {
        List<List<Method>> candidates = candidates(serviceClass, bareMethodName);
        if (candidates.size() != 1) {
            LOG.warn("gRPC log policy: [{0}.{1}] has [{2}] matching Java methods, its payload stays hidden", serviceClass.getName(), bareMethodName,
                    candidates.size());
            return UNRESOLVED;
        }
        List<Method> overrides = candidates.get(0);
        return new Resolution(true, annotated(overrides, LogSpecifierTarget.REQUEST), annotated(overrides, LogSpecifierTarget.RESPONSE));
    }

    /**
     * Matching methods grouped by parameter types; each group lists the same-signature methods from the most specific class upwards.
     */
    private static List<List<Method>> candidates(Class<?> serviceClass, String bareMethodName) {
        List<List<Method>> result = new ArrayList<>();
        List<List<Class<?>>> signatures = new ArrayList<>();
        for (Class<?> type = serviceClass; type != null && type != Object.class; type = type.getSuperclass()) {
            for (Method method : type.getDeclaredMethods()) {
                if (method.isBridge() || method.isSynthetic() || Modifier.isStatic(method.getModifiers())
                        || !method.getName().equalsIgnoreCase(bareMethodName)) {
                    continue;
                }
                List<Class<?>> signature = Arrays.asList(method.getParameterTypes());
                int index = signatures.indexOf(signature);
                if (index < 0) {
                    signatures.add(signature);
                    result.add(new ArrayList<>(List.of(method)));
                } else {
                    result.get(index).add(method);
                }
            }
        }
        return result;
    }

    private static Integer annotated(List<Method> overrides, LogSpecifierTarget target) {
        Integer result = null;
        for (Method method : overrides) {
            Integer size = annotated(method, target);
            if (size != null && size == LOG_DISABLED) {
                return LOG_DISABLED;
            }
            if (result == null) {
                result = size;
            }
        }
        return result;
    }

    private static Integer annotated(Method method, LogSpecifierTarget target) {
        for (LogSpecifier specifier : method.getAnnotationsByType(LogSpecifier.class)) {
            if (Arrays.asList(specifier.target()).contains(target)) {
                // noLog wins over maxEntityLogSize and disables the entry (as in the REST loggers); its default UNLIMIT must not open the payload
                if (specifier.noLog()) {
                    return LOG_DISABLED;
                }
                // a size below UNLIMIT stays hidden (as in PayloadLogBuffer), it never turns into LOG_DISABLED
                int size = specifier.maxEntityLogSize();
                return size < LogSpecifier.UNLIMIT ? LogSpecifier.NO_LOG : size;
            }
        }
        return null;
    }

    private record Resolution(boolean resolved, Integer request, Integer response) {

        int requestOr(IntSupplier fallback) {
            return request != null ? request : defaultSize(fallback);
        }

        int responseOr(IntSupplier fallback) {
            return response != null ? response : defaultSize(fallback);
        }

        private static int defaultSize(IntSupplier fallback) {
            // a default never disables the entry (only noLog does): below UNLIMIT it is hidden, as in PayloadLogBuffer
            int size = fallback.getAsInt();
            return size < LogSpecifier.UNLIMIT ? LogSpecifier.NO_LOG : size;
        }
    }
}
