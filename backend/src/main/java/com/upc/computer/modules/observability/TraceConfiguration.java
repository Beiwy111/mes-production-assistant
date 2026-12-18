package com.upc.computer.modules.observability;

import jakarta.servlet.DispatcherType;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.task.TaskDecorator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class TraceConfiguration implements WebMvcConfigurer {
    @Bean public FilterRegistrationBean<RequestTraceFilter> requestTraceFilter(@Value("${mes.instance-id:mes-local}") String instance,org.springframework.beans.factory.ObjectProvider<RequestMetrics> metrics){
        var filter=new RequestTraceFilter(instance);filter.setMetrics(metrics.getIfAvailable());var bean=new FilterRegistrationBean<>(filter);bean.setOrder(-200);bean.setAsyncSupported(true);bean.setDispatcherTypes(DispatcherType.REQUEST,DispatcherType.ASYNC,DispatcherType.ERROR);return bean;
    }
    @Bean
    @ConditionalOnProperty(name = "mes.training.metrics.enabled", havingValue = "true")
    RequestMetrics requestMetrics() {
        return new RequestMetrics();
    }

    /** Capture the request trace when scheduled and restore the worker's context after each task. */
    @Bean
    public TaskDecorator traceTaskDecorator() {
        return task -> {
            var captured = MDC.getCopyOfContextMap();
            return () -> {
                var previous = MDC.getCopyOfContextMap();
                try {
                    if (captured == null) MDC.clear();
                    else MDC.setContextMap(captured);
                    task.run();
                } finally {
                    if (previous == null) MDC.clear();
                    else MDC.setContextMap(previous);
                }
            };
        };
    }

    @Bean public ThreadPoolTaskExecutor trainingMvcExecutor(){
        var executor=new ThreadPoolTaskExecutor();executor.setCorePoolSize(2);executor.setMaxPoolSize(8);executor.setQueueCapacity(128);executor.setThreadNamePrefix("mes-async-");executor.setTaskDecorator(traceTaskDecorator());return executor;
    }
    @Override public void configureAsyncSupport(AsyncSupportConfigurer configurer){configurer.setTaskExecutor(trainingMvcExecutor());}
}
