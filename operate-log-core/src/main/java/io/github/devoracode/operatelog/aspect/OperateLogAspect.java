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
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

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
    private final OperateLogSerializer serializer;
    private final SensitiveDataMasker sensitiveDataMasker;
    private final SpelEngine spelEngine;
    private final String application;
    private final String environment;
    private final String version;
    private final boolean maskEnabled;
    private final PayloadPolicy payloadPolicy;
    private final String traceIdMdcKey;
    private final int annotationCacheSize;
    private final ExtraPayloadNormalizer extraPayloadNormalizer;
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
        this.serializer = serializer;
        this.sensitiveDataMasker = sensitiveDataMasker;
        this.spelEngine = spelEngine;
        this.application = application;
        this.environment = environment;
        this.version = version;
        this.maskEnabled = maskEnabled;
        this.payloadPolicy = payloadPolicy;
        this.traceIdMdcKey = traceIdMdcKey;
        this.annotationCacheSize = Math.max(annotationCacheSize, 64);
        this.extraPayloadNormalizer = new ExtraPayloadNormalizer(serializer, payloadPolicy, log);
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
        try {
            context = new OperateLogContext(annotation,
                    joinPoint,
                    targetMethod,
                    joinPoint.getTarget(),
                    joinPoint.getArgs());
            context.setStartTime(Instant.now());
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
                finishQuietly(context);
            }
        } finally {
            // 解析与收尾都在清理范围内；嵌套调用恢复外层上下文。
            restorePreviousContext(previous);
        }
    }

    private void finishQuietly(OperateLogContext context) {
        try {
            context.setEndTime(Instant.now());
            context.setCostTime(Duration.between(context.getStartTime(), context.getEndTime())
                    .toMillis());
            handleSafely(context);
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

    private void handleSafely(OperateLogContext context) {
        try {
            // recordOn 先行短路过滤（无 SpEL 求值成本），再进 condition 交集判定
            if (!shouldRecord(context)) {
                return;
            }
            if (!this.spelEngine.evaluateBoolean(context.getAnnotation().condition(), context)) {
                return;
            }
            OperateLogRecord record = buildRecord(context);
            this.handler.handle(record);
        } catch (Throwable ex) {
            warnQuietly(() -> log.warn("operate-log: failed to build/handle log record for module=[{}], "
                            + "operation=[{}] (exceptionType={}).",
                    context.getAnnotation().module(),
                    context.getAnnotation().operation(),
                    ex.getClass().getName()));
        }
    }

    private OperateLogRecord buildRecord(OperateLogContext context) {
        OperateLog annotation = context.getAnnotation();
        Operator operator = context.getOperator();
        HttpContext httpContext = context.getHttp();
        Throwable error = context.getError();
        String requestHeaders = httpContext == null ? null : this.serializer.serialize(httpContext.getHeaders());
        String requestBody = null;
        if (annotation.recordRequest()) {
            Object[] requestArguments = context.getArguments();
            if (this.maskEnabled) {
                requestArguments = this.sensitiveDataMasker.maskArguments(context.getMethod(), requestArguments);
            }
            requestBody = this.serializer.serializeArguments(this.payloadPolicy.filterArguments(requestArguments));
        }
        String responseBody = annotation.recordResponse()
                ? this.serializer.serialize(this.payloadPolicy.filterValue(context.getResult()))
                : null;
        // 脱敏字段：requestHeaders、requestBody、responseBody、requestQuery、errorMessage、errorStack；
        // requestUrl、userAgent、extra 及其余元数据不经过脱敏管道。
        if (this.maskEnabled) {
            requestHeaders = this.sensitiveDataMasker.mask(requestHeaders);
            requestBody = this.sensitiveDataMasker.mask(requestBody);
            responseBody = this.sensitiveDataMasker.mask(responseBody);
        }
        // query string 掩码：复用敏感字段集合按参数名匹配，与 JSON 脱敏并列执行
        String requestQuery = httpContext == null ? null : httpContext.getQuery();
        if (this.maskEnabled && requestQuery != null) {
            requestQuery = this.sensitiveDataMasker.maskQuery(requestQuery);
        }
        // 异常 message 是纯文本（非 JSON），走 plainText 脱敏路径
        String errorMessage = error == null ? null : error.getMessage();
        StackTraceCapture stackTraceCapture = error == null ? null : new StackTraceCapture(this.payloadPolicy.getMaxErrorLength());
        String errorStack = stackTraceCapture == null ? null : stackTraceCapture.capture(error);
        if (this.maskEnabled) {
            errorMessage = this.sensitiveDataMasker.maskPlainText(errorMessage);
            errorStack = this.sensitiveDataMasker.maskPlainText(errorStack);
        }
        if (stackTraceCapture != null && stackTraceCapture.isTruncated()) {
            errorStack = PayloadPolicy.markCapturedStackTruncated(errorStack, this.payloadPolicy.getMaxErrorLength());
        }
        errorStack = this.payloadPolicy.truncateErrorStack(errorStack);
        String userAgent = httpContext == null ? null : httpContext.getUserAgent();
        // 截断在脱敏之后：脱敏可能改变长度，先截断会越界；query/userAgent 同为客户端可控输入，一并受 request 上限保护
        requestHeaders = this.payloadPolicy.truncateRequest(requestHeaders);
        requestBody = this.payloadPolicy.truncateRequest(requestBody);
        responseBody = this.payloadPolicy.truncateResponse(responseBody);
        requestQuery = this.payloadPolicy.truncateRequest(requestQuery);
        userAgent = this.payloadPolicy.truncateRequest(userAgent);
        Map<String, Object> extra = this.extraPayloadNormalizer.normalize(context.getExtra());
        return OperateLogRecord.builder()
                .traceId(context.getTraceId())
                .application(this.application)
                .environment(this.environment)
                .version(this.version)
                .module(annotation.module())
                .operation(annotation.operation())
                .operationType(annotation.type())
                .description(this.spelEngine.evaluateTemplate(annotation.description(), context))
                .businessId(resolveBusinessId(annotation, context))
                .operatorUserId(operator == null ? null : operator.getUserId())
                .operatorUserAccount(operator == null ? null : operator.getUserAccount())
                .operatorUserName(operator == null ? null : operator.getUserName())
                .requestMethod(httpContext == null ? null : httpContext.getMethod())
                .requestUrl(httpContext == null ? null : httpContext.getUrl())
                .requestUri(httpContext == null ? null : httpContext.getUri())
                .requestQuery(requestQuery)
                .requestHeaders(requestHeaders)
                .requestBody(requestBody)
                .responseBody(responseBody)
                .clientIp(httpContext == null ? null : httpContext.getIp())
                .userAgent(userAgent)
                .success(context.isSuccess())
                .costTime(context.getCostTime())
                .startTime(context.getStartTime())
                .endTime(context.getEndTime())
                .errorType(error == null ? null : error.getClass().getName())
                .errorMessage(this.payloadPolicy.truncateErrorMessage(errorMessage))
                .errorStack(errorStack)
                .extra(extra)
                .build();
    }

    private String resolveBusinessId(OperateLog annotation, OperateLogContext context) {
        Object value = this.spelEngine.evaluate(annotation.businessId(), context);
        return value == null ? null : String.valueOf(value);
    }

}
