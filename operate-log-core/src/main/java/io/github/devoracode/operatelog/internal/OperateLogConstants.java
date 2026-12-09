package io.github.devoracode.operatelog.internal;

/** 日志组件和双栈示例共用的内部字符串常量。 */
public final class OperateLogConstants {
    // 载荷占位符

    /** 整段载荷序列化失败时的标记，JSON 脱敏遇到该值时会原样透传。 */
    public static final String UNSERIALIZABLE = "<UNSERIALIZABLE>";

    // 双栈示例开关

    /** 让示例操作人解析器抛出异常，验证解析故障的降级路径。 */
    public static final String CHAOS_OPERATOR = "operator";

    /** 让示例操作人解析器向 {@code extra} 写入角色属性。 */
    public static final String CHAOS_OPERATOR_EXTRA = "operator-extra";

    /** 让示例序列化器在写出参数或其他载荷时抛出异常。 */
    public static final String CHAOS_SERIALIZER = "serializer";

    /** 让示例 Handler 在落地日志记录前抛出异常。 */
    public static final String CHAOS_HANDLER = "handler";

    private OperateLogConstants() {
    }
}
