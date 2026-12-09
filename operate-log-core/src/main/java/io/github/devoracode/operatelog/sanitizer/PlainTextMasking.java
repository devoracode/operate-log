package io.github.devoracode.operatelog.sanitizer;

import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class PlainTextMasking {
    private final Pattern fieldPattern;
    private final String maskText;

    PlainTextMasking(Set<String> sensitiveFields, String maskText) {
        this.fieldPattern = sensitiveFields.isEmpty() ? null : buildFieldPattern(sensitiveFields);
        this.maskText = maskText;
    }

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
            if (valueStart < text.length() && isQuote(text.charAt(valueStart))) {
                quote = text.charAt(valueStart);
                valueStart++;
            }
            int valueEnd = quote == 0 && isCredentialHeader(matcher.group())
                    ? findLineEnd(text, valueStart)
                    : findValueEnd(text, valueStart, quote);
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
            expression.append(Pattern.quote(field));
        }
        return Pattern.compile(expression.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private int findValueEnd(String text, int valueStart, char quote) {
        if (quote != 0) {
            int innerQuote = -1;
            for (int index = valueStart; index < text.length(); index++) {
                char character = text.charAt(index);
                if (character == '\\') {
                    index++;
                } else if (character == quote) {
                    if (index + 1 == text.length() || isValueTerminator(text.charAt(index + 1))) {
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

    private static int findAssignmentSeparator(String text, int nameEnd, int limit) {
        for (int index = nameEnd; index < limit; index++) {
            char character = text.charAt(index);
            if (isAssignmentSeparator(character)) {
                return index;
            }
            if (!Character.isWhitespace(character) && !isQuote(character)) {
                break;
            }
        }
        return -1;
    }

    private static boolean isAssignmentSeparator(char character) {
        return character == '=' || character == ':';
    }

    private static boolean isQuote(char character) {
        return character == '"' || character == '\'';
    }

    private static boolean isCredentialHeader(String field) {
        return "authorization".equalsIgnoreCase(field) || "proxy-authorization".equalsIgnoreCase(field)
                || "cookie".equalsIgnoreCase(field) || "set-cookie".equalsIgnoreCase(field);
    }

    private static int findLineEnd(String text, int start) {
        int end = start;
        while (end < text.length() && text.charAt(end) != '\r' && text.charAt(end) != '\n') {
            end++;
        }
        return end;
    }

    private static boolean isValueTerminator(char character) {
        return Character.isWhitespace(character)
                || character == ',' || character == ';' || character == '&'
                || character == '}' || character == ']' || character == ')';
    }
}
