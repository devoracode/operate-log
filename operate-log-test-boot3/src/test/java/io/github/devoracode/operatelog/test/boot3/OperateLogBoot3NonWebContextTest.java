package io.github.devoracode.operatelog.test.boot3;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.devoracode.operatelog.annotation.OperateLog;
import io.github.devoracode.operatelog.aspect.OperateLogAspect;
import io.github.devoracode.operatelog.context.OperateLogContext;
import io.github.devoracode.operatelog.context.OperateLogContextHolder;
import io.github.devoracode.operatelog.handler.DefaultOperateLogHandler;
import io.github.devoracode.operatelog.model.HttpContext;
import io.github.devoracode.operatelog.model.OperateLogRecord;
import io.github.devoracode.operatelog.payload.PayloadPolicy;
import io.github.devoracode.operatelog.resolver.ClientIpResolver;
import io.github.devoracode.operatelog.resolver.HttpContextResolver;
import io.github.devoracode.operatelog.sanitizer.SensitiveDataMasker;
import io.github.devoracode.operatelog.serializer.OperateLogSerializer;
import io.github.devoracode.operatelog.spel.SpelEngine;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.RequestParam;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static io.github.devoracode.operatelog.test.boot3.LogRecords.text;
import static io.github.devoracode.operatelog.test.boot3.LogRecords.flag;
import static io.github.devoracode.operatelog.test.boot3.LogRecords.isNull;
import static io.github.devoracode.operatelog.test.boot3.LogRecords.child;
import static io.github.devoracode.operatelog.test.boot3.LogRecords.has;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 非 Web 形态（{@code spring.main.web-application-type=none}）下的真实启动验证：无请求上下文时
 * Starter 照常装配、正常启动，HTTP 字段一律 {@code null}，切面对普通 bean 方法仍然生效。
 * 「classpath 完全没有 Servlet API 时兜底装配」由 {@code OperateLogBoot3StarterAssemblyTest}
 * 用 {@code FilteredClassLoader} 覆盖。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.main.web-application-type=none", "operate-log.mask.fields[0]=pinCode",
                "operate-log.mask.mask-text=[hidden]"})
class OperateLogBoot3NonWebContextTest {

    private static final String LOG_PREFIX = "operate-log=";
    private static final String APPENDER_NAME = "test-operate-log-non-web";

    private static ListAppender<ILoggingEvent> appender;

    @Autowired
    private ApplicationContext context;

    @BeforeEach
    void attachAppender() {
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
    void contextStartsWithAllComponentsWired() {
        assertNotNull(this.context.getBean(OperateLogAspect.class));
        assertNotNull(this.context.getBean(HttpContextResolver.class));
        assertNotNull(this.context.getBean(ClientIpResolver.class));
        assertNotNull(this.context.getBean(DefaultOperateLogHandler.class));
    }

    @Test
    void aspectStillAppliesToPlainBeanCalls() {
        DemoController controller = this.context.getBean(DemoController.class);

        assertEquals("ok", controller.query("9").get("message"));

        Map<String, Object> record = lastRecord();
        assertNotNull(record, "非 Web 场景仍应产出日志记录");
        assertEquals("query", text(record, "operation"));
        assertTrue(flag(record, "success"));
        // 无请求上下文：HTTP 字段一律为 null，且不得因此报错
        assertTrue(isNull(record, "requestUri"), String.valueOf(record.get("requestUri")));
        assertTrue(isNull(record, "requestMethod"), String.valueOf(record.get("requestMethod")));
        assertTrue(isNull(record, "clientIp"), String.valueOf(record.get("clientIp")));
        assertTrue(isNull(record, "userAgent"), String.valueOf(record.get("userAgent")));
        assertFalse(has(record, "httpStatus"), "httpStatus 已从日志模型中移除: " + record);
        // 业务方法返回值不受影响
        assertEquals("extra-channel", text(child(record, "extra"), "demo"));
    }

    @Test
    void putExtrasUsesPutExtraKeyValidation() {
        OperateLogContext context = new OperateLogContext(null, null, null, null, new Object[0]);
        OperateLogContextHolder.bind(context);
        try {
            Map<String, Object> extras = new LinkedHashMap<String, Object>();
            extras.put(null, "null-key");
            extras.put("", "empty-key");
            extras.put("valid", "value");

            OperateLogContextHolder.putExtras(extras);

            assertEquals(1, context.getExtra().size());
            assertEquals("value", context.getExtra().get("valid"));
        } finally {
            OperateLogContextHolder.unbind();
        }
    }

    @Test
    void resolversReturnNullWithoutRequestContext() {
        HttpContextResolver resolver = this.context.getBean(HttpContextResolver.class);

        HttpContext resolved = resolver.resolve();
        assertNull(resolved, "非 Web 环境 HTTP 上下文必须为 null，而不是抛异常");
        assertNull(this.context.getBean(ClientIpResolver.class).resolve());
    }

    @Test
    void masksJavaAndMvcArgumentNamesWithoutChangingBusinessValues() {
        List<String> values = this.context.getBean(ProtectedLogging.class)
                .namedArguments("visible", "test-password", "test-token", "test-pin", null);

        assertEquals(Arrays.asList("visible", "test-password", "test-token", "test-pin", null), values);
        assertEquals("[\"visible\",\"[hidden]\",\"[hidden]\",\"[hidden]\",null]", text(lastRecord(), "requestBody"));
    }

    @Test
    void masksInterfaceBindingNameOnJdkProxyWithoutChangingBusinessValues() {
        TokenApi proxy = jdkTokenProxy(this.context.getBean(OperateLogAspect.class));

        assertEquals("token-value", proxy.query("token-value"));
        assertEquals("[\"[hidden]\"]", text(lastRecord(), "requestBody"));
    }

    @Test
    void customArgumentMaskerReceivesOriginalArgumentsOnceOnJdkProxy() {
        List<Method> calls = new ArrayList<>();
        List<OperateLogRecord> records = new ArrayList<>();
        SensitiveDataMasker masker = new SensitiveDataMasker() {
            @Override
            public String mask(String content) {
                return content;
            }

            @Override
            public Object[] maskArguments(Method method, Object[] arguments) {
                calls.add(method);
                return new Object[]{!((String) arguments[0]).isEmpty()};
            }
        };
        OperateLogAspect aspect = new OperateLogAspect(records::add, () -> null, () -> null,
                this.context.getBean(OperateLogSerializer.class), masker, this.context.getBean(SpelEngine.class),
                "test", "test", "test", true, this.context.getBean(PayloadPolicy.class), "traceId", 64);
        TokenApi proxy = jdkTokenProxy(aspect);

        assertEquals("token-value", proxy.query("token-value"));
        assertEquals(1, records.size(), "type-aware argument masker must not cause the log record to be dropped");
        assertEquals("[true]", records.get(0).getRequestBody());
        assertEquals(1, calls.size());
        assertSame(TokenService.class, calls.get(0).getDeclaringClass());
    }

    @Test
    void writingAnExceptionMasksTheEntireCredentialAndRethrowsTheSameException() {
        IllegalStateException failure = new IllegalStateException("Authorization: Bearer test-credential");

        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> this.context.getBean(ProtectedLogging.class).fail(failure)));

        Map<String, Object> record = lastRecord();
        assertEquals("Authorization: [hidden]", text(record, "errorMessage"));
        String stack = text(record, "errorStack");
        assertTrue(stack.contains("Authorization: [hidden]"));
        assertFalse(stack.contains("test-credential"));
        assertTrue(stack.contains("\tat "));
    }

    @Test
    void logsIteratorWithoutAdvancingIt() {
        Iterator<String> iterator = Arrays.asList("first", "second").iterator();

        assertSame(iterator, this.context.getBean(ProtectedLogging.class).iterator(iterator));

        Map<String, Object> record = lastRecord();
        assertEquals("[\"<IGNORED:Iterator>\"]", text(record, "requestBody"));
        assertEquals("\"<IGNORED:Iterator>\"", text(record, "responseBody"));
        assertEquals("first", iterator.next());
        assertEquals("second", iterator.next());
    }

    @Test
    void logsDirectAndNestedStreamsWithoutConsumingOrClosingThem() {
        AtomicInteger closes = new AtomicInteger();
        ProtectedLogging service = this.context.getBean(ProtectedLogging.class);
        try (Stream<String> stream = Stream.of("first", "second").onClose(closes::incrementAndGet)) {
            assertSame(stream, service.stream(stream));
            assertEquals("\"<IGNORED:BaseStream>\"", text(lastRecord(), "responseBody"));

            Map<String, Object> wrapper = new LinkedHashMap<>();
            wrapper.put("stream", stream);
            assertSame(wrapper, service.wrapped(wrapper));

            Map<String, Object> record = lastRecord();
            assertEquals("[{\"stream\":\"<IGNORED:BaseStream>\"}]", text(record, "requestBody"));
            assertEquals("{\"stream\":\"<IGNORED:BaseStream>\"}", text(record, "responseBody"));
            assertEquals("<IGNORED:BaseStream>", text(child(child(record, "extra"), "wrapper"), "stream"));
            assertEquals(0, closes.get());
            assertEquals(Arrays.asList("first", "second"), stream.collect(Collectors.toList()));
        }
        assertEquals(1, closes.get());
    }

    @TestConfiguration
    static class ProtectedLoggingConfiguration {
        @Bean
        ProtectedLogging protectedLogging() {
            return new ProtectedLogging();
        }
    }

    static class ProtectedLogging {
        @OperateLog
        public List<String> namedArguments(String visible, String password, @RequestParam("accessToken") String submitted,
                                           String pinCode, String optional) {
            return Arrays.asList(visible, password, submitted, pinCode, optional);
        }

        @OperateLog(recordRequest = false)
        public void fail(RuntimeException failure) {
            throw failure;
        }

        @OperateLog(recordResponse = true)
        public Iterator<String> iterator(Iterator<String> value) {
            return value;
        }

        @OperateLog(recordResponse = true)
        public Stream<String> stream(Stream<String> value) {
            return value;
        }

        @OperateLog(recordResponse = true)
        public Map<String, Object> wrapped(Map<String, Object> wrapper) {
            OperateLogContextHolder.putExtra("wrapper", wrapper);
            return wrapper;
        }
    }

    private static TokenApi jdkTokenProxy(OperateLogAspect aspect) {
        AspectJProxyFactory factory = new AspectJProxyFactory(new TokenService());
        factory.setInterfaces(TokenApi.class);
        factory.setProxyTargetClass(false);
        factory.addAspect(aspect);
        TokenApi proxy = factory.getProxy();
        assertTrue(AopUtils.isJdkDynamicProxy(proxy), proxy.getClass().getName());
        return proxy;
    }

    interface TokenApi {
        String query(@RequestParam("token") String submitted);
    }

    static class TokenService implements TokenApi {
        @OperateLog
        @Override
        public String query(String submitted) {
            return submitted;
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
