package io.github.devoracode.operatelog.test.boot3;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.devoracode.operatelog.annotation.OperateLog;
import io.github.devoracode.operatelog.aspect.OperateLogAspect;
import io.github.devoracode.operatelog.context.OperateLogContextHolder;
import io.github.devoracode.operatelog.handler.OperateLogHandler;
import io.github.devoracode.operatelog.model.OperateLogRecord;
import io.github.devoracode.operatelog.model.RecordOn;
import io.github.devoracode.operatelog.payload.PayloadPolicy;
import io.github.devoracode.operatelog.sanitizer.DefaultSensitiveDataMasker;
import io.github.devoracode.operatelog.serializer.DefaultOperateLogSerializer;
import io.github.devoracode.operatelog.serializer.OperateLogSerializer;
import io.github.devoracode.operatelog.spel.DefaultSpelEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 入参快照：{@code requestBody} 必须在业务方法执行前序列化，
 * 否则方法内对 DTO 的就地修改会进入审计日志。
 */
class OperateLogBoot3RequestSnapshotTest {

    @AfterEach
    void clearContext() {
        OperateLogContextHolder.unbind();
    }

    @Test
    void requestBodyCapturesEntryStateBeforeBusinessMutatesArguments() {
        List<OperateLogRecord> records = new ArrayList<OperateLogRecord>();
        MutableRequest request = new MutableRequest("BEFORE");

        assertEquals("ok", proxy(new DemoService(), aspect(records, false)).handle(request));

        assertEquals("AFTER", request.getValue(), "业务方法应照常执行");
        assertEquals(1, records.size());
        String requestBody = records.get(0).getRequestBody();
        assertTrue(requestBody.contains("\"BEFORE\""), requestBody);
        assertFalse(requestBody.contains("AFTER"), requestBody);
    }

    @Test
    void snapshotStillGoesThroughMaskingPipeline() {
        List<OperateLogRecord> records = new ArrayList<OperateLogRecord>();

        proxy(new DemoService(), aspect(records, true)).handle(new MutableRequest("BEFORE"));

        assertEquals(1, records.size());
        String requestBody = records.get(0).getRequestBody();
        assertTrue(requestBody.contains("******"), requestBody);
        assertFalse(requestBody.contains("BEFORE"), requestBody);
    }

    @Test
    void sensitiveArgumentNameIsMaskedBeforeSerialization() {
        List<OperateLogRecord> records = new ArrayList<OperateLogRecord>();

        proxy(new DemoService(), aspect(records, true)).handleToken("s3cr3t");

        assertEquals(1, records.size());
        String requestBody = records.get(0).getRequestBody();
        assertTrue(requestBody.contains("******"), requestBody);
        assertFalse(requestBody.contains("s3cr3t"), requestBody);
    }

    @Test
    void errorRecordStillUsesEntrySnapshot() {
        List<OperateLogRecord> records = new ArrayList<OperateLogRecord>();
        MutableRequest request = new MutableRequest("BEFORE");

        assertThrows(IllegalStateException.class,
                () -> proxy(new DemoService(), aspect(records, false)).fail(request));

        assertEquals("AFTER", request.getValue(), "业务方法应照常执行并抛出");
        assertEquals(1, records.size());
        assertFalse(records.get(0).isSuccess());
        String requestBody = records.get(0).getRequestBody();
        assertTrue(requestBody.contains("\"BEFORE\""), requestBody);
        assertFalse(requestBody.contains("AFTER"), requestBody);
    }

    @Test
    void snapshotFailureSkipsOnlyTheRecordAndKeepsBusinessRunning() {
        List<OperateLogRecord> records = new ArrayList<OperateLogRecord>();
        OperateLogSerializer broken = new DefaultOperateLogSerializer() {
            @Override
            public String serializeArguments(Object[] arguments) {
                throw new IllegalStateException("simulated snapshot failure");
            }
        };
        Logger logger = (Logger) LoggerFactory.getLogger(OperateLogAspect.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            MutableRequest request = new MutableRequest("BEFORE");

            assertEquals("ok", proxy(new DemoService(), aspect(records, false, broken)).handle(request));

            assertEquals("AFTER", request.getValue(), "日志侧失败绝不允许影响业务");
            assertTrue(records.isEmpty(), "参数快照失败时该条记录整体跳过");
            assertNull(OperateLogContextHolder.current(), "ThreadLocal 必须恢复");
            assertEquals(1, appender.list.size(), "失败必须留一条诊断: " + appender.list);
            String message = appender.list.get(0).getFormattedMessage();
            assertTrue(message.contains("request payload snapshot failed"), message);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    private static OperateLogAspect aspect(List<OperateLogRecord> records, boolean maskEnabled) {
        return aspect(records, maskEnabled, new DefaultOperateLogSerializer());
    }

    private static OperateLogAspect aspect(List<OperateLogRecord> records, boolean maskEnabled,
                                           OperateLogSerializer serializer) {
        OperateLogHandler handler = records::add;
        return new OperateLogAspect(handler, () -> null, () -> null, serializer,
                new DefaultSensitiveDataMasker(Collections.singleton("value"), "******"),
                new DefaultSpelEngine(), "test", "test", "1.0.0", maskEnabled,
                new PayloadPolicy(0, 0, 0, 0, Collections.<String>emptyList()), null, 64);
    }

    private static DemoService proxy(DemoService target, OperateLogAspect aspect) {
        AspectJProxyFactory factory = new AspectJProxyFactory(target);
        factory.addAspect(aspect);
        return factory.getProxy();
    }

    static class DemoService {
        @OperateLog(module = "snapshot", operation = "handle")
        public String handle(MutableRequest request) {
            request.setValue("AFTER");
            return "ok";
        }

        @OperateLog(module = "snapshot", operation = "token")
        public String handleToken(String token) {
            return "ok";
        }

        @OperateLog(module = "snapshot", operation = "fail", recordOn = RecordOn.ERROR)
        public String fail(MutableRequest request) {
            request.setValue("AFTER");
            throw new IllegalStateException("business failure");
        }
    }

    static class MutableRequest {
        private String value;

        MutableRequest(String value) {
            this.value = value;
        }

        public String getValue() {
            return this.value;
        }

        public void setValue(String value) {
            this.value = value;
        }
    }
}
