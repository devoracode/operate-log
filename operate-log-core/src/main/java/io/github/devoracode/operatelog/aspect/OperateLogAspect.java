package io.github.devoracode.operatelog.aspect;

import io.github.devoracode.operatelog.annotation.OperateLog;
import io.github.devoracode.operatelog.context.OperateLogContext;
import io.github.devoracode.operatelog.context.OperateLogContextHolder;
import io.github.devoracode.operatelog.handler.OperateLogHandler;
import io.github.devoracode.operatelog.model.HttpContext;
import io.github.devoracode.operatelog.model.OperateLogRecord;
import io.github.devoracode.operatelog.model.Operator;
import io.github.devoracode.operatelog.payload.PayloadPolicy;
import io.github.devoracode.operatelog.resolver.HttpContextResolver;
import io.github.devoracode.operatelog.resolver.OperatorResolver;
import io.github.devoracode.operatelog.sanitizer.SensitiveDataMasker;
import io.github.devoracode.operatelog.serializer.OperateLogSerializer;
import io.github.devoracode.operatelog.spel.SpelEngine;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.MDC;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.core.annotation.Order;
import org.springframework.util.ClassUtils;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 操作日志切面。
 *
 * <p>注解查找链（兼容各类代理形态）：目标类 most-specific 方法 → 调用方法 → 目标类接口的同签名方法。
 * CGLIB 代理下注解只标在接口方法上不会织入，需放到实现类方法。</p>
 *
 * <p>业务零影响：日志侧故障只以 warn / debug 暴露，业务异常原样透传，{@code finally} 收尾不外抛。</p>
 *
 * <p>{@code success} 表示本切面观察到的调用是否正常返回，不能作为事务提交结果。
 * 外层事务可能在日志落地后才提交，正常返回也可能回滚。需要最终事务结果时，宿主须在事务同步激活时
 * 注册回调，在 {@code TransactionSynchronization.afterCompletion} 中按完成状态落地。</p>
 */
@Aspect
@Order(Ordered.LOWEST_PRECEDENCE)
@Slf4j
public class OperateLogAspect {
    private static final String DEFAULT_TRACE_ID_MDC_KEY = "traceId";
    private final OperateLogHandler handler;
    private final OperatorResolver operatorResolver;
    private final HttpContextResolver httpContextResolver;
    private final SpelEngine spelEngine;
    private final String traceIdMdcKey;
    private final int annotationCacheSize;
    private final RecordAssembler recordAssembler;
    private final ConcurrentHashMap<String, Optional<OperateLog>> annotationCaches;

    // 参数顺序即二进制签名：README 指引宿主自行 new 本切面以扩大切点，新增字段只能追加到末尾、
    // 禁止重排——改序会让已编译的宿主按位置静默错位传参
    public OperateLogAspect(OperateLogHandler handler,
                            OperatorResolver operatorResolver,
                            HttpContextResolver httpContextResolver,
                            OperateLogSerializer serializer,
                            SensitiveDataMasker sensitiveDataMasker,
                            SpelEngine spelEngine,
                            String application,
                            String environment,
                            String version,
                            boolean maskEnabled,
                            PayloadPolicy payloadPolicy,
                            String traceIdMdcKey,
                            int annotationCacheSize) {
        this.handler = handler;
        this.operatorResolver = operatorResolver;
        this.httpContextResolver = httpContextResolver;
        this.spelEngine = spelEngine;
        this.traceIdMdcKey = traceIdMdcKey;
        this.annotationCacheSize = Math.max(annotationCacheSize, 64);
        this.recordAssembler = new RecordAssembler(serializer, sensitiveDataMasker, spelEngine,
                application, environment, version, maskEnabled, payloadPolicy, log);
        this.annotationCaches = new ConcurrentHashMap<>();
    }

    /**
     * 环绕通知：解析注解 → 绑定线程上下文 → 执行业务 → 静默收尾落地。
     * 未标注 {@link OperateLog} 或日志侧初始化失败时直接放行，不留痕也不影响业务。
     *
     * @param joinPoint 被拦截的业务方法连接点
     * @return 业务方法的原始返回值
     * @throws Throwable 业务方法自身抛出的异常，原样透传不包装
     */
    @Around("@annotation(io.github.devoracode.operatelog.annotation.OperateLog)")
    public Object around(ProceedingJoinPoint joinPoint) throws Throwable {
        final Method invocationMethod;
        final Class<?> targetClass;
        final Method targetMethod;
        final OperateLog annotation;
        try {
            // 签名/目标类解析也属日志侧工作，异常不得穿透到业务
            invocationMethod = ((MethodSignature) joinPoint.getSignature()).getMethod();
            Object target = joinPoint.getTarget();
            targetClass = target == null ? invocationMethod.getDeclaringClass() : target.getClass();
            targetMethod = AopUtils.getMostSpecificMethod(invocationMethod, targetClass);
            annotation = findOperateLogCached(invocationMethod, targetMethod, targetClass);
        } catch (Throwable ex) {
            warnQuietly(() -> log.warn("operate-log: annotation lookup failed, logging skipped (exceptionType={}).",
                    ex.getClass().getName()));
            return joinPoint.proceed();
        }
        if (annotation == null) {
            return joinPoint.proceed();
        }
        final OperateLogContext context;
        final long startNanos;
        try {
            context = new OperateLogContext(annotation,
                    joinPoint,
                    targetMethod,
                    joinPoint.getTarget(),
                    joinPoint.getArgs());
            context.setStartTime(Instant.now());
            startNanos = System.nanoTime();
            context.setTraceId(resolveTraceId());
        } catch (Throwable ex) {
            warnQuietly(() -> log.warn("operate-log: context initialization failed, logging skipped (exceptionType={}).",
                    ex.getClass().getName()));
            return joinPoint.proceed();
        }
        // 绑定线程上下文后再跑解析器：Resolver 与业务方法都能用 OperateLogContextHolder#putExtra 追加字段
        OperateLogContext previous = OperateLogContextHolder.current();
        OperateLogContextHolder.bind(context);
        try {
            context.setOperator(resolveOperator(context));
            context.setHttp(resolveHttpContext());
            // 参数快照必须在 proceed() 前完成：数组里是对象引用，业务方法会就地修改它们。
            // recordOn / condition 可能依赖返回值，无法提前判定，因此被过滤的调用也会采集一次。
            String requestBody = null;
            boolean snapshotReady = true;
            try {
                requestBody = this.recordAssembler.buildRequestBody(context);
            } catch (Throwable ex) {
                snapshotReady = false;
                warnQuietly(() -> log.warn("operate-log: request payload snapshot failed, "
                                + "this record will be skipped (exceptionType={}).",
                        ex.getClass().getName()));
            }
            try {
                Object result = joinPoint.proceed();
                context.setResult(result);
                context.setSuccess(true);
                return result;
            } catch (Throwable ex) {
                context.setError(ex);
                context.setSuccess(false);
                throw ex;
            } finally {
                finishQuietly(context, startNanos, requestBody, snapshotReady);
            }
        } finally {
            // 解析与收尾都在清理范围内；嵌套调用恢复外层上下文。
            restorePreviousContext(previous);
        }
    }

    private void finishQuietly(OperateLogContext context, long startNanos,
                               String requestBody, boolean snapshotReady) {
        try {
            if (!snapshotReady) {
                return;
            }
            long endNanos = System.nanoTime();
            context.setEndTime(Instant.now());
            // 墙钟只保留起止时间；耗时用单调时钟，系统校时回拨不能产生负值。
            context.setCostTime(Math.max(0L, TimeUnit.NANOSECONDS.toMillis(endNanos - startNanos)));
            handleSafely(context, requestBody);
        } catch (Throwable ex) {
            warnQuietly(() -> log.warn("operate-log: log finalization failed, this record may be lost (exceptionType={}).",
                    ex.getClass().getName()));
        }
    }

    private static void warnQuietly(Runnable diagnostic) {
        try {
            diagnostic.run();
        } catch (Throwable ignored) {
            // 诊断后端本身也可能失败；重试同一个后端会让故障再次进入业务路径。
        }
    }

    private void restorePreviousContext(OperateLogContext previous) {
        if (previous == null) {
            OperateLogContextHolder.unbind();
        } else {
            OperateLogContextHolder.bind(previous);
        }
    }

    private boolean shouldRecord(OperateLogContext context) {
        switch (context.getAnnotation().recordOn()) {
            case SUCCESS:
                return context.isSuccess();
            case ERROR:
                return context.hasError();
            default:
                return true;
        }
    }

    private OperateLog findOperateLogCached(Method invocationMethod,
                                            Method targetMethod,
                                            Class<?> targetClass) {
        // 键是完整方法签名：注解解析结果同时取决于调用方法与目标类（查找链会遍历目标类实现的
        // 全部接口），两者都进键才不丢区分度。toGenericString 已覆盖声明类 / 名称 / 参数 /
        // 返回类型，泛型接口下的桥方法与协变返回不会撞键。
        String cacheKey = targetClass.getName() + "#" + invocationMethod.toGenericString();
        // value 包一层 Optional：ConcurrentHashMap 不接受 null value，而「查过且没有注解」
        // 必须与「尚未查过」区分开，否则未标注方法每次调用都要重新反射查找。
        Optional<OperateLog> cached = this.annotationCaches.get(cacheKey);
        if (cached != null) {
            return cached.orElse(null);
        }
        OperateLog resolved = findOperateLog(invocationMethod, targetMethod, targetClass);
        // 判满即整表清空：本缓存只服务「目标类 × 被拦截方法」这一组有限键，预热后基本不再增长，
        // 溢出本就罕见，整表清空的代价远低于为此引入带准入策略的第三方缓存。
        // 并发下 size() 与 put 之间不原子，上界是尽力而为——与原先 maximumSize 的语义同级。
        if (this.annotationCaches.size() >= this.annotationCacheSize) {
            this.annotationCaches.clear();
        }
        this.annotationCaches.putIfAbsent(cacheKey, Optional.ofNullable(resolved));
        return resolved;
    }

    private OperateLog findOperateLog(Method invocationMethod,
                                      Method targetMethod,
                                      Class<?> targetClass) {
        if (targetMethod != null) {
            OperateLog annotation = AnnotationUtils.findAnnotation(targetMethod, OperateLog.class);
            if (annotation != null) {
                return annotation;
            }
        }
        if (invocationMethod != null && invocationMethod != targetMethod) {
            OperateLog annotation = AnnotationUtils.findAnnotation(invocationMethod,
                    OperateLog.class);
            if (annotation != null) {
                return annotation;
            }
        }
        Method lookupMethod = targetMethod != null ? targetMethod : invocationMethod;
        return findInterfaceAnnotation(targetClass, lookupMethod);
    }

    private OperateLog findInterfaceAnnotation(Class<?> targetClass, Method method) {
        if (targetClass == null || method == null) {
            return null;
        }
        for (Class<?> interfaceClass : ClassUtils.getAllInterfacesForClass(targetClass)) {
            try {
                Method interfaceMethod = interfaceClass.getMethod(method.getName(),
                        method.getParameterTypes());
                OperateLog annotation = AnnotationUtils.findAnnotation(interfaceMethod,
                        OperateLog.class);
                if (annotation != null) {
                    return annotation;
                }
            } catch (NoSuchMethodException ignored) {
                // 该接口无同签名方法，继续查找下一个接口
            }
        }
        return null;
    }

    private String resolveTraceId() {
        String mdcKey = StringUtils.defaultIfBlank(this.traceIdMdcKey, DEFAULT_TRACE_ID_MDC_KEY);
        try {
            String existing = MDC.get(mdcKey);
            return StringUtils.isNotBlank(existing) ? existing : null;
        } catch (Throwable ex) {
            warnQuietly(() -> log.warn("operate-log: traceId read failed, degraded to null (exceptionType={}).",
                    ex.getClass().getName()));
            return null;
        }
    }

    private Operator resolveOperator(OperateLogContext context) {
        try {
            return this.operatorResolver.resolve();
        } catch (Throwable ex) {
            // 此时 HTTP 解析器和业务方法尚未执行，新上下文只含本次操作人解析器的写入。
            context.getExtra().clear();
            warnQuietly(() -> log.warn("operate-log: operator resolution failed, degraded to null (exceptionType={}).",
                    ex.getClass().getName()));
            return null;
        }
    }

    private HttpContext resolveHttpContext() {
        try {
            return this.httpContextResolver.resolve();
        } catch (Throwable ex) {
            warnQuietly(() -> log.warn("operate-log: http context resolution failed, degraded to null (exceptionType={}).",
                    ex.getClass().getName()));
            return null;
        }
    }

    private void handleSafely(OperateLogContext context, String requestBody) {
        try {
            // recordOn 先行短路过滤（无 SpEL 求值成本），再进 condition 交集判定
            if (!shouldRecord(context)) {
                return;
            }
            if (!this.spelEngine.evaluateBoolean(context.getAnnotation().condition(), context)) {
                return;
            }
            OperateLogRecord record = this.recordAssembler.build(context, requestBody);
            this.handler.handle(record);
        } catch (Throwable ex) {
            warnQuietly(() -> log.warn("operate-log: failed to build/handle log record for module=[{}], "
                            + "operation=[{}] (exceptionType={}).",
                    context.getAnnotation().module(),
                    context.getAnnotation().operation(),
                    ex.getClass().getName()));
        }
    }

}
