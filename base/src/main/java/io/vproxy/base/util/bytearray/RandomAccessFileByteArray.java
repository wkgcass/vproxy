package io.vproxy.base.util.bytearray;

import io.vproxy.base.util.ByteArray;

import java.io.EOFException;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;

public class RandomAccessFileByteArray extends AbstractByteArray implements ByteArray, AutoCloseable {
    private final RandomAccessFile file;
    private final FileChannel channel;
    private final long length;

    public RandomAccessFileByteArray(String path) throws FileNotFoundException {
        this(new File(path));
    }

    public RandomAccessFileByteArray(Path path) throws FileNotFoundException {
        this(path.toFile());
    }

    public RandomAccessFileByteArray(File file) throws FileNotFoundException {
        this(new RandomAccessFile(file, "rw"));
    }

    public RandomAccessFileByteArray(RandomAccessFile file) {
        this.file = file;
        this.channel = file.getChannel();
        try {
            this.length = file.length();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private void checkIndexAndBounds(int idx, int len) {
        if (idx < 0)
            throw new IllegalArgumentException("index " + idx + " < 0");
        if (len < 0)
            throw new IllegalArgumentException("length " + len + " < 0");
        if (idx > length - len)
            throw new IllegalArgumentException("range " + idx + " + " + len + " exceeds length " + length);
    }

    @Override
    public byte get(int idx) {
        checkIndexAndBounds(idx, 1);
        try {
            file.seek(idx);
            return file.readByte();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public ByteArray set(int idx, byte value) {
        checkIndexAndBounds(idx, 1);
        try {
            file.seek(idx);
            file.write(value);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        return this;
    }

    @Override
    public int length() {
        return (int) length;
    }

    @Override
    public void byteBufferPut(ByteBuffer dst, int off, int len) {
        checkIndexAndBounds(off, len);
        if (len > dst.remaining()) throw new IndexOutOfBoundsException();
        int oldLimit = dst.limit();
        try {
            file.seek(off);
            dst.limit(dst.position() + len);
            while (dst.hasRemaining()) {
                if (channel.read(dst) < 0) throw new EOFException();
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        } finally {
            dst.limit(oldLimit);
        }
    }

    @Override
    public void byteBufferGet(ByteBuffer src, int off, int len) {
        checkIndexAndBounds(off, len);
        if (len > src.remaining()) throw new IndexOutOfBoundsException();
        int oldLimit = src.limit();
        try {
            file.seek(off);
            src.limit(src.position() + len);
            while (src.hasRemaining()) channel.write(src);
        } catch (IOException e) {
            throw new RuntimeException(e);
        } finally {
            src.limit(oldLimit);
        }
    }

    @Override
    public void toNewJavaArray(byte[] dst, int dstOff, int srcOff, int srcLen) {
        checkIndexAndBounds(srcOff, srcLen);
        try {
            file.seek(srcOff);
            file.readFully(dst, dstOff, srcLen);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private byte[] readBytes(int idx, int len) {
        var res = new byte[len];
        toNewJavaArray(res, 0, idx, len);
        return res;
    }

    private void writeBytes(int idx, byte[] bytes) {
        checkIndexAndBounds(idx, bytes.length);
        try {
            file.seek(idx);
            file.write(bytes, 0, bytes.length);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public int uint16(int offset) {
        var b = readBytes(offset, 2);
        return (b[0] & 0xff) << 8 | (b[1] & 0xff);
    }

    @Override
    public int uint16ReverseNetworkByteOrder(int offset) {
        var b = readBytes(offset, 2);
        return (b[1] & 0xff) << 8 | (b[0] & 0xff);
    }

    @Override
    public int uint24(int offset) {
        var b = readBytes(offset, 3);
        return (b[0] & 0xff) << 16 | (b[1] & 0xff) << 8 | (b[2] & 0xff);
    }

    @Override
    public int uint24ReverseNetworkByteOrder(int offset) {
        var b = readBytes(offset, 3);
        return (b[2] & 0xff) << 16 | (b[1] & 0xff) << 8 | (b[0] & 0xff);
    }

    @Override
    public long uint32(int offset) {
        var b = readBytes(offset, 4);
        return (b[0] & 0xffL) << 24 | (b[1] & 0xffL) << 16 | (b[2] & 0xffL) << 8 | (b[3] & 0xffL);
    }

    @Override
    public long uint32ReverseNetworkByteOrder(int offset) {
        var b = readBytes(offset, 4);
        return (b[3] & 0xffL) << 24 | (b[2] & 0xffL) << 16 | (b[1] & 0xffL) << 8 | (b[0] & 0xffL);
    }

    @Override
    public int int32(int offset) {
        var b = readBytes(offset, 4);
        return (b[0] & 0xff) << 24 | (b[1] & 0xff) << 16 | (b[2] & 0xff) << 8 | (b[3] & 0xff);
    }

    @Override
    public int int32ReverseNetworkByteOrder(int offset) {
        var b = readBytes(offset, 4);
        return (b[3] & 0xff) << 24 | (b[2] & 0xff) << 16 | (b[1] & 0xff) << 8 | (b[0] & 0xff);
    }

    @Override
    public long int64(int offset) {
        var b = readBytes(offset, 8);
        return (b[0] & 0xffL) << 56 | (b[1] & 0xffL) << 48 | (b[2] & 0xffL) << 40 | (b[3] & 0xffL) << 32
            | (b[4] & 0xffL) << 24 | (b[5] & 0xffL) << 16 | (b[6] & 0xffL) << 8 | (b[7] & 0xffL);
    }

    @Override
    public long int64ReverseNetworkByteOrder(int offset) {
        var b = readBytes(offset, 8);
        return (b[7] & 0xffL) << 56 | (b[6] & 0xffL) << 48 | (b[5] & 0xffL) << 40 | (b[4] & 0xffL) << 32
            | (b[3] & 0xffL) << 24 | (b[2] & 0xffL) << 16 | (b[1] & 0xffL) << 8 | (b[0] & 0xffL);
    }

    @Override
    public ByteArray int16(int offset, int val) {
        writeBytes(offset, new byte[]{(byte) ((val >> 8) & 0xff), (byte) (val & 0xff)});
        return this;
    }

    @Override
    public ByteArray int16ReverseNetworkByteOrder(int offset, int val) {
        writeBytes(offset, new byte[]{(byte) (val & 0xff), (byte) ((val >> 8) & 0xff)});
        return this;
    }

    @Override
    public ByteArray int24(int offset, int val) {
        writeBytes(offset, new byte[]{(byte) ((val >> 16) & 0xff), (byte) ((val >> 8) & 0xff), (byte) (val & 0xff)});
        return this;
    }

    @Override
    public ByteArray int24ReverseNetworkByteOrder(int offset, int val) {
        writeBytes(offset, new byte[]{(byte) (val & 0xff), (byte) ((val >> 8) & 0xff), (byte) ((val >> 16) & 0xff)});
        return this;
    }

    @Override
    public ByteArray int32(int offset, int val) {
        writeBytes(offset, new byte[]{(byte) ((val >> 24) & 0xff), (byte) ((val >> 16) & 0xff), (byte) ((val >> 8) & 0xff), (byte) (val & 0xff)});
        return this;
    }

    @Override
    public ByteArray int32ReverseNetworkByteOrder(int offset, int val) {
        writeBytes(offset, new byte[]{(byte) (val & 0xff), (byte) ((val >> 8) & 0xff), (byte) ((val >> 16) & 0xff), (byte) ((val >> 24) & 0xff)});
        return this;
    }

    @Override
    public ByteArray int64(int offset, long val) {
        writeBytes(offset, new byte[]{
            (byte) ((val >> 56) & 0xff), (byte) ((val >> 48) & 0xff), (byte) ((val >> 40) & 0xff), (byte) ((val >> 32) & 0xff),
            (byte) ((val >> 24) & 0xff), (byte) ((val >> 16) & 0xff), (byte) ((val >> 8) & 0xff), (byte) (val & 0xff)});
        return this;
    }

    @Override
    public ByteArray int64ReverseNetworkByteOrder(int offset, long val) {
        writeBytes(offset, new byte[]{
            (byte) (val & 0xff), (byte) ((val >> 8) & 0xff), (byte) ((val >> 16) & 0xff), (byte) ((val >> 24) & 0xff),
            (byte) ((val >> 32) & 0xff), (byte) ((val >> 40) & 0xff), (byte) ((val >> 48) & 0xff), (byte) ((val >> 56) & 0xff)});
        return this;
    }

    public RandomAccessFile getFile() {
        return file;
    }

    public FileChannel getChannel() {
        return channel;
    }

    @Override
    public void close() throws Exception {
        file.close();
    }
}
