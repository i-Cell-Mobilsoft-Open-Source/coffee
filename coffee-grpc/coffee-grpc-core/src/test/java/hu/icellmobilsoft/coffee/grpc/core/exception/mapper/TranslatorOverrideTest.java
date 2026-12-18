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
package hu.icellmobilsoft.coffee.grpc.core.exception.mapper;

import java.io.Serializable;
import java.util.Locale;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;

import org.jboss.weld.environment.se.Weld;
import org.jboss.weld.junit5.EnableWeld;
import org.jboss.weld.junit5.WeldInitiator;
import org.jboss.weld.junit5.WeldSetup;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import com.google.rpc.LocalizedMessage;
import com.google.rpc.Status;

import hu.icellmobilsoft.coffee.dto.exception.BusinessException;
import hu.icellmobilsoft.coffee.dto.exception.enums.CoffeeFaultType;
import hu.icellmobilsoft.coffee.grpc.core.config.GrpcErrorConfig;
import hu.icellmobilsoft.coffee.grpc.core.testsupport.TestBeans;
import hu.icellmobilsoft.coffee.rest.projectstage.ProjectStageProducer;
import io.grpc.Metadata;

/**
 * A project {@link IGrpcExceptionTranslator} bean next to the {@link DefaultGrpcExceptionTranslator} is not ambiguous: both Coffee mappers use the
 * project translator.
 *
 * @since 4.0.0
 */
@EnableWeld
class TranslatorOverrideTest {

    @WeldSetup
    WeldInitiator weld = WeldInitiator.of(new Weld().disableDiscovery().addBeanClasses(GrpcBaseExceptionMapper.class, GrpcGeneralExceptionMapper.class,
            DefaultGrpcExceptionTranslator.class, ProjectTranslator.class, LocalizedMessageProducer.class, GrpcErrorConfig.class,
            ProjectStageProducer.class, TestBeans.LoggerProducer.class));

    @Inject
    GrpcGeneralExceptionMapper generalMapper;

    @Inject
    GrpcBaseExceptionMapper baseMapper;

    /** Project translator, a plain bean without {@code @Alternative} or {@code @Priority}. */
    @ApplicationScoped
    public static class ProjectTranslator implements IGrpcExceptionTranslator {
        @Override
        public LocalizedMessage.Builder toLocalizedMessage(Locale locale, Enum<?> faultType, Serializable... messageArguments) {
            return LocalizedMessage.newBuilder().setLocale("en").setMessage("project");
        }
    }

    /** The localization bean of the default translator (the default must still be deployable). */
    @ApplicationScoped
    public static class LocalizedMessageProducer {
        @Produces
        @Dependent
        hu.icellmobilsoft.coffee.module.localization.LocalizedMessage localizedMessage() {
            hu.icellmobilsoft.coffee.module.localization.LocalizedMessage mock = Mockito
                    .mock(hu.icellmobilsoft.coffee.module.localization.LocalizedMessage.class);
            Mockito.when(mock.messageByLanguage(Mockito.any(), Mockito.any(), Mockito.<Serializable[]> any())).thenReturn("default");
            return mock;
        }
    }

    private static String localizedMessage(Status status) throws Exception {
        return status.getDetailsList().stream().filter(a -> a.is(LocalizedMessage.class)).findFirst().orElseThrow().unpack(LocalizedMessage.class)
                .getMessage();
    }

    @Test
    @DisplayName("project translator wins over the default one in GrpcGeneralExceptionMapper and GrpcBaseExceptionMapper")
    void projectTranslatorWins() throws Exception {
        Assertions.assertEquals("project", localizedMessage(generalMapper.toStatus(new Metadata(), new IllegalStateException("x"))));
        Assertions.assertEquals("project",
                localizedMessage(baseMapper.toStatus(new Metadata(), new BusinessException(CoffeeFaultType.OPERATION_FAILED, "x"))));
    }
}
