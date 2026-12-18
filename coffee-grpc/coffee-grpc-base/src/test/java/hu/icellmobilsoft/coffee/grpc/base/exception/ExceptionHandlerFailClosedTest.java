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

import org.jboss.weld.environment.se.Weld;
import org.jboss.weld.junit5.EnableWeld;
import org.jboss.weld.junit5.WeldInitiator;
import org.jboss.weld.junit5.WeldSetup;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import hu.icellmobilsoft.coffee.rest.projectstage.ProjectStage;
import io.grpc.Metadata;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;

/**
 * {@link ExceptionHandler} when resolving the {@link ProjectStage} fails: fail closed, the response is the sanitized production one.
 *
 * @since 4.0.0
 */
@EnableWeld
class ExceptionHandlerFailClosedTest {

    @WeldSetup
    WeldInitiator weld = WeldInitiator.of(new Weld().disableDiscovery().addBeanClasses(ExceptionHandler.class, FailingStageProducer.class));

    @Inject
    ExceptionHandler handler;

    @ApplicationScoped
    public static class FailingStageProducer {
        @Produces
        @Dependent
        ProjectStage projectStage() {
            throw new IllegalStateException("project stage cannot be resolved");
        }
    }

    @Test
    @DisplayName("ProjectStage resolution throws: production (sanitized) behavior, nothing of the exception is exposed")
    void failsClosed() {
        ExceptionHandlerProductionTest.assertSanitizedInternal(handler.handle(new Metadata(), new ExceptionHandlerProductionTest.SecretUnmappedEx()));
    }
}
