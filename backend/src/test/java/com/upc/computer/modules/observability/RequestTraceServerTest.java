package com.upc.computer.modules.observability;

import org.apache.ibatis.logging.Log;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AsyncAppender;
import org.apache.logging.log4j.core.appender.ConsoleAppender;
import org.apache.logging.log4j.core.appender.RollingFileAppender;
import org.apache.logging.log4j.core.async.AsyncQueueFullPolicyFactory;
import org.apache.logging.log4j.core.async.EventRoute;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.web.bind.annotation.*;
import java.net.URI;
import java.net.http.*;
import static org.assertj.core.api.Assertions.*;

class RequestTraceServerTest {
    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods=false)
    @Import({ServletWebServerFactoryAutoConfiguration.class,DispatcherServletAutoConfiguration.class,WebMvcAutoConfiguration.class,TraceConfiguration.class})
    static class ProbeConfiguration {
        @Bean ProbeController probeController(){return new ProbeController();}
    }
    @org.springframework.boot.test.context.TestComponent
    @RestController static class ProbeController {
        @GetMapping("/trace-probe") String probe(){return "ok";}
        @GetMapping("/trace-error") String error(){throw new IllegalStateException("controlled probe failure");}
    }
    @Test void actualTomcatUsesLog4j2AndReturnsTraceOnSuccessAndFailure() throws Exception {
        assertThat(org.slf4j.LoggerFactory.getILoggerFactory().getClass().getName()).containsIgnoringCase("log4j");
        assertThatThrownBy(()->Class.forName("ch.qos.logback.classic.LoggerContext")).isInstanceOf(ClassNotFoundException.class);
        var app=new SpringApplication(ProbeConfiguration.class);
        try(var context=(ServletWebServerApplicationContext)app.run("--server.port=0","--logging.config=classpath:log4j2-spring.xml","--spring.main.web-application-type=servlet")){
            verifyTerminalIsolation(context);
            var client=HttpClient.newHttpClient();int port=context.getWebServer().getPort();
            for(String path:new String[]{"/trace-probe","/trace-error"}){
                var response=client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).GET().build(),HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(path.endsWith("error")?500:200);
                assertThat(response.headers().firstValue("X-Trace-Id").orElse("")).matches("[0-9a-f]{32}");
            }
        }
    }

    private static void verifyTerminalIsolation(ServletWebServerApplicationContext context) throws Exception {
        String implementation = context.getEnvironment().getRequiredProperty("mybatis.configuration.log-impl");
        Log mapper = Class.forName(implementation).asSubclass(Log.class).getConstructor(String.class)
                .newInstance("com.upc.computer.mapper.DispatchTaskMapper.selectById");
        assertThat(mapper.isDebugEnabled()).as("SQL parameters").isFalse();
        assertThat(mapper.isTraceEnabled()).as("result rows").isFalse();

        var logging = (LoggerContext) LogManager.getContext(false);
        var sinks = logging.getRootLogger().getAppenders().values();
        assertThat(sinks).noneMatch(ConsoleAppender.class::isInstance)
                .anyMatch(RollingFileAppender.class::isInstance)
                .anyMatch(sink -> sink instanceof AsyncAppender async && async.isBlocking()
                        && async.getAppenders().stream().anyMatch(ConsoleAppender.class::isInstance));
        // AsyncAppender consults the queue-full policy only in its default blocking mode.
        var overflow = AsyncQueueFullPolicyFactory.create();
        assertThat(overflow.getRoute(-1, Level.INFO)).isEqualTo(EventRoute.DISCARD);
        assertThat(overflow.getRoute(-1, Level.ERROR)).isEqualTo(EventRoute.DISCARD);
    }
}
