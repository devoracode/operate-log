package io.github.devoracode.operatelog.test.boot3;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.devoracode.operatelog.handler.DefaultOperateLogHandler;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static io.github.devoracode.operatelog.test.boot3.LogRecords.child;
import static io.github.devoracode.operatelog.test.boot3.LogRecords.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * 请求头采集与脱敏同时开启时的边界：请求头走脱敏管道，{@code extra} 不走。
 */
@SpringBootTest(properties = {
        "operate-log.http.capture-headers=true",
        "operate-log.mask.enabled=true"})
@AutoConfigureMockMvc
class OperateLogBoot3HeaderMaskingTest {

    private static final String LOG_PREFIX = "operate-log=";
    private static final String APPENDER_NAME = "test-operate-log-header-masking";

    private static ListAppender<ILoggingEvent> appender;

    @Autowired
    private MockMvc mockMvc;

    @BeforeEach
    void attachAppenderAndClear() {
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

    @Test
    void capturedHeadersAreMasked() throws Exception {
        this.mockMvc.perform(get("/demo/5")
                .header("Authorization", "Bearer TOP_SECRET_HEADER")
                .header("X-Api-Key", "TOP_SECRET_API_KEY")
                .header("X-Auth-Token", "TOP_SECRET_AUTH_TOKEN")
                .header("X-Access-Token", "TOP_SECRET_ACCESS_TOKEN")
                .header("Proxy-Authorization", "Basic TOP_SECRET_PROXY")
                .header("X-Trace-Id", "visible-header-value"));

        String headers = text(lastRecord(), "requestHeaders");
        assertFalse(headers.contains("TOP_SECRET_HEADER"), headers);
        assertFalse(headers.contains("TOP_SECRET_API_KEY"), headers);
        assertFalse(headers.contains("TOP_SECRET_AUTH_TOKEN"), headers);
        assertFalse(headers.contains("TOP_SECRET_ACCESS_TOKEN"), headers);
        assertFalse(headers.contains("TOP_SECRET_PROXY"), headers);
        assertTrue(headers.contains("******"), headers);
        assertTrue(headers.contains("visible-header-value"), headers);
    }

    @Test
    @SuppressWarnings("unchecked")
    void extraIsNotMasked() throws Exception {
        this.mockMvc.perform(get("/demo/extra-security"));

        Map<String, Object> extra = child(lastRecord(), "extra");
        List<Object> nested = (List<Object>) extra.get("nested");
        Map<String, Object> value = (Map<String, Object>) nested.get(0);
        assertEquals("EXTRA_SECRET_VALUE", value.get("token"), "extra 不经过脱敏管道");
        assertEquals("visible", value.get("safe"));
    }

    private Map<String, Object> lastRecord() {
        Map<String, Object> last = null;
        for (ILoggingEvent event : appender.list) {
            String message = event.getFormattedMessage();
            if (message.startsWith(LOG_PREFIX)) {
                last = LogRecords.parse(message.substring(LOG_PREFIX.length()));
            }
        }
        assertTrue(last != null, "未捕获到日志记录，appender 看到 " + appender.list.size() + " 条事件");
        return last;
    }
}
