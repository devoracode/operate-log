package io.github.devoracode.operatelog.boot;

import io.github.devoracode.operatelog.aspect.OperateLogAspect;
import io.github.devoracode.operatelog.boot.servlet.jakarta.JakartaClientIpResolver;
import io.github.devoracode.operatelog.boot.servlet.jakarta.JakartaHttpContextResolver;
import io.github.devoracode.operatelog.boot.servlet.javax.JavaxClientIpResolver;
import io.github.devoracode.operatelog.boot.servlet.javax.JavaxHttpContextResolver;
import io.github.devoracode.operatelog.handler.DefaultOperateLogHandler;
import io.github.devoracode.operatelog.handler.OperateLogHandler;
import io.github.devoracode.operatelog.payload.PayloadPolicy;
import io.github.devoracode.operatelog.resolver.AnonymousOperatorResolver;
import io.github.devoracode.operatelog.resolver.ClientIpResolver;
import io.github.devoracode.operatelog.resolver.HttpContextResolver;
import io.github.devoracode.operatelog.resolver.OperatorResolver;
import io.github.devoracode.operatelog.sanitizer.DefaultSensitiveDataMasker;
import io.github.devoracode.operatelog.sanitizer.SensitiveDataMasker;
import io.github.devoracode.operatelog.serializer.DefaultOperateLogSerializer;
import io.github.devoracode.operatelog.serializer.OperateLogSerializer;
import io.github.devoracode.operatelog.spel.DefaultSpelEngine;
import io.github.devoracode.operatelog.spel.SpelEngine;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.ClassUtils;

/**
 * 操作日志自动配置（Boot 2.x / 3.x 双栈通用）。本类做总开关与属性绑定，
 * 定义与 Servlet 栈无关的通用组件，并内联 Servlet 栈探测（{@code ServletStack}）、
 * 互斥条件（{@code ServletStackCondition}）与三个栈配置。
 *
 * <p>三个 Servlet 配置的条件两两互斥，以宿主 Spring Web 使用的 Servlet API 为准。
 * 无匹配的 Servlet 栈时使用空实现；切面只依赖 {@link HttpContextResolver} /
 * {@link ClientIpResolver} 接口，实现由其中之一提供。</p>
 *
 * <p>硬性纪律：条件 bean 方法的返回 / 参数类型只能用 core 接口与跨栈类型
 * （签名里出现栈专属实现类会在条件未命中时触发类加载失败）；
 * 仅通过类名检查可选依赖是否存在。</p>
 *
 * <p>默认序列化器、脱敏器和处理器共用日志专用 {@code ObjectMapper}。
 * 该实例独立于宿主 Jackson 配置，不注册为 Spring Bean。</p>
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(OperateLogProperties.class)
@ConditionalOnClass(name = {"com.fasterxml.jackson.databind.ObjectMapper",
        "com.fasterxml.jackson.datatype.jsr310.JavaTimeModule"})
@ConditionalOnProperty(prefix = "operate-log", name = "enabled", havingValue = "true", matchIfMissing = true)
public class OperateLogAutoConfiguration {
    // 注解缓存按目标类关联，只作热路径优化；单类缓存超限后重新解析，不影响业务结果。
    private static final int ANNOTATION_CACHE_SIZE = 4096;

    /**
     * 默认操作人解析器。
     *
     * @return 匿名实现，恒返回 {@code null}
     */
    @Bean
    @ConditionalOnMissingBean(OperatorResolver.class)
    public OperatorResolver operateLogOperatorResolver() {
        return new AnonymousOperatorResolver();
    }

    /**
     * 使用日志专用 mapper 并支持序列化长度预算。
     *
     * @param properties 配置属性，序列化预算取 {@code payload.max-serialization-length}
     * @return 默认序列化器，宿主可注册同类型 Bean 覆盖
     */
    @Bean
    @ConditionalOnMissingBean(OperateLogSerializer.class)
    public OperateLogSerializer operateLogSerializer(OperateLogProperties properties) {
        return new DefaultOperateLogSerializer(properties.getPayload().getMaxSerializationLength());
    }

    /**
     * 在 Jackson JsonNode 动态树上只替换命中字段名的值。
     *
     * @param properties 配置属性，字段名取 {@code mask.fields}、替换文本取 {@code mask.mask-text}
     * @return 默认脱敏器，宿主可注册同类型 Bean 覆盖
     */
    @Bean
    @ConditionalOnMissingBean(SensitiveDataMasker.class)
    public SensitiveDataMasker operateLogSensitiveDataMasker(OperateLogProperties properties) {
        return new DefaultSensitiveDataMasker(properties.getMask().getFields(),
                properties.getMask().getMaskText());
    }

    /**
     * 默认 SpEL 引擎，降级策略见 {@code DefaultSpelEngine}。
     *
     * @return 默认引擎；需要整体直通时宿主注册 {@code new DefaultSpelEngine(false)} 覆盖
     */
    @Bean
    @ConditionalOnMissingBean(SpelEngine.class)
    public SpelEngine operateLogSpelEngine() {
        return new DefaultSpelEngine();
    }

    /**
     * 大字段截断 + 忽略类型过滤。
     *
     * @param properties 配置属性，读取 {@code payload.*} 长度上限与 {@code payload.ignore-types}
     * @return 默认载荷防护策略，宿主可注册同类型 Bean 覆盖
     */
    @Bean
    @ConditionalOnMissingBean(PayloadPolicy.class)
    public PayloadPolicy operateLogPayloadPolicy(OperateLogProperties properties) {
        OperateLogProperties.Payload payload = properties.getPayload();
        return PayloadPolicy.createWithSafetyDefaults(payload.getMaxRequestLength(),
                payload.getMaxResponseLength(),
                payload.getMaxErrorLength(),
                payload.getMaxExtraLength(),
                payload.getIgnoreTypes());
    }

    /**
     * 通过 SLF4J 写出单行 JSON。
     *
     * @return 默认处理器，宿主可注册同类型 Bean 覆盖
     */
    @Bean
    @ConditionalOnMissingBean(OperateLogHandler.class)
    public OperateLogHandler operateLogHandler() {
        return new DefaultOperateLogHandler();
    }

    /**
     * 操作日志切面，组装上述全部组件。
     *
     * <p>AspectJ 类名用字符串形式（理由见类注释）。宿主关闭 AOP 自动装配
     * （{@code spring.aop.auto=false}）时本 bean 仍会创建但不会被织入，
     * Spring 不报错、日志静默缺失，需宿主自行确认。</p>
     *
     * @param handler 日志处理器
     * @param operatorResolver 操作人解析器
     * @param httpContextResolver HTTP 上下文解析器
     * @param serializer JSON 序列化器，输出形态由宿主可覆盖的 {@link OperateLogSerializer} 决定
     * @param sensitiveDataMasker 敏感数据脱敏器，仅在 {@code mask.enabled=true} 时参与记录组装
     * @param spelEngine SpEL 引擎
     * @param payloadPolicy 载荷防护策略
     * @param properties 配置属性，读应用信息 / 环境 / 版本 / 脱敏开关 / traceId MDC key
     * @return 默认切面，宿主可注册同类型 Bean 覆盖
     */
    @Bean
    @ConditionalOnClass(name = "org.aspectj.lang.annotation.Aspect")
    @ConditionalOnMissingBean(OperateLogAspect.class)
    public OperateLogAspect operateLogAspect(OperateLogHandler handler,
                                             OperatorResolver operatorResolver,
                                             HttpContextResolver httpContextResolver,
                                             OperateLogSerializer serializer,
                                             SensitiveDataMasker sensitiveDataMasker,
                                             SpelEngine spelEngine,
                                             PayloadPolicy payloadPolicy,
                                             OperateLogProperties properties) {
        return new OperateLogAspect(handler,
                operatorResolver,
                httpContextResolver,
                serializer,
                sensitiveDataMasker,
                spelEngine,
                properties.getApplication(),
                properties.getEnvironment(),
                properties.getVersion(),
                properties.getMask().isEnabled(),
                payloadPolicy,
                properties.getTraceIdMdcKey(),
                ANNOTATION_CACHE_SIZE);
    }

    @Configuration(proxyBeanMethods = false)
    @Conditional(ServletStackCondition.Jakarta.class)
    static class JakartaServletConfiguration {
        /**
         * jakarta 栈客户端 IP 解析器（返回类型必须是 core 接口，理由见类注释）。
         */
        @Bean
        @ConditionalOnMissingBean(ClientIpResolver.class)
        public ClientIpResolver operateLogJakartaClientIpResolver(OperateLogProperties properties) {
            return new JakartaClientIpResolver(properties.getHttp().isTrustProxy());
        }

        /**
         * jakarta 栈 HTTP 上下文解析器。
         */
        @Bean
        @ConditionalOnMissingBean(HttpContextResolver.class)
        public HttpContextResolver operateLogJakartaHttpContextResolver(ClientIpResolver clientIpResolver,
                                                                        OperateLogProperties properties) {
            return new JakartaHttpContextResolver(clientIpResolver,
                    properties.getHttp().isCaptureHeaders());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Conditional(ServletStackCondition.Javax.class)
    static class JavaxServletConfiguration {
        /**
         * javax 栈客户端 IP 解析器（返回类型必须是 core 接口，理由见类注释）。
         */
        @Bean
        @ConditionalOnMissingBean(ClientIpResolver.class)
        public ClientIpResolver operateLogJavaxClientIpResolver(OperateLogProperties properties) {
            return new JavaxClientIpResolver(properties.getHttp().isTrustProxy());
        }

        /**
         * javax 栈 HTTP 上下文解析器。
         */
        @Bean
        @ConditionalOnMissingBean(HttpContextResolver.class)
        public HttpContextResolver operateLogJavaxHttpContextResolver(ClientIpResolver clientIpResolver,
                                                                      OperateLogProperties properties) {
            return new JavaxHttpContextResolver(clientIpResolver,
                    properties.getHttp().isCaptureHeaders());
        }
    }

    /**
     * 找不到宿主 Spring Web 对应的 Servlet API 时提供空实现，保证切面可以创建。
     */
    @Configuration(proxyBeanMethods = false)
    @Conditional(ServletStackCondition.Fallback.class)
    static class FallbackConfiguration {
        /**
         * 兜底客户端 IP 解析器：恒返回 {@code null}。
         */
        @Bean
        @ConditionalOnMissingBean(ClientIpResolver.class)
        public ClientIpResolver operateLogFallbackClientIpResolver() {
            return () -> null;
        }

        /**
         * 兜底 HTTP 上下文解析器：恒返回 {@code null}，日志中 HTTP 字段一律为空。
         */
        @Bean
        @ConditionalOnMissingBean(HttpContextResolver.class)
        public HttpContextResolver operateLogFallbackHttpContextResolver() {
            return () -> null;
        }
    }

    // 宿主 Spring Web 编译时依赖的 Servlet API 栈；ServletStackCondition 据此两两互斥。
    private enum ServletStack {
        JAKARTA("jakarta.servlet"), JAVAX("javax.servlet"), NONE(null);

        private final String servletPackage;

        ServletStack(String servletPackage) {
            this.servletPackage = servletPackage;
        }

        private static ServletStack detect(ClassLoader classLoader) {
            try {
                // Servlet API 并存时，以宿主 Spring 编译时使用的监听器接口为准。
                Class<?> listener = ClassUtils.forName(
                        "org.springframework.web.context.request.RequestContextListener", classLoader);
                for (Class<?> listenerInterface : listener.getInterfaces()) {
                    for (ServletStack stack : values()) {
                        String api = stack.servletPackage;
                        if (api != null && listenerInterface.getName().equals(api + ".ServletRequestListener")
                                && ClassUtils.isPresent(api + ".http.HttpServletRequest", classLoader)) {
                            return stack;
                        }
                    }
                }
            } catch (ClassNotFoundException | LinkageError ignored) {
                // 非 Web 宿主可能缺少 Spring Web 或其对应的 Servlet API。
            }
            return NONE;
        }
    }

    // Servlet 栈条件：仅当宿主 Spring Web 使用匹配的 Servlet API 时命中，三者两两互斥。
    private abstract static class ServletStackCondition implements Condition {
        private final ServletStack expected;

        ServletStackCondition(ServletStack expected) {
            this.expected = expected;
        }

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return ServletStack.detect(context.getClassLoader()) == this.expected;
        }

        static final class Jakarta extends ServletStackCondition {
            Jakarta() {
                super(ServletStack.JAKARTA);
            }
        }

        static final class Javax extends ServletStackCondition {
            Javax() {
                super(ServletStack.JAVAX);
            }
        }

        static final class Fallback extends ServletStackCondition {
            Fallback() {
                super(ServletStack.NONE);
            }
        }
    }
}
