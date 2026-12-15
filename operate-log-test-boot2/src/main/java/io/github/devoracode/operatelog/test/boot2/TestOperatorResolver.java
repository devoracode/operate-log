package io.github.devoracode.operatelog.test.boot2;

import io.github.devoracode.operatelog.context.OperateLogContext;
import io.github.devoracode.operatelog.context.OperateLogContextHolder;
import io.github.devoracode.operatelog.internal.OperateLogConstants;
import io.github.devoracode.operatelog.model.Operator;
import io.github.devoracode.operatelog.resolver.OperatorResolver;

import java.time.Instant;

/**
 * 测试操作人解析器：支持 {@link OperateLogConstants#CHAOS_OPERATOR} 故障注入，用于验证解析器故障
 * 只让 operator 字段降级为 {@code null}，不影响业务与其他字段；
 * {@link OperateLogConstants#CHAOS_OPERATOR_EXTRA} 打开时按宿主扩展角色的写法往 {@code extra} 追加属性；
 * {@link #WALL_CLOCK_ROLLBACK} 打开时把上下文起点拨到未来，模拟系统时钟回拨。
 */
public class TestOperatorResolver implements OperatorResolver {
    /** 测试开关：墙钟起点前移，验证 {@code costTime} 仍由单调时钟计算。 */
    public static final String WALL_CLOCK_ROLLBACK = "wall-clock-rollback";

    @Override
    public Operator resolve() {
        if (ChaosFlags.isActive(WALL_CLOCK_ROLLBACK)) {
            OperateLogContext context = OperateLogContextHolder.current();
            if (context != null) {
                // 模拟系统时钟回拨：保留未来起点的墙钟快照，验证耗时仍由单调时钟计算。
                context.setStartTime(Instant.now().plusSeconds(60));
            }
        }
        if (ChaosFlags.isActive(OperateLogConstants.CHAOS_OPERATOR_EXTRA)) {
            OperateLogContextHolder.putExtra("roleId", "20001");
            OperateLogContextHolder.putExtra("roleCode", "ADMIN");
            OperateLogContextHolder.putExtra("roleName", "超级管理员");
        }
        ChaosFlags.throwIfActive(OperateLogConstants.CHAOS_OPERATOR, "chaos: operator resolver down");
        return Operator.builder()
                .userId("10001")
                .userAccount("demo")
                .userName("测试用户")
                .build();
    }
}
