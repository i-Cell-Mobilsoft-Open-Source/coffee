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

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.stream.Collectors;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.enterprise.inject.spi.DeploymentException;

import org.jboss.jandex.AnnotationInstance;
import org.jboss.jandex.AnnotationTransformation;
import org.jboss.jandex.AnnotationTarget;
import org.jboss.jandex.ClassInfo;
import org.jboss.jandex.CompositeIndex;
import org.jboss.jandex.DotName;
import org.jboss.jandex.IndexView;
import org.jboss.logging.Logger;

import hu.icellmobilsoft.coffee.grpc.api.interceptor.GrpcGlobalInterceptor;
import hu.icellmobilsoft.coffee.rest.log.annotation.LogSpecifier;
import hu.icellmobilsoft.coffee.rest.log.annotation.LogSpecifiers;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.log.QuarkusServiceMethodLogPolicy;
import io.quarkus.arc.deployment.AnnotationsTransformerBuildItem;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.builditem.GeneratedResourceBuildItem;
import io.quarkus.deployment.builditem.nativeimage.NativeImageResourceBuildItem;
import io.quarkus.deployment.builditem.nativeimage.ReflectiveClassBuildItem;
import io.quarkus.deployment.builditem.nativeimage.RuntimeInitializedClassBuildItem;
import io.quarkus.grpc.deployment.DelegatingGrpcBeanBuildItem;
import io.quarkus.deployment.builditem.CombinedIndexBuildItem;
import hu.icellmobilsoft.coffee.grpc.base.exception.ExceptionMapper;
import hu.icellmobilsoft.coffee.grpc.core.context.GrpcContextPropagator;
import hu.icellmobilsoft.coffee.grpc.core.exception.mapper.IGrpcExceptionTranslator;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.exception.CoffeeExceptionHandlerProvider;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.exception.QuarkusAuthenticationCompletionExceptionMapper;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.exception.QuarkusAuthenticationRedirectExceptionMapper;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.exception.QuarkusSecurityExceptionMapper;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.interceptor.QuarkusCoffeeClientRequestLogInterceptor;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.interceptor.QuarkusCoffeeClientResponseLogInterceptor;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.interceptor.QuarkusCoffeeContextClientInterceptor;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.interceptor.QuarkusCoffeeContextServerInterceptor;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.interceptor.QuarkusCoffeeErrorServerInterceptor;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.interceptor.QuarkusCoffeeServerRequestLogInterceptor;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.interceptor.QuarkusCoffeeServerResponseLogInterceptor;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.interceptor.QuarkusInboundDeadlineServerInterceptor;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.log.QuarkusServiceMethodLogPolicy;
import hu.icellmobilsoft.coffee.quarkus.extension.grpc.server.GrpcServerModeRecorder;
import io.grpc.ClientInterceptor;
import io.grpc.ServerInterceptor;
import io.quarkus.arc.deployment.AdditionalBeanBuildItem;
import io.quarkus.arc.deployment.BeanArchiveIndexBuildItem;
import io.quarkus.arc.deployment.QualifierRegistrarBuildItem;
import io.quarkus.arc.deployment.RecorderBeanInitializedBuildItem;
import io.quarkus.arc.deployment.UnremovableBeanBuildItem;
import io.quarkus.arc.processor.DotNames;
import io.quarkus.arc.processor.QualifierRegistrar;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.annotations.ExecutionTime;
import io.quarkus.deployment.annotations.Record;
import io.quarkus.deployment.builditem.AdditionalIndexedClassesBuildItem;
import io.quarkus.deployment.builditem.FeatureBuildItem;
import io.quarkus.deployment.builditem.IndexDependencyBuildItem;
import io.quarkus.deployment.builditem.LaunchModeBuildItem;
import io.quarkus.deployment.builditem.RunTimeConfigurationDefaultBuildItem;
import io.quarkus.grpc.deployment.AdditionalGlobalInterceptorBuildItem;
import io.quarkus.grpc.deployment.BindableServiceBuildItem;
import io.quarkus.grpc.deployment.GrpcBuildTimeConfig;
import io.quarkus.runtime.LaunchMode;

/**
 * Build steps of the Coffee gRPC Quarkus extension.
 *
 * @author Coffee
 * @since 4.0.0
 */
public class CoffeeGrpcProcessor {

    private static final Logger LOG = Logger.getLogger(CoffeeGrpcProcessor.class);

    private static final String FEATURE = "coffee-grpc";

    static final DotName GRPC_GLOBAL_INTERCEPTOR = DotName.createSimple(GrpcGlobalInterceptor.class);

    private static final DotName SERVER_INTERCEPTOR = DotName.createSimple(ServerInterceptor.class);

    private static final DotName CLIENT_INTERCEPTOR = DotName.createSimple(ClientInterceptor.class);

    private static final DotName QUARKUS_GLOBAL_INTERCEPTOR = DotName.createSimple("io.quarkus.grpc.GlobalInterceptor");

    private static final DotName GRPC_SERVICE = DotName.createSimple("io.quarkus.grpc.GrpcService");
    private static final DotName LOG_SPECIFIER = DotName.createSimple(LogSpecifier.class);
    private static final DotName LOG_SPECIFIERS = DotName.createSimple(LogSpecifiers.class);
    private static final String USE_SEPARATE_SERVER = "quarkus.grpc.server.use-separate-server";

    /**
     * No-arg constructor
     */
    public CoffeeGrpcProcessor() {
        // No-arg constructor for java 21
    }

    @BuildStep
    FeatureBuildItem feature() {
        return new FeatureBuildItem(FEATURE);
    }

    @BuildStep
    AdditionalBeanBuildItem beans() {
        return AdditionalBeanBuildItem.builder()
                .addBeanClasses(QuarkusInboundDeadlineServerInterceptor.class, QuarkusCoffeeContextServerInterceptor.class,
                        QuarkusCoffeeServerRequestLogInterceptor.class,
                        QuarkusCoffeeServerResponseLogInterceptor.class, QuarkusCoffeeErrorServerInterceptor.class,
                        QuarkusCoffeeContextClientInterceptor.class, QuarkusCoffeeClientRequestLogInterceptor.class,
                        QuarkusCoffeeClientResponseLogInterceptor.class, QuarkusServiceMethodLogPolicy.class, CoffeeExceptionHandlerProvider.class,
                        QuarkusSecurityExceptionMapper.class, QuarkusAuthenticationCompletionExceptionMapper.class,
                        QuarkusAuthenticationRedirectExceptionMapper.class)
                .setUnremovable()
                .build();
    }

    /**
     * The mapper, propagator and translator beans are only looked up dynamically ({@code Instance}), so ArC would remove them as unused.
     */
    @BuildStep
    UnremovableBeanBuildItem unremovableSpiBeans() {
        return UnremovableBeanBuildItem.beanTypes(ExceptionMapper.class, GrpcContextPropagator.class, IGrpcExceptionTranslator.class);
    }

    /**
     * The {@code google.rpc} types ({@code ErrorInfo}, {@code DebugInfo}, {@code LocalizedMessage}) of the error details.
     */
    @BuildStep
    IndexDependencyBuildItem indexCommonProtos() {
        return new IndexDependencyBuildItem("com.google.api.grpc", "proto-google-common-protos");
    }

    /**
     * The {@code coffee-grpc-api} jar is not a bean archive: without this the qualifier is not indexed.
     */
    @BuildStep
    AdditionalIndexedClassesBuildItem indexQualifier() {
        return new AdditionalIndexedClassesBuildItem(GrpcGlobalInterceptor.class.getName());
    }

    /**
     * Indexing alone does not make ArC treat {@link GrpcGlobalInterceptor} as a qualifier: without the registration the annotated beans silently
     * become {@code @Default} beans and a qualified lookup fails.
     */
    @BuildStep
    QualifierRegistrarBuildItem registerQualifier() {
        return new QualifierRegistrarBuildItem(new QualifierRegistrar() {
            @Override
            public Map<DotName, Set<String>> getAdditionalQualifiers() {
                return Map.of(GRPC_GLOBAL_INTERCEPTOR, Set.of());
            }
        });
    }

    /**
     * Quarkus collects its global server interceptors from the {@code @GlobalInterceptor} annotation, not from CDI qualifiers: every concrete
     * {@link ServerInterceptor} class annotated with {@link GrpcGlobalInterceptor} is registered explicitly. A class that also carries
     * {@code @GlobalInterceptor} is still registered once by Quarkus. The type hierarchy is resolved over the bean archive and the combined index,
     * so a {@link ServerInterceptor} inherited from an indexed library superclass is found.
     * <p>
     * There is no equivalent build item for client interceptors: an application client interceptor needs {@code @GlobalInterceptor}, which
     * Quarkus registers itself. A concrete {@code @GrpcGlobalInterceptor} client interceptor without {@code @GlobalInterceptor} would never run:
     * it is reported with a warning. A concrete {@code @GrpcGlobalInterceptor} class that is neither a {@link ServerInterceptor} nor a
     * {@code ClientInterceptor} in the indexed hierarchy (for example a server interceptor whose {@link ServerInterceptor} type comes from a
     * superclass that is not indexed) would never run either, so the build fails instead of silently skipping it.
     * <p>
     * Quarkus registers global interceptors by bean class only, so a {@code @GrpcGlobalInterceptor} producer method or field would never run: the
     * build fails instead of silently skipping it.
     */
    @BuildStep
    void registerGlobalServerInterceptors(BeanArchiveIndexBuildItem beanArchiveIndex, CombinedIndexBuildItem combinedIndex,
            BuildProducer<AdditionalGlobalInterceptorBuildItem> producer) {
        IndexView index = beanArchiveIndex.getIndex();
        IndexView hierarchy = CompositeIndex.create(index, combinedIndex.getIndex());
        List<String> producers = new ArrayList<>();
        List<String> unregistered = new ArrayList<>();
        List<String> clientInterceptors = new ArrayList<>();
        for (AnnotationInstance annotation : index.getAnnotations(GRPC_GLOBAL_INTERCEPTOR)) {
            AnnotationTarget target = annotation.target();
            switch (target.kind()) {
            case CLASS -> {
                ClassInfo classInfo = target.asClass();
                if (Modifier.isAbstract(classInfo.flags()) || classInfo.isInterface()) {
                    continue;
                }
                if (isServerInterceptor(hierarchy, classInfo)) {
                    producer.produce(new AdditionalGlobalInterceptorBuildItem(classInfo.name().toString()));
                } else if (!classInfo.hasDeclaredAnnotation(QUARKUS_GLOBAL_INTERCEPTOR)) {
                    if (isClientInterceptor(hierarchy, classInfo)) {
                        clientInterceptors.add(classInfo.name().toString());
                    } else {
                        unregistered.add(classInfo.name().toString());
                    }
                }
            }
            case METHOD -> {
                if (target.asMethod().hasDeclaredAnnotation(DotNames.PRODUCES)) {
                    producers.add(target.asMethod().declaringClass().name() + "#" + target.asMethod().name());
                }
            }
            case FIELD -> {
                if (target.asField().hasDeclaredAnnotation(DotNames.PRODUCES)) {
                    producers.add(target.asField().declaringClass().name() + "#" + target.asField().name());
                }
            }
            default -> {
                // injection points (@Inject @GrpcGlobalInterceptor Instance<...>) are allowed
            }
            }
        }
        if (!producers.isEmpty()) {
            throw new DeploymentException(
                    "@GrpcGlobalInterceptor producers are not supported on Quarkus, annotate the interceptor bean class instead: " + producers);
        }
        if (!unregistered.isEmpty()) {
            throw new DeploymentException("@GrpcGlobalInterceptor registers only io.grpc.ServerInterceptor bean classes on Quarkus, these classes"
                    + " would never run: " + unregistered + ". For a server interceptor that inherits io.grpc.ServerInterceptor from a library"
                    + " superclass, index that library.");
        }
        if (!clientInterceptors.isEmpty()) {
            LOG.warnf("@GrpcGlobalInterceptor does not register client interceptors on Quarkus, these classes will not run: %s."
                    + " Annotate a client interceptor with @io.quarkus.grpc.GlobalInterceptor.", clientInterceptors);
        }
    }

    /**
     * Coffee supports only the unified gRPC server with this Quarkus platform (see {@link GrpcServerModeRecorder}): its runtime default replaces
     * the Quarkus default ({@code true}). An explicit value (properties, profile, environment variable, system property) still wins and is
     * validated by {@link #rejectNettyServer}.
     */
    @BuildStep
    RunTimeConfigurationDefaultBuildItem unifiedServerDefault() {
        return new RunTimeConfigurationDefaultBuildItem(USE_SEPARATE_SERVER, "false");
    }

    /**
     * Fails the start before the Quarkus gRPC server initialization ({@code GrpcServerProcessor#initializeServer} consumes
     * {@link RecorderBeanInitializedBuildItem}, so this runtime-init step runs first) if the effective configuration selects a grpc-java Netty
     * server. Applications without a gRPC service (client-only) start no server and are not checked, the same condition as in Quarkus.
     */
    @BuildStep
    @Record(ExecutionTime.RUNTIME_INIT)
    void rejectNettyServer(GrpcServerModeRecorder recorder, List<BindableServiceBuildItem> bindableServices, GrpcBuildTimeConfig grpcBuildTimeConfig,
            LaunchModeBuildItem launchMode, BuildProducer<RecorderBeanInitializedBuildItem> beforeGrpcServerInitialization) {
        boolean forcedDevServer = launchMode.getLaunchMode() == LaunchMode.DEVELOPMENT && grpcBuildTimeConfig.devMode().forceServerStart();
        if (bindableServices.isEmpty() && !forcedDevServer) {
            return;
        }
        recorder.rejectNettyServer();
        beforeGrpcServerInitialization.produce(new RecorderBeanInitializedBuildItem());
    }

    /**
     * {@link LogSpecifier} is a CDI qualifier, so ArC would turn an annotated service method into a producer. The annotation is hidden from ArC only
     * (the runtime class keeps it for the log policy).
     */
    @BuildStep
    AnnotationsTransformerBuildItem hideLogSpecifierFromArc() {
        return new AnnotationsTransformerBuildItem(AnnotationTransformation.forMethods()
                .whenAnyMatch(LogSpecifier.class, LogSpecifiers.class)
                .when(ctx -> ctx.declaration().asMethod().declaringClass().hasDeclaredAnnotation(GRPC_SERVICE))
                .transform(ctx -> ctx.remove(a -> a.name().equals(LOG_SPECIFIER) || a.name().equals(LOG_SPECIFIERS))));
    }

    /**
     * Quarkus wraps a Mutiny service in a generated bean; the log policy must read the annotations of the user class behind it. Records that
     * mapping and keeps the service methods reflectively readable in a native image.
     */
    @BuildStep
    void serviceLogPolicyMetadata(CombinedIndexBuildItem index, List<DelegatingGrpcBeanBuildItem> delegating,
            BuildProducer<GeneratedResourceBuildItem> resource, BuildProducer<NativeImageResourceBuildItem> nativeResource,
            BuildProducer<ReflectiveClassBuildItem> reflective) {
        String mapping = delegating.stream().map(d -> d.generatedBean.name() + "=" + d.userDefinedBean.name()).sorted()
                .collect(Collectors.joining("\n"));
        resource.produce(new GeneratedResourceBuildItem(QuarkusServiceMethodLogPolicy.DELEGATES_RESOURCE, mapping.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        nativeResource.produce(new NativeImageResourceBuildItem(QuarkusServiceMethodLogPolicy.DELEGATES_RESOURCE));
        String[] services = index.getIndex().getAnnotations(GRPC_SERVICE).stream().filter(a -> a.target().kind() == AnnotationTarget.Kind.CLASS)
                .map(a -> a.target().asClass().name().toString()).toArray(String[]::new);
        if (services.length > 0) {
            reflective.produce(ReflectiveClassBuildItem.builder(services).methods().build());
        }
    }

    /** The session id generator keeps a {@code Random}, which must not be created while the native image is built. */
    @BuildStep
    RuntimeInitializedClassBuildItem randomUtilAtRuntime() {
        return new RuntimeInitializedClassBuildItem("hu.icellmobilsoft.coffee.se.util.string.RandomUtil");
    }

    static boolean isServerInterceptor(IndexView index, ClassInfo classInfo) {
        return index.getAllKnownImplementations(SERVER_INTERCEPTOR).stream().anyMatch(implementor -> implementor.name().equals(classInfo.name()));
    }

    static boolean isClientInterceptor(IndexView index, ClassInfo classInfo) {
        return index.getAllKnownImplementations(CLIENT_INTERCEPTOR).stream().anyMatch(implementor -> implementor.name().equals(classInfo.name()));
    }
}
