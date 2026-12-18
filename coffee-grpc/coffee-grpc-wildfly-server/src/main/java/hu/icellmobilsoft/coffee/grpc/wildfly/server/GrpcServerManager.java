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
package hu.icellmobilsoft.coffee.grpc.wildfly.server;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import javax.naming.InitialContext;
import javax.naming.NamingException;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.concurrent.ManagedExecutorDefinition;
import jakarta.enterprise.concurrent.ManagedExecutorService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.BeforeDestroyed;
import jakarta.enterprise.context.Initialized;
import jakarta.enterprise.context.spi.CreationalContext;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.inject.Inject;

import org.eclipse.microprofile.config.Config;

import hu.icellmobilsoft.coffee.grpc.api.service.IGrpcService;
import hu.icellmobilsoft.coffee.grpc.core.config.GrpcLogConfig;
import hu.icellmobilsoft.coffee.grpc.core.log.RegisteredServiceMethodLogPolicy;
import hu.icellmobilsoft.coffee.grpc.wildfly.server.config.GrpcServerConfig;
import hu.icellmobilsoft.coffee.grpc.wildfly.server.interceptor.GrpcInterceptorRegistry;
import hu.icellmobilsoft.coffee.se.logging.Logger;
import io.grpc.BindableService;
import io.grpc.ServerServiceDefinition;

/**
 * Lifecycle of the WildFly gRPC server of the application.
 * <p>
 * The server is built and started synchronously on the deployment thread when the application scope is initialized: a configuration, service,
 * interceptor, executor or port failure fails the deployment, and a successfully deployed application has a listening server. It is stopped
 * before the application scope is destroyed, or when this bean is destroyed after a later failure of a deployment into a running server. The stop
 * uses bounded waits (see {@link OwnedNettyServer}): a step that does not finish within its limit is logged and the stop goes on, so the stop
 * returning is not proof that every transport thread has ended.
 * <p>
 * Known defect, not fixed: after a late failure of the deployment while WildFly itself boots (server start or {@code :reload}) this bean is not
 * destroyed and neither stop runs, so the listener keeps serving calls until the failed deployment is undeployed. See the lifecycle section of
 * the documentation.
 * <p>
 * Service calls run on the application-defined managed executor {@value #EXECUTOR_NAME}, declared here with
 * {@link ManagedExecutorDefinition}, so every consuming application gets its own executor without server configuration. The application can
 * override its size with the same name in {@code web.xml}:
 * {@code <managed-executor><name>java:app/concurrent/coffeeGrpcServer</name><max-async>64</max-async></managed-executor>}. The container owns the
 * executor; it is never shut down here. Its queue is unbounded: see the overload section of the documentation.
 *
 * @author czenczl
 * @author Imre Scheffer
 * @since 2.1.0
 */
@ApplicationScoped
@ManagedExecutorDefinition(name = GrpcServerManager.EXECUTOR_NAME, maxAsync = GrpcServerManager.DEFAULT_MAX_ASYNC)
public class GrpcServerManager {

    /** JNDI name of the application-defined managed executor of the gRPC service calls. */
    public static final String EXECUTOR_NAME = "java:app/concurrent/coffeeGrpcServer";
    /** Default worker count of {@link #EXECUTOR_NAME}. */
    public static final int DEFAULT_MAX_ASYNC = 32;

    @Inject
    private Logger log;

    @Inject
    private BeanManager beanManager;

    @Inject
    private Config config;

    @Inject
    private GrpcInterceptorRegistry interceptorRegistry;

    @Inject
    private GrpcLogConfig logConfig;

    private volatile OwnedNettyServer server;

    private MonitoredExecutor executor;

    private final List<CreationalContext<?>> serviceContexts = new ArrayList<>();

    /**
     * Default constructor, constructs a new object.
     */
    public GrpcServerManager() {
        super();
    }

    /**
     * Builds and starts the server when the application starts.
     *
     * @param event
     *            the application scope initialization event
     * @throws IllegalStateException
     *             if the server cannot be configured or started; the deployment fails
     */
    public void start(@Observes @Initialized(ApplicationScoped.class) Object event) {
        GrpcServerConfig serverConfig = GrpcServerConfig.read(config);
        executor = new MonitoredExecutor(lookupExecutor(), serverConfig.getPendingWarningThreshold());
        RegisteredServiceMethodLogPolicy logPolicy = new RegisteredServiceMethodLogPolicy(logConfig::serverRequestSize,
                logConfig::serverResponseSize);
        List<ServerServiceDefinition> services = bindServices(logPolicy);
        OwnedNettyServer candidate = new OwnedNettyServer(serverConfig, executor, services, interceptorRegistry.serverInterceptors(logPolicy));
        try {
            candidate.start();
        } catch (IOException e) {
            throw new IllegalStateException("gRPC server could not be started on port [" + serverConfig.getPort() + "]: " + e.getMessage(), e);
        }
        server = candidate;
        log.info("gRPC server listening on port [{0}] ({1}), [{2}] service(s), executor [{3}]", String.valueOf(candidate.getPort()),
                serverConfig.getTls().map(t -> "TLS, client-auth " + t.clientAuth()).orElse("plaintext"), services.size(), EXECUTOR_NAME);
    }

    /**
     * Stops the server before the application scope is destroyed, while the managed executor and the beans are still available, then releases
     * the service instances obtained at start (a {@code @Dependent} service gets its {@code @PreDestroy}).
     *
     * @param event
     *            the application scope destruction event
     */
    public void stop(@Observes @BeforeDestroyed(ApplicationScoped.class) Object event) {
        stopServer();
    }

    /**
     * Stops the server if a deployment into a running WildFly fails after the server started (for example a later startup observer or
     * {@code ServletContextListener} failure): the container rolls the deployment back and destroys this bean without firing
     * {@code @BeforeDestroyed}, and the listener would otherwise outlive the deployment. It does not run for the same late failure while WildFly
     * itself boots (server start or {@code :reload}): that deployment is not rolled back and its listener stays open (known defect, see the class
     * description). No-op after {@link #stop(Object)}.
     */
    @PreDestroy
    void preDestroy() {
        stopServer();
    }

    private synchronized void stopServer() {
        OwnedNettyServer current = server;
        if (current != null) {
            log.info("Stopping gRPC server...");
            current.stop();
            server = null;
            log.info("gRPC server stopped, executor tasks: {0}", executor.statistics());
        }
        releaseServices();
    }

    private void releaseServices() {
        for (CreationalContext<?> context : serviceContexts) {
            context.release();
        }
        serviceContexts.clear();
    }

    /**
     * Checks the server started.
     *
     * @return True if the server is listening and not shut down
     */
    public boolean isStarted() {
        OwnedNettyServer current = server;
        return current != null && current.isRunning();
    }

    private static ManagedExecutorService lookupExecutor() {
        try {
            return InitialContext.doLookup(EXECUTOR_NAME);
        } catch (NamingException e) {
            throw new IllegalStateException("gRPC server executor [" + EXECUTOR_NAME + "] is not available: " + e.getMessage(), e);
        }
    }

    private List<ServerServiceDefinition> bindServices(RegisteredServiceMethodLogPolicy logPolicy) {
        Set<Bean<?>> beans = beanManager.getBeans(IGrpcService.class);
        List<ServerServiceDefinition> services = new ArrayList<>(beans.size());
        for (Bean<?> bean : beans) {
            ServerServiceDefinition definition = bind(bean);
            // the log policy key is the CDI bean class (metadata), not the proxy class
            logPolicy.register(definition.getServiceDescriptor().getName(), bean.getBeanClass());
            services.add(definition);
        }
        return services;
    }

    private ServerServiceDefinition bind(Bean<?> bean) {
        CreationalContext<?> context = beanManager.createCreationalContext(bean);
        serviceContexts.add(context);
        IGrpcService service = (IGrpcService) beanManager.getReference(bean, bean.getBeanClass(), context);
        Class<? extends BindableService> delegator = service.bindableDelegator();
        Constructor<? extends BindableService> constructor = findConstructor(bean, delegator);
        if (constructor == null) {
            throw new IllegalStateException("gRPC service [" + bean.getBeanClass().getName() + "]: BindableService [" + delegator
                    + "] must have a public constructor with one parameter assignable from the service class");
        }
        try {
            return constructor.newInstance(service).bindService();
        } catch (InstantiationException | IllegalAccessException | InvocationTargetException e) {
            throw new IllegalStateException("gRPC service [" + bean.getBeanClass().getName() + "]: could not create [" + delegator + "]", e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Constructor<? extends BindableService> findConstructor(Bean<?> bean, Class<? extends BindableService> delegator) {
        if (delegator == null) {
            return null;
        }
        for (Constructor<?> constructor : delegator.getConstructors()) {
            if (constructor.getParameterCount() == 1 && constructor.getParameterTypes()[0].isAssignableFrom(bean.getBeanClass())) {
                return (Constructor<? extends BindableService>) constructor;
            }
        }
        return null;
    }
}
