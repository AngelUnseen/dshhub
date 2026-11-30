package com.iflytek.dshhub.observability;

import com.iflytek.dshhub.observability.tracing.DSHHubObservabilityProperties;
import com.iflytek.dshhub.observability.tracing.TracingMode;
import io.micrometer.context.ContextRegistry;
import io.micrometer.context.ContextSnapshotFactory;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.contextpropagation.ObservationAwareSpanThreadLocalAccessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.support.ContextPropagatingTaskDecorator;

/**
 * Defines the context captured by DSHHub-managed asynchronous executors.
 */
@Configuration(proxyBeanMethods = false)
public class DSHHubContextPropagationConfiguration {

    @Bean
    ContextRegistry dshHubContextRegistry(
            RequestIdAccessor requestIdAccessor,
            DSHHubObservabilityProperties observabilityProperties,
            ObservationRegistry observationRegistry,
            Tracer tracer
    ) {
        ContextRegistry registry = new ContextRegistry()
                .loadContextAccessors()
                .loadThreadLocalAccessors();
        registry.registerThreadLocalAccessor(
                new RequestIdThreadLocalAccessor(requestIdAccessor)
        );
        if (observabilityProperties.getTracingMode() == TracingMode.OTEL_SDK) {
            registry.registerThreadLocalAccessor(
                    new ObservationAwareSpanThreadLocalAccessor(observationRegistry, tracer)
            );
        }
        return registry;
    }

    @Bean
    ContextPropagatingTaskDecorator dshHubContextPropagatingTaskDecorator(
            ContextRegistry dshHubContextRegistry
    ) {
        ContextSnapshotFactory snapshotFactory = ContextSnapshotFactory.builder()
                .contextRegistry(dshHubContextRegistry)
                .clearMissing(true)
                .build();
        return new ContextPropagatingTaskDecorator(snapshotFactory);
    }
}
