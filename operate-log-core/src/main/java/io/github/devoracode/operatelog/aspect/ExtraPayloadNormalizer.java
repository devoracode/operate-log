package io.github.devoracode.operatelog.aspect;

import io.github.devoracode.operatelog.internal.SerializationPlaceholders;
import io.github.devoracode.operatelog.payload.PayloadPolicy;
import io.github.devoracode.operatelog.serializer.OperateLogSerializer;
import org.slf4j.Logger;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.PriorityQueue;

final class ExtraPayloadNormalizer {
    private final OperateLogSerializer serializer;
    private final PayloadPolicy payloadPolicy;
    private final Logger logger;

    ExtraPayloadNormalizer(OperateLogSerializer serializer, PayloadPolicy payloadPolicy, Logger logger) {
        this.serializer = serializer;
        this.payloadPolicy = payloadPolicy;
        this.logger = logger;
    }

    Map<String, Object> normalize(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return null;
        }
        int limit = this.payloadPolicy.getMaxExtraLength();
        // 限长路径的逐条测量同时承担可用性探测，避免复杂对象先完整序列化再重复测量。
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (entry.getKey() != null) {
                Object value = entry.getValue();
                result.put(String.valueOf(entry.getKey()), limit > 0 ? value : toSerializableValue(value));
            }
        }
        if (limit > 0) {
            enforceExtraLimit(result, limit);
        }
        return result.isEmpty() ? null : result;
    }

    private Object toSerializableValue(Object value) {
        if (isSimpleExtraValue(value)) {
            return value;
        }
        String probe = this.serializer.serialize(value);
        if (probe != null && !SerializationPlaceholders.UNSERIALIZABLE.equals(probe)) {
            return value;
        }
        return unserializableValue(value);
    }

    private boolean isSimpleExtraValue(Object value) {
        return value == null || value instanceof String || value instanceof Number
                || value instanceof Boolean || value instanceof Character;
    }

    private Object unserializableValue(Object value) {
        return "<UNSERIALIZABLE:" + value.getClass().getSimpleName() + ">";
    }

    void enforceExtraLimit(Map<String, Object> extra, int limit) {
        PriorityQueue<ExtraEntry> entries = new PriorityQueue<>(
                Math.max(1, extra.size()), (left, right) -> Integer.compare(right.serializedLength, left.serializedLength));
        int serializedLength = 2;
        int entryCount = 0;
        for (Map.Entry<String, Object> entry : extra.entrySet()) {
            ExtraEntry measured = measureExtraEntry(entry.getKey(), entry.getValue());
            if (measured == null) {
                Object value = entry.getValue();
                if (isSimpleExtraValue(value)) {
                    dropExtra(extra, "a simple value could not be serialized");
                    return;
                }
                Object placeholder = unserializableValue(value);
                extra.put(entry.getKey(), placeholder);
                measured = measureExtraEntry(entry.getKey(), placeholder);
                if (measured == null) {
                    dropExtra(extra, "the degraded placeholder could not be serialized");
                    return;
                }
            }
            entries.offer(measured);
            serializedLength += measured.serializedLength - 2;
            entryCount++;
        }
        if (entryCount > 1) {
            serializedLength += entryCount - 1;
        }

        while (serializedLength > limit && !entries.isEmpty()) {
            ExtraEntry largest = entries.poll();
            if (!extra.containsKey(largest.key)) {
                continue;
            }
            int excess = serializedLength - limit;
            if (largest.value instanceof String && largest.serializedValueLength - excess >= 2) {
                String shortened = shortenSerializedString((String) largest.value,
                        largest.serializedValueLength - excess);
                if (shortened != null) {
                    extra.put(largest.key, shortened);
                    String serializedValue = this.serializer.serialize(shortened);
                    int shortenedLength = serializedValue.length();
                    int previousLength = largest.serializedLength;
                    largest.update(shortened, shortenedLength);
                    serializedLength += largest.serializedLength - previousLength;
                    entries.offer(largest);
                    continue;
                }
            }
            extra.remove(largest.key);
            serializedLength = extra.isEmpty() ? 0 : serializedLength - largest.serializedLength + 1;
        }

        if (!extra.isEmpty()) {
            String serialized = this.serializer.serialize(extra);
            if (serialized == null || SerializationPlaceholders.UNSERIALIZABLE.equals(serialized)
                    || serialized.length() > limit) {
                dropExtra(extra, "the limited map still exceeds the configured limit");
            }
        }
    }

    // 整表清空之后记录里的 extra 与「业务方法本来就没写 extra」完全同形，审计方无从分辨，
    // 所以清空必须留痕；否则这段数据就是静默丢失的。
    private void dropExtra(Map<String, Object> extra, String reason) {
        int droppedKeys = extra.size();
        extra.clear();
        try {
            this.logger.warn("operate-log: extra dropped entirely because {}; {} key(s) lost.",
                    reason, droppedKeys);
        } catch (Throwable ignored) {
            // 诊断后端本身也可能失败；不能让它回到业务调用路径。
        }
    }

    private ExtraEntry measureExtraEntry(String key, Object value) {
        String serializedEntry = this.serializer.serialize(Collections.singletonMap(key, value));
        if (serializedEntry == null || SerializationPlaceholders.UNSERIALIZABLE.equals(serializedEntry)) {
            return null;
        }
        int serializedValueLength = 0;
        if (value instanceof String) {
            String serializedValue = this.serializer.serialize(value);
            if (serializedValue == null || SerializationPlaceholders.UNSERIALIZABLE.equals(serializedValue)) {
                return null;
            }
            serializedValueLength = serializedValue.length();
        }
        return new ExtraEntry(key, value, serializedEntry.length(), serializedValueLength);
    }

    private String shortenSerializedString(String value, int maxSerializedLength) {
        int low = 0;
        int high = value.length();
        String shortened = null;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            String candidate = PayloadPolicy.truncate(value, middle);
            String serialized = this.serializer.serialize(candidate);
            if (serialized != null && serialized.length() <= maxSerializedLength) {
                shortened = candidate;
                low = middle + 1;
            } else {
                high = middle - 1;
            }
        }
        return shortened;
    }

    private static final class ExtraEntry {
        private final String key;
        private Object value;
        private int serializedLength;
        private int serializedValueLength;

        private ExtraEntry(String key, Object value, int serializedLength, int serializedValueLength) {
            this.key = key;
            this.value = value;
            this.serializedLength = serializedLength;
            this.serializedValueLength = serializedValueLength;
        }

        private void update(Object value, int serializedValueLength) {
            this.serializedLength += serializedValueLength - this.serializedValueLength;
            this.value = value;
            this.serializedValueLength = serializedValueLength;
        }
    }
}
