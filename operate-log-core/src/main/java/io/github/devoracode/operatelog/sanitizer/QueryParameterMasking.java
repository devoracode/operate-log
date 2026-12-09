package io.github.devoracode.operatelog.sanitizer;

import org.apache.commons.lang3.StringUtils;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.function.Predicate;

final class QueryParameterMasking {
    private final Predicate<String> sensitiveFieldMatcher;
    private final String queryMaskText;

    QueryParameterMasking(Predicate<String> sensitiveFieldMatcher, String maskText) {
        this.sensitiveFieldMatcher = sensitiveFieldMatcher;
        this.queryMaskText = urlEncode(maskText);
    }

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
     * 非法编码序列按原样返回，只影响该参数的匹配，不中断整段 query 的脱敏。
     */
    private static String urlDecode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException | IllegalArgumentException ex) {
            return value;
        }
    }

    /**
     * 按 form 编码替换值，使 maskText 含 {@code &} / {@code =} 时仍不破坏 query 结构。
     */
    private static String urlEncode(String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException ex) {
            return value;
        }
    }
}
