package io.vproxy.base.util.bytearray;

import io.vproxy.base.util.ByteArray;

import java.nio.ByteBuffer;

public class CompositeByteArray extends AbstractByteArray implements ByteArray {
    private final ByteArray first;
    private final ByteArray second;
    private final int firstLen;
    private final int len;
    private final int depth;
    private final long retainedBackingSize;

    /**
     * Join two byte arrays while keeping the composite tree logarithmic in the
     * number of leaves. The children themselves remain shared and mutable.
     */
    public static ByteArray concatBalanced(ByteArray first, ByteArray second) {
        return join(first, second);
    }

    private static ByteArray join(ByteArray first, ByteArray second) {
        int firstDepth = first.treeDepth();
        int secondDepth = second.treeDepth();
        if (firstDepth > secondDepth + 1 && first instanceof CompositeByteArray composite) {
            return rebalance(composite.firstRange(), join(composite.secondRange(), second));
        }
        if (secondDepth > firstDepth + 1 && second instanceof CompositeByteArray composite) {
            return rebalance(join(first, composite.firstRange()), composite.secondRange());
        }
        return new CompositeByteArray(first, second);
    }

    private static ByteArray rebalance(ByteArray first, ByteArray second) {
        int firstDepth = first.treeDepth();
        int secondDepth = second.treeDepth();
        if (firstDepth > secondDepth + 1 && first instanceof CompositeByteArray left) {
            if (left.firstRange().treeDepth() >= left.secondRange().treeDepth()) {
                return new CompositeByteArray(left.firstRange(), new CompositeByteArray(left.secondRange(), second));
            }
            if (left.secondRange() instanceof CompositeByteArray middle) {
                return new CompositeByteArray(
                    new CompositeByteArray(left.firstRange(), middle.firstRange()),
                    new CompositeByteArray(middle.secondRange(), second));
            }
        } else if (secondDepth > firstDepth + 1 && second instanceof CompositeByteArray right) {
            if (right.secondRange().treeDepth() >= right.firstRange().treeDepth()) {
                return new CompositeByteArray(new CompositeByteArray(first, right.firstRange()), right.secondRange());
            }
            if (right.firstRange() instanceof CompositeByteArray middle) {
                return new CompositeByteArray(
                    new CompositeByteArray(first, middle.firstRange()),
                    new CompositeByteArray(middle.secondRange(), right.secondRange()));
            }
        }
        return new CompositeByteArray(first, second);
    }

    public CompositeByteArray(ByteArray first, ByteArray second) {
        this.first = first;
        this.second = second;
        this.firstLen = first.length();
        this.len = firstLen + second.length();
        this.depth = 1 + Math.max(first.treeDepth(), second.treeDepth());
        this.retainedBackingSize = first.retainedBackingSize() + second.retainedBackingSize();
    }

    // A growing leaf must not extend its visible range when a rotation
    // rebuilds this node. sub() preserves sharing of the captured prefix.
    private ByteArray firstRange() {
        return first.length() == firstLen ? first : first.sub(0, firstLen);
    }

    private ByteArray secondRange() {
        int secondLen = len - firstLen;
        return second.length() == secondLen ? second : second.sub(0, secondLen);
    }

    public ByteArray getFirst() {
        return first;
    }

    public ByteArray getSecond() {
        return second;
    }

    @Override
    public byte get(int idx) {
        checkBoundForOffset(idx);
        if (idx < firstLen) {
            return first.get(idx);
        } else {
            return second.get(idx - firstLen);
        }
    }

    @Override
    public ByteArray set(int idx, byte value) {
        checkBoundForOffset(idx);
        if (idx < firstLen) {
            first.set(idx, value);
        } else {
            second.set(idx - firstLen, value);
        }
        return this;
    }

    @Override
    public int length() {
        return len;
    }

    @Override
    public int treeDepth() {
        return depth;
    }

    @Override
    public long retainedBackingSize() {
        return retainedBackingSize;
    }

    @Override
    public void copyInto(ByteArray dst, int dstOff, int srcOff, int srcLen) {
        dst.copyFrom(this, dstOff, srcOff, srcLen);
    }

    @Override
    public void copyInto(SimpleByteArray dst, int dstOff, int srcOff, int srcLen) {
        if (firstLen > srcOff) {
            int len = Math.min(srcLen, firstLen - srcOff);
            dst.copyFrom(first, dstOff, srcOff, len);
            if (srcLen > len) {
                dst.copyFrom(second, dstOff + len, 0, srcLen - len);
            }
            return;
        }
        dst.copyFrom(second, dstOff, srcOff - firstLen, srcLen);
    }

    @Override
    public void copyFrom(SimpleByteArray src, int dstOff, int srcOff, int srcLen) {
        if (firstLen > dstOff) {
            int len = Math.min(srcLen, firstLen - dstOff);
            src.copyInto(first, dstOff, srcOff, len);
            if (srcLen > len) {
                src.copyInto(second, dstOff + len - firstLen, srcOff + len, srcLen - len);
            }
            return;
        }
        src.copyInto(second, dstOff - firstLen, srcOff, srcLen);
    }

    @Override
    protected void checkBoundForOffset(int off) {
        if (off < 0) {
            throw new IllegalArgumentException("off=" + off + " < 0");
        }
        if (off >= len) {
            throw new ArrayIndexOutOfBoundsException("off=" + off + ", length=" + len);
        }
    }

    @Override
    protected void checkBoundForOffsetAndLength(int off, int size) {
        if (size < 0) {
            throw new IllegalArgumentException("len=" + size + " < 0");
        }
        if (size > 0) {
            checkBoundForOffset(off);
        }
        if (off > len || (size > 0 && size > len - off)) {
            throw new ArrayIndexOutOfBoundsException("off=" + off + ", len=" + size + ", length=" + len);
        }
    }

    @Override
    public int uint16(int offset) {
        checkBoundForOffsetAndLength(offset, 2);
        if (offset + 2 <= firstLen) return first.uint16(offset);
        if (offset >= firstLen) return second.uint16(offset - firstLen);
        return ((first.get(offset) & 0xff) << 8) | (second.get(0) & 0xff);
    }

    @Override
    public int uint16ReverseNetworkByteOrder(int offset) {
        checkBoundForOffsetAndLength(offset, 2);
        if (offset + 2 <= firstLen) return first.uint16ReverseNetworkByteOrder(offset);
        if (offset >= firstLen) return second.uint16ReverseNetworkByteOrder(offset - firstLen);
        return ((second.get(0) & 0xff) << 8) | (first.get(offset) & 0xff);
    }

    @Override
    public int int32(int offset) {
        checkBoundForOffsetAndLength(offset, 4);
        if (offset + 4 <= firstLen) return first.int32(offset);
        if (offset >= firstLen) return second.int32(offset - firstLen);
        return (uint8(offset) << 24) | (uint8(offset + 1) << 16) | (uint8(offset + 2) << 8) | uint8(offset + 3);
    }

    @Override
    public int int32ReverseNetworkByteOrder(int offset) {
        checkBoundForOffsetAndLength(offset, 4);
        if (offset + 4 <= firstLen) return first.int32ReverseNetworkByteOrder(offset);
        if (offset >= firstLen) return second.int32ReverseNetworkByteOrder(offset - firstLen);
        return (uint8(offset + 3) << 24) | (uint8(offset + 2) << 16) | (uint8(offset + 1) << 8) | uint8(offset);
    }

    @Override
    public long uint32(int offset) {
        return int32(offset) & 0xffffffffL;
    }

    @Override
    public long uint32ReverseNetworkByteOrder(int offset) {
        return int32ReverseNetworkByteOrder(offset) & 0xffffffffL;
    }

    @Override
    public long int64(int offset) {
        checkBoundForOffsetAndLength(offset, 8);
        if (offset + 8 <= firstLen) return first.int64(offset);
        if (offset >= firstLen) return second.int64(offset - firstLen);
        long result = 0;
        for (int i = 0; i < 8; ++i) result = (result << 8) | uint8(offset + i);
        return result;
    }

    @Override
    public long int64ReverseNetworkByteOrder(int offset) {
        checkBoundForOffsetAndLength(offset, 8);
        if (offset + 8 <= firstLen) return first.int64ReverseNetworkByteOrder(offset);
        if (offset >= firstLen) return second.int64ReverseNetworkByteOrder(offset - firstLen);
        long result = 0;
        for (int i = 7; i >= 0; --i) result = (result << 8) | uint8(offset + i);
        return result;
    }

    @Override
    public int uint24(int offset) {
        checkBoundForOffsetAndLength(offset, 3);
        return (uint8(offset) << 16) | (uint8(offset + 1) << 8) | uint8(offset + 2);
    }

    @Override
    public int uint24ReverseNetworkByteOrder(int offset) {
        checkBoundForOffsetAndLength(offset, 3);
        return (uint8(offset + 2) << 16) | (uint8(offset + 1) << 8) | uint8(offset);
    }

    @Override
    public ByteArray int16(int offset, int val) {
        checkBoundForOffsetAndLength(offset, 2);
        if (offset + 2 <= firstLen) {
            first.int16(offset, val);
        } else if (offset >= firstLen) {
            second.int16(offset - firstLen, val);
        } else {
            writeMultiByteSlow(offset, val, 2, false);
        }
        return this;
    }

    @Override
    public ByteArray int16ReverseNetworkByteOrder(int offset, int val) {
        checkBoundForOffsetAndLength(offset, 2);
        if (offset + 2 <= firstLen) {
            first.int16ReverseNetworkByteOrder(offset, val);
        } else if (offset >= firstLen) {
            second.int16ReverseNetworkByteOrder(offset - firstLen, val);
        } else {
            writeMultiByteSlow(offset, val, 2, true);
        }
        return this;
    }

    @Override
    public ByteArray int24(int offset, int val) {
        checkBoundForOffsetAndLength(offset, 3);
        if (offset + 3 <= firstLen) {
            first.int24(offset, val);
        } else if (offset >= firstLen) {
            second.int24(offset - firstLen, val);
        } else {
            writeMultiByteSlow(offset, val, 3, false);
        }
        return this;
    }

    @Override
    public ByteArray int24ReverseNetworkByteOrder(int offset, int val) {
        checkBoundForOffsetAndLength(offset, 3);
        if (offset + 3 <= firstLen) {
            first.int24ReverseNetworkByteOrder(offset, val);
        } else if (offset >= firstLen) {
            second.int24ReverseNetworkByteOrder(offset - firstLen, val);
        } else {
            writeMultiByteSlow(offset, val, 3, true);
        }
        return this;
    }

    @Override
    public ByteArray int32(int offset, int val) {
        checkBoundForOffsetAndLength(offset, 4);
        if (offset + 4 <= firstLen) {
            first.int32(offset, val);
        } else if (offset >= firstLen) {
            second.int32(offset - firstLen, val);
        } else {
            writeMultiByteSlow(offset, val, 4, false);
        }
        return this;
    }

    @Override
    public ByteArray int32ReverseNetworkByteOrder(int offset, int val) {
        checkBoundForOffsetAndLength(offset, 4);
        if (offset + 4 <= firstLen) {
            first.int32ReverseNetworkByteOrder(offset, val);
        } else if (offset >= firstLen) {
            second.int32ReverseNetworkByteOrder(offset - firstLen, val);
        } else {
            writeMultiByteSlow(offset, val, 4, true);
        }
        return this;
    }

    @Override
    public ByteArray int64(int offset, long val) {
        checkBoundForOffsetAndLength(offset, 8);
        if (offset + 8 <= firstLen) {
            first.int64(offset, val);
        } else if (offset >= firstLen) {
            second.int64(offset - firstLen, val);
        } else {
            writeMultiByteSlow(offset, val, 8, false);
        }
        return this;
    }

    @Override
    public ByteArray int64ReverseNetworkByteOrder(int offset, long val) {
        checkBoundForOffsetAndLength(offset, 8);
        if (offset + 8 <= firstLen) {
            first.int64ReverseNetworkByteOrder(offset, val);
        } else if (offset >= firstLen) {
            second.int64ReverseNetworkByteOrder(offset - firstLen, val);
        } else {
            writeMultiByteSlow(offset, val, 8, true);
        }
        return this;
    }

    @Override
    public long updateChecksum(long state, int off, int size) {
        checkBoundForOffsetAndLength(off, size);
        int from = off;
        int remaining = size;
        if (from < firstLen) {
            int count = Math.min(remaining, firstLen - from);
            state = first.updateChecksum(state, from, count);
            from = 0;
            remaining -= count;
        } else {
            from -= firstLen;
        }
        if (remaining > 0) {
            state = second.updateChecksum(state, from, remaining);
        }
        return state;
    }

    @Override
    public void byteBufferPut(ByteBuffer dst, int off, int len) {
        checkBoundForByteBufferAndOffsetAndLength(dst, off, len);

        if (off > firstLen) {
            second.byteBufferPut(dst, off - firstLen, len);
            return;
        }
        if (len < firstLen - off) {
            first.byteBufferPut(dst, off, len);
            return;
        }
        first.byteBufferPut(dst, off, firstLen - off);
        second.byteBufferPut(dst, 0, len - (firstLen - off));
    }

    @Override
    public void byteBufferGet(ByteBuffer src, int off, int len) {
        checkBoundForByteBufferAndOffsetAndLength(src, off, len);

        if (off > firstLen) {
            second.byteBufferGet(src, off - firstLen, len);
            return;
        }
        if (len < firstLen - off) {
            first.byteBufferGet(src, off, len);
            return;
        }
        first.byteBufferGet(src, off, firstLen - off);
        second.byteBufferGet(src, 0, len - (firstLen - off));
    }

    @Override
    public void toNewJavaArray(byte[] dst, int dstOff, int srcOff, int srcLen) {
        if (firstLen > srcOff) {
            //noinspection UnnecessaryLocalVariable
            int off = srcOff;
            int len = Math.min(srcLen, firstLen - off);
            first.toNewJavaArray(dst, dstOff, off, len);
            if (srcLen > len) {
                second.toNewJavaArray(dst, dstOff + len, 0, srcLen - len);
            }
        } else {
            second.toNewJavaArray(dst, dstOff, srcOff - firstLen, srcLen);
        }
    }
}
