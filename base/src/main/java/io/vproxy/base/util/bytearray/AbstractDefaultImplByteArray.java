package io.vproxy.base.util.bytearray;

import io.vproxy.base.util.ByteArray;

/**
 * The byte-by-byte scalar operations shared by implementations without
 * contiguous-storage fast paths. Implementations with bulk access override
 * these; everything here routes through {@link #get(int)} and
 * {@link #set(int, byte)}.
 */
public abstract class AbstractDefaultImplByteArray extends AbstractByteArray {
    @Override
    public int uint24(int offset) {
        return uint8(offset) << 16 | uint8(offset + 1) << 8 | uint8(offset + 2);
    }

    @Override
    public int uint24ReverseNetworkByteOrder(int offset) {
        return uint8(offset + 2) << 16 | uint8(offset + 1) << 8 | uint8(offset);
    }

    @Override
    public long int64(int offset) {
        return uint8long(offset) << 56
            | uint8long(offset + 1) << 48
            | uint8long(offset + 2) << 40
            | uint8long(offset + 3) << 32
            | uint8long(offset + 4) << 24
            | uint8long(offset + 5) << 16
            | uint8long(offset + 6) << 8
            | uint8long(offset + 7);
    }

    @Override
    public long int64ReverseNetworkByteOrder(int offset) {
        return uint8long(offset + 7) << 56
            | uint8long(offset + 6) << 48
            | uint8long(offset + 5) << 40
            | uint8long(offset + 4) << 32
            | uint8long(offset + 3) << 24
            | uint8long(offset + 2) << 16
            | uint8long(offset + 1) << 8
            | uint8long(offset);
    }

    @Override
    public int int32(int offset) {
        return uint8(offset) << 24 | uint8(offset + 1) << 16 | uint8(offset + 2) << 8 | uint8(offset + 3);
    }

    @Override
    public int int32ReverseNetworkByteOrder(int offset) {
        return uint8(offset + 3) << 24 | uint8(offset + 2) << 16 | uint8(offset + 1) << 8 | uint8(offset);
    }

    @Override
    public long uint32(int offset) {
        return (((long) uint8(offset)) << 24) | (((long) uint8(offset + 1)) << 16) | (((long) uint8(offset + 2)) << 8) | (((long) uint8(offset + 3)));
    }

    @Override
    public long uint32ReverseNetworkByteOrder(int offset) {
        return (((long) uint8(offset + 3)) << 24) | (((long) uint8(offset + 2)) << 16) | (((long) uint8(offset + 1)) << 8) | (((long) uint8(offset)));
    }

    @Override
    public int uint16(int offset) {
        return uint8(offset) << 8 | uint8(offset + 1);
    }

    @Override
    public int uint16ReverseNetworkByteOrder(int offset) {
        return uint8(offset + 1) << 8 | uint8(offset);
    }

    @Override
    public ByteArray int24(int offset, int val) {
        set(offset, (byte) ((val >> 16) & 0xff));
        set(offset + 1, (byte) ((val >> 8) & 0xff));
        set(offset + 2, (byte) ((val) & 0xff));
        return this;
    }

    @Override
    public ByteArray int24ReverseNetworkByteOrder(int offset, int val) {
        set(offset, (byte) ((val) & 0xff));
        set(offset + 1, (byte) ((val >> 8) & 0xff));
        set(offset + 2, (byte) ((val >> 16) & 0xff));
        return this;
    }

    @Override
    public ByteArray int16(int offset, int val) {
        set(offset, (byte) ((val >> 8) & 0xff));
        set(offset + 1, (byte) ((val) & 0xff));
        return this;
    }

    @Override
    public ByteArray int16ReverseNetworkByteOrder(int offset, int val) {
        set(offset, (byte) ((val) & 0xff));
        set(offset + 1, (byte) ((val >> 8) & 0xff));
        return this;
    }

    @Override
    public ByteArray int32(int offset, int val) {
        set(offset, (byte) ((val >> 24) & 0xff));
        set(offset + 1, (byte) ((val >> 16) & 0xff));
        set(offset + 2, (byte) ((val >> 8) & 0xff));
        set(offset + 3, (byte) ((val) & 0xff));
        return this;
    }

    @Override
    public ByteArray int32ReverseNetworkByteOrder(int offset, int val) {
        set(offset, (byte) ((val) & 0xff));
        set(offset + 1, (byte) ((val >> 8) & 0xff));
        set(offset + 2, (byte) ((val >> 16) & 0xff));
        set(offset + 3, (byte) ((val >> 24) & 0xff));
        return this;
    }

    @Override
    public ByteArray int64(int offset, long val) {
        set(offset, (byte) ((val >> 56) & 0xff));
        set(offset + 1, (byte) ((val >> 48) & 0xff));
        set(offset + 2, (byte) ((val >> 40) & 0xff));
        set(offset + 3, (byte) ((val >> 32) & 0xff));
        set(offset + 4, (byte) ((val >> 24) & 0xff));
        set(offset + 5, (byte) ((val >> 16) & 0xff));
        set(offset + 6, (byte) ((val >> 8) & 0xff));
        set(offset + 7, (byte) ((val) & 0xff));
        return this;
    }

    @Override
    public ByteArray int64ReverseNetworkByteOrder(int offset, long val) {
        set(offset, (byte) ((val) & 0xff));
        set(offset + 1, (byte) ((val >> 8) & 0xff));
        set(offset + 2, (byte) ((val >> 16) & 0xff));
        set(offset + 3, (byte) ((val >> 24) & 0xff));
        set(offset + 4, (byte) ((val >> 32) & 0xff));
        set(offset + 5, (byte) ((val >> 40) & 0xff));
        set(offset + 6, (byte) ((val >> 48) & 0xff));
        set(offset + 7, (byte) ((val >> 56) & 0xff));
        return this;
    }
}
