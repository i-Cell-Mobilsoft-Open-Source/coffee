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
package hu.icellmobilsoft.coffee.grpc.base.exception;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.stream.Stream;

import org.jboss.weld.environment.se.Weld;
import org.jboss.weld.junit5.EnableWeld;
import org.jboss.weld.junit5.WeldInitiator;
import org.jboss.weld.junit5.WeldSetup;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.google.rpc.Code;
import com.google.rpc.ErrorInfo;
import com.google.rpc.Status;

import hu.icellmobilsoft.coffee.rest.projectstage.ProjectStage;
import hu.icellmobilsoft.coffee.se.api.exception.BaseException;
import hu.icellmobilsoft.coffee.se.api.exception.wrapper.IBaseExceptionWrapper;
import io.grpc.Metadata;
import io.grpc.StatusRuntimeException;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Qualifier;

/**
 * {@link ExceptionHandler} cases: SRE pass-through, wrapper(SRE), {@code IBaseExceptionWrapper} unwrapping, equal priority, null message. The
 * handler is a CDI bean; each case uses its own exception class (a mapper only answers for its class, otherwise returns {@code null} so the handler falls through).
 * <p>
 * The project stage is {@code Development} here, so the non-production fallback detail (message, {@link ErrorInfo} with the exception class) is
 * asserted; the production sanitization is covered by {@link ExceptionHandlerProductionTest}. The base test declares its own
 * {@code ExceptionMapper<BaseException>} and {@code IBaseExceptionWrapper}; it does not depend on coffee-grpc-core.
 *
 * @since 4.0.0
 */
@EnableWeld
class ExceptionHandlerTest {

    @WeldSetup
    WeldInitiator weld = WeldInitiator.of(new Weld().disableDiscovery().addBeanClasses(ExceptionHandler.class, DevelopmentStageProducer.class,
            BaseMapper.class, GeneralMapper.class, SubLevelMapper.class, ThrowingMapper.class, NullMapper.class,
            PrioFiveAMapper.class, PrioTwoZMapper.class, NoPriorityMapper.class, EqualAMapper.class, EqualBMapper.class,
            QualifiedMapper.class, PrioritizedMapperProducer.class, ManagedProducedExMapper.class));

    @Inject
    ExceptionHandler handler;

    /** Fault type enum of the test (the base module does not depend on coffee-dto). */
    enum TestFaultType {
        GENERIC_EXCEPTION
    }

    @ApplicationScoped
    public static class DevelopmentStageProducer {
        @Produces
        @Dependent
        ProjectStage projectStage() {
            return new ProjectStage("Development");
        }
    }

    private static Status proto(StatusResponse r) throws Exception {
        return io.grpc.protobuf.StatusProto.fromStatusAndTrailers(r.getStatus(), r.getMetadata());
    }

    private static Status status(Code code, String msg, String reason) {
        Status s = Status.newBuilder()
                .setCode(code.getNumber())
                .setMessage(msg)
                .addDetails(com.google.protobuf.Any.pack(ErrorInfo.newBuilder().setReason(reason).build()))
                .build();
        return s;
    }

    // ---- exception classes: one per case (static handler cache) ----

    static class HierarchyBaseEx extends BaseException {
        private static final long serialVersionUID = 1L;

        HierarchyBaseEx() {
            super(TestFaultType.GENERIC_EXCEPTION, "hierarchy");
        }
    }

    static class NullMessageEx extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    static class PriorityOrderEx extends RuntimeException {
        private static final long serialVersionUID = 1L;

        PriorityOrderEx() {
            super("PriorityOrderEx message");
        }
    }

    static class NoPriorityEx extends RuntimeException {
        private static final long serialVersionUID = 1L;

        NoPriorityEx() {
            super("NoPriorityEx message");
        }
    }

    static class EqualPriorityEx extends RuntimeException {
        private static final long serialVersionUID = 1L;

        EqualPriorityEx() {
            super("EqualPriorityEx message");
        }
    }

    static class ThrowingEx extends RuntimeException {
        private static final long serialVersionUID = 1L;

        ThrowingEx() {
            super("ThrowingEx message");
        }
    }

    static class NullEx extends RuntimeException {
        private static final long serialVersionUID = 1L;

        NullEx() {
            super("NullEx message");
        }
    }

    static class UnmappedEx extends RuntimeException {
        private static final long serialVersionUID = 1L;

        UnmappedEx() {
            super("unmapped msg");
        }
    }

    static class WrappedBaseEx extends BaseException {
        private static final long serialVersionUID = 1L;

        WrappedBaseEx() {
            super(TestFaultType.GENERIC_EXCEPTION, "wrapped");
        }
    }

    static class WrapperViaInterfaceEx extends RuntimeException implements IBaseExceptionWrapper<WrappedBaseEx> {
        private static final long serialVersionUID = 1L;

        WrapperViaInterfaceEx() {
            super("wrapper message");
        }

        private final transient WrappedBaseEx inner = new WrappedBaseEx();

        @Override
        public WrappedBaseEx getWrappedBaseException() {
            return inner;
        }
    }

    static class ThrowingWrapperEx extends RuntimeException implements IBaseExceptionWrapper<WrappedBaseEx> {
        private static final long serialVersionUID = 1L;

        @Override
        public WrappedBaseEx getWrappedBaseException() {
            throw new IllegalStateException("cannot unwrap");
        }
    }

    // ---- mappers (only answer for their own exception class, null otherwise => fall through) ----

    @ApplicationScoped
    @Priority(1)
    public static class BaseMapper implements ExceptionMapper<BaseException> {
        @Override
        public Status toStatus(Metadata h, BaseException e) {
            if (e instanceof HierarchyBaseEx || e instanceof WrappedBaseEx) {
                return status(Code.FAILED_PRECONDITION, "base", "BASE_MAPPER");
            }
            return null;
        }
    }

    @ApplicationScoped
    @Priority(0)
    public static class GeneralMapper implements ExceptionMapper<Exception> {
        @Override
        public Status toStatus(Metadata h, Exception e) {
            if (e instanceof HierarchyBaseEx) {
                return status(Code.INTERNAL, "general", "GENERAL_MAPPER");
            }
            return null;
        }
    }

    @ApplicationScoped
    public static class SubLevelMapper implements ExceptionMapper<UnmappedEx> {
        @Override
        public Status toStatus(Metadata h, UnmappedEx e) {
            return null;
        }
    }

    /** Priority value 5, but first by class name: only the {@code @Priority} order gives the expected winner. */
    @ApplicationScoped
    @Priority(5)
    public static class PrioFiveAMapper implements ExceptionMapper<PriorityOrderEx> {
        @Override
        public Status toStatus(Metadata h, PriorityOrderEx e) {
            return status(Code.ABORTED, "p5", "P5");
        }
    }

    /** Priority value 2, but last by class name. */
    @ApplicationScoped
    @Priority(2)
    public static class PrioTwoZMapper implements ExceptionMapper<PriorityOrderEx> {
        @Override
        public Status toStatus(Metadata h, PriorityOrderEx e) {
            return status(Code.DATA_LOSS, "p2", "P2");
        }
    }

    @ApplicationScoped
    public static class NoPriorityMapper implements ExceptionMapper<NoPriorityEx> {
        @Override
        public Status toStatus(Metadata h, NoPriorityEx e) {
            return status(Code.UNIMPLEMENTED, "none", "NONE");
        }
    }

    @ApplicationScoped
    @Priority(3)
    public static class EqualAMapper implements ExceptionMapper<EqualPriorityEx> {
        @Override
        public Status toStatus(Metadata h, EqualPriorityEx e) {
            return status(Code.ABORTED, "a", "A");
        }
    }

    @ApplicationScoped
    @Priority(3)
    public static class EqualBMapper implements ExceptionMapper<EqualPriorityEx> {
        @Override
        public Status toStatus(Metadata h, EqualPriorityEx e) {
            return status(Code.DATA_LOSS, "b", "B");
        }
    }

    @ApplicationScoped
    public static class ThrowingMapper implements ExceptionMapper<ThrowingEx> {
        @Override
        public Status toStatus(Metadata h, ThrowingEx e) {
            throw new IllegalStateException("mapper failure");
        }
    }

    @ApplicationScoped
    public static class NullMapper implements ExceptionMapper<NullEx> {
        @Override
        public Status toStatus(Metadata h, NullEx e) {
            return null;
        }
    }

    static class QualifiedOnlyEx extends RuntimeException {
        private static final long serialVersionUID = 1L;

        QualifiedOnlyEx() {
            super("QualifiedOnlyEx message");
        }
    }

    static class ProducedEx extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    /** A qualifier other than {@code @Default}. */
    @Qualifier
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ ElementType.TYPE, ElementType.METHOD, ElementType.FIELD, ElementType.PARAMETER })
    public @interface OtherQualifier {
    }

    @ApplicationScoped
    @OtherQualifier
    public static class QualifiedMapper implements ExceptionMapper<QualifiedOnlyEx> {
        @Override
        public Status toStatus(Metadata h, QualifiedOnlyEx e) {
            return status(Code.ABORTED, "qualified", "QUALIFIED");
        }
    }

    /** Producer of a mapper; the {@link Priority} of the declaring class must not be taken as the priority of the produced mapper. */
    @ApplicationScoped
    @Priority(1)
    public static class PrioritizedMapperProducer {
        @Produces
        @Dependent
        ExceptionMapper<ProducedEx> producedMapper() {
            return (h, e) -> status(Code.DATA_LOSS, "produced", "PRODUCED");
        }
    }

    @ApplicationScoped
    @Priority(5)
    public static class ManagedProducedExMapper implements ExceptionMapper<ProducedEx> {
        @Override
        public Status toStatus(Metadata h, ProducedEx e) {
            return status(Code.ABORTED, "managed", "MANAGED");
        }
    }

    // ---- tests ----

    @Test
    @DisplayName("exact-class level mapper (BaseException) wins over a @Priority(0) ExceptionMapper<Exception> of a higher hierarchy level")
    void hierarchyLevelBeforePriority() throws Exception {
        StatusResponse r = handler.handle(new Metadata(), new HierarchyBaseEx());
        Assertions.assertEquals(io.grpc.Status.Code.FAILED_PRECONDITION, r.getStatus().getCode());
        Assertions.assertEquals("BASE_MAPPER", proto(r).getDetails(0).unpack(ErrorInfo.class).getReason());
    }

    @Test
    @DisplayName("within a level the lower @Priority value runs first (the class name order says the opposite)")
    void lowerPriorityValueFirst() {
        StatusResponse r = handler.handle(new Metadata(), new PriorityOrderEx());
        Assertions.assertEquals(io.grpc.Status.Code.DATA_LOSS, r.getStatus().getCode());
        Assertions.assertEquals("p2", r.getStatus().getDescription());
    }

    @Test
    @DisplayName("equal @Priority: the class name decides")
    void equalPriorityByClassName() {
        StatusResponse r = handler.handle(new Metadata(), new EqualPriorityEx());
        Assertions.assertEquals(io.grpc.Status.Code.ABORTED, r.getStatus().getCode());
        Assertions.assertEquals("a", r.getStatus().getDescription());
    }

    static Stream<Arguments> devInternalCases() {
        return Stream.of(
                Arguments.of("no mapper", new UnmappedEx(), "unmapped msg", UnmappedEx.class.getName(), "Could not find"),
                Arguments.of("mapper throws (swallowed)", new ThrowingEx(), "ThrowingEx message", ThrowingEx.class.getName(), "Could not find"),
                Arguments.of("mapper returns null", new NullEx(), "NullEx message", NullEx.class.getName(), "Could not find"),
                Arguments.of("non-default qualifier only", new QualifiedOnlyEx(), "QualifiedOnlyEx message", QualifiedOnlyEx.class.getName(),
                        "Could not find"),
                Arguments.of("null message", new NullMessageEx(), ExceptionHandler.GENERIC_INTERNAL_DESCRIPTION, NullMessageEx.class.getName(),
                        "Could not find"),
                Arguments.of("null throwable", null, ExceptionHandler.GENERIC_INTERNAL_DESCRIPTION, "", "Exception to handle is null"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("devInternalCases")
    @DisplayName("outside production an unhandled exception -> INTERNAL with the original message, the exception class as ErrorInfo domain and the reason")
    void devInternalFallback(String name, Throwable t, String description, String domain, String reasonPrefix) throws Exception {
        StatusResponse r = handler.handle(new Metadata(), t);
        Assertions.assertEquals(io.grpc.Status.Code.INTERNAL, r.getStatus().getCode());
        Assertions.assertEquals(description, r.getStatus().getDescription());
        ErrorInfo info = proto(r).getDetails(0).unpack(ErrorInfo.class);
        Assertions.assertEquals(domain, info.getDomain());
        Assertions.assertTrue(info.getReason().startsWith(reasonPrefix), info.getReason());
    }

    static Stream<Throwable> wrappers() {
        return Stream.of(new GrpcRuntimeExceptionWrapper(new WrappedBaseEx()), new WrapperViaInterfaceEx());
    }

    @ParameterizedTest
    @MethodSource("wrappers")
    @DisplayName("a wrapper is unwrapped, the wrapped BaseException is mapped by the BaseException mapper")
    void wrapperUnwrappedThenMapped(Throwable wrapper) throws Exception {
        StatusResponse r = handler.handle(new Metadata(), wrapper);
        Assertions.assertEquals(io.grpc.Status.Code.FAILED_PRECONDITION, r.getStatus().getCode());
        Assertions.assertEquals("BASE_MAPPER", proto(r).getDetails(0).unpack(ErrorInfo.class).getReason());
    }

    @Test
    @DisplayName("IBaseExceptionWrapper whose getWrappedBaseException() throws: the wrapper itself is handled (INTERNAL, its class as domain)")
    void throwingWrapperHandledItself() throws Exception {
        StatusResponse r = handler.handle(new Metadata(), new ThrowingWrapperEx());
        Assertions.assertEquals(io.grpc.Status.Code.INTERNAL, r.getStatus().getCode());
        Assertions.assertEquals(ThrowingWrapperEx.class.getName(), proto(r).getDetails(0).unpack(ErrorInfo.class).getDomain());
    }

    @Test
    @DisplayName("wrapper chain one level deeper than MAX_UNWRAP_DEPTH: the remaining wrapper is unmapped, INTERNAL with the wrapper class as domain")
    void chainBeyondUnwrapDepthIsInternal() throws Exception {
        Throwable chain = new StatusRuntimeException(io.grpc.Status.NOT_FOUND);
        for (int i = 0; i <= ExceptionHandler.MAX_UNWRAP_DEPTH; i++) {
            chain = new GrpcRuntimeExceptionWrapper(chain);
        }
        StatusResponse r = handler.handle(new Metadata(), chain);
        Assertions.assertEquals(io.grpc.Status.Code.INTERNAL, r.getStatus().getCode());
        Assertions.assertEquals(GrpcRuntimeExceptionWrapper.class.getName(), proto(r).getDetails(0).unpack(ErrorInfo.class).getDomain());
    }

    @Test
    @DisplayName("outside production a StatusRuntimeException passes through with its status, description and trailers")
    void statusRuntimeExceptionPassThrough() {
        Metadata trailers = new Metadata();
        Metadata.Key<String> key = Metadata.Key.of("x-test", Metadata.ASCII_STRING_MARSHALLER);
        trailers.put(key, "v");
        StatusRuntimeException sre = new StatusRuntimeException(io.grpc.Status.NOT_FOUND.withDescription("down"), trailers);
        StatusResponse r = handler.handle(new Metadata(), sre);
        Assertions.assertEquals(io.grpc.Status.Code.NOT_FOUND, r.getStatus().getCode());
        Assertions.assertEquals("down", r.getStatus().getDescription());
        Assertions.assertEquals("v", r.getMetadata().get(key));
    }

    @Test
    @DisplayName("a producer method mapper has no priority (the declaring class @Priority is not read): the @Priority(5) managed mapper runs first")
    void producerMapperPriorityNotFromDeclaringClass() {
        StatusResponse r = handler.handle(new Metadata(), new ProducedEx());
        Assertions.assertEquals(io.grpc.Status.Code.ABORTED, r.getStatus().getCode());
        Assertions.assertEquals("managed", r.getStatus().getDescription());
    }
}
