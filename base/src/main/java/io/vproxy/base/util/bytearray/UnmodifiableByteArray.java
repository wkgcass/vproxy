package io.vproxy.base.util.bytearray;

import io.vproxy.base.util.ByteArray;

import java.nio.ByteBuffer;

public class UnmodifiableByteArray extends AbstractByteArray {
    private final ByteArray array;

    public UnmodifiableByteArray(ByteArray array) {
        this.array = array;
    }

    @Override
    public ByteArray unmodifiable() {
        return this;
    }

    @Override
    public byte[] toJavaArray() {
        return array.toJavaArray();
    }

    @Override
    public byte get(int idx) {
        return array.get(idx);
    }

    @Override
    public ByteArray set(int idx, byte value) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int length() {
        return array.length();
    }

    @Override
    public long retainedBackingSize() {
        // concatOrCopy historically treats this wrapper as an opaque leaf.
        return length();
    }

    @Override
    public int uint16(int offset) {
        return array.uint16(offset);
    }

    @Override
    public int uint16ReverseNetworkByteOrder(int offset) {
        return array.uint16ReverseNetworkByteOrder(offset);
    }

    @Override
    public int int32(int offset) {
        return array.int32(offset);
    }

    @Override
    public int int32ReverseNetworkByteOrder(int offset) {
        return array.int32ReverseNetworkByteOrder(offset);
    }

    @Override
    public long uint32(int offset) {
        return array.uint32(offset);
    }

    @Override
    public long uint32ReverseNetworkByteOrder(int offset) {
        return array.uint32ReverseNetworkByteOrder(offset);
    }

    @Override
    public long int64(int offset) {
        return array.int64(offset);
    }

    @Override
    public long int64ReverseNetworkByteOrder(int offset) {
        return array.int64ReverseNetworkByteOrder(offset);
    }

    @Override
    public int uint24(int offset) {
        return array.uint24(offset);
    }

    @Override
    public int uint24ReverseNetworkByteOrder(int offset) {
        return array.uint24ReverseNetworkByteOrder(offset);
    }

    @Override
    public ByteArray int16(int offset, int val) {
        throw new UnsupportedOperationException();
    }

    @Override
    public ByteArray int16ReverseNetworkByteOrder(int offset, int val) {
        throw new UnsupportedOperationException();
    }

    @Override
    public ByteArray int32(int offset, int val) {
        throw new UnsupportedOperationException();
    }

    @Override
    public ByteArray int32ReverseNetworkByteOrder(int offset, int val) {
        throw new UnsupportedOperationException();
    }

    @Override
    public ByteArray int64(int offset, long val) {
        throw new UnsupportedOperationException();
    }

    @Override
    public ByteArray int64ReverseNetworkByteOrder(int offset, long val) {
        throw new UnsupportedOperationException();
    }

    @Override
    public ByteArray int24(int offset, int val) {
        throw new UnsupportedOperationException();
    }

    @Override
    public ByteArray int24ReverseNetworkByteOrder(int offset, int val) {
        throw new UnsupportedOperationException();
    }

    @Override
    public long updateChecksum(long state, int off, int len) {
        return array.updateChecksum(state, off, len);
    }

    @Override
    public void copyInto(ByteArray dst, int dstOff, int srcOff, int srcLen) {
        dst.copyFrom(this, dstOff, srcOff, srcLen);
    }

    @Override
    public void copyInto(SimpleByteArray dst, int dstOff, int srcOff, int srcLen) {
        array.toNewJavaArray(dst.byteArray(), dstOff, srcOff, srcLen);
    }

    @Override
    public void byteBufferPut(ByteBuffer dst, int off, int len) {
        array.byteBufferPut(dst, off, len);
    }

    @Override
    public void byteBufferGet(ByteBuffer src, int off, int len) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void toNewJavaArray(byte[] dst, int dstOff, int srcOff, int srcLen) {
        array.toNewJavaArray(dst, dstOff, srcOff, srcLen);
    }

    @Override
    public void toNewJavaArray(byte[] holder, int off) {
        array.toNewJavaArray(holder, off);
    }

    @Override
    public String toString() {
        return array.toString();
    }
}
