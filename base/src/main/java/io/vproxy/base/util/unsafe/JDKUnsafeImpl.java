package io.vproxy.base.util.unsafe;

import jdk.internal.misc.Unsafe;

public class JDKUnsafeImpl implements JDKUnsafe {
    private static final Unsafe unsafe = Unsafe.getUnsafe();
    private static final long ARRAY_BYTE_BASE_OFFSET = unsafe.ARRAY_BYTE_BASE_OFFSET;

    public byte[] allocateUninitialized0(int len) {
        return (byte[]) unsafe.allocateUninitializedArray(byte.class, len);
    }

    @Override
    public short getShortUnaligned(byte[] arr, int offset, boolean bigEndian) {
        return unsafe.getShortUnaligned(arr, ARRAY_BYTE_BASE_OFFSET + offset, bigEndian);
    }

    @Override
    public void putShortUnaligned(byte[] arr, int offset, short val, boolean bigEndian) {
        unsafe.putShortUnaligned(arr, ARRAY_BYTE_BASE_OFFSET + offset, val, bigEndian);
    }

    @Override
    public int getIntUnaligned(byte[] arr, int offset, boolean bigEndian) {
        return unsafe.getIntUnaligned(arr, ARRAY_BYTE_BASE_OFFSET + offset, bigEndian);
    }

    @Override
    public void putIntUnaligned(byte[] arr, int offset, int val, boolean bigEndian) {
        unsafe.putIntUnaligned(arr, ARRAY_BYTE_BASE_OFFSET + offset, val, bigEndian);
    }

    @Override
    public long getLongUnaligned(byte[] arr, int offset, boolean bigEndian) {
        return unsafe.getLongUnaligned(arr, ARRAY_BYTE_BASE_OFFSET + offset, bigEndian);
    }

    @Override
    public void putLongUnaligned(byte[] arr, int offset, long val, boolean bigEndian) {
        unsafe.putLongUnaligned(arr, ARRAY_BYTE_BASE_OFFSET + offset, val, bigEndian);
    }
}
