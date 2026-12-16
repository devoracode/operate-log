package io.github.devoracode.operatelog.spel;

import io.github.devoracode.operatelog.context.OperateLogContext;
import io.github.devoracode.operatelog.model.HttpContext;
import io.github.devoracode.operatelog.model.Operator;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.expression.Expression;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.common.TemplateParserContext;
import org.springframework.expression.spel.SpelNode;
import org.springframework.expression.spel.ast.Assign;
import org.springframework.expression.spel.ast.OpDec;
import org.springframework.expression.spel.ast.OpInc;
import org.springframework.expression.spel.standard.SpelExpression;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.ReflectiveMethodResolver;
import org.springframework.expression.spel.support.SimpleEvaluationContext;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 默认 SpEL 执行器：表达式问题只影响字段质量，绝不中断日志链路。
 * 总开关 {@code enabled=false} 时零求值（条件恒通过、模板原样输出、求值返回 null）；
 * 单表达式失败按同一方向就地降级，原因以 debug 暴露。
 *
 * <p><b>安全边界</b>：本引擎使用 {@link SimpleEvaluationContext#forReadOnlyDataBinding()}
 * 加只读实例方法解析器：不提供类型引用（{@code T(...)}）、构造函数（{@code new ...}）、
 * bean 引用（{@code @bean}）与静态方法；实例方法只放行 getter（{@code getX} / {@code isX} /
 * {@code hasX}）、注解属性以及 Map / Collection / CharSequence 的只读访问方法，setter 与集合修改
 * 方法（{@code add} / {@code put} / {@code clear} 等）一律拒绝。{@code #operator} / {@code #http}
 * 绑定的是只读快照，表达式无法改写审计字段。
 * 越界表达式求值即失败，按同一降级方向处理（条件通过、模板原样、求值返回 null），不中断日志链路。</p>
 *
 * <p>{@code #context} 绑定的是只读视图 {@code SpelContextView}：保留记录组装所需的状态读取，
 * 但不暴露 {@code joinPoint} / {@code target} / {@code method} 等内部句柄，避免表达式经实例方法
 * 触达业务方法或改写上下文。</p>
 *
 * <p><b>这层边界仍不是 RCE 承诺</b>：本组件不做通用 AST 校验，只在求值前拒绝包含赋值或自增自减
 * （{@code =} / {@code ++} / {@code --}）的表达式；方法侧只按签名放行只读方法，属性访问能力由
 * Spring 的只读数据绑定提供——例如 {@code #p0.class} 走不通，是因为只读属性访问器不把
 * {@code class} 暴露为属性。宿主升级 Spring 若改变属性访问器的能力，边界仍会随之变化。真正的防线是
 * <b>表达式文本只允许来自编译期注解常量</b>（{@code @OperateLog} 的属性值），它由代码结构保证，
 * 而非沙箱。运行时动态注入的表达式仍受上述边界限制，但不具备这层保证。</p>
 */
@Slf4j
public class DefaultSpelEngine implements SpelEngine {
    /**
     * 解析不到参数名时的空数组哨兵，避免后续遍历判空。
     */
    private static final String[] NO_PARAMETER_NAMES = new String[0];
    /**
     * 保留变量名：内置变量与 {@code #pN} / {@code #aN} 位置别名。参数名撞上时以保留名为准，
     * 静默改写 {@code #result} 语义比取不到该参数名危险得多，撞名参数仍可用位置别名取到。
     */
    private static final Set<String> RESERVED_VARIABLE_NAMES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("context", "annotation", "result", "error", "http",
                    "operator", "traceId", "success", "costTime", "startTime", "endTime")));
    private static final Pattern POSITIONAL_VARIABLE_NAME = Pattern.compile("[pa]\\d+");
    private final ExpressionParser parser = new SpelExpressionParser();
    private final DefaultParameterNameDiscoverer parameterNameDiscoverer = new DefaultParameterNameDiscoverer();
    private final boolean enabled;

    public DefaultSpelEngine() {
        this(true);
    }

    public DefaultSpelEngine(boolean enabled) {
        this.enabled = enabled;
    }

    @Override
    public Object evaluate(String expression, OperateLogContext context) {
        if (StringUtils.isBlank(expression)) {
            return null;
        }
        if (!this.enabled) {
            return null;
        }
        try {
            Expression spelExpression = getExpression(expression, false);
            return spelExpression.getValue(createEvaluationContext(context));
        } catch (Throwable ex) {
            // businessId 允许为空：表达式失败降级为 null
            logDegraded("evaluate", ex);
            return null;
        }
    }

    @Override
    public String evaluateTemplate(String template, OperateLogContext context) {
        if (StringUtils.isEmpty(template)) {
            return template;
        }
        if (!this.enabled) {
            // SpEL 关闭：描述输出模板原文，业务不因此丢失语义
            return template;
        }
        try {
            Expression spelExpression = getExpression(template, true);
            return spelExpression.getValue(createEvaluationContext(context), String.class);
        } catch (Throwable ex) {
            // 模板求值失败：输出原文
            logDegraded("evaluateTemplate", ex);
            return template;
        }
    }

    @Override
    public boolean evaluateBoolean(String expression, OperateLogContext context) {
        if (StringUtils.isBlank(expression)) {
            return true;
        }
        if (!this.enabled) {
            return true;
        }
        try {
            Expression spelExpression = getExpression(expression, false);
            Boolean result = spelExpression.getValue(createEvaluationContext(context),
                    Boolean.class);
            return Boolean.TRUE.equals(result);
        } catch (Throwable ex) {
            // 条件求值失败：宁可多记不可漏记，视为通过
            logDegraded("evaluateBoolean", ex);
            return true;
        }
    }

    private void logDegraded(String operation, Throwable ex) {
        log.debug("operate-log: SpEL '{}' failed, degraded (exceptionType={}).",
                operation, ex.getClass().getName());
    }

    private Expression getExpression(String value, boolean template) {
        Expression expression = template
                ? this.parser.parseExpression(value, new TemplateParserContext())
                : this.parser.parseExpression(value);
        rejectWrites(expression);
        return expression;
    }

    private static void rejectWrites(Expression expression) {
        if (!(expression instanceof SpelExpression)) {
            return;
        }
        SpelNode ast = ((SpelExpression) expression).getAST();
        if (ast != null && containsWrite(ast)) {
            // SimpleEvaluationContext 的只读属性访问器不拦列表 / Map 的下标写入，必须在 AST 侧拒绝
            throw new IllegalArgumentException("SpEL write operation is not allowed");
        }
    }

    private static boolean containsWrite(SpelNode node) {
        if (node instanceof Assign || node instanceof OpInc || node instanceof OpDec) {
            return true;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            if (containsWrite(node.getChild(i))) {
                return true;
            }
        }
        return false;
    }

    private SimpleEvaluationContext createEvaluationContext(OperateLogContext context) {
        // forReadOnlyDataBinding() 只装只读属性访问器；方法解析器换成只读白名单，
        // 防止表达式经 setter / add / put 等实例方法改写业务对象与审计字段
        Operator operator = snapshotOperator(context.getOperator());
        HttpContext http = snapshotHttpContext(context.getHttp());
        SimpleEvaluationContext evaluationContext = SimpleEvaluationContext.forReadOnlyDataBinding()
                .withMethodResolvers(new ReadOnlyMethodResolver())
                .build();
        evaluationContext.setVariable("context", new SpelContextView(context, operator, http));
        evaluationContext.setVariable("annotation", context.getAnnotation());
        evaluationContext.setVariable("result", context.getResult());
        evaluationContext.setVariable("error", context.getError());
        evaluationContext.setVariable("http", http);
        evaluationContext.setVariable("operator", operator);
        evaluationContext.setVariable("traceId", context.getTraceId());
        evaluationContext.setVariable("success", context.isSuccess());
        evaluationContext.setVariable("costTime", context.getCostTime());
        evaluationContext.setVariable("startTime", context.getStartTime());
        evaluationContext.setVariable("endTime", context.getEndTime());
        Object[] arguments = context.getArguments();
        for (int i = 0; i < arguments.length; i++) {
            evaluationContext.setVariable("p" + i, arguments[i]);
            evaluationContext.setVariable("a" + i, arguments[i]);
        }
        String[] parameterNames = resolveParameterNames(context.getMethod());
        for (int i = 0; i < parameterNames.length && i < arguments.length; i++) {
            String parameterName = parameterNames[i];
            if (StringUtils.isNotBlank(parameterName) && !isReservedVariableName(parameterName)) {
                evaluationContext.setVariable(parameterName, arguments[i]);
            }
        }
        return evaluationContext;
    }

    private static Operator snapshotOperator(Operator operator) {
        if (operator == null) {
            return null;
        }
        return Operator.builder()
                .userId(operator.getUserId())
                .userAccount(operator.getUserAccount())
                .userName(operator.getUserName())
                .build();
    }

    private static HttpContext snapshotHttpContext(HttpContext http) {
        if (http == null) {
            return null;
        }
        Map<String, String> headers = http.getHeaders();
        return HttpContext.builder()
                .method(http.getMethod())
                .url(http.getUrl())
                .uri(http.getUri())
                .query(http.getQuery())
                .ip(http.getIp())
                .userAgent(http.getUserAgent())
                .headers(headers == null ? null
                        : Collections.unmodifiableMap(new LinkedHashMap<String, String>(headers)))
                .build();
    }

    private static boolean isReservedVariableName(String variableName) {
        return RESERVED_VARIABLE_NAMES.contains(variableName)
                || POSITIONAL_VARIABLE_NAME.matcher(variableName).matches();
    }

    private String[] resolveParameterNames(Method method) {
        if (method == null) {
            return NO_PARAMETER_NAMES;
        }
        String[] discovered = this.parameterNameDiscoverer.getParameterNames(method);
        return discovered == null ? NO_PARAMETER_NAMES : discovered;
    }

    /**
     * 只读实例方法解析器：放行 getter、注解属性与集合 / 字符串的只读访问方法。
     * setter、集合修改和其他实例方法都不解析，等于在方法侧关掉写入口。
     */
    private static final class ReadOnlyMethodResolver extends ReflectiveMethodResolver {
        private ReadOnlyMethodResolver() {
            super(true);
        }

        @Override
        protected boolean isCandidateForInvocation(Method method, Class<?> targetClass) {
            if (!super.isCandidateForInvocation(method, targetClass)) {
                return false;
            }
            // 注解属性是接口方法，读取无副作用；#annotation.operation() 这类显式调用必须保留
            if (isAnnotationAttribute(method, targetClass)) {
                return true;
            }
            String name = method.getName();
            int parameters = method.getParameterCount();
            if (parameters == 0) {
                if ("getClass".equals(name)) {
                    return false;
                }
                if (name.startsWith("get") && name.length() > 3) {
                    return method.getReturnType() != Void.TYPE;
                }
                if (name.startsWith("is") && name.length() > 2) {
                    Class<?> returnType = method.getReturnType();
                    return returnType == boolean.class || returnType == Boolean.class;
                }
                if (name.startsWith("has") && name.length() > 3) {
                    Class<?> returnType = method.getReturnType();
                    return returnType == boolean.class || returnType == Boolean.class;
                }
                if (Map.class.isAssignableFrom(targetClass)) {
                    return "size".equals(name) || "isEmpty".equals(name) || "keySet".equals(name)
                            || "values".equals(name) || "entrySet".equals(name);
                }
                return (Collection.class.isAssignableFrom(targetClass)
                        && ("size".equals(name) || "isEmpty".equals(name)))
                        || (CharSequence.class.isAssignableFrom(targetClass) && "length".equals(name));
            }
            if (parameters == 1) {
                if (Map.class.isAssignableFrom(targetClass)) {
                    return "get".equals(name) || "containsKey".equals(name) || "containsValue".equals(name);
                }
                if (Collection.class.isAssignableFrom(targetClass)) {
                    return "contains".equals(name) || "indexOf".equals(name) || "lastIndexOf".equals(name);
                }
                return CharSequence.class.isAssignableFrom(targetClass)
                        && ("charAt".equals(name) || "contains".equals(name));
            }
            if (parameters == 2) {
                return Map.class.isAssignableFrom(targetClass) && "getOrDefault".equals(name);
            }
            return false;
        }

        private static boolean isAnnotationAttribute(Method method, Class<?> targetClass) {
            if (method.getParameterCount() != 0 || method.getReturnType() == Void.TYPE) {
                return false;
            }
            if (targetClass.isAnnotation()) {
                return true;
            }
            for (Class<?> interfaceClass : targetClass.getInterfaces()) {
                if (interfaceClass.isAnnotation()) {
                    return true;
                }
            }
            return false;
        }
    }
}
