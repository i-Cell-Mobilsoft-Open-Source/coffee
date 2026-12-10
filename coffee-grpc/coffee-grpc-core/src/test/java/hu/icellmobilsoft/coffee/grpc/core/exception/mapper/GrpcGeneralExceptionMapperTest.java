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

import java.util.stream.Stream;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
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

import com.google.rpc.Code;
import com.google.rpc.DebugInfo;
import com.google.rpc.LocalizedMessage;
import com.google.rpc.Status;

import hu.icellmobilsoft.coffee.grpc.base.exception.ExceptionHandler;
import hu.icellmobilsoft.coffee.grpc.core.config.GrpcErrorConfig;
import hu.icellmobilsoft.coffee.rest.projectstage.ProjectStage;
import hu.icellmobilsoft.coffee.se.logging.Logger;
import io.grpc.Metadata;

/**
 * {@link GrpcGeneralExceptionMapper}: production INTERNAL sanitization, behaviour of the explicitly mapped types, null message, DebugInfo
 * policy.
 *
 * @since 4.0.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GrpcGeneralExceptionMapperTest {

    static final String SECRET = "SECRET-connection-string";

    @Mock
    private IGrpcExceptionTranslator translator;

    @Mock
    private ProjectStage projectStage;

    @Mock
    private GrpcErrorConfig errorConfig;

    @Mock
    private Logger log;

    @InjectMocks
    private GrpcGeneralExceptionMapper mapper;

    @BeforeEach
    void stub() {
        Mockito.when(translator.toLocalizedMessage(ArgumentMatchers.any(), ArgumentMatchers.<Enum<?>> any()))
                .thenReturn(LocalizedMessage.newBuilder().setLocale("en").setMessage("translated"));
    }

    @Test
    @DisplayName("production: unknown exception -> INTERNAL with generic description, no secret, no class name, no DebugInfo even with opt-in")
    void productionUnknownSanitized() {
        Mockito.when(projectStage.isProductionStage()).thenReturn(true);
        Mockito.when(errorConfig.isDebugInfoRequested()).thenReturn(true);
        Status s = mapper.toStatus(new Metadata(), new IllegalStateException(SECRET));
        Assertions.assertEquals(Code.INTERNAL.getNumber(), s.getCode());
        Assertions.assertEquals(ExceptionHandler.GENERIC_INTERNAL_DESCRIPTION, s.getMessage());
        String all = s.toString();
        Assertions.assertFalse(all.contains(SECRET), all);
        Assertions.assertFalse(all.contains(IllegalStateException.class.getName()), all);
        Assertions.assertFalse(s.getDetailsList().stream().anyMatch(a -> a.is(DebugInfo.class)));
    }

    static Stream<Arguments> codeAndDescriptionTable() {
        // exception, production stage, expected code, expected description, text that must not appear anywhere in the status (null: none)
        return Stream.of(
                Arguments.of(new IllegalArgumentException(SECRET), true, Code.INVALID_ARGUMENT,
                        GrpcGeneralExceptionMapper.GENERIC_INVALID_ARGUMENT_DESCRIPTION, SECRET),
                Arguments.of(new RuntimeException(SECRET, new IllegalArgumentException(SECRET)), true, Code.INVALID_ARGUMENT,
                        GrpcGeneralExceptionMapper.GENERIC_INVALID_ARGUMENT_DESCRIPTION, SECRET),
                Arguments.of(new IllegalArgumentException("bad input"), false, Code.INVALID_ARGUMENT, "bad input", null),
                // null message: no NullPointerException, empty description outside production
                Arguments.of(new IllegalStateException(), false, Code.INTERNAL, "", null));
    }

    @ParameterizedTest
    @MethodSource("codeAndDescriptionTable")
    @DisplayName("IllegalArgumentException (or one as cause) -> INVALID_ARGUMENT, sanitized in production; null message gives an empty description")
    void codeAndDescription(Exception exception, boolean production, Code expectedCode, String expectedDescription, String forbiddenText) {
        Mockito.when(projectStage.isProductionStage()).thenReturn(production);
        Status s = mapper.toStatus(new Metadata(), exception);
        Assertions.assertEquals(expectedCode.getNumber(), s.getCode());
        Assertions.assertEquals(expectedDescription, s.getMessage());
        if (forbiddenText != null) {
            Assertions.assertFalse(s.toString().contains(forbiddenText), s.toString());
        }
    }

    @Test
    @DisplayName("outside production with opt-in: DebugInfo present; without opt-in: absent")
    void debugInfoPolicy() {
        Mockito.when(projectStage.isProductionStage()).thenReturn(false);
        Mockito.when(errorConfig.isDebugInfoRequested()).thenReturn(true);
        Assertions.assertTrue(mapper.toStatus(new Metadata(), new IllegalStateException("x")).getDetailsList().stream().anyMatch(a -> a.is(DebugInfo.class)));
        Mockito.when(errorConfig.isDebugInfoRequested()).thenReturn(false);
        Assertions.assertFalse(mapper.toStatus(new Metadata(), new IllegalStateException("x")).getDetailsList().stream().anyMatch(a -> a.is(DebugInfo.class)));
    }
}
