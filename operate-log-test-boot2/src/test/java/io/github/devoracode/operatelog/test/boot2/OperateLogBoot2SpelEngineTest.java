package io.github.devoracode.operatelog.test.boot2;

import io.github.devoracode.operatelog.annotation.OperateLog;
import io.github.devoracode.operatelog.context.OperateLogContext;
import io.github.devoracode.operatelog.model.HttpContext;
import io.github.devoracode.operatelog.model.Operator;
import io.github.devoracode.operatelog.spel.DefaultSpelEngine;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SpEL 引擎回归：默认开启时每次调用重新解析表达式，并发共用一个解析器仍求值正确；
 * 越界表达式求值失败并降级；{@code enabled=false} 时三个入口全部直通。
 */
class OperateLogBoot2SpelEngineTest {

    private static OperateLogContext emptyContext() {
        return new OperateLogContext(null, null, null, null, new Object[0]);
    }

    @Test
    void concurrentEvaluationReturnsCorrectResults() throws Exception {
        DefaultSpelEngine engine = new DefaultSpelEngine(true);
        int threads = 8;
        int iterations = 500;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Callable<Void>> tasks = new ArrayList<Callable<Void>>();
            for (int t = 0; t < threads; t++) {
                tasks.add(() -> {
                    OperateLogContext context = emptyContext();
                    for (int i = 0; i < iterations; i++) {
                        String value = "c" + (i % 32);
                        assertEquals(value, engine.evaluate("'" + value + "'", context));
                    }
                    return null;
                });
            }
            for (Future<Void> future : pool.invokeAll(tasks)) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void templatesAndDegradationUnaffected() {
        DefaultSpelEngine engine = new DefaultSpelEngine(true);
        OperateLogContext context = emptyContext();
        assertNotNull(engine.evaluateTemplate("no-placeholder", context));
        assertEquals("no-placeholder", engine.evaluateTemplate("no-placeholder", context));
        // 语法错误按方向降级：不抛异常，业务链路不受影响
        engine.evaluate("1 +", context);
    }

    /**
     * 越界表达式必须求值失败并降级，不能执行成功。钉的是 README 与 {@link DefaultSpelEngine}
     * javadoc 描述的边界：{@code T(...)} / {@code new} / {@code @bean} 没有对应解析器，而
     * {@code #p0.class} 这条反射链走不通靠的是 Spring 过滤掉 {@link Object} 声明的方法。
     * 本组件没有任何 AST 守卫——宿主升级 Spring 若放宽那条过滤，这里就会变红。
     */
    @Test
    void sandboxBlocksTypeAndReflectionEscapes() {
        DefaultSpelEngine engine = new DefaultSpelEngine(true);
        OperateLogContext context = new OperateLogContext(null, null, null, null,
                new Object[]{"a-value"});
        List<String> escapes = Arrays.asList(
                "T(java.lang.Runtime)",
                "T(java.lang.Runtime).getRuntime()",
                "@java.lang.System",
                "new java.lang.String('x')",
                "#p0.class",
                "#p0.getClass()",
                "#p0.class.forName('java.lang.Runtime')",
                "#p0.class.classLoader");
        for (String escape : escapes) {
            assertNull(engine.evaluate(escape, context), "越界表达式不得求值成功: " + escape);
        }
        // 条件入口按同一方向降级：失败视为通过（宁可多记不可漏记），不抛异常
        assertTrue(engine.evaluateBoolean("#p0.class != null", context));
    }

    @Test
    void contextViewExposesStateWithoutInternalHandles() throws Exception {
        DefaultSpelEngine engine = new DefaultSpelEngine(true);
        Method method = OperateLogBoot2SpelEngineTest.class.getDeclaredMethod(
                "contextViewExposesStateWithoutInternalHandles");
        OperateLogContext context = new OperateLogContext(null, null, method, new Object(), new Object[]{"a-value"});

        assertNull(engine.evaluate("#context.target", context), "#context 不得暴露 target");
        assertNull(engine.evaluate("#context.method", context), "#context 不得暴露 method");
        assertEquals("a-value", engine.evaluate("#context.arguments[0]", context));
    }

    @Test
    void settersAndCollectionMutationsAreRejected() {
        DefaultSpelEngine engine = new DefaultSpelEngine(true);
        Operator operator = Operator.builder().userId("1").userName("before").build();
        List<String> values = new ArrayList<String>(Collections.singletonList("a"));
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("x", "y");
        OperateLogContext context = emptyContext();
        context.setOperator(operator);
        context.setResult(values);
        context.setHttp(HttpContext.builder().method("GET").headers(headers).build());

        assertNull(engine.evaluate("#operator.setUserName('HACKED')", context));
        assertNull(engine.evaluate("#operator.userName = 'HACKED'", context));
        assertEquals("before", operator.getUserName(), "表达式不得改写真实操作人");

        assertNull(engine.evaluate("#http.setMethod('POST')", context));
        assertEquals("GET", context.getHttp().getMethod(), "表达式不得改写真实 HTTP 上下文");

        assertNull(engine.evaluate("#result.add('b')", context));
        assertNull(engine.evaluate("#result.clear()", context));
        assertNull(engine.evaluate("#result[0] = 'changed'", context));
        assertEquals(1, values.size());
        assertEquals("a", values.get(0));

        List<Integer> counters = new ArrayList<Integer>(Collections.singletonList(1));
        OperateLogContext counterContext = new OperateLogContext(null, null, null, null, new Object[0]);
        counterContext.setResult(counters);
        assertNull(engine.evaluate("#result[0]++", counterContext));
        assertNull(engine.evaluate("#result[0]--", counterContext));
        assertEquals(1, counters.get(0).intValue());

        assertNull(engine.evaluate("#http.headers.put('z', 'w')", context));
        assertNull(engine.evaluate("#http.headers['x'] = 'changed'", context));
        assertFalse(headers.containsKey("z"), "表达式不得改写真实请求头");
        assertEquals("y", headers.get("x"));

        assertNull(engine.evaluate("#context.extra.put('k', 'v')", context));
        assertTrue(context.getExtra().isEmpty(), "表达式不得写入 extra");
    }

    @Test
    void getterCallsRemainAvailable() {
        DefaultSpelEngine engine = new DefaultSpelEngine(true);
        Operator operator = Operator.builder().userName("demo").build();
        OperateLogContext context = new OperateLogContext(null, null, null, null,
                new Object[]{new NamedValue()});
        context.setOperator(operator);

        assertEquals("demo", engine.evaluate("#operator.getUserName()", context));
        assertEquals("demo", engine.evaluate("#operator.userName", context));
        assertEquals("named", engine.evaluate("#p0.getName()", context));
        assertEquals("named", engine.evaluate("#p0.name", context));
        assertFalse(engine.evaluateBoolean("#context.hasError()", context));
        assertNull(engine.evaluate("#operator.getClass()", context));
        assertNull(engine.evaluate("#operator.toString()", context));
    }

    @Test
    void documentedReadOnlyCallsRemainAvailable() throws Exception {
        DefaultSpelEngine engine = new DefaultSpelEngine(true);
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("message", "value");
        OperateLogContext context = emptyContext();
        context.setResult(result);

        assertEquals("value", engine.evaluate("#result.get('message')", context));
        assertEquals(1, engine.evaluate("#result.size()", context));
        assertTrue(engine.evaluateBoolean("#result.containsKey('message')", context));

        OperateLog annotation = OperateLogBoot2SpelEngineTest.class
                .getDeclaredMethod("annotatedTarget")
                .getAnnotation(OperateLog.class);
        OperateLogContext annotated = new OperateLogContext(annotation, null, null, null, new Object[0]);
        assertEquals("attr", engine.evaluate("#annotation.operation()", annotated));
    }

    @OperateLog(module = "test", operation = "attr")
    private void annotatedTarget() {
    }

    @Test
    void disabledEnginePassesThroughWithoutEvaluation() {
        DefaultSpelEngine engine = new DefaultSpelEngine(false);
        OperateLogContext context = emptyContext();
        assertNull(engine.evaluate("'v'", context));
        assertEquals("查询用户 #{#userId}", engine.evaluateTemplate("查询用户 #{#userId}", context));
        assertTrue(engine.evaluateBoolean("1 +", context));
    }

    public static class NamedValue {
        public String getName() {
            return "named";
        }
    }
}
