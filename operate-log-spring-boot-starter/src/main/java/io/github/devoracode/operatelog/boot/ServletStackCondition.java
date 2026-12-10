package io.github.devoracode.operatelog.boot;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

// Servlet 栈条件：仅当宿主 Spring Web 使用匹配的 Servlet API 时命中，三者两两互斥。
abstract class ServletStackCondition implements Condition {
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
