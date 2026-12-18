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
package hu.icellmobilsoft.coffee.quarkus.extension.grpc.log;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Typed;
import jakarta.inject.Inject;

import hu.icellmobilsoft.coffee.grpc.core.config.GrpcLogConfig;
import hu.icellmobilsoft.coffee.grpc.core.log.RegisteredServiceMethodLogPolicy;
import hu.icellmobilsoft.coffee.grpc.core.log.ServiceMethodLogPolicy;
import hu.icellmobilsoft.coffee.se.logging.Logger;
import io.grpc.BindableService;
import io.grpc.MethodDescriptor;
import io.quarkus.grpc.GrpcService;
import io.quarkus.grpc.MutinyBean;

/**
 * {@link ServiceMethodLogPolicy} of the Quarkus server log interceptors: a {@link RegisteredServiceMethodLogPolicy} with every {@link GrpcService}
 * bean registered under the proto service name of its {@link BindableService#bindService() service descriptor} and its bean class (no
 * {@code Class.forName} on the proto name).
 * <p>
 * The registration runs once, on the first call, after the gRPC server has created the service beans. Only typed to itself, so it never competes
 * with an application {@link ServiceMethodLogPolicy}.
 *
 * @author Coffee
 * @since 4.0.0
 */
@ApplicationScoped
@Typed(QuarkusServiceMethodLogPolicy.class)
public class QuarkusServiceMethodLogPolicy implements ServiceMethodLogPolicy {

    /** Build-time mapping of a generated Mutiny service bean to the user service class (one {@code generated=user} line each). */
    public static final String DELEGATES_RESOURCE = "META-INF/coffee-grpc-service-delegates.properties";

    private static final Logger LOG = Logger.getLogger(QuarkusServiceMethodLogPolicy.class);

    @Inject
    private GrpcLogConfig logConfig;

    @Inject
    @GrpcService
    private Instance<BindableService> services;

    private volatile RegisteredServiceMethodLogPolicy policy;

    /**
     * Default constructor, constructs a new object.
     */
    public QuarkusServiceMethodLogPolicy() {
        super();
    }

    @Override
    public int requestLogSize(MethodDescriptor<?, ?> method) {
        return policy().requestLogSize(method);
    }

    @Override
    public int responseLogSize(MethodDescriptor<?, ?> method) {
        return policy().responseLogSize(method);
    }

    private static Properties delegates() {
        Properties result = new Properties();
        try (InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream(DELEGATES_RESOURCE)) {
            if (in != null) {
                result.load(in);
            }
        } catch (IOException e) {
            LOG.warn("Could not read the gRPC service mapping, delegating services stay hidden", e);
        }
        return result;
    }

    private static Class<?> loadClass(String name) {
        try {
            return Class.forName(name, false, Thread.currentThread().getContextClassLoader());
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("gRPC service class [" + name + "] is not available", e);
        }
    }

    /**
     * Registers one service bean. A service that cannot be registered is skipped with a warning (its payload stays hidden), so the policy of the
     * other services is still published and the calls are not failed by the log interceptors.
     */
    private static void register(RegisteredServiceMethodLogPolicy policy, Properties delegates, Instance.Handle<BindableService> service) {
        Class<?> beanClass = service.getBean().getBeanClass();
        try {
            String serviceName = service.get().bindService().getServiceDescriptor().getName();
            String user = delegates.getProperty(beanClass.getName());
            if (user != null) {
                policy.register(serviceName, loadClass(user));
            } else if (MutinyBean.class.isAssignableFrom(beanClass)) {
                LOG.warn("gRPC log policy: no user service found behind [{0}], its payload stays hidden", beanClass.getName());
            } else {
                policy.register(serviceName, beanClass);
            }
        } catch (RuntimeException | LinkageError e) {
            LOG.warn("gRPC log policy: service bean [" + beanClass.getName() + "] could not be registered, its payload stays hidden", e);
        }
    }

    private RegisteredServiceMethodLogPolicy policy() {
        RegisteredServiceMethodLogPolicy current = policy;
        if (current == null) {
            synchronized (this) {
                current = policy;
                if (current == null) {
                    current = new RegisteredServiceMethodLogPolicy(logConfig::serverRequestSize, logConfig::serverResponseSize);
                    Properties delegates = delegates();
                    for (Instance.Handle<BindableService> service : services.handles()) {
                        register(current, delegates, service);
                    }
                    policy = current;
                }
            }
        }
        return current;
    }
}
