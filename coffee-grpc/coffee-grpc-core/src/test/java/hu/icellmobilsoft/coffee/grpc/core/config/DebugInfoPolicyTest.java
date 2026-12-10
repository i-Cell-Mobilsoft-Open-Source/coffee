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
package hu.icellmobilsoft.coffee.grpc.core.config;

import java.util.stream.Stream;

import jakarta.inject.Inject;

import org.jboss.weld.environment.se.Weld;
import org.jboss.weld.junit5.EnableWeld;
import org.jboss.weld.junit5.WeldInitiator;
import org.jboss.weld.junit5.WeldSetup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.google.rpc.DebugInfo;
import com.google.rpc.Status;

import hu.icellmobilsoft.coffee.dto.exception.BusinessException;
import hu.icellmobilsoft.coffee.dto.exception.TechnicalException;
import hu.icellmobilsoft.coffee.dto.exception.enums.CoffeeFaultType;
import hu.icellmobilsoft.coffee.grpc.base.exception.ExceptionHandler;
import hu.icellmobilsoft.coffee.grpc.base.exception.StatusResponse;
import hu.icellmobilsoft.coffee.grpc.core.exception.mapper.GrpcBaseExceptionMapper;
import hu.icellmobilsoft.coffee.grpc.core.exception.mapper.GrpcGeneralExceptionMapper;
import hu.icellmobilsoft.coffee.grpc.core.testsupport.TestBeans;
import hu.icellmobilsoft.coffee.grpc.core.testsupport.TestConfigSource;
import hu.icellmobilsoft.coffee.rest.projectstage.ProjectStageProducer;
import io.grpc.Metadata;
import io.grpc.protobuf.StatusProto;

/**
 * DebugInfo policy with the real Coffee keys: the real {@link ProjectStageProducer} and MicroProfile Config, through the real
 * {@link ExceptionHandler} and mappers. {@code coffee.grpc.error.debug-info=true} with an unset {@code coffee.app.projectStage} gives no DebugInfo
 * (fail closed); {@code Staging} counts as TEST (not production), so the opt-in is honoured there.
 *
 * @since 4.0.0
 */
@EnableWeld
class DebugInfoPolicyTest {

    @WeldSetup
    WeldInitiator weld = WeldInitiator.of(new Weld().disableDiscovery().addBeanClasses(ExceptionHandler.class, GrpcBaseExceptionMapper.class,
            GrpcGeneralExceptionMapper.class, GrpcErrorConfig.class, ProjectStageProducer.class, TestBeans.LoggerProducer.class,
            TestBeans.StubTranslator.class));

    @Inject
    ExceptionHandler handler;

    @Inject
    GrpcErrorConfig errorConfig;

    @AfterEach
    void cleanup() {
        TestConfigSource.clear();
    }

    private boolean hasDebugInfo(Throwable t) {
        StatusResponse r = handler.handle(new Metadata(), t);
        Status proto = StatusProto.fromStatusAndTrailers(r.getStatus(), r.getMetadata());
        return proto.getDetailsList().stream().anyMatch(a -> a.is(DebugInfo.class));
    }

    private Stream<Throwable> samples() {
        return Stream.of(new BusinessException(CoffeeFaultType.OPERATION_FAILED, "business"), new TechnicalException(CoffeeFaultType.OPERATION_FAILED, "tech"),
                new IllegalStateException("general"));
    }

    @Test
    @DisplayName("debug-info=true and stage Production: no DebugInfo")
    void productionMeansNoDebugInfo() {
        TestConfigSource.set(GrpcErrorConfig.DEBUG_INFO_KEY, "true");
        TestConfigSource.set("coffee.app.projectStage", "Production");
        samples().forEach(t -> Assertions.assertFalse(hasDebugInfo(t), t.toString()));
    }

    @Test
    @DisplayName("stage Development without the debug-info key: no DebugInfo (opt-in is required)")
    void developmentWithoutOptInMeansNoDebugInfo() {
        TestConfigSource.set("coffee.app.projectStage", "Development");
        samples().forEach(t -> Assertions.assertFalse(hasDebugInfo(t), t.toString()));
    }

    @Test
    @DisplayName("debug-info=true and unset stage: no DebugInfo (fail closed)")
    void unsetStageMeansNoDebugInfo() {
        TestConfigSource.set(GrpcErrorConfig.DEBUG_INFO_KEY, "true");
        samples().forEach(t -> Assertions.assertFalse(hasDebugInfo(t), t.toString()));
    }

    @Test
    @DisplayName("debug-info=true and stage Development: DebugInfo present")
    void developmentOptIn() {
        TestConfigSource.set(GrpcErrorConfig.DEBUG_INFO_KEY, "true");
        TestConfigSource.set("coffee.app.projectStage", "Development");
        samples().forEach(t -> Assertions.assertTrue(hasDebugInfo(t), t.toString()));
    }
}
