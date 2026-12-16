package io.github.devoracode.operatelog.boot;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 操作日志配置属性（前缀 {@code operate-log}）。这里的注释即 IDE 在 application.yml
 * 中的悬停提示，逐项语义与默认值另见 README「配置参考」。
 */
@Data
@ConfigurationProperties(prefix = "operate-log")
public class OperateLogProperties {

    /** 总开关；关闭后不注册任何 bean，切面也不织入。 */
    private boolean enabled = true;

    /** 应用名称，便于多应用共用日志库时区分。 */
    private String application = "";

    /** 运行环境，如 dev / test / prod。 */
    private String environment = "";

    /** 应用版本号。 */
    private String version = "";

    /** traceId 的 MDC key；只读不写，取不到值时 traceId 为 null（Micrometer 常见 traceId，OTel 桥接常见 trace_id）。 */
    private String traceIdMdcKey = "traceId";

    /** HTTP 请求采集配置。 */
    private Http http = new Http();

    /** 敏感数据脱敏配置。 */
    private Mask mask = new Mask();

    /** 载荷防护配置。 */
    private Payload payload = new Payload();

    public OperateLogProperties() {
    }

    @Data
    public static class Http {

        /** 是否信任反向代理头；代理不可信时开启会被客户端伪造 IP。 */
        private boolean trustProxy;

        /** 是否采集完整请求头（脱敏后写入 requestHeaders）。 */
        private boolean captureHeaders;

        public Http() {
        }
    }

    @Data
    public static class Mask {

        /**
         * 是否启用脱敏。默认关闭——宿主若已有一套自己的脱敏方案，默认开启只会造成重复处理并让日志
         * 可读性下降；需要本组件兜底时显式置 {@code true}。
         */
        private boolean enabled = false;

        /** 命中字段的替换文本。 */
        private String maskText = "******";

        /**
         * 在默认字段之外<b>追加</b>的敏感字段名，匹配忽略大小写并忽略 {@code _} / {@code -}。与
         * {@link io.github.devoracode.operatelog.sanitizer.DefaultSensitiveDataMasker#DEFAULT_FIELDS}
         * 内置 20 项取并集生效：默认字段始终脱敏，配置无法移除。
         */
        private Set<String> fields = new LinkedHashSet<>();

        public Mask() {
        }
    }

    @Data
    public static class Payload {

        /** 默认序列化器单次 JSON 写出预算（字符），<=0 不限；独立于最终字段长度上限，也参与 extra 的逐条可用性探测。 */
        private int maxSerializationLength = 0;

        /** requestBody / requestHeaders / requestQuery / userAgent 最大字符数（含截断标记），<=0 不截断。 */
        private int maxRequestLength = 0;

        /** responseBody 最大字符数（含截断标记），<=0 不截断。 */
        private int maxResponseLength = 0;

        /** errorStack / errorMessage 最大字符数（含截断标记），<=0 不截断。 */
        private int maxErrorLength = 0;

        /** extra 整体 JSON 最大字符数，<=0 不截断；超限时按单条实际 JSON 长度逐项收缩，String 截短保留标记，非 String 移除。 */
        private int maxExtraLength = 0;

        /**
         * 在内置类型之外追加的忽略类型（全限定类名，命中父类或任意接口即算），日志中占位为
         * {@code <IGNORED:类型简名>}。内置 19 项始终生效，配置无法移除。
         * 字节数组的 JVM 内部名 {@code [B} 在 YAML 中须加引号写成 {@code - "[B"}，否则解析为流式序列而失败。
         */
        private List<String> ignoreTypes = new ArrayList<>();

        public Payload() {
        }
    }
}
