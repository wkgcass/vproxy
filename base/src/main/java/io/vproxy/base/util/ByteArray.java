package io.vproxy.base.util;

import io.vproxy.base.util.bytearray.SimpleByteArray;

import io.vproxy.base.util.bytearray.*;
import io.vproxy.base.util.nio.ByteArrayChannel;

import java.io.ByteArrayOutputStream;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;

@SuppressWarnings("UnusedReturnValue")
public interface ByteArray extends ToByteArray {
    static ByteArray allocate(int len) {
        if (len == 0) {
            return AbstractByteArray.EMPTY;
        } else if (len == 1) {
            return new OneByteArray();
        } else {
            return from(Utils.allocateByteArray(len));
        }
    }

    static ByteArray allocateInitZero(int len) {
        if (len == 0 || len == 1) {
            return allocate(len);
        } else {
            return from(Utils.allocateByteArrayInitZero(len));
        }
    }

    static ByteArray from(byte b) {
        return new OneByteArray(b);
    }

    static ByteArray from(byte[] array) {
        return new SimpleByteArray(array);
    }

    static ByteArray from(ByteBuffer buf) {
        int len = buf.limit() - buf.position();
        if (buf.hasArray()) {
            return from(buf.array()).sub(buf.position(), len);
        } else {
            var seg = MemorySegment.ofBuffer(buf);
            return new MemorySegmentByteArray(seg);
        }
    }

    static ByteArray from(int... array) {
        byte[] bytes = Utils.allocateByteArray(array.length);
        for (int i = 0; i < array.length; ++i) {
            bytes[i] = (byte) array[i];
        }
        return from(bytes);
    }

    static ByteArray from(String str) {
        return from(str.getBytes());
    }

    static ByteArray from(MemorySegment seg) {
        return new MemorySegmentByteArray(seg);
    }

    static ByteArray fromHexString(String str) throws IllegalArgumentException {
        return from(Utils.hexToBytes(str));
    }

    static ByteArray fromBinString(String str) throws IllegalArgumentException {
        return from(Utils.binToBytes(str));
    }

    byte get(int idx);

    ByteArray set(int idx, byte value);

    int length();

    default ByteArray sub(int fromInclusive, int len) {
        return SubByteArray.sub(this, fromInclusive, len);
    }

    /**
     * Concatenates two visible ranges while retaining their backing storage.
     * CompositeByteArray captures the child lengths at this call; subsequent
     * growth of a mutable child remains visible only within its captured range.
     */
    default ByteArray concat(ByteArray array) {
        if (array.length() == 0) {
            return this;
        }
        if (length() == 0)
            return array;
        return CompositeByteArray.concatBalanced(this, array);
    }

    /**
     * Concatenates without copying unless the sum of backing leaf lengths minus
     * the concatenated length exceeds {@code wasteLimit}. Only CompositeByteArray and
     * SubByteArray are traversed; other implementations are leaves of length().
     * Slices count their entire source, and shared leaves are counted
     * once per occurrence. Copying retains only the visible concatenated bytes.
     *
     * @param wasteLimit non-negative maximum number of wasted backing bytes
     */
    default ByteArray concatOrCopy(int wasteLimit, ByteArray arr) {
        if (wasteLimit < 0) {
            throw new IllegalArgumentException("wasteLimit must be non-negative");
        }
        int len = length() + arr.length();
        ByteArray result = concat(arr);
        if (result.retainedBackingSize() <= (long) len + wasteLimit) {
            return result;
        }

        byte[] bytes = Utils.allocateByteArray(len);
        toNewJavaArray(bytes, 0);
        arr.toNewJavaArray(bytes, length());
        return ByteArray.from(bytes);
    }

    /**
     * Number of backing bytes retained by this visible value under concatOrCopy's
     * accounting rules. SubByteArray counts its full source; opaque wrappers count
     * only their visible length.
     */
    default long retainedBackingSize() {
        return length();
    }

    /** Internal structural depth used to keep concatenation trees bounded. */
    default int treeDepth() {
        return 1;
    }

    default ByteArray concat(String str) {
        if (str.isEmpty())
            return this;
        return concat(ByteArray.from(str));
    }

    default ByteArray toByteArray() {
        return this;
    }

    default byte[] toJavaArray() {
        return toNewJavaArray();
    }

    default byte[] toNewJavaArray() {
        int len = length();
        byte[] array = Utils.allocateByteArray(len);
        toNewJavaArray(array, 0);
        return array;
    }

    void toNewJavaArray(byte[] holder, int off);

    void toNewJavaArray(byte[] dst, int dstOff, int srcOff, int srcLen);

    default ByteArray arrange() {
        return new SimpleByteArray(toNewJavaArray());
    }

    default ByteArray copy() {
        return ByteArray.from(toNewJavaArray());
    }

    default ByteArray unmodifiable() {
        return new UnmodifiableByteArray(this);
    }

    default ByteArray persist() {
        return new PersistByteArray(this);
    }

    default ByteArrayChannel toFullChannel() {
        return ByteArrayChannel.fromFull(this);
    }

    default ByteArrayChannel toEmptyChannel() {
        return ByteArrayChannel.fromEmpty(this);
    }

    int uint24(int offset);

    int uint24ReverseNetworkByteOrder(int offset);

    long int64(int offset);

    long int64ReverseNetworkByteOrder(int offset);

    int int32(int offset);

    int int32ReverseNetworkByteOrder(int offset);

    long uint32(int offset);

    long uint32ReverseNetworkByteOrder(int offset);

    int uint16(int offset);

    int uint16ReverseNetworkByteOrder(int offset);

    default long uint8long(int offset) {
        return get(offset) & 0xffL;
    }

    default int uint8(int offset) {
        return get(offset) & 0xff;
    }

    /**
     * Add a visible range to the Internet checksum accumulator. The
     * accumulator is passed in and returned as a packed {@code long} state:
     * <p><code><pre>
     *  63                           9  8   7 ...... 0
     * +-----------------------------+--+-------------+
     * |        running sum          | P|  high byte  |
     * +-----------------------------+--+-------------+
     * </pre></code>
     * <p>
     * The low eight bits hold a pending odd byte, which will pair with the
     * first byte of the next range as the high eight bits of a 16-bit word;
     * bit 8 records whether such a byte is present; the signed value above
     * bit 8 is the running sum, kept bounded by folding. Implementations
     * with contiguous storage override this to process words directly.
     * This method is primarily for checksum implementations.
     */
    default long updateChecksum(long state, int off, int len) {
        checkRange(off, len, length());
        long sum = state >> 9;
        boolean pending = ((state >>> 8) & 1) != 0;
        int high = (int) (state & 0xff);
        int end = off + len;
        for (int i = off; i < end; ++i) {
            int b = get(i) & 0xff;
            if (pending) {
                sum += (high << 8) | b;
                pending = false;
                if (sum >= 0x7fff0000) {
                    sum = (sum & 0xffff) + (sum >>> 16);
                }
            } else {
                high = b;
                pending = true;
            }
        }
        // Keep the state bounded across leaves, including leaves smaller than
        // one folding batch. Otherwise many small leaves can overflow a later
        // int accumulator even though each individual leaf is short.
        sum = (sum & 0xffff) + (sum >>> 16);
        sum = (sum & 0xffff) + (sum >>> 16);
        return (sum << 9) | (pending ? 1L << 8 : 0) | high;
    }

    private static void checkRange(int off, int len, int size) {
        if (off < 0) {
            throw new IllegalArgumentException("off=" + off + " < 0");
        }
        if (len < 0) {
            throw new IllegalArgumentException("len=" + len + " < 0");
        }
        if (off > size || len > size - off) {
            throw new ArrayIndexOutOfBoundsException("off=" + off + ", len=" + len + ", length=" + size);
        }
    }

    ByteArray int24(int offset, int val);
    ByteArray int24ReverseNetworkByteOrder(int offset, int val);

    ByteArray int16(int offset, int val);

    ByteArray int16ReverseNetworkByteOrder(int offset, int val);

    ByteArray int32(int offset, int val);

    ByteArray int32ReverseNetworkByteOrder(int offset, int val);

    ByteArray int64(int offset, long val);

    ByteArray int64ReverseNetworkByteOrder(int offset, long val);

    /**
     * <pre>
     *      for (int i = off; i < off + len; i++)
     *          dst.put(this[i]);
     * </pre>
     */
    void byteBufferPut(ByteBuffer dst, int off, int len);

    /**
     * <pre>
     *      for (int i = off; i < off + len; i++)
     *          this[i] = src.get();
     * </pre>
     */
    void byteBufferGet(ByteBuffer src, int off, int len);

    default void copyInto(ByteArray dst, int dstOff, int srcOff, int srcLen) {
        for (int i = 0; i < srcLen; ++i) {
            dst.set(dstOff + i, get(srcOff + i));
        }
    }

    default void copyFrom(ByteArray source, int dstOff, int srcOff, int srcLen) {
        for (int i = 0; i < srcLen; ++i) {
            set(dstOff + i, source.get(srcOff + i));
        }
    }

    default void copyInto(SimpleByteArray dst, int dstOff, int srcOff, int srcLen) {
        copyInto((ByteArray) dst, dstOff, srcOff, srcLen);
    }

    default void copyFrom(SimpleByteArray source, int dstOff, int srcOff, int srcLen) {
        copyFrom((ByteArray) source, dstOff, srcOff, srcLen);
    }

    default String toHexString() {
        return Utils.bytesToHex(toJavaArray());
    }

    default String hexDump() {
        return hexDump(16);
    }

    default String hexDump(int bytesPerLine) {
        var result = new StringBuilder();

        var sb = new StringBuilder();
        for (int i = 0, size = this.length(); i < size; i += bytesPerLine) {
            sb.delete(0, sb.length());
            int j = 0;
            for (; j < bytesPerLine && i + j < size; ++j) {
                int n = this.get(i + j) & 0xff;
                var s = Integer.toString(n, 16);
                if (s.length() == 1) {
                    s = "0" + s;
                }
                result.append(s);
                result.append(" ");
                if (n >= 33 && n <= 126) {
                    sb.append((char) n);
                } else {
                    sb.append(".");
                }
            }
            result.append(" ".repeat(7));
            if (bytesPerLine > j) {
                result.append(" ".repeat((bytesPerLine - j) * 3));
            }
            result.append(sb).append("\n");
        }

        return result.toString();
    }

    default byte[] toGZipJavaByteArray() {
        byte[] dataToCompress = toJavaArray();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        return Utils.gzipCompress(out, dataToCompress);
    }

    private byte upperByte(byte b) {
        return 'a' <= b && b <= 'z' ? (byte) (b - ('a' - 'A')) : b;
    }

    default ByteArray trim() {
        int len = this.length();
        int start = 0;
        while (start < len && Character.isWhitespace((char) this.get(start))) {
            start++;
        }

        if (len == start) {
            return AbstractByteArray.EMPTY;
        }

        int end = length() - 1;
        while (end >= 0 && Character.isWhitespace((char) this.get(end))) {
            end--;
        }

        if (start == end) {
            return AbstractByteArray.EMPTY;
        }

        return this.sub(start, end - start + 1);
    }

    default boolean equalsIgnoreCase(ByteArray other) {
        if (this.length() != other.length()) {
            return false;
        }

        for (int i = 0; i < length(); i++) {
            if (upperByte(this.get(i)) != upperByte(other.get(i))) {
                return false;
            }
        }
        return true;
    }

    default boolean equalsIgnoreCaseAfterTrim(ByteArray other) {
        return this.trim().equalsIgnoreCase(other.trim());
    }
}
