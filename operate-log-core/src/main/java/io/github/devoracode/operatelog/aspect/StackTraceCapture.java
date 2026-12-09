package io.github.devoracode.operatelog.aspect;

import java.io.PrintWriter;
import java.io.StringWriter;

final class StackTraceCapture {
    private final LimitedStringWriter writer;

    StackTraceCapture(int limit) {
        this.writer = new LimitedStringWriter(limit);
    }

    String capture(Throwable throwable) {
        PrintWriter printWriter = new PrintWriter(this.writer);
        throwable.printStackTrace(printWriter);
        printWriter.flush();
        return this.writer.toString();
    }

    boolean isTruncated() {
        return this.writer.truncated;
    }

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
