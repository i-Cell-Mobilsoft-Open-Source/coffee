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

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.spi.InjectionPoint;
import jakarta.inject.Inject;

import hu.icellmobilsoft.coffee.grpc.wildfly.client.GrpcClient;
import hu.icellmobilsoft.coffee.tool.utils.annotation.AnnotationUtil;
import io.grpc.Channel;
import io.grpc.stub.AbstractBlockingStub;

/**
 * Template producer of the blocking stub injection points: {@link GrpcClientExtension} registers one bean per injected stub type from the
 * producer method of this class.
 *
 * @since 2.1.0
 */
@ApplicationScoped
public class GrpcClientProducerFactory {

    @Inject
    private ManagedChannelProducer channelProducer;

    /**
     * Default constructor, constructs a new object.
     */
    public GrpcClientProducerFactory() {
        super();
    }

    /**
     * Creates the generated blocking stub on the shared channel of the injection point's config key.
     *
     * @param injectionPoint
     *            the injection point
     * @return the blocking stub
     * @throws NoSuchMethodException
     *             if the stub class has no generated {@code newBlockingStub} factory
     * @throws IllegalAccessException
     *             if the factory is not accessible
     * @throws InvocationTargetException
     *             if the factory fails
     */
    @SuppressWarnings("rawtypes")
    @Dependent
    @GrpcClient(configKey = "")
    public AbstractBlockingStub grpcClientTemplateProducer(final InjectionPoint injectionPoint)
            throws NoSuchMethodException, IllegalAccessException, InvocationTargetException {
        String configKey = AnnotationUtil.getAnnotation(injectionPoint, GrpcClient.class).map(GrpcClient::configKey).orElse(null);
        @SuppressWarnings("unchecked")
        Class<? extends AbstractBlockingStub> stubType = (Class<? extends AbstractBlockingStub>) injectionPoint.getType();
        Method stubCreate = stubType.getDeclaringClass().getMethod("newBlockingStub", Channel.class);
        return (AbstractBlockingStub) stubCreate.invoke(null, channelProducer.channel(configKey));
    }
}
