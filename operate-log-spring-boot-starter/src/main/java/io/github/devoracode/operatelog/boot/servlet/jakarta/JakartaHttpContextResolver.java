package io.github.devoracode.operatelog.boot.servlet.jakarta;

import io.github.devoracode.operatelog.boot.servlet.ServletRequestUtils;
import io.github.devoracode.operatelog.model.HttpContext;
import io.github.devoracode.operatelog.resolver.ClientIpResolver;
import io.github.devoracode.operatelog.resolver.HttpContextResolver;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;

/**
 * Servlet HTTP 上下文解析器：从 {@code RequestContextHolder} 取宿主请求，
 * 采集请求侧快照。
 *
 * <p>只读 request，不采集 response 状态码。</p>
 */
public class JakartaHttpContextResolver implements HttpContextResolver {
    /** 本栈 IP 解析器，可与本类共享同一条 request 通道。 */
    private final ClientIpResolver clientIpResolver;
    private final boolean captureHeaders;

    public JakartaHttpContextResolver(ClientIpResolver clientIpResolver, boolean captureHeaders) {
        this.clientIpResolver = clientIpResolver;
        this.captureHeaders = captureHeaders;
    }

    @Override
    public HttpContext resolve() {
        HttpServletRequest request = JakartaRequestAccess.currentRequest();
        if (request == null) {
            return null;
        }
        Map<String, String> headers = this.captureHeaders
                ? ServletRequestUtils.resolveHeaders(request.getHeaderNames(), request::getHeaders)
                : null;
        return HttpContext.builder()
                .method(request.getMethod())
                .url(request.getRequestURL().toString())
                .uri(request.getRequestURI())
                .query(request.getQueryString())
                .ip(this.clientIpResolver.resolve())
                .userAgent(request.getHeader("User-Agent"))
                .headers(headers)
                .build();
    }
}
