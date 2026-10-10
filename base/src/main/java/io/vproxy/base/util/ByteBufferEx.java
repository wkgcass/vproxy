package io.vproxy.base.util;

import java.nio.ByteBuffer;

public class ByteBufferEx {
    protected final int cap;
    protected final ByteBuffer buffer;

    public ByteBufferEx(ByteBuffer buffer) {
        this.buffer = buffer;
        cap = buffer.capacity();
    }

    public ByteBuffer realBuffer() {
        return buffer;
    }

    public void clean() {
    }

    protected ByteBuffer checkedBuffer() {
        return buffer;
    }

    public int capacity() {
        return checkedBuffer().capacity();
    }

    public int limit() {
        return checkedBuffer().limit();
    }

    public ByteBufferEx limit(int limit) {
        checkedBuffer().limit(limit);
        return this;
    }

    public int position() {
        return checkedBuffer().position();
    }

    public ByteBufferEx position(int position) {
        checkedBuffer().position(position);
        return this;
    }

    public ByteBufferEx get(byte[] dst, int off, int len) {
        checkedBuffer().get(dst, off, len);
        return this;
    }

    public ByteBufferEx put(ByteBufferEx src) {
        checkedBuffer().put(src.checkedBuffer());
        return this;
    }

    public ByteBufferEx put(byte[] bytes) {
        checkedBuffer().put(bytes);
        return this;
    }

    public ByteBufferEx flip() {
        checkedBuffer().flip();
        return this;
    }

    public ByteBufferEx putLong(long l) {
        checkedBuffer().putLong(l);
        return this;
    }

    public ByteBufferEx get(byte[] array) {
        checkedBuffer().get(array);
        return this;
    }
}
