package io.github.devoracode.operatelog.boot;

import org.springframework.util.ClassUtils;

// 宿主 Spring Web 编译时依赖的 Servlet API 栈；ServletStackCondition 据此两两互斥。
enum ServletStack {
    JAKARTA("jakarta.servlet"), JAVAX("javax.servlet"), NONE(null);

    private final String servletPackage;

    ServletStack(String servletPackage) {
        this.servletPackage = servletPackage;
    }

    static ServletStack detect(ClassLoader classLoader) {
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
