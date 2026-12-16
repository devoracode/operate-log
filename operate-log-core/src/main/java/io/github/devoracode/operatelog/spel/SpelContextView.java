package io.github.devoracode.operatelog.spel;

import io.github.devoracode.operatelog.annotation.OperateLog;
import io.github.devoracode.operatelog.context.OperateLogContext;
import io.github.devoracode.operatelog.model.HttpContext;
import io.github.devoracode.operatelog.model.Operator;

import java.time.Instant;
import java.util.Collections;
import java.util.Map;

/**
 * {@code #context} 的只读视图：暴露记录组装需要的上下文状态，但不暴露
 * {@code joinPoint} / {@code target} / {@code method} 等内部句柄。操作人与 HTTP 上下文
 * 使用独立快照，即使表达式侧绕过只读约束也改不到真实上下文。
 */
final class SpelContextView {
    private final OperateLogContext context;
    private final Operator operator;
    private final HttpContext http;

    SpelContextView(OperateLogContext context, Operator operator, HttpContext http) {
        this.context = context;
        this.operator = operator;
        this.http = http;
    }

    public OperateLog getAnnotation() {
        return this.context.getAnnotation();
    }

    public Object getResult() {
        return this.context.getResult();
    }

    public Throwable getError() {
        return this.context.getError();
    }

    public HttpContext getHttp() {
        return this.http;
    }

    public Operator getOperator() {
        return this.operator;
    }

    public String getTraceId() {
        return this.context.getTraceId();
    }

    public boolean isSuccess() {
        return this.context.isSuccess();
    }

    public long getCostTime() {
        return this.context.getCostTime();
    }

    public Instant getStartTime() {
        return this.context.getStartTime();
    }

    public Instant getEndTime() {
        return this.context.getEndTime();
    }

    public Object[] getArguments() {
        Object[] arguments = this.context.getArguments();
        return arguments == null ? null : arguments.clone();
    }

    public Map<String, Object> getExtra() {
        return Collections.unmodifiableMap(this.context.getExtra());
    }

    public boolean hasError() {
        return this.context.hasError();
    }
}
