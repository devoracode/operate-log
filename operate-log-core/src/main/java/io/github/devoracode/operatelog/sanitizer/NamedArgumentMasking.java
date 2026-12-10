package io.github.devoracode.operatelog.sanitizer;

import io.github.devoracode.operatelog.context.OperateLogContext;
import io.github.devoracode.operatelog.context.OperateLogContextHolder;
import org.aspectj.lang.Signature;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.core.annotation.AnnotationUtils;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 命名入参脱敏：按参数名或 MVC 绑定注解名判断入参是否敏感，命中则整值替换。
 *
 * <p>同时读取两套方法签名：切面传入的目标方法（JDK 动态代理下通常是实现类的 most-specific 方法），
 * 以及 join point 上的被调方法（代理下是接口方法）。这样「实现类参数名不可识别、但接口方法标了
 * {@code @RequestParam("token")} 等绑定名」时仍能命中（1.1.3 起）。</p>
 *
 * @since 1.1.2
 */
final class NamedArgumentMasking {
    private static final Parameter[] NO_PARAMETERS = new Parameter[0];
    private static final Set<String> NAMED_BINDINGS = new HashSet<>(Arrays.asList(
            "org.springframework.web.bind.annotation.RequestParam",
            "org.springframework.web.bind.annotation.RequestHeader",
            "org.springframework.web.bind.annotation.CookieValue",
            "org.springframework.web.bind.annotation.PathVariable",
            "org.springframework.web.bind.annotation.MatrixVariable",
            "org.springframework.web.bind.annotation.RequestPart"));

    private NamedArgumentMasking() {
    }

    /**
     * 把命中的入参替换为 {@code replacement}。
     *
     * <p>逐个参数判断：参数名可识别且命中，或标注了命名绑定注解且其 {@code name} / {@code value}
     * 命中，即视为敏感。无命中返回原数组，有命中先克隆再替换，不改调用方入参；
     * {@code null} 实参不参与替换（无内容可脱敏）。</p>
     *
     * @param method 切面解析出的目标方法，可为 {@code null}
     * @param arguments 被拦截方法的实参数组，可为 {@code null}
     * @param isSensitive 字段名命中判断
     * @param replacement 替换文本
     * @return 替换后的实参数组；无命中时返回原数组
     */
    static Object[] mask(Method method, Object[] arguments, Predicate<String> isSensitive, String replacement) {
        if (method == null || arguments == null || arguments.length == 0) {
            return arguments;
        }
        Parameter[] parameters = method.getParameters();
        Parameter[] invokedParameters = getInvokedParameters(method, arguments);
        Object[] masked = arguments;
        for (int index = 0; index < parameters.length && index < arguments.length; index++) {
            if (arguments[index] != null && (matches(parameters[index], isSensitive)
                    || (index < invokedParameters.length && matches(invokedParameters[index], isSensitive)))) {
                if (masked == arguments) {
                    masked = arguments.clone();
                }
                masked[index] = replacement;
            }
        }
        return masked;
    }

    /**
     * 取 join point 上被调方法的参数列表，用于补齐代理接口方法上的绑定注解。
     *
     * <p>仅当上下文与本次调用同源（同一实参数组、同一方法）且能取到 {@link MethodSignature} 时才返回，
     * 否则返回空数组——避免把别的调用的参数注解错配到当前入参。</p>
     *
     * @param targetMethod 切面解析出的目标方法
     * @param arguments 被拦截方法的实参数组
     * @return 被调方法的参数列表；不可用时返回空数组
     */
    private static Parameter[] getInvokedParameters(Method targetMethod, Object[] arguments) {
        OperateLogContext context = OperateLogContextHolder.current();
        if (context == null || context.getArguments() != arguments || !targetMethod.equals(context.getMethod())
                || context.getJoinPoint() == null) {
            return NO_PARAMETERS;
        }
        Signature signature = context.getJoinPoint().getSignature();
        if (!(signature instanceof MethodSignature)) {
            return NO_PARAMETERS;
        }
        Method invokedMethod = ((MethodSignature) signature).getMethod();
        return invokedMethod == null || targetMethod.equals(invokedMethod)
                ? NO_PARAMETERS : invokedMethod.getParameters();
    }

    /**
     * 判断单个参数是否敏感：先看可识别的参数名，再看命名绑定注解的 {@code name} / {@code value}。
     *
     * @param parameter 待判定的参数
     * @param isSensitive 字段名命中判断
     * @return 敏感返回 {@code true}
     */
    private static boolean matches(Parameter parameter, Predicate<String> isSensitive) {
        if (parameter.isNamePresent() && isSensitive.test(parameter.getName())) {
            return true;
        }
        for (Annotation annotation : parameter.getAnnotations()) {
            if (NAMED_BINDINGS.contains(annotation.annotationType().getName())
                    && (matchesAlias(annotation, "name", isSensitive)
                    || matchesAlias(annotation, "value", isSensitive))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断注解某个属性上的绑定名是否命中。
     *
     * @param annotation 命名绑定注解
     * @param attribute 属性名（{@code name} 或 {@code value}）
     * @param isSensitive 字段名命中判断
     * @return 属性为非空字符串且命中返回 {@code true}
     */
    private static boolean matchesAlias(Annotation annotation, String attribute, Predicate<String> isSensitive) {
        Object binding = AnnotationUtils.getValue(annotation, attribute);
        return binding instanceof String && !((String) binding).isEmpty() && isSensitive.test((String) binding);
    }
}
