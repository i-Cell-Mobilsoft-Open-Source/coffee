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
package hu.icellmobilsoft.coffee.grpc.wildfly.client.extension;

import java.lang.annotation.Annotation;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Default;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.spi.AfterBeanDiscovery;
import jakarta.enterprise.inject.spi.AfterDeploymentValidation;
import jakarta.enterprise.inject.spi.AnnotatedMethod;
import jakarta.enterprise.inject.spi.AnnotatedType;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanAttributes;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.enterprise.inject.spi.InjectionPoint;
import jakarta.enterprise.inject.spi.ProcessInjectionPoint;
import jakarta.inject.Provider;

import org.apache.commons.lang3.reflect.TypeUtils;

import hu.icellmobilsoft.coffee.grpc.wildfly.client.GrpcClient;
import hu.icellmobilsoft.coffee.grpc.wildfly.client.config.GrpcClientConfig;
import hu.icellmobilsoft.coffee.se.logging.Logger;
import io.grpc.stub.AbstractBlockingStub;

/**
 * CDI extension of the {@link GrpcClient} injection points: registers a producer bean for every injected blocking stub type and fails the
 * deployment if the configuration of any {@link GrpcClient#configKey()} in use is invalid (channels themselves are created lazily). Only
 * blocking stub and {@link io.grpc.ManagedChannel} injection is supported, other types stay unsatisfied dependencies.
 *
 * @since 2.1.0
 */
public class GrpcClientExtension implements Extension {

    private static final Logger LOGGER = Logger.getLogger(GrpcClientExtension.class);

    private final Set<Type> stubTypes = new HashSet<>();
    private final Set<String> configKeys = new TreeSet<>();

    /**
     * Default constructor, constructs a new object.
     */
    public GrpcClientExtension() {
        super();
    }

    /**
     * Registers the stub producer beans.
     *
     * @param abd
     *            CDI event
     * @param beanManager
     *            CDI bean manager
     */
    @SuppressWarnings("unchecked")
    public void afterBeanDiscovery(@Observes final AfterBeanDiscovery abd, BeanManager beanManager) {
        LOGGER.info("gRPC client extension is active");
        AnnotatedMethod<? super GrpcClientProducerFactory> producerMethodTemplate = findProducerMethodTemplate(beanManager);
        final BeanAttributes<?> producerAttributes = beanManager.createBeanAttributes(producerMethodTemplate);
        @SuppressWarnings("rawtypes")
        Bean producerFactory = beanManager.getBeans(GrpcClientProducerFactory.class, new Default.Literal()).iterator().next();
        for (Type type : stubTypes) {
            Bean<?> bean = beanManager.createBean(new GrpcDelegatingBeanAttributes<>(producerAttributes) {
                @Override
                public final Set<Type> getTypes() {
                    return Set.of(Object.class, type);
                }

                @Override
                public Class<? extends Annotation> getScope() {
                    return Dependent.class;
                }
            }, GrpcClientProducerFactory.class, beanManager.getProducerFactory(producerMethodTemplate, producerFactory));
            abd.addBean(bean);
        }
        LOGGER.info("Found gRPC client stubs: [{0}], configKeys: [{1}]", stubTypes.size(), configKeys);
    }

    /**
     * Collects the config key of every {@link GrpcClient} injection point, whatever its type is, and the stub types (also behind {@link Instance} or {@link Provider}).
     *
     * @param pip
     *            CDI event
     * @param <T>
     *            bean type
     * @param <X>
     *            injected type
     */
    public <T, X> void processInjectionPoint(final @Observes ProcessInjectionPoint<T, X> pip) {
        InjectionPoint ip = pip.getInjectionPoint();
        for (Annotation annotation : ip.getQualifiers()) {
            if (annotation instanceof GrpcClient grpcClient) {
                configKeys.add(grpcClient.configKey());
                Type type = ip.getType();
                if (type instanceof ParameterizedType parameterized && (parameterized.getRawType() == Instance.class || parameterized.getRawType() == Provider.class)) {
                    type = parameterized.getActualTypeArguments()[0];
                }
                if (TypeUtils.isAssignable(type, AbstractBlockingStub.class)) {
                    LOGGER.debug("Found @Inject @GrpcClient AbstractBlockingStub: [{0}]", type);
                    stubTypes.add(type);
                }
            }
        }
    }

    /**
     * Validates the configuration of every collected config key, every problem is a deployment problem.
     *
     * @param adv
     *            CDI event
     * @param beanManager
     *            CDI bean manager
     */
    public void afterDeploymentValidation(@Observes final AfterDeploymentValidation adv, BeanManager beanManager) {
        Instance<GrpcClientConfig> config = beanManager.createInstance().select(GrpcClientConfig.class);
        GrpcClientConfig clientConfig = config.get();
        try {
            for (String configKey : configKeys) {
                try {
                    clientConfig.settings(configKey);
                } catch (RuntimeException e) {
                    adv.addDeploymentProblem(e);
                }
            }
        } finally {
            config.destroy(clientConfig);
        }
    }

    private AnnotatedMethod<? super GrpcClientProducerFactory> findProducerMethodTemplate(BeanManager beanManager) {
        AnnotatedType<GrpcClientProducerFactory> factory = beanManager.createAnnotatedType(GrpcClientProducerFactory.class);
        return factory.getMethods().stream().filter(m -> m.getJavaMember().getReturnType() == AbstractBlockingStub.class).findFirst().orElseThrow();
    }
}
