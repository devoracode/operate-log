# operate-log

[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)
[![Java](https://img.shields.io/badge/Java-8%2B-orange.svg)](#支持的版本)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.devoracode/operate-log-spring-boot-starter.svg)](https://central.sonatype.com/artifact/io.github.devoracode/operate-log-spring-boot-starter)

面向 Spring Boot 2.x / 3.x 的轻量级操作日志 Starter。

在关键业务方法上标注一个 `@OperateLog` 注解，即可自动记录：

- **谁**在操作（操作人扩展点，可对接登录态 / Session / Token）
- **操作了什么**（模块、操作、操作类型、业务 ID、SpEL 描述模板）
- **怎么操作的**（HTTP 请求方法 / URL / 参数 / 响应 / 客户端 IP / User-Agent）
- **结果如何**（成功 / 失败、耗时、异常类型与堆栈、traceId 透传宿主 MDC）

默认 Handler 使用组件专用的 Jackson `ObjectMapper`，通过 SLF4J 输出单行 JSON。业务方可通过扩展点替换落地方式（数据库、MQ、ES、审计系统等）。

---

## 核心特性

| 特性 | 说明 |
| --- | --- |
| 注解驱动 | `@OperateLog` 方法级标注（`@Target(METHOD)`），Spring AOP 环绕拦截，零侵入 |
| 双栈兼容 | 单一 Starter 同时支持 Spring Boot 2.x（`javax.servlet`）与 3.x（`jakarta.servlet`），按宿主 classpath 自动条件装配；非 Web 环境自动降级为空实现 |
| 记录时机 | `recordOn = ALWAYS / SUCCESS / ERROR` 直观过滤「仅成功 / 仅失败」，零 SpEL 开销，与 `condition` 取交集 |
| SpEL 表达式 | 条件过滤、业务 ID 提取、描述模板（`#{...}` 模板语法） |
| 敏感数据脱敏 | **默认关闭**；开启后按方法参数名、JSON 字段名、URL 查询参数名和异常文本中的字段名脱敏，字段与替换文本可配置 |
| 全链路关联 | traceId **只从 MDC 透传，不自造**（`operate-log.trace-id-mdc-key`，默认 `traceId`，对齐 Sleuth / Micrometer / OTel 等链路追踪体系）；MDC 无值时该字段为 `null`。本组件从不写入或清理宿主 MDC |
| 异常安全 | 日志侧故障降级，业务异常原样透传；组件诊断以 warn / debug 记录故障阶段与异常类型 |
| 载荷防护 | `requestBody` / `responseBody` / `requestHeaders` / `requestQuery` / `userAgent` / `errorMessage` / `errorStack` 最大长度可配，超限截断打标记（标记计入上限，结果长度恒 `<=` 配置值）；文件 / 流 / Servlet 容器 / 字节数组等不宜序列化的值，在**顶层入参与顶层返回值**两侧都自动替换为 `<IGNORED:类型>` 占位符（`byte[]` 的占位符是 `<IGNORED:[B>`，JVM 数组类名没有结尾方括号）；嵌套 `Iterator` / `BaseStream` 由默认序列化模块写为占位符，DTO 内嵌 `byte[]` 默认编码为 Base64；序列化失败逐元素降级，单个坏参数不拖垮整条记录 |
| 自定义字段 | 业务方法与 Resolver 内通过 `OperateLogContextHolder#putExtra` 向当前日志记录追加任意字段（`extra`），无需扩展记录模型 |
| 宿主零污染 | 默认日志组件共用独立的 `ObjectMapper`，无需宿主提供 mapper，也不注册为 Spring Bean。宿主 `spring.jackson.*` 与自定义 `Module` 照常用于宿主序列化。脱敏默认关闭，开启时内置默认字段始终生效、配置只追加不移除 |
| 可插拔扩展点 | Handler / 操作人解析 / HTTP 上下文解析 / 序列化 / 脱敏 / SpEL 引擎 / 载荷策略全部可替换（`@ConditionalOnMissingBean` 自动让位） |
| 异常降级 | 操作人、HTTP 上下文解析失败时降级为 `null`，SpEL 表达式求值失败按方向降级（condition 视为通过、模板输出原文），日志其余字段照常记录 |

## 模块结构

| 模块 | 说明 |
| --- | --- |
| `operate-log-core` | 核心：注解、AOP 切面、上下文模型（含 `extra` 自定义字段通道）、SpEL 引擎、序列化、脱敏、载荷防护（PayloadPolicy）、Handler / Resolver 扩展点。Java 8 基线；Spring、SLF4J、Jackson 为 `optional`（版本由宿主 Boot 决定），aspectjweaver / commons-lang3 以 compile 传递（宿主不必然提供） |
| `operate-log-spring-boot-starter` | Boot 2.x / 3.x 双栈自动装配：`javax` / `jakarta` 两套 Servlet 解析实现按 classpath 自动选择，非 Web 环境兜底。Java 8 字节码，Boot 相关依赖全部 `provided` 零传递 |
| `operate-log-test-boot2` | Boot 2.x 可运行示例（`javax` 栈冒烟） |
| `operate-log-test-boot3` | Boot 3.x 可运行示例与全部集成用例（`jakarta` 栈，JDK 17+ 时自动纳入构建） |

## 快速开始

### 1. 引入依赖

Boot 2.x 与 3.x 使用同一坐标（Starter 本体为 Java 8 字节码；Boot 2.x 应用需 JDK 8+，Boot 3.x 应用需 JDK 17+）：

```xml
<dependency>
    <groupId>io.github.devoracode</groupId>
    <artifactId>operate-log-spring-boot-starter</artifactId>
    <version>1.3.0</version>
</dependency>
```

> 默认序列化器、脱敏器和 Handler 共用组件内部的 `ObjectMapper`，内置 `JavaTimeModule` 和迭代器、流的占位符支持。该实例不注册为 Spring Bean。宿主的 `spring.jackson.*`、`@Primary` mapper 和自定义 `Module` 不会改变默认日志 JSON。
>
> 从复用宿主 mapper 的版本升级时，这是 **日志格式的破坏性变更**。若下游依赖旧版继承的命名、日期格式、缩进、字段包含或自定义序列化规则，可用 `OperateLogHandler` 定制整条记录，并用 `OperateLogSerializer` 和 `SensitiveDataMasker` 定制载荷及脱敏后的 JSON。如果旧 mapper 用过滤器或自定义序列化器排除了敏感字段，请在日志 DTO 或相应扩展点保留过滤规则。
>
> 接收 `ObjectMapper` 的旧构造器已移除。手动创建默认实现的应用需要改用 `DefaultOperateLogSerializer()` 或 `DefaultOperateLogSerializer(int)`、`DefaultSensitiveDataMasker(Set<String>, String)`、`DefaultOperateLogHandler()`，并重新编译。直接使用 core 时，运行时需提供 Jackson 2 的 `jackson-databind` 和 `jackson-datatype-jsr310`。
>
> **非 Web 应用**可同时引入 `spring-boot-starter-aop` 和 `spring-boot-starter-json`。HTTP 字段为 `null`；缺少 Jackson 2 的 `jackson-databind` 或 `jackson-datatype-jsr310` 时，Starter 跳过自动配置，宿主仍可启动。可开启 Boot 的 `debug` 查看条件报告。

### 2. 标注注解

```java
@OperateLog(
        module = "user",
        operation = "query",
        type = OperateType.QUERY,
        description = "查询用户 #{#userId}",
        businessId = "#userId",
        recordResponse = true)
@GetMapping("/{userId}")
public UserVO query(@PathVariable String userId) { ... }
```

方法执行后，默认 Handler 通过 SLF4J 输出如下的单行 JSON。

```text
operate-log={"traceId":null,"application":"order-app","environment":"prod","version":"1.0.0","module":"user","operation":"query","operationType":"QUERY","description":"查询用户 42","businessId":"42","operatorUserId":"10001","operatorUserAccount":"demo","operatorUserName":"演示用户","requestMethod":"GET","requestUrl":"http://localhost:8080/demo/42","requestUri":"/demo/42","requestQuery":null,"requestHeaders":null,"requestBody":"[\"42\"]","responseBody":"{\"userId\":\"42\",\"message\":\"ok\"}","clientIp":"127.0.0.1","userAgent":"curl/8.21.0","success":true,"costTime":4,"startTime":"...","endTime":"...","errorType":null,"errorMessage":null,"errorStack":null,"extra":null}
```

上例的 `traceId` 为 `null`：示例未接入链路追踪体系，MDC 里没有对应 key。若已接入并写入 MDC，
该字段会是宿主的真实 traceId（见「配置参考」`operate-log.trace-id-mdc-key`）。

> 生产接入时，若宿主未对操作日志脱敏，请设置 `operate-log.mask.enabled: true`。敏感接口可用 `recordRequest = false` 关闭方法入参记录；URL 查询串仍会独立采集。需要省略查询串时，可以用自定义 `HttpContextResolver` 返回不含 `query` 的快照。

### 3. 对接操作人（推荐）

默认操作人为匿名（三个字段均为 `null`）。对接登录态只需注册一个 `OperatorResolver` Bean，自动配置会让位：

```java
@Bean
public OperatorResolver operatorResolver() {
    return () -> {
        LoginUser user = LoginContextHolder.get(); // 你的登录态上下文
        if (user == null) {
            return null;
        }
        // 角色这类扩展属性写进 extra，不占记录字段
        OperateLogContextHolder.putExtra("roleId", user.getRoleId());
        OperateLogContextHolder.putExtra("roleCode", user.getRoleCode());
        OperateLogContextHolder.putExtra("roleName", user.getRoleName());
        return Operator.builder()
                .userId(user.getId())
                .userAccount(user.getAccount())
                .userName(user.getName())
                .build();
    };
}
```

`Operator` 刻意只留三要素：角色、部门、租户的形状各系统差别太大（单角色 / 多角色 / 角色带层级），做成固定字段等于把某一家的模型钉进公共契约。解析器在日志上下文绑定之后执行，所以 `resolve()` 内可以直接写 `extra`——多角色 `putExtra("roleCodes", user.getRoles())`，多个键也可用 `putExtras(Map)` 一次写入。这些键与业务方法内写入的共存，同样不自动脱敏（见「日志输出字段」）。

---

## 注解属性（`@OperateLog`）

注解只标注在**方法**上（`@Target(ElementType.METHOD)`）：审计范围由业务方法逐个显式声明。类上不识别 `@OperateLog`——类级标注会连带拦截该类全部方法（getter、内部复用方法一并进日志），噪声与开销都不可控，因此不提供类级默认值与字段级继承语义。

| 属性 | 类型 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `module` | `String` | `""` | 模块名（如 `user` / `order`） |
| `operation` | `String` | `""` | 操作名（如 `create` / `cancel`） |
| `type` | `OperateType` | `OTHER` | 操作类型：`CREATE` / `UPDATE` / `DELETE` / `QUERY` / `EXPORT` / `IMPORT` / `LOGIN` / `LOGOUT` / `ENABLE` / `DISABLE` / `GRANT` / `REVOKE` / `DOWNLOAD` / `PRINT` / `OTHER` |
| `description` | `String` | `""` | 操作描述，支持 **SpEL 模板**（`#{...}` 包裹），如 `"查询用户 #{#userId}"` |
| `businessId` | `String` | `""` | 业务 ID，**纯 SpEL 表达式**（无 `#{}`），求值结果转字符串，如 `"#userId"`、`"#result.id"` |
| `condition` | `String` | `""` | 记录条件，**纯 SpEL 布尔表达式**；为空或空白视为通过，求值非 `true` 时不记录。如 `"#success"`、`"#costTime > 1000"`（慢调用审计）。与 `recordOn` 取交集 |
| `recordOn` | `RecordOn` | `ALWAYS` | 记录时机：`ALWAYS` 总是 / `SUCCESS` 仅正常返回 / `ERROR` 仅抛出异常。先于 `condition` 短路求值，零 SpEL 成本 |
| `recordRequest` | `boolean` | `true` | 是否记录方法参数（序列化进 `requestBody`）；不控制 `requestQuery` 等 HTTP 快照字段 |
| `recordResponse` | `boolean` | `false` | 是否记录返回值（序列化进 `responseBody`），需显式开启 |

> 注解查找链：目标类 most-specific 方法 → 调用方法（JDK 代理时为接口方法）→ 目标类实现的全部接口上的同签名方法。CGLIB / JDK 代理、标注在接口方法上（JDK 代理场景）均可识别。
> 注意：Spring 创建 CGLIB 代理的资格判定只看目标类方法，若注解**仅**标注在接口方法上且宿主使用 CGLIB 代理（Boot 默认 `proxyTargetClass=true`），advice 不会织入——此时请把注解同时放到实现类方法上。

### 使用示例

```java
// 仅在成功时记录（登录失败不刷日志）——recordOn 比 condition 更直观且零 SpEL 开销
@OperateLog(module = "auth", operation = "login", type = OperateType.LOGIN,
        recordOn = RecordOn.SUCCESS)

// 仅记录失败（排障场景）
@OperateLog(module = "pay", operation = "refund", type = OperateType.UPDATE,
        recordOn = RecordOn.ERROR)

// 权限审计：授权 / 回收
@OperateLog(module = "acl", operation = "grantRole", type = OperateType.GRANT)

// 慢调用审计：只记录超过 1 秒的调用（condition 适合表达这类数值条件）
@OperateLog(module = "report", operation = "export", type = OperateType.EXPORT,
        condition = "#costTime > 1000")

// 需要记录返回值时必须显式开启（默认不记录）
@OperateLog(module = "order", operation = "pay", type = OperateType.CREATE,
        recordResponse = true)

// 大参数方法关闭参数记录（返回值默认也不记录，通常无需额外设置）
@OperateLog(module = "file", operation = "upload", recordRequest = false)

// 想覆盖一个类的多个方法：逐个方法显式标注即可。
// 若确实需要按类粒度全量审计，请自行注册 OperateLogAspect Bean 并扩大切点，
// 而不是把注解贴到类上——类上不识别 @OperateLog。
@OperateLog(module = "order", operation = "cancel", type = OperateType.UPDATE, businessId = "#orderNo")
public void cancel(String orderNo) { ... }
```

## SpEL 支持

`description` / `businessId` / `condition` 均可使用 SpEL，可用变量：

| 变量 | 说明 |
| --- | --- |
| `#p0`、`#p1`... | 按位置的方法参数 |
| `#a0`、`#a1`... | 同 `#p0`（别名） |
| `#参数名` | 方法参数名（依赖编译时保留参数名；应用需启用 `-parameters`，本项目已在 Maven 编译配置中启用） |
| `#result` | 方法返回值（异常时为 `null`） |
| `#error` | 异常对象（正常时为 `null`） |
| `#success` | 是否成功（`boolean`） |
| `#operator` | 当前操作人 `Operator` 的只读快照（可能为 `null`） |
| `#http` | 当前 HTTP 上下文 `HttpContext` 的只读快照（非 Web 环境为 `null`） |
| `#traceId` | 当前链路 traceId（宿主 MDC 无值时为 `null`） |
| `#costTime` | 已耗时（`long`，毫秒） |
| `#startTime` / `#endTime` | 起止时间 `Instant` |
| `#annotation` | 当前方法上的 `@OperateLog` 注解实例 |
| `#context` | 只读上下文视图：可读 `annotation` / `result` / `error` / `http` / `operator` / `traceId` / `success` / `costTime` / `startTime` / `endTime` / `arguments` / `extra`；不暴露 `joinPoint` / `target` / `method` 等内部句柄 |

- `description` 使用**模板语法**：`"订单 #{#orderNo} 支付成功"`，仅 `#{...}` 内求值，其余为字面文本。
- `businessId` / `condition` 为**纯表达式**：`"#orderNo"`、`"#success && #result.count > 0"`。
- 方法参数名与内置变量或位置别名 `#pN` / `#aN` 同名时**以保留名为准**：撞名参数不写入求值上下文（否则 `#result` 会被参数静默改写，审计字段失真），该参数改用 `#p0` / `#a0` 等位置别名取。
- `#pN` / `#aN` / `#参数名` 绑定的是方法入口传入的原始参数对象，表达式在业务方法返回后求值，因此方法内对参数对象的就地修改在这些变量中可见；`requestBody` 则在方法执行前序列化，记录的是入口状态。
- **表达式失败不中断日志**：语法错误 / 空指针访问等按方向降级——`condition` 视为通过（宁可多记不漏记）、`description` 输出模板原文、`businessId` 记 `null`，原因以 debug 日志暴露。
- 需要整体关闭 SpEL 求值（零求值开销）时，注册自定义 `SpelEngine` bean 返回 `new DefaultSpelEngine(false)`：condition 恒通过、description 输出原文、businessId 为 `null`。
- **表达式边界**：SpEL 表达式仅允许来自**编译期注解常量**（即 `@OperateLog` 的 `description` / `businessId` / `condition` 属性值），**禁止运行时动态注入表达式**（如从数据库、配置文件或外部接口读取表达式文本）——这是本组件唯一由代码结构保证的防线，请不要绕过。
  引擎使用受限的 `SimpleEvaluationContext`（不提供类型引用 `T(...)`、构造函数 `new ...`、bean 引用 `@bean` 与静态方法的解析器）；实例方法只放行 getter（`getX` / `isX` / `hasX`）、注解属性以及 Map / Collection / 字符串的只读访问方法（`get` / `size` / `contains` / `length` 等），setter、`add` / `put` / `clear` 等集合修改与其他实例方法都会被拒绝。越界表达式求值失败后按降级方向处理，不会中断日志链路。
  `#operator` / `#http` 绑定只读快照，`#context` 绑定只读视图（不暴露 `joinPoint` / `target` / `method`），表达式无法改写操作人、HTTP 上下文或审计字段。
  但这层边界**仍不是 RCE 承诺**：本组件不做通用 AST 校验，只在求值前拒绝包含赋值或自增自减（`=` / `++` / `--`）的表达式；方法侧只按签名放行只读方法，属性访问能力仍由 Spring 的只读数据绑定提供（例如 `#p0.class` 走不通，依赖它不把 `class` 暴露为属性）。宿主升级 Spring 若改变属性访问器的能力，边界仍会随之变化；若表达式文本可能来自不可信来源，请不要依赖本组件兜底。

## 配置参考（`application.yml`）

所有配置均有合理默认值，零配置即可工作。

```yaml
operate-log:
  enabled: true                    # 总开关；设为 false 整个组件不装配
  application: order-app          # 应用名，写入日志（多应用聚合检索时区分来源）
  environment: prod               # 运行环境标识（dev / test / prod）
  version: 1.0.0                  # 应用版本号
  trace-id-mdc-key: traceId       # traceId 的 MDC key（对齐追踪体系可改为 trace_id 等），只读不写
  http:
    trust-proxy: false            # 是否信任反向代理头（X-Forwarded-For / X-Real-IP）
    capture-headers: false        # 是否采集完整请求头（写入 requestHeaders）
  mask:
    enabled: false                # 是否启用敏感数据脱敏，默认关闭；需要本组件兜底时置 true
    mask-text: "******"          # 脱敏替换文本
    # fields 为【追加】语义（匹配忽略大小写与 _ / - 差异）：内置 20 项默认字段始终脱敏，配置只往里加。
    # 默认字段：password / passwd / pwd / token / accessToken / refreshToken / authorization /
    #          cookie / set-cookie / secret / clientSecret / apiKey / privateKey / accessKey / secretKey / creditCard /
    #          x-api-key / x-auth-token / x-access-token / proxy-authorization
    fields:
      - mobile
      - idCard
  payload:                        # 载荷防护
    max-serialization-length: 0   # 默认序列化器单次 JSON 写出预算（字符），<=0 不限
    max-request-length: 0         # requestBody / requestHeaders / requestQuery / userAgent 最大字符数，<=0 不截断
    max-response-length: 0        # responseBody 最大字符数，<=0 不截断
    max-error-length: 0           # errorStack / errorMessage 最大字符数，<=0 不截断
    max-extra-length: 0           # extra 整体 JSON 最大字符数，<=0 不截断（超限按实际 JSON 长度缩减）
    # ignore-types:               # 在内置安全基线之外追加的忽略类型
    #   - java.util.concurrent.Callable
    # 注意：配置项只追加类型，内置的 Servlet、安全上下文、迭代器、流、字节数组等防护保留。
```

| 配置项 | 默认值 | 说明 |
| --- | --- | --- |
| `operate-log.enabled` | `true` | 总开关。`false` 时自动配置整体不生效 |
| `operate-log.application` | `""` | 应用名 |
| `operate-log.environment` | `""` | 环境标识 |
| `operate-log.version` | `""` | 版本号 |
| `operate-log.trace-id-mdc-key` | `traceId` | traceId 的 MDC key。与链路追踪体系的 MDC 写入 key 对齐（Micrometer/Sleuth 常见 `traceId`，OTel logback 桥接常见 `trace_id`）；**只读不写**，本组件不写入也不清理该 key，MDC 取不到值时 `traceId` 为 `null`，配置空白回退默认 key |
| `operate-log.http.trust-proxy` | `false` | 信任代理头时，客户端 IP 解析顺序：`X-Forwarded-For`（取逗号链最后一个，即可信代理追加值）→ `X-Real-IP` → `getRemoteAddr()`；否则直接取 `getRemoteAddr()`。**仅在应用前存在单一可信代理、且该代理会清洗客户端头并追加转发链时开启**；多级代理需自行注册 `ClientIpResolver` |
| `operate-log.http.capture-headers` | `false` | 开启后采集全部请求头写入 `requestHeaders`（JSON 对象）。请求头可能含凭据；请同时启用脱敏或使用宿主的脱敏策略 |
| `operate-log.mask.enabled` | `false` | 脱敏总开关，**默认关闭**——宿主若已有自己的脱敏方案，保持关闭即可避免重复处理、让日志保留原值可查；需要本组件兜底时置 `true`。作用于 `requestHeaders` / `requestBody` / `responseBody` 三个 JSON 字段、`requestQuery`（按参数名匹配）、`errorMessage` / `errorStack`（纯文本子串匹配）。**不作用于 `extra`**——见字段表说明 |
| `operate-log.mask.mask-text` | `******` | 替换文本 |
| `operate-log.mask.fields` | 空 | 在 20 个内置默认字段之外**追加**的脱敏字段名（匹配忽略大小写，并忽略 `_` / `-` 差异）。默认字段始终生效，无法通过配置移除 |
| `operate-log.payload.max-serialization-length` | `0` | 默认序列化器的 JSON 写出预算（字符），`<=0` 不限。超限时停止当前序列化，整组入参记为 `["<SERIALIZATION_LIMIT>"]`，单值走序列化失败的占位路径。各字段最终长度上限仍单独生效；自定义序列化器需自行实施预算。该预算也参与 `extra` 的逐条可用性探测：单条 `{key:value}` 的 JSON 超过预算时会被判为不可序列化，见 `max-extra-length` |
| `operate-log.payload.max-request-length` | `0` | `requestBody` / `requestHeaders` / `requestQuery` / `userAgent` 最大字符数，`<=0` 不截断；超限时截断为**恰好该长度**（`...[truncated]` 标记计入上限，不外挂）；上限小于 14（标记本身长度）时放不下标记，只截断、不加标记 |
| `operate-log.payload.max-response-length` | `0` | `responseBody` 最大字符数，`<=0` 不截断；标记与小于 14 的边界同 `max-request-length` |
| `operate-log.payload.max-error-length` | `0` | `errorStack` / `errorMessage` 最大字符数，`<=0` 不截断；标记与边界同 `max-request-length` |
| `operate-log.payload.max-extra-length` | `0` | `extra` 整体 JSON 的最大字符数，`<=0` 不截断（与其他三项载荷上限一致）；超限时按单条实际 JSON 长度缩减：`String` 二分截短并保留 `...[truncated]` 标记，非 `String` 按实际大小移除，保留项类型不变；最终结果严格不超过上限。注意：逐条测量复用 `max-serialization-length` 预算——全局预算小于某条目的序列化 JSON 长度时，该条目会被判为不可序列化；字符串值会直接触发整表清空。需要让逐项收缩按本项上限生效时，请把 `max-serialization-length` 保持为 `0`，或设得明显大于 `max-extra-length` |
| `operate-log.payload.ignore-types` | 19 项内置 | 在内置安全类型之外**追加**序列化时跳过的类型（全限定类名，父类/接口命中即算），仅对**顶层入参与顶层返回值**生效，命中后替换为 `<IGNORED:类型简名>`；嵌套 `Iterator` / `BaseStream` 仍由默认序列化模块写为占位符，DTO 内嵌 `byte[]` 不由此配置过滤，默认编码为 Base64。内置集合包含 `Iterator` 和 `BaseStream`，无法通过配置移除，如需不同集合请注册自定义 `PayloadPolicy` bean。字节数组的 JVM 内部名为 `[B`，YAML 里须写成 `- "[B"`（不加引号会被当成流式序列而解析失败） |

> **升级提示**：`payload.ignore-types` 已从“整体替换”改为“追加”，内置安全防护无法再通过配置移除；必须自定义完整集合时，请改注册 `PayloadPolicy` bean。

序列化预算限制的是 Jackson 写出的字符，无法限制 getter 的执行时间或阻止 ORM 延迟加载。
需要采集大对象时，优先用字段和集合规模明确的 DTO，或按方法关闭入参/返回值记录。
>
> **脱敏默认值变更**：`operate-log.mask.enabled` 由 `true` 改为 `false`。宿主若没有自己的脱敏方案，**升级后 `password` / `token` / `authorization` 等内置默认字段会以原值进日志**，请显式配置 `operate-log.mask.enabled: true` 保持原行为。

## 日志输出字段（`OperateLogRecord`）

| 字段 | 来源 | 说明 |
| --- | --- | --- |
| `traceId` | MDC（key = `operate-log.trace-id-mdc-key`，默认 `traceId`） | 链路 ID：**只从 MDC 透传，本组件不自造**。宿主 MDC 中该 key 有值则原样记录，缺失或为空白则为 `null`。需要非空请让追踪体系（Micrometer / Sleuth / OTel 等）在进入业务方法前写入 MDC；本组件不写入、不清理、不传播该 key |
| `application` / `environment` / `version` | 配置 | 应用、环境、版本 |
| `module` / `operation` / `operationType` | 注解 | 模块、操作、操作类型 |
| `description` | 注解 + SpEL | 模板求值后的描述 |
| `businessId` | SpEL | 业务 ID |
| `operatorUserId` / `operatorUserAccount` / `operatorUserName` | `OperatorResolver` | 操作人三要素，未对接时为 `null` |
| `requestMethod` / `requestUrl` / `requestUri` / `requestQuery` | HTTP 上下文 | 请求方法、完整 URL、URI、查询串 |
| `requestHeaders` | HTTP 上下文 + 序列化 | 请求头 JSON（仅 `capture-headers: true` 时） |
| `requestBody` | 方法参数序列化 | 参数 JSON，在方法执行前采集入口快照（`recordRequest = false` 时为 `null`） |
| `responseBody` | 返回值序列化 | 响应 JSON（默认 `null`，需注解显式 `recordResponse = true`） |
| `clientIp` / `userAgent` | HTTP 请求 | 客户端 IP（含代理解析）、User-Agent |
| `success` | 运行时 | 方法是否正常返回 |
| `costTime` | 运行时 | 耗时（毫秒） |
| `startTime` / `endTime` | 运行时 | 起止时间（`Instant`，默认输出 ISO-8601 字符串） |
| `errorType` / `errorMessage` / `errorStack` | 运行时 | 异常类名 / message / 堆栈（message 与堆栈按 `payload.max-error-length` 截断），正常时为 `null` |
| `extra` | `OperateLogContextHolder#putExtra`（业务方法内 / 各 Resolver 内） | 业务自定义字段（Map），写入后随记录落地；**由开发者主动写入，本组件不对其脱敏**（脱敏需要字段的业务语义，工具无法代判，硬猜只会误伤），请勿往 `extra` 里放密码 / token 等敏感数据；坏值（循环引用 / getter 抛错）降级为 `<UNSERIALIZABLE:类型>` 占位、不拖垮整条日志，并按 `payload.max-extra-length` 的实际 JSON 长度规则限长；未写入时为 `null` |

> 默认 Handler 在 JSON 中保留值为 `null` 的日志字段，字段名与表中一致。
> `requestBody` / `responseBody` / `requestHeaders` / `requestQuery` / `userAgent` / `errorMessage` / `errorStack` 均受 `payload.*` 长度上限保护，超限截断。

## 为什么没有 `httpStatus`

日志模型中**不提供 HTTP 状态码**，这是刻意的取舍而非遗漏：环绕通知的 `finally` 早于 Spring MVC 的返回值处理与全局异常处理，`response.getStatus()` 在那个时刻既可能读不到业务即将写入的值、也必然读不到 `ResponseEntity` / `@ResponseStatus` / `@ControllerAdvice` 的最终改写：

```text
Filter → DispatcherServlet → Interceptor#preHandle
        → 【OperateLogAspect：resolve() 采集请求侧 → 业务方法 → finally 落地日志】  ← 切面到此为止
        → HandlerMethodReturnValueHandler（ResponseEntity / @ResponseStatus 在此写 status）
        → @ControllerAdvice / @ExceptionHandler（异常场景在此改 status）
        → Interceptor#afterCompletion → Filter 收尾（容器错误页可能再改成 500）
```

留一个「看起来像最终状态码、实际是过程快照」的字段，比没有更危险（审计上会被当成判据）。因此：

- 审计判据请用 `success` + `errorType` / `errorMessage`（异常路径由切面如实捕获）；
- 需要 HTTP 访问状态码时，请在宿主侧用 `OncePerRequestFilter` / `HandlerInterceptor#afterCompletion` **另记一行访问日志**，用 `traceId`（需宿主已接入追踪体系并写入 MDC）或宿主自己的请求 ID 关联；
- 非要把最终状态码写进同一条审计日志，只能用「延后落地」：自定义 `OperateLogHandler` 先入队、状态定稿后补写再刷出。Starter 不自带 Filter——那会把「单一环绕通知、日志同步落地」的架构换成 Filter + Aspect 双体系。

## 敏感数据脱敏

- **默认关闭**（`operate-log.mask.enabled`）。不少宿主已有自己的脱敏通道（网关、序列化层、`SensitiveDataMasker` 自定义实现等），默认开启只会让同一份数据被处理两遍、并让日志失去原值可查性，因此不配置即不介入。需要本组件兜底时显式置 `true`；关闭时敏感字段按原样写入，这是配置选择而非缺陷。
- 作用于 `requestHeaders`、`requestBody`、`responseBody` 三个 JSON 字符串字段、`requestQuery`（URL 查询参数）以及 `errorMessage` / `errorStack`（异常消息与堆栈）。JSON 脱敏会查找嵌套对象和数组中的敏感字段；字符串值本身是 JSON 对象 / 数组时（例如 `@RequestBody String`）会在受控深度与长度内递归脱敏，避免多一层字符串封装绕过。查询串按参数名匹配；异常文本匹配带赋值符的字段，并识别 `{\"password\":\"...\"}` 这类转义 JSON 键，未加引号的授权头和 Cookie 值会掩码到行尾。
- 方法入参在序列化前按 Java 参数名或显式 MVC 绑定名匹配同一份敏感字段集合，保持 `requestBody` 的数组形状和参数顺序。显式绑定名覆盖 `@RequestParam` / `@RequestHeader` / `@CookieValue` / `@PathVariable` / `@MatrixVariable` / `@RequestPart` 的 `name` 或 `value`（如 `@RequestParam("token")`）。Java 参数名依赖 `-parameters`。默认脱敏规则也读取 JDK 代理所调用的接口方法上的显式绑定名。没有可识别名称的敏感标量，应通过显式命名的 DTO 传入，或关闭对应载荷采集。
- query 参数名先按 `application/x-www-form-urlencoded` **解码再匹配**，`%74oken=...` / `Pass%77ord=...` 这类编码写法与明文同名同等命中，防止编码绕过；输出仍保留参数名原始写法，只替换值。
- 一个敏感字段都没命中时返回原文，不做无谓的重写（避免数字与格式漂移）。
- 字段名匹配**忽略大小写**，并把 `_` / `-` 视为等价分隔符：`Password` / `PASSWORD` / `password`、`clientSecret` / `client_secret` / `client-secret` 均命中同一字段。
- 命中字段的值替换为 `mask-text`（默认 `******`）。`requestQuery` 中的替换值会按 `application/x-www-form-urlencoded` 编码后再写入，以免自定义 `mask-text` 含 `&` / `=` 时破坏 query 结构——例如 `mask-text: "[MASKED]"` 在 query 里显示为 `%5BMASKED%5D`；JSON 与异常文本字段则原样写入。
- 默认脱敏器无法安全处理 JSON 时（例如自定义序列化器返回非 JSON、重复键或多个根值），用 `<MASKED>` 替换整个字段。日志其余部分照常记录。
- 敏感字段集合通过 `operate-log.mask.fields` **追加**。开启脱敏后，20 个内置默认字段（`password` / `passwd` / `pwd` / `token` / `accessToken` / `refreshToken` / `authorization` / `cookie` / `set-cookie` / `secret` / `clientSecret` / `apiKey` / `privateKey` / `accessKey` / `secretKey` / `creditCard` / `x-api-key` / `x-auth-token` / `x-access-token` / `proxy-authorization`）**始终脱敏，配置无法移除**——避免「只想加一个字段」却把既有脱敏项一起关掉。`authorization` / `proxy-authorization` / `cookie` / `set-cookie` 在异常文本中按凭证类头处理，命中的值会一直掩码到行尾，避免值里的逗号、分号被当作边界而漏出后半段。
- **作用边界**：脱敏仅作用于 `requestHeaders`、`requestBody`、`responseBody`、`requestQuery`、`errorMessage` 和 `errorStack`；`requestUrl`（不含 query 的完整 URL）、`userAgent`、`extra` 及其他元数据字段不经过脱敏管道。`extra` 只按开发者显式写入的内容采集，不做字段语义猜测或自动脱敏。

## 扩展点

以下接口均可通过注册同名 Bean 覆盖默认实现（自动配置全部标注 `@ConditionalOnMissingBean`，用户 Bean 优先）：

| 扩展点 | 默认实现 | 用途 |
| --- | --- | --- |
| `OperateLogHandler` | `DefaultOperateLogHandler`（通过 SLF4J INFO 输出单行 JSON，前缀 `operate-log=`） | 替换日志落地方式：写数据库 / MQ / ES / 审计系统 |
| `OperatorResolver` | 匿名（返回 `null`） | 对接登录态，提供 `userId` / `userAccount` / `userName` |
| `HttpContextResolver` | Starter 内置（`javax` / `jakarta` 自动选择） | 定制 HTTP 上下文采集（如接入非 Servlet 容器） |
| `ClientIpResolver` | Starter 内置（含 `trust-proxy` 逻辑） | 定制客户端 IP 解析策略 |
| `OperateLogSerializer` | `DefaultOperateLogSerializer`（日志专用 `ObjectMapper`） | 更换序列化器（如 Gson、自定义日期格式） |
| `SensitiveDataMasker` | `DefaultSensitiveDataMasker`（方法入参、JSON、查询串、异常文本） | 定制脱敏规则（如手机号部分掩码 `138****1234`） |
| `SpelEngine` | `DefaultSpelEngine`（每次调用重新解析表达式；`new DefaultSpelEngine(false)` 可整体直通） | 定制表达式引擎（如增加自定义函数） |
| `PayloadPolicy` | 按 `operate-log.payload.*` 组装 | 定制载荷防护（自定义截断 / 忽略类型逻辑，注册 Bean 即覆盖） |

Starter 的默认日志序列化器和 Handler 也会把嵌套的 `Iterator`、`BaseStream` 写为占位符，避免读取或关闭业务对象。自定义序列化器或 Handler 时，请对这些对象记录摘要或占位符。

### 示例：业务自定义字段（extra）

落库方常常要记一些日志模型没有的业务字段（渠道、金额、审批单号……）。无需扩展 `OperateLogRecord`，在业务方法内写 `extra` 即可（操作人角色等登录态属性同理，在 `OperatorResolver` 内写，见「快速开始」第 3 步）：

```java
@OperateLog(module = "order", operation = "cancel", type = OperateType.UPDATE,
        businessId = "#orderNo")
public void cancel(String orderNo) {
    Order order = orderService.get(orderNo);
    OperateLogContextHolder.putExtra("channel", order.getChannel());
    OperateLogContextHolder.putExtra("amount", order.getAmount());
    orderService.doCancel(orderNo);
}
```

- 记录 JSON 中体现为 `"extra":{"channel":"APP","amount":9900}`；未写入时 `extra` 为 `null`。
- 切面管辖范围之外（如业务另起的异步线程）调用是安全 no-op，不抛异常、不入日志。
- 默认 Handler 用组件内部的 Jackson 把 `extra` 原样写入日志；配置的 `OperateLogSerializer` 只负责入参 / 返回值 / 异常文本的序列化，并参与 `extra` 的可用性探测与长度测量，不参与最终写出。**本组件不对 `extra` 做自动脱敏**（脱敏开关 `mask.enabled` 不覆盖它），请勿放入密码 / token 等敏感数据。

### 示例：落库 Handler

落库时由宿主的 Handler 或数据库按目标表的规则生成主键。

```java
@Bean
public OperateLogHandler operateLogHandler(OperateLogJdbcRepository repository) {
    return record -> repository.insert(record); // 替换默认的 SLF4J 输出
}
```

### 示例：手机号部分掩码

自定义实现应同时处理 `mask`、`maskPlainText` 与 `maskQuery`。即使只覆写 `mask`，`maskPlainText` 也会回退到内置默认字段；要使用自定义字段或替换文本，请覆写 `maskPlainText`。`maskArguments` 的默认实现保护内置敏感参数；需要追加参数名或更换掩码时，可委托给配置过的默认脱敏器。

```java
@Bean
public SensitiveDataMasker operateLogSensitiveDataMasker() {
    Set<String> fields = new HashSet<String>(Arrays.asList("mobile", "phone"));
    SensitiveDataMasker base = new DefaultSensitiveDataMasker(fields, null);
    return new SensitiveDataMasker() {
        @Override
        public String mask(String content) {
            return postProcess(base.mask(content));
        }

        @Override
        public Object[] maskArguments(java.lang.reflect.Method method, Object[] arguments) {
            return base.maskArguments(method, arguments);
        }

        @Override
        public String maskPlainText(String text) {
            return base.maskPlainText(text);
        }

        @Override
        public String maskQuery(String query) {
            return base.maskQuery(query);
        }
    };
}
```

### 示例：仅记录慢调用

配合注解 `condition` 属性零代码实现（见「使用示例」），无需扩展点。

## 工作原理

```text
@OperateLog 方法调用
        │
        ▼
OperateLogAspect @Around 拦截
        │
        ├─► 透传 MDC traceId（key 可配，无值则留 null）
        ├─► 绑定线程上下文（OperateLogContextHolder.bind）
        ├─► OperatorResolver 解析操作人（异常降级 null；resolve() 内可写 extra）
        ├─► HttpContextResolver#resolve() 采集 HTTP 请求侧信息：method/url/uri/query/headers/ip/UA
        │     （不采集 response status，理由见「为什么没有 httpStatus」）
        ├─► 序列化入参快照（requestBody 必须在业务方法前采集，否则方法内修改 DTO 会进入日志）
        ▼
   执行业务方法（正常 → result；异常 → error 并原样抛出）
        │
        ▼
   finally 中 finishQuietly（本方法绝不抛出：日志侧异常若逃逸会顶替业务异常）
        ├─► 计时（endTime / costTime）
        └─► handleSafely（全程 try-catch Throwable，绝不影响业务；失败以 warn 暴露）
              ├─► recordOn（ALWAYS/SUCCESS/ERROR）先行短路 → 不满足直接跳过
              ├─► condition SpEL 条件不满足 → 直接跳过
              ├─► 组装 OperateLogRecord（使用入口快照 + 忽略类型过滤 + 整组/逐元素序列化降级 + 脱敏 + 截断）
              └─► OperateLogHandler.handle(record)
        └─► 恢复/清理 OperateLogContextHolder（嵌套场景还原外层，线程池零泄漏）
```

关键设计保证：

- **业务无感**：切面在业务调用前解析注解、上下文并采集入参快照，在 `finally` 中组装和落地。各阶段的日志侧故障，包括诊断日志后端自身的异常，都不会阻止业务执行或替换业务异常。
- **组件可观测**：解析和组装故障以 `warn` 记录；JSON 脱敏和表达式求值故障可用 `logging.level.io.github.devoracode.operatelog=debug` 查看。组件诊断只保留故障阶段、异常类型或累计次数，避免异常消息和堆栈中的数据进入诊断日志。
- **解析降级**：操作人 / HTTP 上下文解析各自独立 try-catch，单个解析器故障只损失对应字段，其余字段照常落地。
- **finally 不吞业务异常**：切面 `finally` 内的计时、组装与落地全部包在 `finishQuietly` 的
  `catch (Throwable)` 中——日志收尾异常绝不允许顶替业务异常（`recordOn=ERROR` 的审计恰恰依赖这点）。
- **序列化隔离**：参数整体序列化失败时逐元素降级，坏元素替换为 `<UNSERIALIZABLE:类型>` 占位、其余照常记录；返回值序列化失败降级为占位符。默认 Handler 在整条 JSON 最终写出失败时，会再输出一条只含 `traceId` / `module` / `operation` / `success` / `errorType` 等安全元数据的降级记录，避免审计记录完全消失；自定义 Handler 仍需自行保证降级路径。

## 双栈 Starter 说明

`operate-log-spring-boot-starter` 以 **JDK 8 / Java 8 字节码**编译，同时服务两类宿主：

| 宿主 | Servlet API | 生效实现 | 注册机制 |
| --- | --- | --- | --- |
| Spring Boot 2.x（JDK 8+） | `javax.servlet` | `...boot.servlet.javax` 栈 | `META-INF/spring.factories` |
| Spring Boot 3.x（JDK 17+） | `jakarta.servlet` | `...boot.servlet.jakarta` 栈 | `META-INF/spring/...AutoConfiguration.imports` |

- 装配结构：与栈无关的 Bean 直接定义在入口类，Servlet 栈配置内联为成员类，其条件**两两互斥**：

  ```text
  OperateLogAutoConfiguration              operate-log.enabled 总开关 + 属性绑定
  │   与栈无关的 Bean 直接定义在本类：Serializer / Masker / SpelEngine / PayloadPolicy / Handler / Aspect
  ├── JakartaServletConfiguration           Spring Web 使用 jakarta.servlet
  ├── JavaxServletConfiguration             Spring Web 使用 javax.servlet
  └── FallbackConfiguration                 无可用的 Servlet 栈
  ```

  两种 Servlet API 同时出现在 classpath 时，以宿主 Spring Web 的 `RequestContextListener` 所实现的 Servlet 接口为准。
  缺少 Spring Web 或对应的 Servlet API 时使用空实现。每套配置中的 `@ConditionalOnMissingBean` 仍会让位给用户自定义 Bean。
- 可选依赖按类名检查，条件 bean 方法的返回/参数类型只出现 core 接口（栈专属类型只在方法体内 `new`）。
- Starter 的 Boot / Spring 相关编译依赖全部为 `provided`，不向宿主传递任何 Boot 2.7 坐标，与 Boot 3 宿主零冲突。
- `operate-log-core` 中 Spring、SLF4J、Jackson 为 `optional`（版本只用于 core 自身编译，
  不进消费者依赖图）；aspectjweaver / commons-lang3 保留 compile 传递
  （宿主不必然提供；版本 == Boot 2.7.18 基线，不会反向压过宿主版本）。
  于是 Boot 2 宿主解析到 Spring 5.x / Jackson 2.13、Boot 3 宿主解析到 Spring 6.x / Jackson 2.17：
  宿主框架版本始终由宿主自己定，
  可分别用 `mvn -B -pl operate-log-test-boot2,operate-log-test-boot3 dependency:tree` 核对。
- jakarta 栈编译期使用 Servlet API 5.0.0（Java 8 字节码），运行时兼容 Boot 3 提供的 6.0.0。

## 支持的版本

| 宿主 | 支持范围 | 验证基线（示例工程所用版本） | 说明 |
| --- | --- | --- | --- |
| Spring Boot 2.x | **2.2+ 全 2.x 线** | **Boot 2.7.18**（JDK 8 起，17 / 21 亦可） | 自动配置经 `spring.factories` 注册（Boot 2 全系一致）；2.0 / 2.1 理论可用（Spring < 5.2 忽略 `proxyBeanMethods` 属性，仅退化为 CGLIB 全代理），未列入认证范围；1.x 不支持 |
| Spring Boot 3.x | **3.0 – 3.5 全 3.x 线** | **Boot 3.3.13**（JDK 17+，由 `boot3-test` profile 自动纳入） | `AutoConfiguration.imports` 注册机制自 3.0 起一致；所用 Spring / Servlet API 均为跨小版本稳定面 |
| Spring Boot 4.x | 未认证 | — | Boot 4 默认使用 Jackson 3（`tools.jackson`）。本组件的自动配置需要 Jackson 2（`com.fasterxml.jackson`）的 `jackson-databind` 和 `jackson-datatype-jsr310` 依赖 |

- **JDK**：发布物字节码为 Java 8，任意 Boot 2 宿主 JDK ≥ 8；Boot 3 宿主跟随
  Spring Framework 6 要求 JDK ≥ 17。
- **Servlet API**：jakarta 实现按 Servlet 5.0 编译，运行于 5.0 / 6.0 / 6.1
  均可（仅使用签名一致的 API）。
- **PR 检查**：JDK 8 跑 Boot 2 基线和 Javadoc（告警即失败），JDK 17 跑双栈测试并检查两套 Servlet 适配器的源码对称性；
  另以 Boot 2.2.13 / 3.5.8 两条哨兵覆盖兼容区间两端。原有状态检查 `test (JDK 8, Boot 2.7.18)` 汇总这些任务，
  全部通过时才通过。完整兼容性矩阵在推送 `main` 或手动触发时运行。
- 日志字段与扩展点接口只依赖上述版本区间内稳定的公共 API。
- 提示：截至 2026-09，Boot 2.x / 3.x 各线在**上游均已 OSS 停止维护**，
  安全补丁请自行评估（商业延长支持如 HeroDevs NES 可选）。

## 已知限制与规划

当前版本不包含（可按需向社区提 PR 或等待后续版本）：

- 异步 / 批量 Handler（当前 Handler 同步调用；自定义 Handler 访问外部存储时应设超时，异步时使用有界队列并明确队满策略）。
- 内置 JDBC / MQ / Redis / ES Handler（请通过 `OperateLogHandler` 扩展点自行落地）。
- 注解只支持方法级（`@Target(METHOD)`）：不提供类级标注与「类级默认值继承」。需要整类全量审计时，
  自行注册 `OperateLogAspect` / 扩大切点，而不是把注解贴到类上。
- CGLIB 代理 + 注解仅标注接口方法（advice 不织入，见「注解属性」处的说明；JDK 代理场景已支持接口注解查找）。
- 不记录 HTTP 状态码：切面时刻取不到最终值，`ResponseEntity` / `@ResponseStatus` /
  `@ControllerAdvice` 改写的状态一律不在审计日志里，见「为什么没有 `httpStatus`」。
- `success` 表示日志切面观察到的调用是否正常返回，**不能作为事务提交结果**。切面与事务通知的默认顺序
  均为 `Ordered.LOWEST_PRECEDENCE`，相对次序没有保证。事务通知位于外层时，日志可能在事务提交前就已落地；
  位于内层时，提交异常如果向外传播，切面可以记录到异常。即使 `success = true`，事务仍可能因被标记为
  `rollback-only` 而回滚，或等待外层事务完成。
- 需要按事务结果审计时，在实际事务和事务同步均已激活时，注册 `TransactionSynchronization`，
  在 `afterCompletion(status)` 中按 `STATUS_COMMITTED`、`STATUS_ROLLED_BACK` 或 `STATUS_UNKNOWN` 落地。
  例如给事务通知较小的 order 值，使其位于日志切面外层；同步 `OperateLogHandler` 可以检查
  `TransactionSynchronizationManager.isActualTransactionActive()` 和 `isSynchronizationActive()` 后注册回调。
  要覆盖全部事务结果，使用 `recordOn = ALWAYS` 并避免以 `success` 过滤记录。回调应使用已组装的记录；
  若要写入数据库，使用独立事务（`REQUIRES_NEW`）。没有活动事务时单独处理。
- traceId **只透传，不自造**：本组件从不写入或清理宿主 MDC。宿主未接入 Sleuth / Micrometer /
  OTel 等链路追踪体系、MDC 里没有对应 key 时，`traceId` 就是 `null`——本组件不会生成 UUID 充数，
  因为自造值不参与任何分布式追踪，字段名叫 `traceId` 却与真实链路无关，比留空更容易误导排查。
  需要该字段有值，请让追踪体系在进入业务方法前写入 MDC。
- traceId **不跨服务**：即便有值，跨进程传递也完全依赖宿主追踪体系（Micrometer / Sleuth / OTel）
  自己的传播能力，本组件不参与传播。
- 注解缓存的键是字符串（`目标类名#方法签名`），**不持有 `Class` 引用**，因此类可正常卸载。
  代价是每次被拦截的调用都要拼一次方法签名，比直接用 `Method` 的 `hashCode` 略贵；
  换来的是缓存结构为单层 map，且键可读、便于排查。
- `extra` 与 traceId 都随线程走：业务方法内切换线程的场景（`@Async`、自建线程池、
  `CompletableFuture` 默认线程池等）不会自动传播——切线程后 `OperateLogContextHolder#putExtra`
  写入的字段不再归属当前记录，MDC 也不会跟着切过去，traceId 关联同样失效。跨线程需要时自行传递
  上下文（如以 `TaskDecorator` 包装任务，在异步方法内重新 `putExtra`；MDC 则由追踪体系自己传播）。

> 已实现（原计划项）：载荷长度截断（`operate-log.payload.*`）、序列化忽略类型与逐元素降级、
> `extra` 自定义字段通道、traceId MDC key 可配置（`trace-id-mdc-key`）、
> `recordOn` 记录时机过滤、`OperateType` 扩展（GRANT / REVOKE / DOWNLOAD / PRINT）。

## License

本项目基于 [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0) 开源，详见 [LICENSE](LICENSE)。
