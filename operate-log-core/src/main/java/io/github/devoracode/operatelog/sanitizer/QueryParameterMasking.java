package io.github.devoracode.operatelog.sanitizer;

import org.apache.commons.lang3.StringUtils;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.function.Predicate;

/**
 * query 参数脱敏：按 {@code name=value} 逐对处理，命中敏感名的值替换为编码后的替换文本。
 *
 * <p>参数名先按 {@code application/x-www-form-urlencoded} 解码再匹配，因此编码形式与明文同名都能命中；
 * 替换文本会再编码，避免含 {@code &} / {@code =} 时破坏 query 结构。无名参数（如 {@code =value}）
 * 与无值参数原样保留。无命中时原样返回同一实例。</p>
 *
 * @since 1.1.3
 */
final class QueryParameterMasking {
    private final Predicate<String> sensitiveFieldMatcher;
    private final String queryMaskText;

    QueryParameterMasking(Predicate<String> sensitiveFieldMatcher, String maskText) {
        this.sensitiveFieldMatcher = sensitiveFieldMatcher;
        this.queryMaskText = urlEncode(maskText);
    }

    /**
     * 脱敏 query 中命中的参数值。
     *
     * <p>输入为 {@code null} / 空白时原样返回；无命中时也原样返回同一实例。</p>
     *
     * @param query 原始 query 串，可为 {@code null}
     * @return 脱敏后的 query；无需处理或无命中时原样返回
     */
    String mask(String query) {
        if (StringUtils.isBlank(query)) {
            return query;
        }
        StringBuilder result = new StringBuilder(query.length());
        boolean changed = false;
        String[] pairs = query.split("&", -1);
        for (int index = 0; index < pairs.length; index++) {
            if (index > 0) {
                result.append('&');
            }
            String pair = pairs[index];
            int separatorIndex = pair.indexOf('=');
            // 无名参数（如 "=value"）或无值参数（无 '='），不参与脱敏，原样保留
            if (separatorIndex > 0) {
                String name = pair.substring(0, separatorIndex);
                String decodedName = urlDecode(name);
                if (this.sensitiveFieldMatcher.test(decodedName)) {
                    result.append(name).append('=').append(this.queryMaskText);
                    changed = true;
                    continue;
                }
            }
            result.append(pair);
        }
        return changed ? result.toString() : query;
    }

    /**
     * 按 {@code application/x-www-form-urlencoded} 解码参数名，使编码形式与明文同名命中。
     *
     * @param value 编码后的参数名
     * @return 解码结果；非法编码序列按原样返回，只影响该参数的匹配，不中断整段 query 的脱敏
     */
    private static String urlDecode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException | IllegalArgumentException ex) {
            return value;
        }
    }

    /**
     * 按 form 编码替换值，使替换文本含 {@code &} / {@code =} 时仍不破坏 query 结构。
     *
     * @param value 待编码的替换文本
     * @return 编码结果；编码器不可用时原样返回
     */
    private static String urlEncode(String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException ex) {
            return value;
        }
    }
}
