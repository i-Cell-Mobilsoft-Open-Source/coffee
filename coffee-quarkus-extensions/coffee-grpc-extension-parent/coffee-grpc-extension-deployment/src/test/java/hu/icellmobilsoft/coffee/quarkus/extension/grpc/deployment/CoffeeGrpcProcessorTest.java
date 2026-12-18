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
package hu.icellmobilsoft.coffee.quarkus.extension.grpc.deployment;

import java.io.IOException;

import org.jboss.jandex.ClassInfo;
import org.jboss.jandex.CompositeIndex;
import org.jboss.jandex.Index;
import org.jboss.jandex.IndexView;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;

/**
 * Server interceptor detection of {@link CoffeeGrpcProcessor} over split indexes.
 *
 * @author Coffee
 * @since 4.0.0
 */
class CoffeeGrpcProcessorTest {

    @Test
    void serverInterceptorInheritedFromAnotherIndexIsFound() throws IOException {
        Index beanArchive = Index.of(InheritedServerInterceptor.class);
        Index library = Index.of(LibraryServerInterceptor.class);
        ClassInfo classInfo = beanArchive.getClassByName(InheritedServerInterceptor.class);

        Assertions.assertFalse(CoffeeGrpcProcessor.isServerInterceptor(beanArchive, classInfo), "superclass is not in the bean archive index");
        IndexView hierarchy = CompositeIndex.create(beanArchive, library);
        Assertions.assertTrue(CoffeeGrpcProcessor.isServerInterceptor(hierarchy, classInfo));
    }

    /**
     * Stands in for a library superclass outside the bean archive.
     */
    abstract static class LibraryServerInterceptor implements ServerInterceptor {

        @Override
        public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers,
                ServerCallHandler<ReqT, RespT> next) {
            return next.startCall(call, headers);
        }
    }

    /**
     * Application interceptor inheriting {@link ServerInterceptor}.
     */
    static class InheritedServerInterceptor extends LibraryServerInterceptor {
    }
}
