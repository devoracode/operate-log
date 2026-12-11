package io.github.devoracode.operatelog.payload;

import lombok.Getter;

/**
 * 载荷长度上限：request / response / error / extra 四类上限的整体值对象。
 *
 * <p>各上限 {@code <= 0} 表示不截断，语义与 {@link PayloadPolicy} 一致。</p>
 *
 * @since 1.1.4
 */
@Getter
public class PayloadLimits {
    private final int maxRequestLength;
    private final int maxResponseLength;
    private final int maxErrorLength;
    private final int maxExtraLength;

    /**
     * @param maxRequestLength request 载荷最大字符数
     * @param maxResponseLength response 载荷最大字符数
     * @param maxErrorLength 错误载荷最大字符数
     * @param maxExtraLength extra 载荷最大字符数
     */
    public PayloadLimits(int maxRequestLength,
                         int maxResponseLength,
                         int maxErrorLength,
                         int maxExtraLength) {
        this.maxRequestLength = maxRequestLength;
        this.maxResponseLength = maxResponseLength;
        this.maxErrorLength = maxErrorLength;
        this.maxExtraLength = maxExtraLength;
    }
}
