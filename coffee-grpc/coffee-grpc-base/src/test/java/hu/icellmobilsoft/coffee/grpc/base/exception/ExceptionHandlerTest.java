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

import org.jboss.weld.environment.se.Weld;
import org.jboss.weld.junit5.EnableWeld;
import org.jboss.weld.junit5.WeldInitiator;
import org.jboss.weld.junit5.WeldSetup;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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
            BaseMapper.class, GeneralMapper.class, SubLevelMapper.class, TopLevelMapper.class, ThrowingMapper.class, NullMapper.class,
            LowPriorityMapper.class, HighPriorityMapper.class, NoPriorityMapper.class, EqualAMapper.class, EqualBMapper.class));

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

    static class SuperclassFallbackEx extends RuntimeException {
        private static final long serialVersionUID = 1L;

        SuperclassFallbackEx() {
            super("fallback message");
        }
    }

    static class SubclassOfFallbackEx extends SuperclassFallbackEx {
        private static final long serialVersionUID = 1L;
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
    public static class TopLevelMapper implements ExceptionMapper<SuperclassFallbackEx> {
        @Override
        public Status toStatus(Metadata h, SuperclassFallbackEx e) {
            return status(Code.NOT_FOUND, "top", "TOP_MAPPER");
        }
    }

    @ApplicationScoped
    public static class SubLevelMapper implements ExceptionMapper<UnmappedEx> {
        @Override
        public Status toStatus(Metadata h, UnmappedEx e) {
            return null;
        }
    }

    @ApplicationScoped
    @Priority(5)
    public static class LowPriorityMapper implements ExceptionMapper<PriorityOrderEx> {
        @Override
        public Status toStatus(Metadata h, PriorityOrderEx e) {
            return status(Code.ABORTED, "p5", "P5");
        }
    }

    @ApplicationScoped
    @Priority(2)
    public static class HighPriorityMapper implements ExceptionMapper<PriorityOrderEx> {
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

    // ---- tests ----

    @Test
    @DisplayName("exact-class level mapper (BaseException) wins over a @Priority(0) ExceptionMapper<Exception> of a higher hierarchy level")
    void hierarchyLevelBeforePriority() throws Exception {
        StatusResponse r = handler.handle(new Metadata(), new HierarchyBaseEx());
        Assertions.assertEquals(io.grpc.Status.Code.FAILED_PRECONDITION, r.getStatus().getCode());
        Assertions.assertEquals("BASE_MAPPER", proto(r).getDetails(0).unpack(ErrorInfo.class).getReason());
    }

    @Test
    @DisplayName("superclass mapper is used when no mapper exists for the exact class")
    void superclassFallback() {
        StatusResponse r = handler.handle(new Metadata(), new SubclassOfFallbackEx());
        Assertions.assertEquals(io.grpc.Status.Code.NOT_FOUND, r.getStatus().getCode());
    }

    @Test
    @DisplayName("within a level the lower @Priority value runs first")
    void lowerPriorityValueFirst() {
        StatusResponse r = handler.handle(new Metadata(), new PriorityOrderEx());
        Assertions.assertEquals(io.grpc.Status.Code.DATA_LOSS, r.getStatus().getCode());
    }

    @Test
    @DisplayName("mapper throwing -> INTERNAL via the 'Could not find' branch (handleByBean swallows the mapper exception)")
    void mapperThrowsGivesInternal() throws Exception {
        StatusResponse r = handler.handle(new Metadata(), new ThrowingEx());
        Assertions.assertEquals(io.grpc.Status.Code.INTERNAL, r.getStatus().getCode());
        ErrorInfo info = proto(r).getDetails(0).unpack(ErrorInfo.class);
        Assertions.assertTrue(info.getReason().startsWith("Could not find"), info.getReason());
        Assertions.assertEquals(ThrowingEx.class.getName(), info.getDomain());
    }

    @Test
    @DisplayName("no mapper at all -> INTERNAL with original message and original class as ErrorInfo domain")
    void unmappedGivesInternal() throws Exception {
        StatusResponse r = handler.handle(new Metadata(), new UnmappedEx());
        Assertions.assertEquals(io.grpc.Status.Code.INTERNAL, r.getStatus().getCode());
        Assertions.assertEquals(UnmappedEx.class.getName(), proto(r).getDetails(0).unpack(ErrorInfo.class).getDomain());
    }

    @Test
    @DisplayName("GrpcRuntimeExceptionWrapper(BaseException) is unwrapped and mapped by the BaseException mapper")
    void grpcRuntimeExceptionWrapperUnwrapped() {
        StatusResponse r = handler.handle(new Metadata(), new GrpcRuntimeExceptionWrapper(new WrappedBaseEx()));
        Assertions.assertEquals(io.grpc.Status.Code.FAILED_PRECONDITION, r.getStatus().getCode());
    }

    @Test
    @DisplayName("StatusRuntimeException passes through with its status and trailers")
    void statusRuntimeExceptionPassThrough() {
        Metadata trailers = new Metadata();
        Metadata.Key<String> key = Metadata.Key.of("x-test", Metadata.ASCII_STRING_MARSHALLER);
        trailers.put(key, "v");
        StatusRuntimeException sre = new StatusRuntimeException(io.grpc.Status.NOT_FOUND.withDescription("down"), trailers);
        StatusResponse r = handler.handle(new Metadata(), sre);
        Assertions.assertEquals(io.grpc.Status.Code.NOT_FOUND, r.getStatus().getCode());
        Assertions.assertEquals("v", r.getMetadata().get(key));
    }
}
