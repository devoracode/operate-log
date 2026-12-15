package io.github.devoracode.operatelog.test.boot2;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonMappingException;
import io.github.devoracode.operatelog.handler.DefaultOperateLogHandler;
import io.github.devoracode.operatelog.model.OperateLogRecord;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OperateLogBoot2HandlerFailureLogTest {

    private static final String APPENDER_NAME = "test-operate-log-handler-failure";

    @Test
    void failureDiagnosticsKeepTypeAndCountWithoutRawExceptions() {
        Logger logger = (Logger) LoggerFactory.getLogger(DefaultOperateLogHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<ILoggingEvent>();
        appender.setName(APPENDER_NAME);
        appender.start();
        logger.addAppender(appender);
        try {
            DefaultOperateLogHandler handler = new DefaultOperateLogHandler();
            OperateLogRecord record = OperateLogRecord.builder()
                    .extra(Collections.singletonMap("broken", new UnserializableHolder()))
                    .build();

            handler.handle(record);
            handler.handle(record);
            handler.handle(record);

            List<ILoggingEvent> warnings = new ArrayList<ILoggingEvent>();
            List<ILoggingEvent> fallbacks = new ArrayList<ILoggingEvent>();
            for (ILoggingEvent event : appender.list) {
                if (event.getLevel() == Level.WARN) {
                    warnings.add(event);
                } else if (event.getLevel() == Level.INFO) {
                    fallbacks.add(event);
                }
            }

            assertEquals(3, warnings.size(), "每次失败都应留一条 warn: " + appender.list);
            assertEquals(3, fallbacks.size(), "每次失败都应留一条降级记录: " + appender.list);
            ILoggingEvent first = warnings.get(0);
            assertEquals(Level.WARN, first.getLevel());
            assertTrue(first.getFormattedMessage().contains(JsonMappingException.class.getName()));
            for (ILoggingEvent event : appender.list) {
                assertNull(event.getThrowableProxy());
                assertFalse(event.getFormattedMessage().contains("intentionally unserializable"));
            }
            assertTrue(warnings.get(1).getFormattedMessage().contains("(2 failures so far)"));
            assertTrue(warnings.get(2).getFormattedMessage().contains("(3 failures so far)"));
            for (ILoggingEvent fallback : fallbacks) {
                assertTrue(fallback.getFormattedMessage().startsWith("operate-log="));
                assertTrue(fallback.getFormattedMessage().contains("\"serializationFailure\":true"));
            }
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
