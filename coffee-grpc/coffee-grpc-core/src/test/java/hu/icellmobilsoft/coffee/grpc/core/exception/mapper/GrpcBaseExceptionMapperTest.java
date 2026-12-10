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
import java.util.stream.Stream;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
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

    static Stream<Arguments> codeAndMessageTable() {
        // exception, production stage, expected gRPC code (null: not asserted), expected description (null: not asserted)
        return Stream.of(
                Arguments.of(new AccessDeniedException("m"), true, Code.UNAUTHENTICATED, null),
                Arguments.of(new BONotFoundException("m"), true, Code.NOT_FOUND, null),
                Arguments.of(new DtoConversionException("m"), true, Code.INVALID_ARGUMENT, null),
                Arguments.of(new ServiceUnavailableException("m"), true, Code.UNAVAILABLE, null),
                Arguments.of(new BusinessException("m"), true, Code.FAILED_PRECONDITION, null),
                Arguments.of(new BaseException(CoffeeFaultType.GENERIC_EXCEPTION, "m"), true, Code.INTERNAL, null),
                // production keeps the public business-error contract: the messages of explicitly mapped types
                Arguments.of(new BusinessException(CoffeeFaultType.OPERATION_FAILED, "business text"), true, null, "business text"),
                Arguments.of(new BONotFoundException("nf"), true, null, "nf"),
                Arguments.of(new AccessDeniedException("ad"), true, null, "ad"),
                Arguments.of(new DtoConversionException("dc"), true, null, "dc"),
                Arguments.of(new ServiceUnavailableException("su"), true, null, "su"),
                // null message does not throw: empty description
                Arguments.of(new BusinessException(CoffeeFaultType.OPERATION_FAILED, null), false, null, ""));
    }

    @ParameterizedTest
    @MethodSource("codeAndMessageTable")
    @DisplayName("exception type -> gRPC code table; production keeps mapped messages; null message gives an empty description")
    void codeAndMessage(BaseException exception, boolean production, Code expectedCode, String expectedMessage) {
        Mockito.when(projectStage.isProductionStage()).thenReturn(production);
        Status s = map(exception);
        if (expectedCode != null) {
            Assertions.assertEquals(expectedCode.getNumber(), s.getCode());
        }
        if (expectedMessage != null) {
            Assertions.assertEquals(expectedMessage, s.getMessage());
        }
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

    static Stream<BaseException> unmappedProductionExceptions() {
        String secret = "SECRET-jdbc-url-and-password";
        return Stream.of(new TechnicalException(CoffeeFaultType.OPERATION_FAILED, secret), new BaseException(CoffeeFaultType.GENERIC_EXCEPTION, secret));
    }

    @ParameterizedTest
    @MethodSource("unmappedProductionExceptions")
    @DisplayName("production, unmapped (INTERNAL branch) exception with a secret: generic description, no secret and no exception class name in any detail")
    void productionUnmappedExceptionSanitized(BaseException exception) {
        Mockito.when(projectStage.isProductionStage()).thenReturn(true);
        Mockito.when(errorConfig.isDebugInfoRequested()).thenReturn(true);
        Status s = map(exception);
        Assertions.assertEquals(Code.INTERNAL.getNumber(), s.getCode());
        Assertions.assertEquals(ExceptionHandler.GENERIC_INTERNAL_DESCRIPTION, s.getMessage());
        String all = s.toString();
        Assertions.assertFalse(all.contains("SECRET-jdbc-url-and-password"), all);
        Assertions.assertFalse(all.contains(exception.getClass().getName()), all);
        Assertions.assertFalse(detailTypes(s).contains(DebugInfo.class), all);
    }
}
