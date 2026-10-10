package io.vproxy.base.util.bytearray;

import io.vproxy.base.util.ByteArray;

import java.nio.ByteBuffer;

public class OneByteArray extends AbstractDefaultImplByteArray {
    private byte b;

    public OneByteArray() {
    }

    public OneByteArray(byte b) {
        this.b = b;
    }

    @Override
    public byte get(int idx) {
        if (idx == 0)
            return b;
        throw new ArrayIndexOutOfBoundsException("off=" + idx);
    }

    @Override
    public ByteArray set(int idx, byte value) {
        if (idx == 0) {
            b = value;
            return this;
        }
        throw new ArrayIndexOutOfBoundsException("off=" + idx);
    }

    @Override
    public int length() {
        return 1;
    }

    @Override
    public void byteBufferPut(ByteBuffer dst, int off, int len) {
        checkBoundForByteBufferAndOffsetAndLength(dst, off, len);
        if (len == 0)
            return;
        dst.put(b);
    }

    @Override
    public void byteBufferGet(ByteBuffer src, int off, int len) {
        checkBoundForByteBufferAndOffsetAndLength(src, off, len);
        if (len == 0)
            return;
        b = src.get();
    }

    @Override
    public void toNewJavaArray(byte[] dst, int dstOff, int srcOff, int srcLen) {
        if (srcLen == 0) return;
        dst[dstOff] = b;
    }
}
