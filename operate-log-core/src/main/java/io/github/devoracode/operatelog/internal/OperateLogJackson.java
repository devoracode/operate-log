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

/** 日志组件内部的 JSON 读写工具，共用首次使用前配置好的 Jackson mapper。 */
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
     * 序列化为日志字段使用的 JSON 文本。
     *
     * @param value 待写入日志的值
     * @return JSON 文本
     * @throws JsonProcessingException Jackson 无法序列化该值
     */
    public static String writeValueAsString(Object value) throws JsonProcessingException {
        return MAPPER.writeValueAsString(value);
    }

    /**
     * 直接写入字符流，调用方可用有界 Writer 限制输出。
     *
     * @param writer 接收 JSON 的字符流
     * @param value 待写入日志的值
     * @throws IOException 序列化失败或字符流拒绝写入
     */
    public static void writeValue(Writer writer, Object value) throws IOException {
        MAPPER.writeValue(writer, value);
    }

    /**
     * 解析供脱敏的 JSON 树，拒绝尾随内容和重复字段名。
     *
     * @param content 已序列化的载荷
     * @return 可遍历的 JSON 树
     * @throws IOException 无法通过严格 JSON 解析
     */
    public static JsonNode readTree(String content) throws IOException {
        return TREE_READER.readTree(content);
    }

    private static SimpleModule singleUseValueModule() {
        SimpleModule module = new SimpleModule("operate-log-single-use-values");
        module.addSerializer(Iterator.class, placeholderSerializer(Iterator.class));
        module.addSerializer(BaseStream.class, placeholderSerializer(BaseStream.class));
        return module;
    }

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
