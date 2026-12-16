package io.github.devoracode.operatelog.sanitizer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import io.github.devoracode.operatelog.internal.OperateLogConstants;
import io.github.devoracode.operatelog.internal.OperateLogJackson;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Iterator;
import java.util.Map;
import java.util.function.Predicate;

/**
 * JSON 载荷脱敏：在 Jackson JSON 树上，把命中敏感字段名的节点值替换为替换文本。
 *
 * <p>只按字段名匹配（由外部传入的判定决定），不做启发式识别；对象与数组递归处理，
 * 命中即整棵子树的值被替换。看起来像 JSON 对象 / 数组的字符串节点会在受控深度与长度内
 * 递归解析并脱敏，覆盖 {@code @RequestBody String} 这类多一层字符串封装的载荷。
 * 输入为空串 / 空白 / 整段序列化失败标记时原样返回；解析或回写失败时降级为
 * {@code <MASKED>}，避免明文外泄。</p>
 *
 * @since 1.1.3
 */
final class JsonPayloadMasking {
    private static final Logger LOGGER = LoggerFactory.getLogger(DefaultSensitiveDataMasker.class);
    private static final String INVALID_PAYLOAD = "<MASKED>";
    private static final int MAX_NESTED_TEXT_DEPTH = 8;
    private static final int MAX_NESTED_TEXT_LENGTH = 1024 * 1024;

    private final Predicate<String> sensitiveFieldMatcher;
    private final String maskText;

    JsonPayloadMasking(Predicate<String> sensitiveFieldMatcher, String maskText) {
        this.sensitiveFieldMatcher = sensitiveFieldMatcher;
        this.maskText = maskText;
    }

    /**
     * 脱敏一段 JSON 文本。
     *
     * <p>输入为 {@code null} / 空白 / 整段序列化失败标记（{@code <UNSERIALIZABLE>}）时原样返回；
     * 无命中时也原样返回同一实例。解析或回写失败时降级为 {@code <MASKED>}，只记 debug 不外抛——
     * 脱敏失败不能拖垮业务调用。</p>
     *
     * @param content 已序列化的 JSON 载荷，可为 {@code null}
     * @return 脱敏后的 JSON；无需处理或无命中时原样返回
     */
    String mask(String content) {
        if (StringUtils.isBlank(content) || OperateLogConstants.UNSERIALIZABLE.equals(content)) {
            return content;
        }
        try {
            JsonNode root = OperateLogJackson.readTree(content);
            String rootText = maskNestedText(root, 0);
            if (rootText != null) {
                root = TextNode.valueOf(rootText);
            } else if (!maskNode(root, 0)) {
                return content;
            }
            return OperateLogJackson.writeValueAsString(root);
        } catch (Exception | StackOverflowError ex) {
            LOGGER.debug("operate-log: JSON payload replaced after masking failure (exceptionType={}).",
                    ex.getClass().getName());
            return INVALID_PAYLOAD;
        }
    }

    /**
     * 递归遍历 JSON 树，命中字段名时把值整体替换为替换文本。
     *
     * <p>对象逐字段判断，数组逐元素下沉，其它节点（含 {@code null} 与 missing 节点）不改动。</p>
     *
     * @param node 待遍历的节点，可为 {@code null}
     * @param depth 当前嵌套深度
     * @return 是否发生过替换；据此决定要不要重写整段 JSON
     */
    private boolean maskNode(JsonNode node, int depth) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return false;
        }
        if (node.isObject()) {
            return maskObject((ObjectNode) node, depth);
        }
        if (node.isArray()) {
            ArrayNode array = (ArrayNode) node;
            boolean changed = false;
            for (int index = 0; index < array.size(); index++) {
                JsonNode element = array.get(index);
                String maskedText = maskNestedText(element, depth);
                if (maskedText != null) {
                    array.set(index, TextNode.valueOf(maskedText));
                    changed = true;
                } else {
                    changed |= maskNode(element, depth);
                }
            }
            return changed;
        }
        return false;
    }

    /**
     * 处理对象节点：字段名命中则整值替换，否则递归下沉到字段值。
     *
     * @param object 待处理的对象节点，非 {@code null}
     * @param depth 当前嵌套深度
     * @return 是否发生过替换
     */
    private boolean maskObject(ObjectNode object, int depth) {
        boolean changed = false;
        Iterator<Map.Entry<String, JsonNode>> fields = object.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String name = entry.getKey();
            if (name != null && this.sensitiveFieldMatcher.test(name)) {
                object.set(name, TextNode.valueOf(this.maskText));
                changed = true;
            } else {
                String maskedText = maskNestedText(entry.getValue(), depth);
                if (maskedText != null) {
                    object.set(name, TextNode.valueOf(maskedText));
                    changed = true;
                } else {
                    changed |= maskNode(entry.getValue(), depth);
                }
            }
        }
        return changed;
    }

    /**
     * 把看起来像 JSON 对象 / 数组的字符串节点递归脱敏。
     *
     * <p>深度或长度超过上限时返回 {@code <MASKED>}，避免通过无限嵌套绕过；
     * 看起来像 JSON 但无法解析的文本原样返回 {@code null}，避免把 {@code [hidden]}
     * 这类普通字符串误判成 JSON。只有成功解析并发生替换时才回写。</p>
     *
     * @param node 待检查的节点
     * @param depth 当前嵌套深度
     * @return 脱敏后的内部 JSON 文本；无需处理时返回 {@code null}
     */
    private String maskNestedText(JsonNode node, int depth) {
        if (node == null || !node.isTextual()) {
            return null;
        }
        String text = node.textValue();
        String trimmed = text == null ? null : text.trim();
        if (!looksLikeJson(trimmed)) {
            return null;
        }
        if (depth >= MAX_NESTED_TEXT_DEPTH || text.length() > MAX_NESTED_TEXT_LENGTH) {
            return INVALID_PAYLOAD;
        }
        JsonNode nested;
        try {
            nested = OperateLogJackson.readTree(trimmed);
        } catch (Exception | StackOverflowError ex) {
            return null;
        }
        try {
            String nestedText = maskNestedText(nested, depth + 1);
            JsonNode masked;
            if (nestedText != null) {
                masked = TextNode.valueOf(nestedText);
            } else if (maskNode(nested, depth + 1)) {
                masked = nested;
            } else {
                return null;
            }
            return OperateLogJackson.writeValueAsString(masked);
        } catch (Exception | StackOverflowError ex) {
            return INVALID_PAYLOAD;
        }
    }

    private static boolean looksLikeJson(String text) {
        if (text == null || text.length() < 2) {
            return false;
        }
        char first = text.charAt(0);
        char last = text.charAt(text.length() - 1);
        return (first == '{' && last == '}') || (first == '[' && last == ']');
    }
}
