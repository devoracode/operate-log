package io.github.devoracode.operatelog.boot.servlet.jakarta;

import io.github.devoracode.operatelog.boot.servlet.ServletRequestUtils;
import io.github.devoracode.operatelog.resolver.ClientIpResolver;
import org.apache.commons.lang3.StringUtils;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Servlet 客户端 IP 解析器。
 *
 * <p>一个类只 import 一种 Servlet API（javax/jakarta 混用会在单栈宿主触发
 * {@link NoClassDefFoundError}），两套实现分开，由自动配置按宿主 Spring Web 使用的 Servlet API 装配。</p>
 */
public class JakartaClientIpResolver implements ClientIpResolver {
    private static final String FORWARDED_FOR = "X-Forwarded-For";
    private static final String REAL_IP = "X-Real-IP";
    /** 代理头长度上限：超长头几乎必为伪造 / 溢出攻击载荷，直接判为不可信。 */
    private static final int MAX_HEADER_LENGTH = 256;
    private final boolean trustProxy;

    public JakartaClientIpResolver(boolean trustProxy) {
        this.trustProxy = trustProxy;
    }

    @Override
    public String resolve() {
        HttpServletRequest request = JakartaRequestAccess.currentRequest();
        if (request == null) {
            return null;
        }
        // 信任代理时取代理透传头，但必须过 IP 格式 + 长度校验，非法即回落到直连地址
        if (this.trustProxy) {
            String forwardedFor = request.getHeader(FORWARDED_FOR);
            if (StringUtils.isNotBlank(forwardedFor)) {
                // XFF 左侧可由客户端预置，只接受当前可信代理追加的链尾
                if (forwardedFor.length() <= MAX_HEADER_LENGTH) {
                    int separator = forwardedFor.lastIndexOf(',');
                    String candidate = StringUtils.trim(forwardedFor.substring(separator + 1));
                    if (ServletRequestUtils.isValidIp(candidate)) {
                        return candidate;
                    }
                }
            }
            String realIp = request.getHeader(REAL_IP);
            if (StringUtils.isNotBlank(realIp)) {
                String trimmed = StringUtils.trim(realIp);
                if (trimmed.length() <= MAX_HEADER_LENGTH && ServletRequestUtils.isValidIp(trimmed)) {
                    return trimmed;
                }
            }
        }
        // 兜底：容器直连地址（不可被客户端头伪造）
        return request.getRemoteAddr();
    }
}
