package io.github.devoracode.operatelog.test.boot3;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategy;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.github.devoracode.operatelog.aspect.OperateLogAspect;
import io.github.devoracode.operatelog.boot.OperateLogAutoConfiguration;
import io.github.devoracode.operatelog.handler.DefaultOperateLogHandler;
import io.github.devoracode.operatelog.handler.OperateLogHandler;
import io.github.devoracode.operatelog.model.OperateLogRecord;
import io.github.devoracode.operatelog.sanitizer.SensitiveDataMasker;
import io.github.devoracode.operatelog.serializer.OperateLogSerializer;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OperateLogBoot3JacksonAssemblyTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(OperateLogAutoConfiguration.class))
            .withClassLoader(new FilteredClassLoader("javax.servlet", "jakarta.servlet"));

    @Test
    void missingJacksonComponentsSkipAutoConfiguration() {
        for (String hidden : new String[]{"com.fasterxml.jackson.databind", "com.fasterxml.jackson.datatype.jsr310"}) {
            this.runner.withClassLoader(new FilteredClassLoader("javax.servlet", "jakarta.servlet", hidden)).run(context -> {
                assertNull(context.getStartupFailure());
                assertEquals(0, context.getBeanNamesForType(OperateLogAspect.class).length);
                assertFalse(ConditionEvaluationReport.get(context.getBeanFactory()).getConditionAndOutcomesBySource()
                        .get(OperateLogAutoConfiguration.class.getName()).isFullMatch());
            });
        }
    }

    @Test
    void privateMapperCanSerializeTimeWithoutAnyHostMapperBean() {
        this.runner.run(context -> {
            assertEquals(0, context.getBeanNamesForType(ObjectMapper.class).length);
            assertEquals("\"1970-01-01T00:00:00Z\"",
                    context.getBean(OperateLogSerializer.class).serialize(Instant.EPOCH));
        });
    }

    @Test
    void defaultComponentsDoNotInitializeLazyHostMapper() {
        this.runner.withBean("hostMapper", ObjectMapper.class, ObjectMapper::new,
                        definition -> definition.setLazyInit(true))
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertEquals(1, context.getBeanNamesForType(ObjectMapper.class).length);
                    assertFalse(context.getBeanFactory().containsSingleton("hostMapper"));
                    assertEquals("\"1970-01-01T00:00:00Z\"",
                            context.getBean(OperateLogSerializer.class).serialize(Instant.EPOCH));
                });
    }

    @Test
    @SuppressWarnings("deprecation")
    void defaultComponentsIgnorePrimaryHostMapperSettings() {
        ObjectMapper primary = new ObjectMapper()
                .enable(SerializationFeature.INDENT_OUTPUT, SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .disable(SerializationFeature.WRITE_DATE_TIMESTAMPS_AS_NANOSECONDS)
                .setSerializationInclusion(JsonInclude.Include.NON_NULL)
                .setPropertyNamingStrategy(PropertyNamingStrategy.SNAKE_CASE);
        this.runner.withBean("firstMapper", ObjectMapper.class, ObjectMapper::new)
                .withBean("primaryMapper", ObjectMapper.class, () -> primary, definition -> definition.setPrimary(true))
                .run(context -> {
                    assertSame(primary, context.getBean(ObjectMapper.class));
                    assertEquals(2, context.getBeanNamesForType(ObjectMapper.class).length);
                    assertEquals(0, primary.getRegisteredModuleIds().size());

                    assertEquals("\"1970-01-01T00:00:00Z\"",
                            context.getBean(OperateLogSerializer.class).serialize(Instant.EPOCH));
                    assertEquals("{\"password\":\"******\"}",
                            context.getBean(SensitiveDataMasker.class).mask("{\"password\":\"sample\"}"));

                    OperateLogRecord record = OperateLogRecord.builder().costTime(7L).startTime(Instant.EPOCH).build();
                    String line = logLine(context.getBean(OperateLogHandler.class), record);
                    assertTrue(line.startsWith("operate-log="), line);
                    assertFalse(line.contains("\n") || line.contains("\r"), line);
                    JsonNode json = new ObjectMapper().readTree(line.substring("operate-log=".length()));
                    assertEquals("1970-01-01T00:00:00Z", json.path("startTime").asText());
                    assertEquals(7L, json.path("costTime").asLong());
                    assertTrue(json.path("traceId").isNull());
                });
    }

    private static String logLine(OperateLogHandler handler, OperateLogRecord record) {
        Logger logger = (Logger) LoggerFactory.getLogger(DefaultOperateLogHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            handler.handle(record);
            assertEquals(1, appender.list.size());
            return appender.list.get(0).getFormattedMessage();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
