package io.github.devoracode.operatelog.boot.servlet.jakarta;

import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 从 {@code RequestContextHolder} 取当前线程绑定的本栈请求。
 *
 * <p>走 {@code resolveReference(REFERENCE_REQUEST)} 而非 {@code getRequest()}：后者返回类型
 * 在 Spring 5.3 与 6 的描述符不同，跨版本调用会抛 {@code NoSuchMethodError}；
 * {@code RequestAttributes} 签名两代一致。非 Web 场景或非本栈宿主返回 {@code null}。</p>
 */
final class JakartaRequestAccess {
    private JakartaRequestAccess() {
    }

    static HttpServletRequest currentRequest() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes == null) {
            return null;
        }
        Object requestObject = attributes.resolveReference(RequestAttributes.REFERENCE_REQUEST);
        if (!(requestObject instanceof HttpServletRequest)) {
            return null;
        }
        return (HttpServletRequest) requestObject;
    }
}
