package io.vproxy.base.util.unsafe;

public class JDKUnsafeFallback implements JDKUnsafe {
    @Override
    public byte[] allocateUninitialized0(int len) {
        return new byte[len];
    }

    @Override
    public short getShortUnaligned(byte[] arr, int offset, boolean bigEndian) {
        if (bigEndian) {
            return (short) (((arr[offset] & 0xff) << 8) | (arr[offset + 1] & 0xff));
        }
        return (short) ((arr[offset] & 0xff) | ((arr[offset + 1] & 0xff) << 8));
    }

    @Override
    public void putShortUnaligned(byte[] arr, int offset, short val, boolean bigEndian) {
        if (bigEndian) {
            arr[offset] = (byte) (val >> 8);
            arr[offset + 1] = (byte) val;
        } else {
            arr[offset] = (byte) val;
            arr[offset + 1] = (byte) (val >> 8);
        }
    }

    @Override
    public int getIntUnaligned(byte[] arr, int offset, boolean bigEndian) {
        if (bigEndian) {
            return ((arr[offset] & 0xff) << 24) | ((arr[offset + 1] & 0xff) << 16)
                | ((arr[offset + 2] & 0xff) << 8) | (arr[offset + 3] & 0xff);
        }
        return (arr[offset] & 0xff) | ((arr[offset + 1] & 0xff) << 8)
            | ((arr[offset + 2] & 0xff) << 16) | ((arr[offset + 3] & 0xff) << 24);
    }

    @Override
    public void putIntUnaligned(byte[] arr, int offset, int val, boolean bigEndian) {
        if (bigEndian) {
            arr[offset] = (byte) (val >> 24);
            arr[offset + 1] = (byte) (val >> 16);
            arr[offset + 2] = (byte) (val >> 8);
            arr[offset + 3] = (byte) val;
        } else {
            arr[offset] = (byte) val;
            arr[offset + 1] = (byte) (val >> 8);
            arr[offset + 2] = (byte) (val >> 16);
            arr[offset + 3] = (byte) (val >> 24);
        }
    }

    @Override
    public long getLongUnaligned(byte[] arr, int offset, boolean bigEndian) {
        if (bigEndian) {
            return ((arr[offset] & 0xffL) << 56) | ((arr[offset + 1] & 0xffL) << 48)
                | ((arr[offset + 2] & 0xffL) << 40) | ((arr[offset + 3] & 0xffL) << 32)
                | ((arr[offset + 4] & 0xffL) << 24) | ((arr[offset + 5] & 0xffL) << 16)
                | ((arr[offset + 6] & 0xffL) << 8) | (arr[offset + 7] & 0xffL);
        }
        return (arr[offset] & 0xffL) | ((arr[offset + 1] & 0xffL) << 8)
            | ((arr[offset + 2] & 0xffL) << 16) | ((arr[offset + 3] & 0xffL) << 24)
            | ((arr[offset + 4] & 0xffL) << 32) | ((arr[offset + 5] & 0xffL) << 40)
            | ((arr[offset + 6] & 0xffL) << 48) | ((arr[offset + 7] & 0xffL) << 56);
    }

    @Override
    public void putLongUnaligned(byte[] arr, int offset, long val, boolean bigEndian) {
        if (bigEndian) {
            arr[offset] = (byte) (val >> 56);
            arr[offset + 1] = (byte) (val >> 48);
            arr[offset + 2] = (byte) (val >> 40);
            arr[offset + 3] = (byte) (val >> 32);
            arr[offset + 4] = (byte) (val >> 24);
            arr[offset + 5] = (byte) (val >> 16);
            arr[offset + 6] = (byte) (val >> 8);
            arr[offset + 7] = (byte) val;
        } else {
            arr[offset] = (byte) val;
            arr[offset + 1] = (byte) (val >> 8);
            arr[offset + 2] = (byte) (val >> 16);
            arr[offset + 3] = (byte) (val >> 24);
            arr[offset + 4] = (byte) (val >> 32);
            arr[offset + 5] = (byte) (val >> 40);
            arr[offset + 6] = (byte) (val >> 48);
            arr[offset + 7] = (byte) (val >> 56);
        }
    }
}
