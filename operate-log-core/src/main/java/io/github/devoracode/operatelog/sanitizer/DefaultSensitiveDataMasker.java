package io.github.devoracode.operatelog.sanitizer;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.lang3.StringUtils;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 默认脱敏器为 JSON、纯文本和 URL 查询串共用敏感字段与替换文本。
 *
 * <p>JSON 脱敏递归替换命中字段的值，未命中时保留原文，无法安全处理时返回占位符。
 * 需要别的脱敏策略（如手机号部分掩码）时注册自定义 {@link SensitiveDataMasker} bean 覆盖。</p>
 */
public class DefaultSensitiveDataMasker implements SensitiveDataMasker {
    static final String DEFAULT_MASK_TEXT = "******";
    /**
     * 内置默认敏感字段，<b>始终生效</b>：构造时与传入集合取并集，配置无法移除。
     * 免得「只想追加一个字段」的动作静默关掉既有脱敏项——整体替换默认集的代价远大于无法精简。
     */
    public static final Set<String> DEFAULT_FIELDS = Collections.unmodifiableSet(new LinkedHashSet<>(
            Arrays.asList("password",
                    "passwd",
                    "pwd",
                    "token",
                    "accessToken",
                    "refreshToken",
                    "authorization",
                    "cookie",
                    "set-cookie",
                    "secret",
                    "clientSecret",
                    "apiKey",
                    "privateKey",
                    "accessKey",
                    "secretKey",
                    "creditCard")));
    private final Predicate<String> sensitiveFieldMatcher;
    private final String maskText;
    private final JsonPayloadMasking jsonMasking;
    private final QueryParameterMasking queryMasking;
    private final PlainTextMasking plainTextMasking;

    public DefaultSensitiveDataMasker(ObjectMapper objectMapper,
                                      Set<String> sensitiveFields,
                                      String maskText) {
        Set<String> normalizedFields = normalizeFields(sensitiveFields);
        this.sensitiveFieldMatcher = name -> normalizedFields.contains(StringUtils.lowerCase(name, Locale.ROOT));
        this.maskText = StringUtils.defaultIfEmpty(maskText, DEFAULT_MASK_TEXT);
        this.jsonMasking = new JsonPayloadMasking(objectMapper, this.sensitiveFieldMatcher, this.maskText);
        this.queryMasking = new QueryParameterMasking(this.sensitiveFieldMatcher, this.maskText);
        this.plainTextMasking = new PlainTextMasking(normalizedFields, this.maskText);
    }

    @Override
    public String mask(String content) {
        return this.jsonMasking.mask(content);
    }

    @Override
    public Object[] maskArguments(Method method, Object[] arguments) {
        return NamedArgumentMasking.mask(method, arguments, this.sensitiveFieldMatcher, this.maskText);
    }

    /**
     * 按参数名（忽略大小写）掩码 URL query string 的敏感值。参数名先按 form 解码再匹配，
     * 避免 {@code pass%77ord} 之类编码绕过；输出保留原始参数名写法，仅替换值。
     */
    @Override
    public String maskQuery(String query) {
        return this.queryMasking.mask(query);
    }

    /**
     * 纯文本脱敏：按敏感字段名做大小写不敏感的子串搜索，仅在字段名后出现 {@code =} / {@code :}
     * 赋值分隔符时替换对应值，避免把 {@code TokenService} 等标识符误判为敏感值。
     * 覆盖常见异常 message 格式：{@code password=abc123}、{@code token: xyz}、{@code "secret":"val"}。
     */
    @Override
    public String maskPlainText(String text) {
        return this.plainTextMasking.mask(text);
    }

    /**
     * {@link #DEFAULT_FIELDS} 与追加字段取并集；字段名精确匹配（非子串），大小写不敏感。
     */
    private static Set<String> normalizeFields(Set<String> fields) {
        Set<String> normalized = new HashSet<>();
        for (String field : DEFAULT_FIELDS) {
            normalized.add(StringUtils.lowerCase(field, Locale.ROOT));
        }
        if (fields == null) {
            return normalized;
        }
        for (String field : fields) {
            if (StringUtils.isNotBlank(field)) {
                normalized.add(StringUtils.lowerCase(field, Locale.ROOT));
            }
        }
        return normalized;
    }
}
