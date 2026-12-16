package io.github.devoracode.operatelog.sanitizer;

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
                    "creditCard",
                    "x-api-key",
                    "x-auth-token",
                    "x-access-token",
                    "proxy-authorization")));
    private static final Set<String> DEFAULT_CANONICAL_FIELDS = canonicalizeFields(DEFAULT_FIELDS);
    private static final PlainTextMasking DEFAULT_PLAIN_TEXT_MASKING =
            new PlainTextMasking(normalizeFields(null), DEFAULT_MASK_TEXT);
    private final Predicate<String> sensitiveFieldMatcher;
    private final String maskText;
    private final JsonPayloadMasking jsonMasking;
    private final QueryParameterMasking queryMasking;
    private final PlainTextMasking plainTextMasking;

    public DefaultSensitiveDataMasker(Set<String> sensitiveFields, String maskText) {
        Set<String> normalizedFields = normalizeFields(sensitiveFields);
        this.sensitiveFieldMatcher = name -> {
            String canonical = canonicalizeFieldName(name);
            return canonical != null && normalizedFields.contains(canonical);
        };
        this.maskText = StringUtils.defaultIfEmpty(maskText, DEFAULT_MASK_TEXT);
        this.jsonMasking = new JsonPayloadMasking(this.sensitiveFieldMatcher, this.maskText);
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

    @Override
    public String maskQuery(String query) {
        return this.queryMasking.mask(query);
    }

    @Override
    public String maskPlainText(String text) {
        return this.plainTextMasking.mask(text);
    }

    static String maskPlainTextWithDefaults(String text) {
        return DEFAULT_PLAIN_TEXT_MASKING.mask(text);
    }

    /**
     * {@link #DEFAULT_FIELDS} 与追加字段取并集；匹配前统一忽略大小写并去掉 {@code _} / {@code -}，
     * 再做精确匹配（非子串）。因此 {@code client_secret} / {@code client-secret} 与
     * {@code clientSecret} 同权。
     */
    private static Set<String> normalizeFields(Set<String> fields) {
        Set<String> normalized = new HashSet<>();
        for (String field : DEFAULT_FIELDS) {
            normalized.add(canonicalizeFieldName(field));
        }
        if (fields == null) {
            return normalized;
        }
        for (String field : fields) {
            if (StringUtils.isNotBlank(field)) {
                normalized.add(canonicalizeFieldName(field));
            }
        }
        return normalized;
    }

    static boolean isDefaultSensitiveField(String name) {
        String canonical = canonicalizeFieldName(name);
        return canonical != null && DEFAULT_CANONICAL_FIELDS.contains(canonical);
    }

    private static Set<String> canonicalizeFields(Set<String> fields) {
        Set<String> canonicalized = new HashSet<>();
        for (String field : fields) {
            canonicalized.add(canonicalizeFieldName(field));
        }
        return canonicalized;
    }

    static String canonicalizeFieldName(String name) {
        if (name == null) {
            return null;
        }
        String lower = StringUtils.lowerCase(name, Locale.ROOT);
        StringBuilder canonical = new StringBuilder(lower.length());
        for (int index = 0; index < lower.length(); index++) {
            char character = lower.charAt(index);
            if (character != '_' && character != '-') {
                canonical.append(character);
            }
        }
        return canonical.toString();
    }
}
