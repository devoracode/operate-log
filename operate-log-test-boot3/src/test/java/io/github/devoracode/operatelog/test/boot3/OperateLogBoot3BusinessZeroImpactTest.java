package io.github.devoracode.operatelog.test.boot3;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.devoracode.operatelog.aspect.OperateLogAspect;
import io.github.devoracode.operatelog.handler.DefaultOperateLogHandler;
import io.github.devoracode.operatelog.handler.OperateLogHandler;
import io.github.devoracode.operatelog.internal.OperateLogConstants;
import io.github.devoracode.operatelog.model.OperateLogRecord;
import io.github.devoracode.operatelog.model.OperateType;
import io.github.devoracode.operatelog.serializer.DefaultOperateLogSerializer;
import io.github.devoracode.operatelog.serializer.OperateLogSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.Map;

import static io.github.devoracode.operatelog.test.boot3.LogRecords.text;
import static io.github.devoracode.operatelog.test.boot3.LogRecords.isNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Business Zero Impact：真实 Servlet 容器下，日志链路任何一环故障都不得影响业务。
 * 故障点经 {@link ChaosFlags} 逐个点亮：{@code OperatorResolver}（业务执行前）、
 * {@code OperateLogSerializer} 与 {@code OperateLogHandler}（收尾阶段，即切面
 * {@code finally}）——后两者正是「日志异常容易顶替业务异常」的位置。
 *
 * <p>用 {@code RANDOM_PORT} + {@link TestRestTemplate} 而非 MockMvc：需要真实容器的返回值
 * 处理与 {@code /error} 路径，才能判定客户端实际拿到了什么。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OperateLogBoot3BusinessZeroImpactTest {

    private static final String LOG_PREFIX = "operate-log=";
    private static final String APPENDER_NAME = "test-operate-log-zero-impact";
    private static final String HANDLER_FAILURE_DETAIL = "test-handler-detail";

    private static ListAppender<ILoggingEvent> appender;

    @Autowired
    private TestRestTemplate restTemplate;

    /** 故障版序列化器与 Handler：未点亮故障时完全委托默认实现，控制组仍走真实落地路径。 */
    @TestConfiguration
    static class ChaosConfiguration {

        @Bean
        OperateLogSerializer operateLogSerializer() {
            final OperateLogSerializer delegate = new DefaultOperateLogSerializer();
            return new OperateLogSerializer() {
                @Override
                public String serialize(Object value) {
                    ChaosFlags.throwIfActive(OperateLogConstants.CHAOS_SERIALIZER, "chaos: serializer down");
                    return delegate.serialize(value);
                }

                @Override
                public String serializeArguments(Object[] arguments) {
                    ChaosFlags.throwIfActive(OperateLogConstants.CHAOS_SERIALIZER, "chaos: serializer down");
                    return delegate.serializeArguments(arguments);
                }
            };
        }

        @Bean
        OperateLogHandler operateLogHandler() {
            final OperateLogHandler delegate = new DefaultOperateLogHandler();
            return record -> {
                ChaosFlags.throwIfActive(OperateLogConstants.CHAOS_HANDLER, HANDLER_FAILURE_DETAIL);
                delegate.handle(record);
            };
        }
    }

    @BeforeEach
    void attachAppenderAndClearFlags() {
        ChaosFlags.disableAll();
        Logger logger = (Logger) LoggerFactory.getLogger(DefaultOperateLogHandler.class);
        if (logger.getAppender(APPENDER_NAME) == null) {
            appender = new ListAppender<ILoggingEvent>();
            appender.setName(APPENDER_NAME);
            appender.start();
            logger.addAppender(appender);
        } else {
            appender = (ListAppender<ILoggingEvent>) logger.getAppender(APPENDER_NAME);
        }
        appender.list.clear();
    }

    @AfterAll
    static void detachAppender() {
        Logger logger = (Logger) LoggerFactory.getLogger(DefaultOperateLogHandler.class);
        ch.qos.logback.core.Appender<ILoggingEvent> existing = logger.getAppender(APPENDER_NAME);
        if (existing != null) {
            logger.detachAppender(existing);
            existing.stop();
        }
    }

    @AfterEach
    void clearFlags() {
        // 故障开关是静态的，必须在本类范围内复位，避免影响复用同一主上下文的其他用例
        ChaosFlags.disableAll();
    }

    @Test
    void controlGroupLogsNormallyWhenNoChaos() {
        ResponseEntity<String> response = this.restTemplate.getForEntity("/demo/42", String.class);

        assertEquals(200, response.getStatusCode().value());
        assertTrue(response.getBody().contains("\"message\":\"ok\""), String.valueOf(response.getBody()));
        Map<String, Object> record = lastRecord();
        assertNotNull(record, "控制组必须照常落地日志");
        assertEquals("10001", text(record, "operatorUserId"));
    }

    @Test
    void costTimeUsesMonotonicClockWhenWallClockGoesBackwards() {
        ChaosFlags.enable(TestOperatorResolver.WALL_CLOCK_ROLLBACK);

        ResponseEntity<String> response = this.restTemplate.getForEntity("/demo/spel/7", String.class);

        assertEquals(200, response.getStatusCode().value());
        Map<String, Object> record = lastRecord();
        assertNotNull(record);
        assertEquals("measured", text(record, "businessId"), "墙钟回拨不应让 costTime 变成负数");
        assertTrue(((Number) record.get("costTime")).longValue() >= 0L);
    }

    @Test
    void operatorResolverFailureDegradesOnlyOperatorFields() {
        ChaosFlags.enable(OperateLogConstants.CHAOS_OPERATOR);

        ResponseEntity<String> response = this.restTemplate.getForEntity("/demo/42", String.class);

        assertEquals(200, response.getStatusCode().value(), "解析器异常绝不允许影响业务响应");
        assertTrue(response.getBody().contains("\"message\":\"ok\""), String.valueOf(response.getBody()));
        // 解析降级只损失 operator 三个字段，其余字段照常（各自独立 try-catch 的契约）
        Map<String, Object> record = lastRecord();
        assertNotNull(record);
        assertTrue(isNull(record, "operatorUserId"),
                "解析失败时 operator 字段应为空: " + record.get("operatorUserId"));
        assertEquals("/demo/42", text(record, "requestUri"));
        assertEquals("query", text(record, "operation"));
    }

    @Test
    void serializerFailureLosesRecordNotBusiness() {
        ChaosFlags.enable(OperateLogConstants.CHAOS_SERIALIZER);

        ResponseEntity<String> response = this.restTemplate.getForEntity("/demo/42", String.class);

        assertEquals(200, response.getStatusCode().value());
        assertTrue(response.getBody().contains("\"message\":\"ok\""), String.valueOf(response.getBody()));
        assertNull(lastRecord(), "序列化故障只允许丢这条日志，不得抛出到业务");
    }

    @Test
    void handlerFailureDoesNotTouchBusinessOrExposeExceptionDetails() {
        ChaosFlags.enable(OperateLogConstants.CHAOS_HANDLER);
        Logger logger = (Logger) LoggerFactory.getLogger(OperateLogAspect.class);
        ListAppender<ILoggingEvent> diagnostics = new ListAppender<>();
        diagnostics.start();
        logger.addAppender(diagnostics);
        try {
            ResponseEntity<String> response = this.restTemplate.postForEntity(
                    "/demo", java.util.Collections.singletonMap("password", "p"), String.class);

            assertEquals(200, response.getStatusCode().value());
            assertTrue(response.getBody().contains("p"), String.valueOf(response.getBody()));
            assertEquals(1, diagnostics.list.size());
            ILoggingEvent diagnostic = diagnostics.list.get(0);
            assertTrue(diagnostic.getFormattedMessage().contains("exceptionType=" + IllegalStateException.class.getName()));
            assertFalse(diagnostic.getFormattedMessage().contains(HANDLER_FAILURE_DETAIL));
            assertNull(diagnostic.getThrowableProxy());
        } finally {
            logger.detachAppender(diagnostics);
            diagnostics.stop();
        }
    }

    @Test
    void businessExceptionNotDisplacedByLogFailures() {
        // 收尾阶段（切面 finally）全线故障：业务异常必须原样冒到容器错误处理，
        // 不能被日志异常顶替——否则 500 的成因会被误判为「审计系统故障」
        ChaosFlags.enable(OperateLogConstants.CHAOS_SERIALIZER, OperateLogConstants.CHAOS_HANDLER);

        ResponseEntity<String> response = this.restTemplate.getForEntity("/demo/fail", String.class);

        assertEquals(500, response.getStatusCode().value());
        String body = String.valueOf(response.getBody());
        assertTrue(!body.contains("chaos:"), "日志侧异常顶替了业务异常: " + body);
    }

    @Test
    void recordNotEmittedWhenHandlerDownAndNestingUnaffected() {
        ChaosFlags.enable(OperateLogConstants.CHAOS_HANDLER);

        ResponseEntity<String> response = this.restTemplate.getForEntity("/demo/nested/9", String.class);

        assertEquals(200, response.getStatusCode().value());
        assertTrue(response.getBody().contains("context-restored"), String.valueOf(response.getBody()));
        // 内层落地失败不影响外层业务返回，也不得把 ThreadLocal 留成脏值
        assertTrue(appender.list.isEmpty(), "Handler 故障时不应有成功落地的记录");
    }

    @Test
    void defaultHandlerEmitsSafeFallbackWhenWholeRecordSerializationFails() {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("broken", new BrokenExtraValue());
        OperateLogRecord record = OperateLogRecord.builder()
                .traceId("fallback-trace")
                .application("app")
                .environment("test")
                .version("1.0.0")
                .module("fallback")
                .operation("serialize")
                .operationType(OperateType.OTHER)
                .success(false)
                .costTime(7L)
                .errorType(IllegalStateException.class.getName())
                .extra(extra)
                .build();

        new DefaultOperateLogHandler().handle(record);

        Map<String, Object> fallback = lastRecord();
        assertNotNull(fallback);
        assertEquals("fallback-trace", text(fallback, "traceId"));
        assertEquals("fallback", text(fallback, "module"));
        assertEquals("serialize", text(fallback, "operation"));
        assertEquals(Boolean.FALSE, fallback.get("success"));
        assertEquals(7L, ((Number) fallback.get("costTime")).longValue());
        assertEquals(IllegalStateException.class.getName(), text(fallback, "errorType"));
        assertEquals(Boolean.TRUE, fallback.get("serializationFailure"));
        assertFalse(fallback.containsKey("extra"));
        assertFalse(fallback.containsKey("requestBody"));
    }

    public static final class BrokenExtraValue {
        public String getValue() {
            throw new IllegalStateException("broken extra value");
        }
    }

    private Map<String, Object> lastRecord() {
        Map<String, Object> last = null;
        for (ILoggingEvent event : appender.list) {
            String message = event.getFormattedMessage();
            if (message.startsWith(LOG_PREFIX)) {
                last = LogRecords.parse(message.substring(LOG_PREFIX.length()));
            }
        }
        return last;
    }
}
