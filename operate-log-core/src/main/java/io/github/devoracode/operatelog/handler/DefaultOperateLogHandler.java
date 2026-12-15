package io.github.devoracode.operatelog.handler;

import io.github.devoracode.operatelog.internal.OperateLogJackson;
import io.github.devoracode.operatelog.model.OperateLogRecord;
import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/** 默认处理器：以单行 JSON 输出到 SLF4J。 */
@Slf4j
public class DefaultOperateLogHandler implements OperateLogHandler {
    private final AtomicLong serializationFailures = new AtomicLong();

    @Override
    public void handle(OperateLogRecord record) {
        try {
            log.info("operate-log={}", OperateLogJackson.writeValueAsString(record));
        } catch (Exception | StackOverflowError ex) {
            long failures = this.serializationFailures.incrementAndGet();
            if (failures == 1L) {
                log.warn("Failed to serialize operation log (exceptionType={}); later failures are reported as a count.",
                        ex.getClass().getName());
            } else {
                log.warn("Failed to serialize operation log ({} failures so far).", failures);
            }
            logFallback(record);
        }
    }

    private void logFallback(OperateLogRecord record) {
        try {
            Map<String, Object> fallback = new LinkedHashMap<>();
            fallback.put("traceId", record.getTraceId());
            fallback.put("application", record.getApplication());
            fallback.put("environment", record.getEnvironment());
            fallback.put("version", record.getVersion());
            fallback.put("module", record.getModule());
            fallback.put("operation", record.getOperation());
            fallback.put("operationType", record.getOperationType() == null ? null : record.getOperationType().name());
            fallback.put("success", record.isSuccess());
            fallback.put("costTime", record.getCostTime());
            fallback.put("startTime", record.getStartTime() == null ? null : record.getStartTime().toString());
            fallback.put("endTime", record.getEndTime() == null ? null : record.getEndTime().toString());
            fallback.put("errorType", record.getErrorType());
            fallback.put("serializationFailure", true);
            log.info("operate-log={}", OperateLogJackson.writeValueAsString(fallback));
        } catch (Throwable ignored) {
            // 降级路径再次失败时不再重试，避免把序列化故障放大成日志侧异常。
        }
    }
}
