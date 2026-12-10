/*-
 * #%L
 * Coffee
 * %%
 * Copyright (C) 2020 - 2025 i-Cell Mobilsoft Zrt.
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

import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.google.protobuf.Any;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.rpc.Code;
import com.google.rpc.DebugInfo;
import com.google.rpc.ErrorInfo;
import com.google.rpc.LocalizedMessage;
import com.google.rpc.Status;

import hu.icellmobilsoft.coffee.dto.exception.AccessDeniedException;
import hu.icellmobilsoft.coffee.dto.exception.BONotFoundException;
import hu.icellmobilsoft.coffee.dto.exception.BusinessException;
import hu.icellmobilsoft.coffee.dto.exception.DtoConversionException;
import hu.icellmobilsoft.coffee.dto.exception.ServiceUnavailableException;
import hu.icellmobilsoft.coffee.dto.exception.enums.CoffeeFaultType;
import hu.icellmobilsoft.coffee.dto.exception.TechnicalException;
import hu.icellmobilsoft.coffee.grpc.base.exception.ExceptionHandler;
import hu.icellmobilsoft.coffee.grpc.core.config.GrpcErrorConfig;
import hu.icellmobilsoft.coffee.rest.projectstage.ProjectStage;
import hu.icellmobilsoft.coffee.se.api.exception.BaseException;
import io.grpc.Metadata;

/**
 * {@link GrpcBaseExceptionMapper} code table, ErrorInfo/LocalizedMessage, production description
 * policy and the DebugInfo policy (only with {@code coffee.grpc.error.debug-info=true} outside production).
 *
 * @since 4.0.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GrpcBaseExceptionMapperTest {

    @Mock
    private IGrpcExceptionTranslator translator;

    @Mock
    private ProjectStage projectStage;

    @Mock
    private GrpcErrorConfig errorConfig;

    @InjectMocks
    private GrpcBaseExceptionMapper mapper;

    private void stubTranslator() {
        Mockito.when(translator.toLocalizedMessage(ArgumentMatchers.any(), ArgumentMatchers.<BaseException> any()))
                .thenReturn(LocalizedMessage.newBuilder().setLocale("en").setMessage("translated"));
    }

    private static List<Class<?>> detailTypes(Status s) {
        return s.getDetailsList().stream().map(a -> a.is(ErrorInfo.class) ? ErrorInfo.class : a.is(LocalizedMessage.class) ? LocalizedMessage.class : a.is(DebugInfo.class) ? DebugInfo.class : Any.class).collect(Collectors.toList());
    }

    private Status map(BaseException e) {
        stubTranslator();
        return mapper.toStatus(new Metadata(), e);
    }

    @Test
    @DisplayName("exception type -> gRPC code table")
    void codeTable() {
        Mockito.when(projectStage.isProductionStage()).thenReturn(true);
        Assertions.assertEquals(Code.UNAUTHENTICATED.getNumber(), map(new AccessDeniedException("m")).getCode());
        Assertions.assertEquals(Code.NOT_FOUND.getNumber(), map(new BONotFoundException("m")).getCode());
        Assertions.assertEquals(Code.INVALID_ARGUMENT.getNumber(), map(new DtoConversionException("m")).getCode());
        Assertions.assertEquals(Code.UNAVAILABLE.getNumber(), map(new ServiceUnavailableException("m")).getCode());
        Assertions.assertEquals(Code.FAILED_PRECONDITION.getNumber(), map(new BusinessException("m")).getCode());
        Assertions.assertEquals(Code.INTERNAL.getNumber(), map(new BaseException(CoffeeFaultType.GENERIC_EXCEPTION, "m")).getCode());
    }

    @Test
    @DisplayName("status carries message, LocalizedMessage and ErrorInfo(reason/domain from fault type)")
    void errorInfoAndLocalizedMessage() throws InvalidProtocolBufferException {
        Mockito.when(projectStage.isProductionStage()).thenReturn(true);
        Status s = map(new BusinessException(CoffeeFaultType.OPERATION_FAILED, "boom"));
        Assertions.assertEquals("boom", s.getMessage());
        Assertions.assertEquals(List.of(LocalizedMessage.class, ErrorInfo.class), detailTypes(s));
        Assertions.assertEquals("translated", s.getDetails(0).unpack(LocalizedMessage.class).getMessage());
        ErrorInfo info = s.getDetails(1).unpack(ErrorInfo.class);
        Assertions.assertEquals(CoffeeFaultType.OPERATION_FAILED.name(), info.getReason());
        Assertions.assertEquals(CoffeeFaultType.class.getName(), info.getDomain());
    }

    @Test
    @DisplayName("DebugInfo is added outside production stage with the explicit opt-in (coffee.grpc.error.debug-info=true)")
    void debugInfoOutsideProduction() throws InvalidProtocolBufferException {
        Mockito.when(projectStage.isProductionStage()).thenReturn(false);
        // DebugInfo is disabled by default, opt-in only outside production
        Mockito.when(errorConfig.isDebugInfoRequested()).thenReturn(true);
        Status s = map(new BusinessException(CoffeeFaultType.OPERATION_FAILED, "boom"));
        Assertions.assertEquals(List.of(LocalizedMessage.class, ErrorInfo.class, DebugInfo.class), detailTypes(s));
        DebugInfo debug = s.getDetails(2).unpack(DebugInfo.class);
        Assertions.assertFalse(debug.getStackEntriesList().isEmpty());
    }

    @Test
    @DisplayName("DebugInfo is not added in production stage")
    void noDebugInfoInProduction() {
        Mockito.when(projectStage.isProductionStage()).thenReturn(true);
        Status s = map(new BusinessException(CoffeeFaultType.OPERATION_FAILED, "boom"));
        Assertions.assertFalse(detailTypes(s).contains(DebugInfo.class));
    }

    @Test
    @DisplayName("production: an unmapped (INTERNAL branch) BaseException gets a generic description without message/class name")
    void productionUnmappedGetsGenericDescription() {
        Mockito.when(projectStage.isProductionStage()).thenReturn(true);
        Status s = map(new BaseException(CoffeeFaultType.GENERIC_EXCEPTION, "secret internal detail"));
        Assertions.assertEquals(Code.INTERNAL.getNumber(), s.getCode());
        Assertions.assertFalse(s.getMessage().contains("secret internal detail"));
    }

    @Test
    @DisplayName("production, TechnicalException with a secret: generic description, no secret and no exception class name in any detail")
    void productionTechnicalExceptionSanitized() {
        Mockito.when(projectStage.isProductionStage()).thenReturn(true);
        Mockito.when(errorConfig.isDebugInfoRequested()).thenReturn(true);
        String secret = "SECRET-jdbc-url-and-password";
        Status s = map(new TechnicalException(CoffeeFaultType.OPERATION_FAILED, secret));
        Assertions.assertEquals(Code.INTERNAL.getNumber(), s.getCode());
        Assertions.assertEquals(ExceptionHandler.GENERIC_INTERNAL_DESCRIPTION, s.getMessage());
        String all = s.toString();
        Assertions.assertFalse(all.contains(secret), all);
        Assertions.assertFalse(all.contains(TechnicalException.class.getName()), all);
    }

    @Test
    @DisplayName("production keeps the public business-error contract: BusinessException message and the messages of explicitly mapped types")
    void productionKeepsBusinessAndMappedMessages() {
        Mockito.when(projectStage.isProductionStage()).thenReturn(true);
        Assertions.assertEquals("business text", map(new BusinessException(CoffeeFaultType.OPERATION_FAILED, "business text")).getMessage());
        Assertions.assertEquals("nf", map(new BONotFoundException("nf")).getMessage());
        Assertions.assertEquals("ad", map(new AccessDeniedException("ad")).getMessage());
        Assertions.assertEquals("dc", map(new DtoConversionException("dc")).getMessage());
        Assertions.assertEquals("su", map(new ServiceUnavailableException("su")).getMessage());
    }

    @Test
    @DisplayName("null message does not throw: empty description")
    void nullMessage() {
        Mockito.when(projectStage.isProductionStage()).thenReturn(false);
        Assertions.assertEquals("", map(new BusinessException(CoffeeFaultType.OPERATION_FAILED, null)).getMessage());
    }
}
