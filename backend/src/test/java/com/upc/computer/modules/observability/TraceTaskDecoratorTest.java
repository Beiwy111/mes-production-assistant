package com.upc.computer.modules.observability;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import static org.assertj.core.api.Assertions.*;
class TraceTaskDecoratorTest {
    @Test void metricsAreOptInAndDoNotDisableTracePropagation() {
        var runner = new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withUserConfiguration(TraceConfiguration.class);
        runner.run(context -> assertThat(context).doesNotHaveBean(RequestMetrics.class)
                .hasSingleBean(org.springframework.core.task.TaskDecorator.class));
        runner.withPropertyValues("mes.training.metrics.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(RequestMetrics.class)
                        .hasSingleBean(org.springframework.core.task.TaskDecorator.class));
    }

    @Test void taskFailureRestoresWorkerContext() {
        MDC.clear();
        Runnable task = new TraceConfiguration().traceTaskDecorator().decorate(() -> {
            assertThat(MDC.get("traceId")).isNull();
            throw new IllegalStateException("test failure");
        });
        MDC.put("traceId", "worker");
        try {
            assertThatThrownBy(task::run).isInstanceOf(IllegalStateException.class);
            assertThat(MDC.get("traceId")).isEqualTo("worker");
        } finally {
            MDC.clear();
        }
    }

    @Test void workerUsesCapturedTraceAndRestoresItsOwnContext(){
        MDC.put("traceId","request");Runnable decorated=new TraceConfiguration().traceTaskDecorator().decorate(()->assertThat(MDC.get("traceId")).isEqualTo("request"));
        MDC.put("traceId","worker");try{decorated.run();assertThat(MDC.get("traceId")).isEqualTo("worker");}finally{MDC.clear();}
    }
}
