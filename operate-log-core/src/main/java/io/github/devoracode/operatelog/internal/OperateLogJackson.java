package io.github.devoracode.operatelog.internal;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.IOException;
import java.io.Writer;
import java.util.Iterator;
import java.util.stream.BaseStream;

/**
 * 日志组件内部的 JSON 读写工具，共用首次初始化好的 Jackson mapper。
 *
 * <p>该 mapper 独立于宿主 Jackson 配置、不注册为 Spring Bean：注册 {@code JavaTimeModule} 并关闭
 * {@code WRITE_DATES_AS_TIMESTAMPS}（日期输出 ISO-8601），关闭 {@code FAIL_ON_UNKNOWN_PROPERTIES}，
 * 同时挂载把一次性值写成占位符的模块——遇到 {@code Iterator} / {@code BaseStream} 只写
 * {@code <IGNORED:类型>}，不遍历、不关闭，避免日志序列化消费掉宿主的数据流。</p>
 *
 * <p>{@link #readTree(String)} 供脱敏使用，比写出侧更严格：拒绝尾随内容与重复字段名。</p>
 *
 * @since 1.1.3
 */
public final class OperateLogJackson {
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .registerModule(singleUseValueModule());
    private static final ObjectReader TREE_READER = MAPPER.reader()
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    private OperateLogJackson() {
    }

    /**
     * 把值序列化为日志字段使用的 JSON 文本。
     *
     * <p>不使用宿主 ObjectMapper，输出形态由本工具内的 mapper 决定（见类注释）。</p>
     *
     * @param value 待写入日志的值，可为 {@code null}
     * @return JSON 文本
     * @throws JsonProcessingException Jackson 无法序列化该值
     */
    public static String writeValueAsString(Object value) throws JsonProcessingException {
        return MAPPER.writeValueAsString(value);
    }

    /**
     * 把值直接写入字符流，调用方可用有界 {@link Writer} 限制输出长度。
     *
     * <p>写入中途失败时底层流可能已收到部分字符，由调用方决定后续处理。</p>
     *
     * @param writer 接收 JSON 的字符流
     * @param value 待写入日志的值，可为 {@code null}
     * @throws IOException 序列化失败或字符流拒绝写入
     */
    public static void writeValue(Writer writer, Object value) throws IOException {
        MAPPER.writeValue(writer, value);
    }

    /**
     * 把已序列化的载荷解析成可遍历、可修改的 JSON 树，供脱敏定位字段。
     *
     * <p>比写出侧严格：拒绝尾随内容与重复字段名，避免脱敏与后续落地对同一段文本的理解不一致。</p>
     *
     * @param content 已序列化的载荷，调用方保证非 {@code null}
     * @return 可遍历的 JSON 树
     * @throws IOException 无法通过严格 JSON 解析
     */
    public static JsonNode readTree(String content) throws IOException {
        return TREE_READER.readTree(content);
    }

    /**
     * 构造把一次性值写成占位符的模块：{@code Iterator} 与 {@code BaseStream} 只写标记，不遍历、不关闭。
     *
     * @return 已注册两个占位符序列化器的模块
     */
    private static SimpleModule singleUseValueModule() {
        SimpleModule module = new SimpleModule("operate-log-single-use-values");
        module.addSerializer(Iterator.class, placeholderSerializer(Iterator.class));
        module.addSerializer(BaseStream.class, placeholderSerializer(BaseStream.class));
        return module;
    }

    /**
     * 为某个忽略类型生成占位符序列化器，输出 {@code <IGNORED:类型简名>}。
     *
     * @param ignoredType 被忽略的类型，用于拼出占位符短名
     * @return 恒写占位符字符串、不读取值的序列化器
     */
    private static JsonSerializer<Object> placeholderSerializer(Class<?> ignoredType) {
        String marker = "<IGNORED:" + ignoredType.getSimpleName() + ">";
        return new JsonSerializer<Object>() {
            @Override
            public void serialize(Object value, JsonGenerator generator, SerializerProvider provider) throws IOException {
                generator.writeString(marker);
            }
        };
    }
}
