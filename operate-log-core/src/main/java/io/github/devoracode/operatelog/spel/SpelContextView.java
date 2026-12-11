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
 * {@code joinPoint} / {@code target} / {@code method} 等内部句柄，避免 SpEL 表达式
 * 经实例方法调用触达业务方法或改写上下文。
 */
final class SpelContextView {
    private final OperateLogContext context;

    SpelContextView(OperateLogContext context) {
        this.context = context;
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
        return this.context.getHttp();
    }

    public Operator getOperator() {
        return this.context.getOperator();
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
