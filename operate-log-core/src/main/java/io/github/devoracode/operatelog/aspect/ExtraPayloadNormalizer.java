package io.github.devoracode.operatelog.aspect;

import io.github.devoracode.operatelog.internal.OperateLogConstants;
import io.github.devoracode.operatelog.payload.PayloadPolicy;
import io.github.devoracode.operatelog.serializer.OperateLogSerializer;
import org.slf4j.Logger;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * {@code extra} 载荷规范化器：把业务写入的 {@code Map<String, Object>} 整理成可安全序列化、
 * 且不超过配置上限的形态，供日志记录落地。
 *
 * <p>先按键规范化，再按 {@code operate-log.payload.max-extra-length} 决定后续处理：</p>
 * <ul>
 *   <li>上限 {@code <= 0}（不截断）：仅逐个值做可用性探测，无法序列化的值替换成
 *       {@code <UNSERIALIZABLE:类型>} 占位符。</li>
 *   <li>上限 {@code > 0}：值原样交给 {@link #enforceExtraLimit}，按序列化后的 JSON 字符数收缩——
 *       优先二分截短最长的字符串值，装不下再移除非字符串值，整表仍超限才清空并告警。</li>
 * </ul>
 *
 * <p>键为 {@code null} 的条目丢弃，其余键经 {@code String.valueOf} 转成字符串，因此
 * 底层键 {@code 1} 与 {@code "1"} 会归并到同一项、后写入者覆盖先写入者。输入为
 * {@code null}、空表，或规范化后无可用条目时返回 {@code null}（与「业务未写 extra」同形）。</p>
 *
 * <p>本类不抛异常：序列化失败一律降级为占位符或丢弃，诊断只经注入的 {@link Logger} 发出。</p>
 *
 * @since 1.1.3
 */
final class ExtraPayloadNormalizer {
    private final OperateLogSerializer serializer;
    private final PayloadPolicy payloadPolicy;
    private final Logger logger;

    ExtraPayloadNormalizer(OperateLogSerializer serializer, PayloadPolicy payloadPolicy, Logger logger) {
        this.serializer = serializer;
        this.payloadPolicy = payloadPolicy;
        this.logger = logger;
    }

    /**
     * 规范化 {@code extra} 并施加长度上限。
     *
     * <p>输入为 {@code null} 或空表时返回 {@code null}；否则丢弃 {@code null} 键，
     * 其余键转为字符串后按 {@code max-extra-length} 决定是否截断（见类注释）。</p>
     *
     * <p>返回新建的 {@code LinkedHashMap}，不修改入参；迭代顺序与入参一致，
     * 键归并后只保留最后一个值。</p>
     *
     * <pre>{@code
     * normalize(null)             = null
     * normalize(emptyMap)         = null
     * normalize({userId=1})       = {userId=1}                     // 值可序列化
     * normalize({cycle=selfRef})  = {cycle=<UNSERIALIZABLE:Node>}  // 值不可序列化
     * }</pre>
     *
     * @param source 业务写入的 {@code extra} 原始表，允许 {@code null}
     * @return 规范化后的表；无可用条目时为 {@code null}
     */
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

    /**
     * 返回可安全落入 {@code extra} 的值：简单值原样返回，其余先试序列化。
     *
     * <p>简单值（见 {@link #isSimpleExtraValue}）必定可序列化，不做探测；其余值试序列化，
     * 只要结果非 {@code null} 且不是 {@code <UNSERIALIZABLE>} 就保留原对象（不换成字符串），
     * 否则降级为 {@link #unserializableValue} 占位符。</p>
     *
     * @param value 待判定的值，允许 {@code null}
     * @return 原值，或不可序列化时的占位符
     */
    private Object toSerializableValue(Object value) {
        if (isSimpleExtraValue(value)) {
            return value;
        }
        String probe = this.serializer.serialize(value);
        if (probe != null && !OperateLogConstants.UNSERIALIZABLE.equals(probe)) {
            return value;
        }
        return unserializableValue(value);
    }

    /**
     * 判断值是否属于无需探测即可序列化的简单类型。
     *
     * <p>覆盖 {@code null}、{@link String}、{@link Number}、{@link Boolean} 与
     * {@link Character}；这些类型经 Jackson 写出不会失败，可跳过试序列化。</p>
     *
     * @param value 待判定的值，允许 {@code null}
     * @return 属于简单类型返回 {@code true}
     */
    private boolean isSimpleExtraValue(Object value) {
        return value == null || value instanceof String || value instanceof Number
                || value instanceof Boolean || value instanceof Character;
    }

    /**
     * 构造不可序列化值的占位符，形如 {@code <UNSERIALIZABLE:类型>}。
     *
     * <p>类型取 {@link Class#getSimpleName()}（匿名类为空串），与整段载荷失败标记
     * {@link OperateLogConstants#UNSERIALIZABLE}（无类型后缀）区分。</p>
     *
     * @param value 不可序列化的值，调用方保证非 {@code null}
     * @return 占位符字符串
     */
    private Object unserializableValue(Object value) {
        return "<UNSERIALIZABLE:" + value.getClass().getSimpleName() + ">";
    }

    /**
     * 收缩 {@code extra}，使整表序列化后的 JSON 字符数不超过 {@code limit}。
     *
     * <p>先逐项测量序列化长度（顺带完成可用性探测），并计入外层 {@code {}} 的两个字符与
     * 条目间的逗号。随后反复取出当前最长的条目：字符串值在剩余额度内二分截短
     * （见 {@link #shortenSerializedString}），非字符串值直接移除，字符串连最短占位都放不下时同样移除。
     * 循环结束后若整表仍超限或无法序列化，则整表清空（见 {@link #dropExtra}）。</p>
     *
     * <p>本方法就地修改 {@code extra}，返回时其内容可能已被清空，调用方需自行判断。</p>
     *
     * @param extra 待收缩的表，非 {@code null}
     * @param limit JSON 字符数上限，调用方保证 {@code > 0}
     */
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
            if (serialized == null || OperateLogConstants.UNSERIALIZABLE.equals(serialized)
                    || serialized.length() > limit) {
                dropExtra(extra, "the limited map still exceeds the configured limit");
            }
        }
    }

    /**
     * 清空 {@code extra} 并告警，同时记录丢失的键数。
     *
     * <p>整表清空之后，记录里的 {@code extra} 与「业务方法本来就没写 extra」完全同形，
     * 审计方无从分辨，所以清空必须留痕；否则这段数据就是静默丢失的。</p>
     *
     * <p>告警自身失败时静默吞掉——诊断后端出错不能回到业务调用路径。</p>
     *
     * @param extra 待清空的表，非 {@code null}
     * @param reason 触发清空的原因，随告警输出便于定位
     */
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

    /**
     * 测量单个条目的序列化长度，并顺带完成可用性探测。
     *
     * <p>以单条目对象 {@code {key: value}} 的序列化结果为准（据此可反推整表长度）；
     * 值为字符串时额外测量其单独序列化后的长度，供截短逻辑计算可用额度。
     * 任一步返回 {@code null} 或 {@code <UNSERIALIZABLE>} 时返回 {@code null}，
     * 表示该条目无法安全落地。</p>
     *
     * @param key 条目键，非 {@code null}
     * @param value 条目值，允许 {@code null}
     * @return 测量结果；不可序列化时为 {@code null}
     */
    private ExtraEntry measureExtraEntry(String key, Object value) {
        String serializedEntry = this.serializer.serialize(Collections.singletonMap(key, value));
        if (serializedEntry == null || OperateLogConstants.UNSERIALIZABLE.equals(serializedEntry)) {
            return null;
        }
        int serializedValueLength = 0;
        if (value instanceof String) {
            String serializedValue = this.serializer.serialize(value);
            if (serializedValue == null || OperateLogConstants.UNSERIALIZABLE.equals(serializedValue)) {
                return null;
            }
            serializedValueLength = serializedValue.length();
        }
        return new ExtraEntry(key, value, serializedEntry.length(), serializedValueLength);
    }

    /**
     * 二分搜索 {@code value} 的最长前缀，使其序列化后不超过 {@code maxSerializedLength}。
     *
     * <p>每轮用 {@link PayloadPolicy#truncate(String, int)} 生成候选并序列化实测，
     * 因此截断标记与转义字符都计入长度。连长度为 0 的候选都放不下时返回 {@code null}。</p>
     *
     * @param value 待截短的字符串，非 {@code null}
     * @param maxSerializedLength 序列化后允许的最大字符数
     * @return 满足长度的最长截断结果；无法满足时为 {@code null}
     */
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

    /**
     * 收缩过程中在优先队列里维护的单个条目，按序列化长度让最大者优先出队。
     */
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
