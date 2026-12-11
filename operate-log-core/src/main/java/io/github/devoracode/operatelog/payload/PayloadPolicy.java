package io.github.devoracode.operatelog.payload;

import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.util.ClassUtils;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 载荷防护策略：大字段截断 + 序列化忽略类型过滤。
 *
 * <p>忽略类型按<b>全限定类名</b>匹配父类链与全部接口（含传递接口），配置接口名即可覆盖所有
 * 实现类；命中后替换为 {@code <IGNORED:命中类型短名>}，短名取命中的接口 / 父类而非运行时实现类。
 * 直接构造时按传入集合精确生效；需要内置安全基线时使用 {@link #createWithSafetyDefaults}。</p>
 *
 * <p>截断额度含 {@code ...[truncated]} 标记，各上限 {@code <= 0} 表示不截断；
 * {@code extra} 的限长不走整串截断，而由切面侧按 JSON 长度逐值收缩。</p>
 *
 * @since 1.0.0
 */
public class PayloadPolicy {
    private static final String TRUNCATED_SUFFIX = "...[truncated]";
    private static final List<String> SAFETY_DEFAULT_IGNORED_TYPES = Collections.unmodifiableList(Arrays.asList(
            "javax.servlet.ServletRequest",
            "javax.servlet.ServletResponse",
            "javax.servlet.http.HttpSession",
            "jakarta.servlet.ServletRequest",
            "jakarta.servlet.ServletResponse",
            "jakarta.servlet.http.HttpSession",
            "org.springframework.web.multipart.MultipartFile",
            "org.springframework.validation.BindingResult",
            "org.springframework.web.servlet.ModelAndView",
            "java.security.Principal",
            "org.springframework.security.core.Authentication",
            "org.springframework.security.core.context.SecurityContext",
            "java.io.InputStream",
            "java.io.OutputStream",
            "java.io.Reader",
            "java.io.Writer",
            "java.util.Iterator",
            "java.util.stream.BaseStream",
            "[B"));
    private final PayloadLimits limits;
    private final Set<String> ignoredTypes;

    public PayloadPolicy(int maxRequestLength,
                         int maxResponseLength,
                         int maxErrorLength,
                         int maxExtraLength,
                         Collection<String> ignoredTypes) {
        this(new PayloadLimits(maxRequestLength, maxResponseLength, maxErrorLength, maxExtraLength), ignoredTypes);
    }

    public PayloadPolicy(PayloadLimits limits,
                         Collection<String> ignoredTypes) {
        this.limits = Objects.requireNonNull(limits, "limits");
        this.ignoredTypes = normalize(ignoredTypes);
    }

    public int getMaxErrorLength() {
        return this.limits.getMaxErrorLength();
    }

    public int getMaxExtraLength() {
        return this.limits.getMaxExtraLength();
    }

    /**
     * 创建包含内置序列化防护类型与调用方追加类型的载荷策略。内置防护类型始终生效，
     * 追加项为空或含重复值时仍保留完整安全基线。
     *
     * @param maxRequestLength request 载荷最大字符数
     * @param maxResponseLength response 载荷最大字符数
     * @param maxErrorLength 错误载荷最大字符数
     * @param maxExtraLength extra 载荷最大字符数
     * @param additionalIgnoredTypes 调用方追加的忽略类型，可为 {@code null}
     * @return 合并内置与追加类型后的策略
     */
    public static PayloadPolicy createWithSafetyDefaults(int maxRequestLength,
                                                         int maxResponseLength,
                                                         int maxErrorLength,
                                                         int maxExtraLength,
                                                         Collection<String> additionalIgnoredTypes) {
        return createWithSafetyDefaults(
                new PayloadLimits(maxRequestLength, maxResponseLength, maxErrorLength, maxExtraLength),
                additionalIgnoredTypes);
    }

    /**
     * 创建包含内置序列化防护类型与调用方追加类型的载荷策略。内置防护类型始终生效，
     * 追加项为空或含重复值时仍保留完整安全基线。
     *
     * @param limits 四类载荷长度上限
     * @param additionalIgnoredTypes 调用方追加的忽略类型，可为 {@code null}
     * @return 合并内置与追加类型后的策略
     * @since 1.1.4
     */
    public static PayloadPolicy createWithSafetyDefaults(PayloadLimits limits,
                                                         Collection<String> additionalIgnoredTypes) {
        Set<String> ignoredTypes = new LinkedHashSet<>(SAFETY_DEFAULT_IGNORED_TYPES);
        if (additionalIgnoredTypes != null) {
            ignoredTypes.addAll(additionalIgnoredTypes);
        }
        return new PayloadPolicy(limits, ignoredTypes);
    }

    /**
     * 命中「忽略类型」的参数替换为 {@code <IGNORED:命中类型短名>}（短名取配置命中的接口/父类，非运行时实现类）。
     * 无命中返回原数组；有命中先克隆再替换，不改调用方入参。
     *
     * @param arguments 被拦截方法的实参数组
     * @return 过滤后的实参数组
     */
    public Object[] filterArguments(Object[] arguments) {
        if (ArrayUtils.isEmpty(arguments) || this.ignoredTypes.isEmpty()) {
            return arguments;
        }
        Object[] filtered = arguments;
        for (int i = 0; i < arguments.length; i++) {
            Object argument = arguments[i];
            if (argument == null) {
                continue;
            }
            String ignoredType = resolveIgnoredType(argument.getClass());
            if (ignoredType == null) {
                continue;
            }
            if (filtered == arguments) {
                filtered = arguments.clone();
            }
            filtered[i] = "<IGNORED:" + ClassUtils.getShortName(ignoredType) + ">";
        }
        return filtered;
    }

    /**
     * 命中「忽略类型」的单值替换为 {@code <IGNORED:命中类型短名>}，未命中原样返回同一实例。
     *
     * <p>返回值侧走本方法而非 {@link #filterArguments(Object[])}：{@code byte[]} 虽在忽略名单内，
     * 但直接交给序列化器会被编成 base64 全文，二进制载荷将整份落进日志。</p>
     *
     * @param value 待过滤的单值，可为 {@code null}
     * @return 占位符字符串，或未命中时返回 {@code value} 本身
     * @since 1.1.0
     */
    public Object filterValue(Object value) {
        if (value == null || this.ignoredTypes.isEmpty()) {
            return value;
        }
        String ignoredType = resolveIgnoredType(value.getClass());
        if (ignoredType == null) {
            return value;
        }
        return "<IGNORED:" + ClassUtils.getShortName(ignoredType) + ">";
    }

    /**
     * 按 {@code payload.max-request-length} 截断请求载荷。
     *
     * @param value 待截断文本，可为 {@code null}
     * @return 截断结果；无需截断时原样返回 {@code value}
     */
    public String truncateRequest(String value) {
        return truncate(value, this.limits.getMaxRequestLength());
    }

    /**
     * 按 {@code payload.max-response-length} 截断响应载荷。
     *
     * @param value 待截断文本，可为 {@code null}
     * @return 截断结果；无需截断时原样返回 {@code value}
     */
    public String truncateResponse(String value) {
        return truncate(value, this.limits.getMaxResponseLength());
    }

    /**
     * 按 {@code payload.max-error-length} 截断错误堆栈。
     *
     * @param value 待截断文本，可为 {@code null}
     * @return 截断结果；无需截断时原样返回 {@code value}
     */
    public String truncateErrorStack(String value) {
        return truncate(value, this.limits.getMaxErrorLength());
    }

    /**
     * 按 {@code payload.max-error-length} 截断错误信息，与 {@link #truncateErrorStack(String)} 共用额度。
     *
     * @param value 待截断文本，可为 {@code null}
     * @return 截断结果；无需截断时原样返回 {@code value}
     */
    public String truncateErrorMessage(String value) {
        return truncate(value, this.limits.getMaxErrorLength());
    }

    /**
     * 按最大长度截断。{@code maxLength} 是最终落地字符串的长度上限，
     * 截断标记 {@code ...[truncated]} 计入该额度：{@code maxLength > 0} 时
     * 恒有 {@code result.length() <= maxLength}。
     *
     * <p>边界：{@code null} 原样返回；{@code maxLength <= 0} 不截断；
     * 额度装不下标记时只截不标记。</p>
     *
     * @param value     待截断文本
     * @param maxLength 含截断标记在内的最终长度上限
     * @return 截断结果；无需截断时原样返回 {@code value}
     */
    public static String truncate(String value, int maxLength) {
        return truncate(value, maxLength, false);
    }

    /**
     * 标记采集时已截断的堆栈，即使脱敏后的文本未超限也保留截断信息。
     *
     * @param value 脱敏后的堆栈前缀，可为 {@code null}
     * @param maxLength 含截断标记在内的长度上限，无法容纳标记时只保留前缀
     * @return 可交给 {@link #truncateErrorStack(String)} 继续处理的堆栈
     * @since 1.1.2
     */
    public static String markCapturedStackTruncated(String value, int maxLength) {
        return truncate(value, maxLength, true);
    }

    private static String truncate(String value, int maxLength, boolean sourceTruncated) {
        if (value == null || maxLength <= 0 || (!sourceTruncated && value.length() <= maxLength)) {
            return value;
        }
        String suffix = maxLength < TRUNCATED_SUFFIX.length() ? "" : TRUNCATED_SUFFIX;
        int cutIndex = Math.min(value.length(), maxLength - suffix.length());
        return value.substring(0, safeCutIndex(value, cutIndex, sourceTruncated)).concat(suffix);
    }

    // 采集截断时，当前文本末尾也可能只剩代理对的前半个字符。
    private static int safeCutIndex(String value, int cutIndex, boolean sourceTruncated) {
        if (cutIndex > 0 && (cutIndex < value.length() || sourceTruncated)
                && Character.isHighSurrogate(value.charAt(cutIndex - 1))) {
            return cutIndex - 1;
        }
        return cutIndex;
    }

    private String resolveIgnoredType(Class<?> type) {
        Set<Class<?>> visited = new HashSet<>();
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (this.ignoredTypes.contains(current.getName())) {
                return current.getName();
            }
            String matched = findIgnoredInterface(current, visited);
            if (matched != null) {
                return matched;
            }
        }
        return null;
    }

    private String findIgnoredInterface(Class<?> type, Set<Class<?>> visited) {
        Class<?>[] interfaces = type.getInterfaces();
        for (Class<?> interfaceClass : interfaces) {
            if (!visited.add(interfaceClass)) {
                continue;
            }
            if (this.ignoredTypes.contains(interfaceClass.getName())) {
                return interfaceClass.getName();
            }
            String matched = findIgnoredInterface(interfaceClass, visited);
            if (matched != null) {
                return matched;
            }
        }
        return null;
    }

    private static Set<String> normalize(Collection<String> types) {
        if (types == null || types.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> normalized = new HashSet<>();
        for (String type : types) {
            if (StringUtils.isNotBlank(type)) {
                normalized.add(StringUtils.trim(type));
            }
        }
        return normalized.isEmpty() ? Collections.<String>emptySet() : normalized;
    }
}
