package io.github.devoracode.operatelog.aspect;

import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * 异常堆栈采集器：把 {@link Throwable} 的堆栈格式化成文本，并在写入过程中按长度上限截断。
 *
 * <p>截断是「边写边丢」的：超出上限的字符不再进入底层缓冲区，只置位截断标记，
 * 因此不会先生成完整堆栈再截断，高频异常场景下省去一次完整字符串的分配与拷贝。
 * {@code limit <= 0} 表示不截断，此时缓冲区仍按 8192 字符预分配，避免大堆栈反复扩容。</p>
 *
 * @since 1.1.3
 */
final class StackTraceCapture {
    private final LimitedStringWriter writer;

    StackTraceCapture(int limit) {
        this.writer = new LimitedStringWriter(limit);
    }

    /**
     * 采集 {@code throwable} 的堆栈文本，内容等价于 {@code printStackTrace}，超出上限即停止写入。
     *
     * <p>底层有界 writer 是实例字段，多次调用会追加而非覆盖。</p>
     *
     * @param throwable 待采集的异常，调用方保证非 {@code null}
     * @return 堆栈文本；超限时为截断后的前缀
     */
    String capture(Throwable throwable) {
        PrintWriter printWriter = new PrintWriter(this.writer);
        throwable.printStackTrace(printWriter);
        printWriter.flush();
        return this.writer.toString();
    }

    /**
     * 最近一次 {@link #capture(Throwable)} 是否因超出上限丢弃过字符。
     *
     * @return 丢弃过字符返回 {@code true}；上限为 {@code <= 0}（不截断）时恒为 {@code false}
     */
    boolean isTruncated() {
        return this.writer.truncated;
    }

    /**
     * 有界 {@link StringWriter}：累计写入超过 {@code limit} 后丢弃后续字符并置位 {@code truncated}。
     *
     * <p>{@code limit <= 0} 表示不截断。三个 {@code write} 重载全部覆写，保证批量写入也不越界；
     * 单次写入会超限时只写入容纳得下的部分。</p>
     */
    private static final class LimitedStringWriter extends StringWriter {
        private final int limit;
        private boolean truncated;

        private LimitedStringWriter(int limit) {
            // limit<=0（不截断）同样按 8192 预分配：初始 256 会让大堆栈多次扩容拷贝，高频异常场景放大 GC 压力
            super(limit > 0 ? Math.min(limit, 8192) : 8192);
            this.limit = limit;
        }

        @Override
        public void write(int c) {
            if (this.limit <= 0 || getBuffer().length() < this.limit) {
                super.write(c);
            } else {
                this.truncated = true;
            }
        }

        @Override
        public void write(char[] cbuf, int off, int len) {
            if (this.limit <= 0) {
                super.write(cbuf, off, len);
                return;
            }
            int remaining = this.limit - getBuffer().length();
            if (remaining > 0) {
                super.write(cbuf, off, Math.min(len, remaining));
            }
            if (len > remaining) {
                this.truncated = true;
            }
        }

        @Override
        public void write(String str, int off, int len) {
            if (this.limit <= 0) {
                super.write(str, off, len);
                return;
            }
            int remaining = this.limit - getBuffer().length();
            if (remaining > 0) {
                super.write(str, off, Math.min(len, remaining));
            }
            if (len > remaining) {
                this.truncated = true;
            }
        }
    }
}
