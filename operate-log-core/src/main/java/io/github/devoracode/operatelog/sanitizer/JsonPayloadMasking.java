package io.github.devoracode.operatelog.sanitizer;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import io.github.devoracode.operatelog.internal.SerializationPlaceholders;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Iterator;
import java.util.Map;
import java.util.function.Predicate;

final class JsonPayloadMasking {
    private static final Logger LOGGER = LoggerFactory.getLogger(DefaultSensitiveDataMasker.class);
    private static final String INVALID_PAYLOAD = "<MASKED>";

    private final ObjectMapper objectMapper;
    private final ObjectReader treeReader;
    private final Predicate<String> sensitiveFieldMatcher;
    private final String maskText;

    JsonPayloadMasking(ObjectMapper objectMapper, Predicate<String> sensitiveFieldMatcher, String maskText) {
        this.objectMapper = objectMapper;
        this.treeReader = objectMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
        this.sensitiveFieldMatcher = sensitiveFieldMatcher;
        this.maskText = maskText;
    }

    String mask(String content) {
        if (StringUtils.isBlank(content) || SerializationPlaceholders.UNSERIALIZABLE.equals(content)) {
            return content;
        }
        try {
            JsonNode root = this.treeReader.readTree(content);
            if (!maskNode(root)) {
                return content;
            }
            return this.objectMapper.writeValueAsString(root);
        } catch (Exception | StackOverflowError ex) {
            LOGGER.debug("operate-log: JSON payload replaced after masking failure (exceptionType={}).",
                    ex.getClass().getName());
            return INVALID_PAYLOAD;
        }
    }

    /**
     * 递归遍历 {@link JsonNode} 树，命中字段名时将值替换为 maskText。
     *
     * @return 是否发生过替换，据此决定要不要重写整段 JSON
     */
    private boolean maskNode(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return false;
        }
        if (node.isObject()) {
            return maskObject((ObjectNode) node);
        }
        if (node.isArray()) {
            boolean changed = false;
            for (JsonNode element : node) {
                changed |= maskNode(element);
            }
            return changed;
        }
        return false;
    }

    private boolean maskObject(ObjectNode object) {
        boolean changed = false;
        Iterator<Map.Entry<String, JsonNode>> fields = object.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String name = entry.getKey();
            if (name != null && this.sensitiveFieldMatcher.test(name)) {
                object.set(name, TextNode.valueOf(this.maskText));
                changed = true;
            } else {
                changed |= maskNode(entry.getValue());
            }
        }
        return changed;
    }
}
