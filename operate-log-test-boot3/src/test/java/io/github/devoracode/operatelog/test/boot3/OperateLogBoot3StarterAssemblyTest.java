package io.github.devoracode.operatelog.test.boot3;

import io.github.devoracode.operatelog.annotation.OperateLog;
import io.github.devoracode.operatelog.aspect.OperateLogAspect;
import io.github.devoracode.operatelog.boot.OperateLogAutoConfiguration;
import io.github.devoracode.operatelog.boot.OperateLogProperties;
import io.github.devoracode.operatelog.boot.servlet.jakarta.JakartaClientIpResolver;
import io.github.devoracode.operatelog.boot.servlet.jakarta.JakartaHttpContextResolver;
import io.github.devoracode.operatelog.model.HttpContext;
import io.github.devoracode.operatelog.model.OperateLogRecord;
import io.github.devoracode.operatelog.payload.PayloadPolicy;
import io.github.devoracode.operatelog.resolver.ClientIpResolver;
import io.github.devoracode.operatelog.resolver.HttpContextResolver;
import io.github.devoracode.operatelog.sanitizer.SensitiveDataMasker;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.util.StreamUtils;
import org.springframework.web.bind.annotation.RequestParam;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.annotation.ElementType;
import java.lang.annotation.Target;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Starter 装配规则验证（放在 Boot 3 测试工程里用真实宿主 classpath 跑）：jakarta 栈命中、
 * 无 Servlet API 时兜底、总开关关闭、用户 bean 让位、属性绑定。其中「兜底」与「让位」两种形态
 * 在真实 Web 应用里不会自然出现，只能靠 {@link ApplicationContextRunner} +
 * {@link FilteredClassLoader} 模拟；另两条反射断言用来钉死公共 API 的形状。
 */
class OperateLogBoot3StarterAssemblyTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(OperateLogAutoConfiguration.class));

    @Test
    void jakartaStackSelectedWithBothServletApis() {
        this.runner.run(context -> {
            assertTrue(ClassUtils.isPresent("javax.servlet.http.HttpServletRequest", context.getClassLoader()));
            assertJakartaStack(context);
        });
    }

    @Test
    void jakartaStackSelectedWithOnlyItsServletApi() {
        this.runner.withClassLoader(new FilteredClassLoader("javax.servlet"))
                .run(OperateLogBoot3StarterAssemblyTest::assertJakartaStack);
    }

    private static void assertJakartaStack(ApplicationContext context) {
        assertEquals(1, context.getBeansOfType(HttpContextResolver.class).size());
        assertEquals(1, context.getBeansOfType(ClientIpResolver.class).size());
        assertTrue(context.getBean(HttpContextResolver.class) instanceof JakartaHttpContextResolver);
        assertTrue(context.getBean(ClientIpResolver.class) instanceof JakartaClientIpResolver);
        assertEquals(1, context.getBeanNamesForType(OperateLogAspect.class).length);
    }

    @Test
    void fallbackSelectedWhenNoServletApiPresent() {
        this.runner.withClassLoader(new FilteredClassLoader("javax.servlet", "jakarta.servlet"))
                .run(OperateLogBoot3StarterAssemblyTest::assertFallback);
    }

    @Test
    void fallbackSelectedWhenSpringWebIsAbsent() {
        this.runner.withClassLoader(new FilteredClassLoader("org.springframework.web"))
                .run(OperateLogBoot3StarterAssemblyTest::assertFallback);
    }

    private static void assertFallback(ApplicationContext context) {
        assertSame(context.getBean("operateLogFallbackHttpContextResolver"), context.getBean(HttpContextResolver.class));
        assertSame(context.getBean("operateLogFallbackClientIpResolver"), context.getBean(ClientIpResolver.class));
        assertNull(context.getBean(HttpContextResolver.class).resolve());
        assertNull(context.getBean(ClientIpResolver.class).resolve());
        assertEquals(1, context.getBeansOfType(OperateLogAspect.class).size());
    }

    @Test
    void disabledSwitchSkipsWholeAutoConfiguration() {
        this.runner.withPropertyValues("operate-log.enabled=false").run((context) -> {
            assertEquals(0, context.getBeansOfType(OperateLogAspect.class).size());
            assertEquals(0, context.getBeansOfType(HttpContextResolver.class).size());
            assertEquals(0, context.getBeansOfType(ClientIpResolver.class).size());
            assertEquals(0, context.getBeansOfType(PayloadPolicy.class).size());
        });
    }

    @Test
    void userProvidedResolverWinsAndStackIpResolverStillProvided() {
        HttpContextResolver custom = new HttpContextResolver() {
            @Override
            public HttpContext resolve() {
                return HttpContext.builder().uri("/from-user-bean").build();
            }
        };
        this.runner.withBean(HttpContextResolver.class, () -> custom).run((context) -> {
            assertEquals(1, context.getBeansOfType(HttpContextResolver.class).size());
            assertSame(custom, context.getBean(HttpContextResolver.class));
            assertEquals("/from-user-bean", context.getBean(HttpContextResolver.class).resolve().getUri());
            // 用户只覆盖 HttpContextResolver 时，栈内 ClientIpResolver 仍需提供，否则注入失败
            assertTrue(context.getBean(ClientIpResolver.class) instanceof JakartaClientIpResolver);
        });
    }

    @Test
    void propertiesBoundIntoPayloadPolicyAndMasker() {
        this.runner.withPropertyValues(
                        "operate-log.payload.max-request-length=120",
                        "operate-log.payload.max-response-length=64",
                        "operate-log.payload.max-error-length=32",
                        "operate-log.mask.mask-text=[hidden]")
                .run((context) -> {
                    PayloadPolicy policy = context.getBean(PayloadPolicy.class);
                    // 上限含截断标记：结果长度必须恰好等于配置值，不得超过
                    assertEquals(64, policy.truncateResponse(text(500)).length());
                    assertEquals(120, policy.truncateRequest(text(500)).length());
                    assertEquals(32, policy.truncateErrorStack(text(500)).length());
                    assertEquals(32, policy.truncateErrorMessage(text(500)).length());
                    SensitiveDataMasker masker = context.getBean(SensitiveDataMasker.class);
                    assertTrue(masker.mask("{\"password\":\"x\"}").contains("[hidden]"));
                });
    }

    /**
     * 脱敏默认关闭：宿主多有自己的脱敏方案，本组件默认不介入，避免重复处理并让日志保持原样可查。
     * 这条钉的是配置项默认值——masker bean 仍然装配，开关只控制切面是否调用它。
     */
    @Test
    void maskIsDisabledByDefault() {
        this.runner.run((context) -> {
            OperateLogProperties properties = context.getBean(OperateLogProperties.class);
            assertFalse(properties.getMask().isEnabled(), "mask.enabled 默认必须为 false");
            assertNotNull(context.getBean(SensitiveDataMasker.class), "masker bean 仍应装配");
        });
    }

    @Test
    void configuredIgnoreTypesAreAppendedToBuiltInDefaults() {
        this.runner.withPropertyValues("operate-log.payload.ignore-types[0]=java.lang.Runnable")
                .run((context) -> {
                    PayloadPolicy policy = context.getBean(PayloadPolicy.class);
                    Object[] filtered = policy.filterArguments(new Object[]{
                            new ByteArrayInputStream(new byte[0]),
                            (Runnable) () -> { }
                    });

                    assertEquals("<IGNORED:InputStream>", filtered[0]);
                    assertEquals("<IGNORED:Runnable>", filtered[1]);
                });
    }

    /**
     * 忽略类型必须对单值同样生效：返回值走的是 {@code filterValue} 而非 {@code filterArguments}，
     * 漏掉这条会让 {@code byte[]} 之类被 Jackson 编成 base64 全文进日志。
     */
    @Test
    void ignoredTypesApplyToSingleValuesNotJustArgumentArrays() {
        this.runner.run((context) -> {
            PayloadPolicy policy = context.getBean(PayloadPolicy.class);

            // JVM 的数组类名是 "[B"（无结尾方括号），占位符因此没有额外的 ]
            assertEquals("<IGNORED:[B>", policy.filterValue(new byte[8]));
            assertEquals("<IGNORED:InputStream>",
                    policy.filterValue(new ByteArrayInputStream(new byte[0])));
            assertNull(policy.filterValue(null));
            // 未命中时必须原样返回同一个实例：过滤层不能改变交给序列化器的对象
            String passthrough = "plain text";
            assertSame(passthrough, policy.filterValue(passthrough));
        });
    }

    @Test
    void effectiveIgnoreTypesHelpersAreNotExposedAsConfigurationProperties() throws IOException {
        String metadata = StreamUtils.copyToString(
                new ClassPathResource("META-INF/spring-configuration-metadata.json").getInputStream(),
                StandardCharsets.UTF_8);

        assertFalse(metadata.contains("operate-log.payload.effective-ignore-types"), metadata);
        assertFalse(metadata.contains("operate-log.payload.d-e-f-a-u-l-t-i-g-n-o-r-e-t-y-p-e-s"), metadata);
    }

    /** 注解只允许方法级：类级标注会连带拦截整类方法，此断言防止 {@code @Target} 被顺手放宽。 */
    @Test
    void operateLogAnnotationTargetsMethodsOnly() {
        Target target = OperateLog.class.getAnnotation(Target.class);
        assertArrayEquals(new ElementType[]{ElementType.METHOD}, target.value());
    }

    /** 日志模型与 HTTP 上下文都不携带状态码字段（取舍见 {@code HttpContextResolver}）。 */
    @Test
    void logModelHasNoHttpStatusField() {
        assertFalse(hasField(OperateLogRecord.class, "httpStatus"), "OperateLogRecord 不应再有 httpStatus 字段");
        assertFalse(hasField(OperateLogRecord.class, "requestStatus"), "不应以其他名字重新引入状态码");
        assertFalse(hasField(HttpContext.class, "status"), "HttpContext 不应再有 status 字段");
    }

    /**
     * query 掩码必须保真：命中敏感字段后走的是重建结果，分隔符一旦丢失，记录下来的 query
     * 就与客户端实际发送的不一致——审计日志不能改写被审计对象的原文形态。
     */
    @Test
    void maskedQueryKeepsTrailingSeparators() {
        this.runner.run((context) -> {
            SensitiveDataMasker masker = context.getBean(SensitiveDataMasker.class);

            // split 若丢掉尾部空段，这三种写法都会被改写
            assertEquals("a=1&token=******&", masker.maskQuery("a=1&token=s&"));
            assertEquals("a=1&token=******&&", masker.maskQuery("a=1&token=s&&"));
            assertEquals("token=******&&", masker.maskQuery("token=s&&"));
            // 中间空段与无值参数本来就原样保留
            assertEquals("&&a=1&&token=******&&", masker.maskQuery("&&a=1&&token=s&&"));
            // 未命中时整体原样返回，不做任何规范化
            String untouched = "a=1&&b=2&";
            assertEquals(untouched, masker.maskQuery(untouched));
        });
    }

    /**
     * 脱敏字段配置是「追加」而非「整体替换」：只想加一个字段的配置动作不得静默关掉内置默认项。
     * query string 掩码复用同一份字段集合，一并在此钉死。
     */
    @Test
    void configuredMaskFieldsAreAppendedToBuiltInDefaults() {
        this.runner.withPropertyValues("operate-log.mask.fields=mobile,idCard")
                .run((context) -> {
                    SensitiveDataMasker masker = context.getBean(SensitiveDataMasker.class);

                    // 追加字段生效（JSON 与 query 两条通道）
                    String custom = masker.mask("{\"mobile\":\"13800000000\",\"idCard\":\"11010119900101\"}");
                    assertFalse(custom.contains("13800000000"), custom);
                    assertFalse(custom.contains("11010119900101"), custom);
                    assertFalse(masker.maskQuery("mobile=13800000000&page=1").contains("13800000000"));

                    // 内置默认字段不被配置顶掉——本用例的核心断言
                    String builtIn = masker.mask("{\"password\":\"p\",\"authorization\":\"Bearer t\","
                            + "\"cookie\":\"c\",\"apiKey\":\"api-secret\",\"privateKey\":\"private-secret\","
                            + "\"accessKey\":\"access-secret\",\"secretKey\":\"secret-key-value\","
                            + "\"creditCard\":\"4111111111111111\"}");
                    assertFalse(builtIn.contains("\"p\""), builtIn);
                    assertFalse(builtIn.contains("Bearer t"), builtIn);
                    assertFalse(builtIn.contains("\"c\""), builtIn);
                    assertFalse(builtIn.contains("api-secret"), builtIn);
                    assertFalse(builtIn.contains("private-secret"), builtIn);
                    assertFalse(builtIn.contains("access-secret"), builtIn);
                    assertFalse(builtIn.contains("secret-key-value"), builtIn);
                    assertFalse(builtIn.contains("4111111111111111"), builtIn);
                    assertTrue(builtIn.contains("******"), builtIn);
                    assertFalse(masker.maskQuery("token=abc&page=1").contains("abc"));
                    assertFalse(masker.maskQuery("apiKey=api-secret").contains("api-secret"));
                    assertFalse(masker.maskPlainText("creditCard=4111111111111111")
                            .contains("4111111111111111"));

                    // 未配置任何字段时默认集同样生效
                    assertFalse(masker.mask("{\"password\":\"p\"}").contains("\"p\""));
                });
    }

    /**
     * 字段名归一化：`client_secret` / `client-secret` / `clientSecret` 必须同权，
     * 常见 header 别名也不能因为写法差异绕过 JSON、query 与参数名三条路径。
     */
    @Test
    void canonicalizedFieldAliasesAreMaskedEverywhere() {
        this.runner.run((context) -> {
            SensitiveDataMasker masker = context.getBean(SensitiveDataMasker.class);

            String json = masker.mask("{\"client_secret\":\"json-secret\",\"client-secret\":\"dash-secret\","
                    + "\"access_token\":\"access-secret\",\"refresh-token\":\"refresh-secret\","
                    + "\"X-Api-Key\":\"api-key-secret\",\"X-Access-Token\":\"x-access-secret\","
                    + "\"proxy_authorization\":\"proxy-secret\"}");
            assertFalse(json.contains("json-secret"), json);
            assertFalse(json.contains("dash-secret"), json);
            assertFalse(json.contains("access-secret"), json);
            assertFalse(json.contains("refresh-secret"), json);
            assertFalse(json.contains("api-key-secret"), json);
            assertFalse(json.contains("x-access-secret"), json);
            assertFalse(json.contains("proxy-secret"), json);
            assertTrue(json.contains("******"), json);

            String query = masker.maskQuery("client_secret=query-secret&X-Api-Key=api-query-secret&page=1");
            assertFalse(query.contains("query-secret"), query);
            assertFalse(query.contains("api-query-secret"), query);
            assertTrue(query.contains("page=1"), query);

            Method method = ReflectionUtils.findMethod(
                    OperateLogBoot3StarterAssemblyTest.class, "namedClientSecret", String.class);
            assertNotNull(method, "测试方法必须存在");
            Object[] masked = masker.maskArguments(method, new Object[]{"argument-secret"});
            assertEquals("******", masked[0]);
        });
    }

    /**
     * 纯文本路径必须识别转义 JSON 键（`{\"password\":\"x\"}`）和 `_` / `-` 别名；
     * 凭证类头的别名仍按整行掩码，避免逗号、分号截断后漏出后半段。
     */
    @Test
    void plainTextMasksEscapedJsonKeysAndAliasHeaders() {
        this.runner.run((context) -> {
            SensitiveDataMasker masker = context.getBean(SensitiveDataMasker.class);

            String escaped = masker.maskPlainText(
                    "{\\\"password\\\":\\\"s3cr3t\\\",\\\"client_secret\\\":\\\"client-s3cr3t\\\"}");
            assertFalse(escaped.contains("s3cr3t"), escaped);
            assertFalse(escaped.contains("client-s3cr3t"), escaped);
            assertTrue(escaped.contains("******"), escaped);

            String header = masker.maskPlainText("proxy_authorization: Basic abc,def\nuser=alice");
            assertFalse(header.contains("abc,def"), header);
            assertTrue(header.contains("user=alice"), header);
        });
    }

    /**
     * `@RequestBody String` 会被序列化成 JSON 字符串节点；其中的 JSON 文本必须在
     * 受控深度 / 长度内递归脱敏，不能因为多了一层字符串就原样落地。
     */
    @Test
    void jsonTextNodesAreMaskedRecursively() {
        this.runner.run((context) -> {
            SensitiveDataMasker masker = context.getBean(SensitiveDataMasker.class);

            String array = masker.mask("[\"{\\\"password\\\":\\\"s3cr3t\\\"}\"]");
            assertFalse(array.contains("s3cr3t"), array);
            assertTrue(array.contains("******"), array);

            String field = masker.mask("{\"body\":\"{\\\"token\\\":\\\"abc\\\"}\"}");
            assertFalse(field.contains("abc"), field);
            assertTrue(field.contains("******"), field);

            String bare = masker.mask("\"{\\\"password\\\":\\\"bare-s3cr3t\\\"}\"");
            assertFalse(bare.contains("bare-s3cr3t"), bare);

            assertEquals("[\"not-json\"]", masker.mask("[\"not-json\"]"));
            assertEquals("[\"[hidden]\"]", masker.mask("[\"[hidden]\"]"));
        });
    }

    @Test
    void replacesJsonThatCannotBeMaskedSafely() {
        this.runner.run(context -> {
            SensitiveDataMasker masker = context.getBean(SensitiveDataMasker.class);

            assertEquals("<MASKED>", masker.mask("password=test-value"));
            assertEquals("<MASKED>", masker.mask("{} {\"password\":\"test-value\"}"));
            assertEquals("<MASKED>", masker.mask("{\"entry\":{\"password\":\"test-value\"},\"entry\":{}}"));
            assertEquals("<UNSERIALIZABLE>", masker.mask("<UNSERIALIZABLE>"));
            assertEquals("[\"ordinary\"]", masker.mask("[\"ordinary\"]"));
        });
    }

    @Test
    void plainTextMasksEverySensitiveFieldInEitherTextOrder() {
        this.runner.run((context) -> {
            SensitiveDataMasker masker = context.getBean(SensitiveDataMasker.class);

            assertEquals("token=****** password=******",
                    masker.maskPlainText("token=AAA password=BBB"));
            assertEquals("password=****** token=******",
                    masker.maskPlainText("password=BBB token=AAA"));
        });
    }

    @Test
    void customMaskerWithoutPlainTextOverrideFallsBackToBuiltInDefaults() {
        SensitiveDataMasker masker = new SensitiveDataMasker() {
            @Override
            public String mask(String content) {
                return content;
            }
        };

        assertEquals("password=****** token=******",
                masker.maskPlainText("password=secret token=abc"));
        assertNull(masker.maskPlainText(null));
    }

    @Test
    void plainTextSkipsWhitespaceAfterExplicitAssignmentSeparator() {
        this.runner.run((context) -> {
            SensitiveDataMasker masker = context.getBean(SensitiveDataMasker.class);

            assertEquals("token=\t****** password=******",
                    masker.maskPlainText("token=\tAAA password=BBB"));
        });
    }

    @Test
    void plainTextSkipsSensitiveFieldPrefixesWithoutAssignmentSeparator() {
        this.runner.run((context) -> {
            SensitiveDataMasker masker = context.getBean(SensitiveDataMasker.class);

            assertEquals("com.foo.TokenService.handle(Foo.java:10)",
                    masker.maskPlainText("com.foo.TokenService.handle(Foo.java:10)"));
            assertEquals("java.lang.IllegalStateException: PasswordEncoder",
                    masker.maskPlainText("java.lang.IllegalStateException: PasswordEncoder"));
            assertEquals("\"token bucket exhausted\"",
                    masker.maskPlainText("\"token bucket exhausted\""));
            assertEquals("TokenService SecretKeySpec AccessKeyHelper PasswordEncoder CookieJar",
                    masker.maskPlainText("TokenService SecretKeySpec AccessKeyHelper PasswordEncoder CookieJar"));
            assertEquals("token bucket password=******",
                    masker.maskPlainText("token bucket password=secret"));
        });
    }

    @Test
    void plainTextStopsUnquotedValueAtWhitespace() {
        this.runner.run((context) -> {
            SensitiveDataMasker masker = context.getBean(SensitiveDataMasker.class);

            assertEquals("password=****** def ghi",
                    masker.maskPlainText("password=abc def ghi"));
        });
    }

    @Test
    void plainTextMasksCompleteQuotedValueContainingWhitespace() {
        this.runner.run((context) -> {
            SensitiveDataMasker masker = context.getBean(SensitiveDataMasker.class);

            assertEquals("password=\"******\"",
                    masker.maskPlainText("password=\"BBB CCC\""));
        });
    }

    @Test
    void plainTextKeepsTextAfterQuotedValueThatOnlyContainsSensitiveWord() {
        this.runner.run((context) -> {
            SensitiveDataMasker masker = context.getBean(SensitiveDataMasker.class);

            assertEquals("password=\"******\", user=alice",
                    masker.maskPlainText("password=\"secret\", user=alice"));
            assertEquals("password=\"******\" : user=alice",
                    masker.maskPlainText("password=\"secret\" : user=alice"));
        });
    }

    @Test
    void plainTextDoesNotTreatEscapedQuoteAsClosingDelimiter() {
        this.runner.run((context) -> {
            SensitiveDataMasker masker = context.getBean(SensitiveDataMasker.class);

            assertEquals("password=\"******\"",
                    masker.maskPlainText("password=\"BBB\\\" CCC\""));
        });
    }

    @Test
    void plainTextFailsClosedForUnclosedQuotedValueBeforeAnotherField() {
        this.runner.run((context) -> {
            SensitiveDataMasker masker = context.getBean(SensitiveDataMasker.class);

            assertEquals("password=\"******",
                    masker.maskPlainText("password=\"BBB token=\"CCC\""));
        });
    }

    @Test
    void plainTextDoesNotAcceptNextFieldQuoteAsUnclosedValueDelimiter() {
        this.runner.run((context) -> {
            SensitiveDataMasker masker = context.getBean(SensitiveDataMasker.class);

            assertEquals("password=\"******",
                    masker.maskPlainText("password=\"BBB token=\" LEAKME\""));
        });
    }

    @Test
    void plainTextFailsClosedBeforeQuotedSensitiveField() {
        this.runner.run((context) -> {
            SensitiveDataMasker masker = context.getBean(SensitiveDataMasker.class);

            assertAll(
                    () -> assertEquals("password=\"******",
                            masker.maskPlainText("password=\"prefix \"token\": \" test-value\"")),
                    () -> assertEquals("password=\"******",
                            masker.maskPlainText("password=\"prefix \"token\" : \"test-value\"")));
        });
    }

    /**
     * 参数名 URL 编码后仍须命中同一份敏感字段集合，否则 {@code %74oken=abc}
     * 这类写法会绕过 query 脱敏（P1-3）。
     */
    @Test
    void encodedQueryParameterNamesCannotBypassMasking() {
        this.runner.withPropertyValues("operate-log.mask.fields=mobile").run((context) -> {
            SensitiveDataMasker masker = context.getBean(SensitiveDataMasker.class);

            // 全编码参数名解码后等于 token
            String fullyEncoded = masker.maskQuery("%74oken=abc&page=1");
            assertFalse(fullyEncoded.contains("abc"), fullyEncoded);
            assertTrue(fullyEncoded.contains("page=1"), fullyEncoded);

            // 部分编码 + 大小写混合，解码后仍忽略大小写匹配
            String partial = masker.maskQuery("Pass%77ord=s3cr3t&mobile=13800000000");
            assertFalse(partial.contains("s3cr3t"), partial);
            assertFalse(partial.contains("13800000000"), partial);

            // 参数名原始写法保留，只替换值
            assertTrue(fullyEncoded.startsWith("%74oken="), fullyEncoded);

            // 未命中字段与非法的 % 序列按原样保留，不影响同串其余参数的脱敏
            String mixed = masker.maskQuery("bad%=1&token=abc");
            assertTrue(mixed.contains("bad%=1"), mixed);
            assertFalse(mixed.contains("abc"), mixed);
        });
    }

    /**
     * 切面顺序必须显式声明：默认值（未声明）会让与 {@code @Transactional} 的相对次序变成
     * 实现细节，success 语义随之不可预期。声明为 LOWEST_PRECEDENCE 后语义锁定为
     * 「业务方法未抛异常」，且不再依赖默认值推断（P1-5）。
     */
    @Test
    void aspectOrderIsExplicitlyDeclared() {
        Order order = OperateLogAspect.class.getAnnotation(Order.class);
        assertTrue(order != null, "OperateLogAspect 必须显式声明 @Order，否则与 @Transactional 顺序未定义");
        assertEquals(Ordered.LOWEST_PRECEDENCE, order.value());
    }

    @SuppressWarnings("unused")
    private void namedClientSecret(@RequestParam("client_secret") String value) {
    }

    private static boolean hasField(Class<?> type, String name) {
        for (Field field : type.getDeclaredFields()) {
            if (name.equals(field.getName())) {
                return true;
            }
        }
        return false;
    }

    private static String text(int length) {
        StringBuilder builder = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            builder.append('a');
        }
        return builder.toString();
    }

}
