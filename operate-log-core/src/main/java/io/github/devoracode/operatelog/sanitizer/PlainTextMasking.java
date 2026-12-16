package io.github.devoracode.operatelog.sanitizer;

import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 纯文本脱敏：在非结构化文本（URL query、响应头、错误堆栈等）中，用正则定位
 * {@code 字段名=值} / {@code 字段名:值} 形态并按需替换值。
 *
 * <p>字段名大小写不敏感，{@code _} / {@code -} 视为等价分隔符，长的字段名优先
 * （避免 {@code password} 被 {@code pass} 抢先命中）。转义 JSON 键（如
 * {@code {\"password\":\"secret\"}}）也按同一规则识别。
 * 值可带单 / 双引号；命中凭证类头（{@code authorization} / {@code cookie} / {@code set-cookie} 等）
 * 时按整行取到行尾，因为其值常含逗号、分号等分隔符。找不到赋值分隔符的裸字段名不改动。
 * 无命中时原样返回同一实例。</p>
 *
 * @since 1.1.3
 */
final class PlainTextMasking {
    private final Pattern fieldPattern;
    private final String maskText;

    PlainTextMasking(Set<String> sensitiveFields, String maskText) {
        this.fieldPattern = sensitiveFields.isEmpty() ? null : buildFieldPattern(sensitiveFields);
        this.maskText = maskText;
    }

    /**
     * 脱敏文本中所有可识别的敏感赋值。
     *
     * <p>输入为 {@code null} / 空白、或未配置任何敏感字段时原样返回；无命中时也原样返回同一实例。
     * 仅在真正命中时才构建 {@link StringBuilder}，未命中的文本零拷贝。</p>
     *
     * @param text 待脱敏文本，可为 {@code null}
     * @return 脱敏后的文本；无需处理或无命中时原样返回
     */
    String mask(String text) {
        if (StringUtils.isBlank(text) || this.fieldPattern == null) {
            return text;
        }
        StringBuilder result = null;
        int lastEnd = 0;
        Matcher matcher = this.fieldPattern.matcher(text);
        while (matcher.find(lastEnd)) {
            if (result == null) {
                result = new StringBuilder(text.length() + 16);
            }
            int separatorIndex = findAssignmentSeparator(text, matcher.end(), text.length());
            if (separatorIndex < 0) {
                result.append(text, lastEnd, matcher.end());
                lastEnd = matcher.end();
                continue;
            }
            int valueStart = separatorIndex + 1;
            while (valueStart < text.length() && (isAssignmentSeparator(text.charAt(valueStart))
                    || Character.isWhitespace(text.charAt(valueStart)))) {
                valueStart++;
            }
            char quote = 0;
            boolean escapedQuote = false;
            int quoteStart = valueStart;
            while (quoteStart + 1 < text.length() && text.charAt(quoteStart) == '\\'
                    && text.charAt(quoteStart + 1) == '\\') {
                quoteStart += 2;
            }
            if (quoteStart + 1 < text.length() && text.charAt(quoteStart) == '\\'
                    && isQuote(text.charAt(quoteStart + 1))) {
                quote = text.charAt(quoteStart + 1);
                escapedQuote = true;
                valueStart = quoteStart + 2;
            } else if (valueStart < text.length() && isQuote(text.charAt(valueStart))) {
                quote = text.charAt(valueStart);
                valueStart++;
            }
            int valueEnd = quote == 0 && isCredentialHeader(matcher.group())
                    ? findLineEnd(text, valueStart)
                    : findValueEnd(text, valueStart, quote, escapedQuote);
            result.append(text, lastEnd, valueStart);
            if (valueEnd > valueStart) {
                result.append(this.maskText);
            }
            lastEnd = Math.max(valueEnd, matcher.end());
        }
        if (result == null) {
            return text;
        }
        result.append(text, lastEnd, text.length());
        return result.toString();
    }

    /**
     * 把字段名集合编译成大小写不敏感的正则，长字段名排在前面以保证最长优先匹配。
     *
     * @param fields 敏感字段名集合，调用方保证非空
     * @return 可匹配任一字段名的正则
     */
    private static Pattern buildFieldPattern(Set<String> fields) {
        List<String> orderedFields = new ArrayList<>(fields);
        orderedFields.sort((left, right) -> {
            int byLength = Integer.compare(right.length(), left.length());
            return byLength != 0 ? byLength : left.compareTo(right);
        });
        StringBuilder expression = new StringBuilder();
        for (String field : orderedFields) {
            if (expression.length() > 0) {
                expression.append('|');
            }
            appendFieldExpression(expression, field);
        }
        return Pattern.compile(expression.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private static void appendFieldExpression(StringBuilder expression, String field) {
        for (int index = 0; index < field.length(); index++) {
            if (index > 0) {
                expression.append("[-_]?");
            }
            char character = field.charAt(index);
            if (Character.isLetterOrDigit(character)) {
                expression.append(character);
            } else {
                expression.append(Pattern.quote(String.valueOf(character)));
            }
        }
    }

    /**
     * 定位值的结束位置。
     *
     * <p>带引号时在成对引号处结束；转义 JSON 的 {@code \"} 也按引号处理。若引号区内出现
     * 「字段名后跟 {@code =} / {@code :}」的嵌套赋值，
     * 视为引号未真正闭合，返回文本末尾（宁可多脱敏一段，也不放过后续紧跟的明文赋值）。
     * 不带引号时取到第一个值终止符（空白、逗号、分号、{@code &}，以及右花括号 / 右中括号 / 右圆括号）为止。</p>
     *
     * @param text 完整文本
     * @param valueStart 值起始下标
     * @param quote 引号字符；{@code 0} 表示无引号
     * @param escapedQuote 引号是否以 {@code \"} 形式出现
     * @return 值的结束下标
     */
    private int findValueEnd(String text, int valueStart, char quote, boolean escapedQuote) {
        if (quote != 0) {
            int innerQuote = -1;
            for (int index = valueStart; index < text.length(); index++) {
                char character = text.charAt(index);
                if (character == '\\' && index + 1 < text.length()) {
                    if (escapedQuote && text.charAt(index + 1) == quote && isClosingQuote(text, index + 1)) {
                        return hasNestedAssignment(text, valueStart, innerQuote, index) ? text.length() : index;
                    }
                    index++;
                    continue;
                }
                if (!escapedQuote && character == quote) {
                    if (isClosingQuote(text, index)) {
                        return hasNestedAssignment(text, valueStart, innerQuote, index) ? text.length() : index;
                    }
                    innerQuote = index;
                }
            }
            return text.length();
        }
        int valueEnd = valueStart;
        while (valueEnd < text.length() && !isValueTerminator(text.charAt(valueEnd))) {
            valueEnd++;
        }
        return valueEnd;
    }

    /**
     * 判断引号区内是否还存在「字段名 + 赋值分隔符」的嵌套赋值。
     *
     * @param text 完整文本
     * @param valueStart 值起始下标
     * @param innerQuote 引号区内已见过的引号位置；{@code -1} 表示尚无
     * @param quoteEnd 当前引号位置
     * @return 存在嵌套赋值返回 {@code true}
     */
    private boolean hasNestedAssignment(String text, int valueStart, int innerQuote, int quoteEnd) {
        Matcher fieldMatcher = this.fieldPattern.matcher(text);
        fieldMatcher.region(valueStart, quoteEnd);
        while (fieldMatcher.find()) {
            boolean quoteMayCloseFieldName = innerQuote >= valueStart && innerQuote < fieldMatcher.start();
            int separatorLimit = quoteMayCloseFieldName ? text.length() : quoteEnd;
            if (findAssignmentSeparator(text, fieldMatcher.end(), separatorLimit) >= 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * 从字段名之后跳过空白与引号，找到第一个赋值分隔符。
     *
     * @param text 完整文本
     * @param nameEnd 字段名结束下标
     * @param limit 扫描上界（不含）
     * @return 分隔符下标；越界或先遇到其它非空字符时返回 {@code -1}
     */
    private static int findAssignmentSeparator(String text, int nameEnd, int limit) {
        for (int index = nameEnd; index < limit; index++) {
            char character = text.charAt(index);
            if (isAssignmentSeparator(character)) {
                return index;
            }
            if (character == '\\' && index + 1 < limit && isQuote(text.charAt(index + 1))) {
                index++;
                continue;
            }
            if (!Character.isWhitespace(character) && !isQuote(character)) {
                break;
            }
        }
        return -1;
    }

    /**
     * 判断字符是否为赋值分隔符。
     *
     * @param character 待判定字符
     * @return 是 {@code =} 或 {@code :} 返回 {@code true}
     */
    private static boolean isAssignmentSeparator(char character) {
        return character == '=' || character == ':';
    }

    /**
     * 判断字符是否为引号。
     *
     * @param character 待判定字符
     * @return 是单引号或双引号返回 {@code true}
     */
    private static boolean isQuote(char character) {
        return character == '"' || character == '\'';
    }

    private static boolean isClosingQuote(String text, int quoteIndex) {
        return quoteIndex + 1 == text.length() || isValueTerminator(text.charAt(quoteIndex + 1));
    }

    /**
     * 判断字段名是否为「值可含分隔符」的凭证类头，这类头需要按整行取到行尾。
     *
     * @param field 字段名
     * @return 属于 {@code authorization} / {@code proxy-authorization} / {@code cookie} /
     *         {@code set-cookie} 返回 {@code true}
     */
    private static boolean isCredentialHeader(String field) {
        String canonical = DefaultSensitiveDataMasker.canonicalizeFieldName(field);
        return "authorization".equals(canonical) || "proxyauthorization".equals(canonical)
                || "cookie".equals(canonical) || "setcookie".equals(canonical);
    }

    /**
     * 定位从 {@code start} 起最近的行尾（{@code \r} 或 {@code \n} 之前）。
     *
     * @param text 完整文本
     * @param start 起始下标
     * @return 行尾下标；无换行时为文本长度
     */
    private static int findLineEnd(String text, int start) {
        int end = start;
        while (end < text.length() && text.charAt(end) != '\r' && text.charAt(end) != '\n') {
            end++;
        }
        return end;
    }

    /**
     * 判断字符是否为无引号值的终止符。
     *
     * @param character 待判定字符
     * @return 空白、逗号、分号、{@code &} 或右花括号 / 右中括号 / 右圆括号之一返回 {@code true}
     */
    private static boolean isValueTerminator(char character) {
        return Character.isWhitespace(character)
                || character == ',' || character == ';' || character == '&'
                || character == '}' || character == ']' || character == ')';
    }
}
