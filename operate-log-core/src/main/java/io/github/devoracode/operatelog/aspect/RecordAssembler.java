package io.github.devoracode.operatelog.aspect;

import io.github.devoracode.operatelog.annotation.OperateLog;
import io.github.devoracode.operatelog.context.OperateLogContext;
import io.github.devoracode.operatelog.model.HttpContext;
import io.github.devoracode.operatelog.model.OperateLogRecord;
import io.github.devoracode.operatelog.model.Operator;
import io.github.devoracode.operatelog.payload.PayloadPolicy;
import io.github.devoracode.operatelog.sanitizer.SensitiveDataMasker;
import io.github.devoracode.operatelog.serializer.OperateLogSerializer;
import io.github.devoracode.operatelog.spel.SpelEngine;
import org.slf4j.Logger;

import java.util.Map;

/**
 * 从执行上下文组装 {@link OperateLogRecord}：字段映射、SpEL 求值、脱敏、截断与 extra 规范化。
 *
 * <p>把组装细节从切面中拆出后，{@link OperateLogAspect} 只负责拦截流程与线程上下文管理，
 * 组装规则的变化不再牵动切面代码。</p>
 */
final class RecordAssembler {
    private final OperateLogSerializer serializer;
    private final SensitiveDataMasker sensitiveDataMasker;
    private final SpelEngine spelEngine;
    private final String application;
    private final String environment;
    private final String version;
    private final boolean maskEnabled;
    private final PayloadPolicy payloadPolicy;
    private final ExtraPayloadNormalizer extraPayloadNormalizer;

    RecordAssembler(OperateLogSerializer serializer,
                    SensitiveDataMasker sensitiveDataMasker,
                    SpelEngine spelEngine,
                    String application,
                    String environment,
                    String version,
                    boolean maskEnabled,
                    PayloadPolicy payloadPolicy,
                    Logger logger) {
        this.serializer = serializer;
        this.sensitiveDataMasker = sensitiveDataMasker;
        this.spelEngine = spelEngine;
        this.application = application;
        this.environment = environment;
        this.version = version;
        this.maskEnabled = maskEnabled;
        this.payloadPolicy = payloadPolicy;
        this.extraPayloadNormalizer = new ExtraPayloadNormalizer(serializer, payloadPolicy, logger);
    }

    /**
     * 在业务方法执行前生成 {@code requestBody} 快照。
     *
     * <p>{@link OperateLogContext#getArguments()} 持有的是方法入参对象引用，业务方法对 DTO 的
     * 就地修改（补默认值、规范化、回填 ID）会同步反映到数组里。若等到收尾阶段再序列化，
     * 审计记录到的就是执行后的状态；因此快照必须在 {@code proceed()} 之前完成。</p>
     *
     * @param context 执行上下文，参数数组仍处于方法入口状态
     * @return 参数 JSON；{@code recordRequest=false} 时为 {@code null}
     */
    String buildRequestBody(OperateLogContext context) {
        if (!context.getAnnotation().recordRequest()) {
            return null;
        }
        Object[] requestArguments = context.getArguments();
        if (this.maskEnabled) {
            requestArguments = this.sensitiveDataMasker.maskArguments(context.getMethod(), requestArguments);
        }
        return this.serializer.serializeArguments(this.payloadPolicy.filterArguments(requestArguments));
    }

    OperateLogRecord build(OperateLogContext context, String requestBody) {
        OperateLog annotation = context.getAnnotation();
        Operator operator = context.getOperator();
        HttpContext httpContext = context.getHttp();
        Throwable error = context.getError();
        String requestHeaders = httpContext == null ? null : this.serializer.serialize(httpContext.getHeaders());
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
