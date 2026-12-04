package io.vproxy.base.selector.wrap.quic;

import io.vproxy.base.quic.QuicConnection;
import io.vproxy.base.selector.wrap.AbstractBaseVirtualSocketFD;
import io.vproxy.base.selector.wrap.VirtualFD;
import io.vproxy.vfd.FD;
import io.vproxy.vfd.IPPort;
import io.vproxy.vfd.SocketFD;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;

public final class QuicheSocketFD extends AbstractBaseVirtualSocketFD implements SocketFD, VirtualFD {
    private static final int MAX_PENDING_WRITING = 1024 * 1024;

    private final QuicheServerSocketFD owner;
    private final QuicConnection connection;
    private final long streamId;
    private final ArrayDeque<ByteBuffer> pendingWriting = new ArrayDeque<>();
    private int pendingWritingBytes;
    private boolean finPending;
    private boolean readReady;
    private boolean streamClosed;

    QuicheSocketFD(QuicheServerSocketFD owner, QuicConnection connection, long streamId, boolean accepted) {
        super(accepted, connection.getLocalAddress(), connection.getPeerAddress());
        this.owner = owner;
        this.connection = connection;
        this.streamId = streamId;
        if (accepted) {
            setWritable();
        }
    }

    public long getStreamId() {
        return streamId;
    }

    public QuicConnection getConnection() {
        return connection;
    }

    @Override
    public void connect(IPPort remote) {
        try {
            super.connect(remote);
            alertConnected(connection.getLocalAddress());
        } catch (IOException e) {
            raiseError(e);
        }
    }

    @Override
    protected boolean noDataToRead() {
        return !readReady;
    }

    @Override
    protected int doRead(ByteBuffer destination) throws IOException {
        var read = connection.receiveStream(streamId, destination);
        if (read.result() == -1) {
            readReady = false;
            return 0;
        }
        if (read.result() < 0) {
            readReady = false;
            throw new IOException("QUIC stream " + streamId + " read failed: " + read.result() + ", error=" + read.errorCode());
        }
        if (read.fin()) {
            readReady = false;
            setEof();
        } else {
            readReady = connection.isStreamReadable(streamId);
        }
        return Math.toIntExact(read.result());
    }

    @Override
    protected boolean noSpaceToWrite() {
        return pendingWritingBytes >= MAX_PENDING_WRITING;
    }

    @Override
    protected int doWrite(ByteBuffer source) throws IOException {
        if (finPending || streamClosed) {
            throw new IOException("QUIC stream output is closed");
        }
        int remaining = source.remaining();
        if (remaining == 0) {
            return 0;
        }
        if (pendingWritingBytes != 0) {
            return buffer(source);
        }
        var written = connection.sendStream(streamId, source, false);
        if (written.result() < 0 && written.result() != -1) {
            throw new IOException("QUIC stream " + streamId + " write failed: " + written.result() + ", error=" + written.errorCode());
        }
        int count = Math.max(0, Math.toIntExact(written.result()));
        if (source.hasRemaining()) {
            buffer(source);
        }
        if (!noSpaceToWrite()) {
            setWritable();
        }
        return count + (remaining - count - source.remaining());
    }

    private int buffer(ByteBuffer source) {
        int length = Math.min(source.remaining(), MAX_PENDING_WRITING - pendingWritingBytes);
        if (length <= 0) {
            return 0;
        }
        var bytes = new byte[length];
        var duplicate = source.duplicate();
        duplicate.get(bytes);
        pendingWriting.add(ByteBuffer.wrap(bytes));
        pendingWritingBytes += length;
        source.position(source.position() + length);
        return length;
    }

    void flushWrites() {
        if (connection.isClosed() || connection.isDraining() || streamClosed) {
            return;
        }
        boolean hadPendingWrites = !pendingWriting.isEmpty();
        while (!pendingWriting.isEmpty()) {
            var buffer = pendingWriting.peek();
            var written = connection.sendStream(streamId, buffer, false);
            if (written.result() < 0) {
                if (written.result() == -1) {
                    break;
                }
                raiseError(new IOException("QUIC stream " + streamId + " write failed: " + written.result() + ", error=" + written.errorCode()));
                return;
            }
            int count = Math.toIntExact(written.result());
            pendingWritingBytes -= count;
            if (!buffer.hasRemaining()) {
                pendingWriting.poll();
            }
            if (count == 0) {
                break;
            }
        }
        if (pendingWriting.isEmpty()) {
            pendingWritingBytes = 0;
            if (finPending) {
                var written = connection.sendStream(streamId, ByteBuffer.allocate(0), true);
                if (written.result() >= 0) {
                    finPending = false;
                    if (!isOpen()) {
                        owner.removeStream(this);
                    }
                } else if (written.result() != -1) {
                    raiseError(new IOException("QUIC stream " + streamId + " FIN failed: " + written.result() + ", error=" + written.errorCode()));
                }
            }
            if (hadPendingWrites && isOpen() && !finPending) {
                setWritable();
            }
        }
    }

    void markReadable() {
        if (isOpen()) {
            readReady = true;
            setReadable();
        }
    }

    void connectionClosed() {
        readReady = true;
        streamClosed = true;
        pendingWriting.clear();
        pendingWritingBytes = 0;
        finPending = false;
        if (isOpen()) {
            raiseError(new IOException("QUIC connection closed"));
        }
    }

    @Override
    protected void cancelReadable() {
        if (isEof()) {
            return;
        }
        super.cancelReadable();
    }

    @Override
    public void shutdownOutput() throws IOException {
        super.shutdownOutput();
        finPending = true;
        flushWrites();
    }

    @Override
    protected void doClose(boolean reset) {
        var loop = getLoop();
        if (loop != null) {
            var target = getDelegatingTargetFD();
            loop.remove(target == null ? this : target);
        }
        if (connection.isClosed() || connection.isDraining()) {
            streamClosed = true;
            return;
        }
        if (reset) {
            streamClosed = true;
            connection.shutdownStream(streamId, QuicConnection.Shutdown.READ, 0);
            connection.shutdownStream(streamId, QuicConnection.Shutdown.WRITE, 0);
            owner.removeStream(this);
        } else {
            if (!isEof()) {
                connection.shutdownStream(streamId, QuicConnection.Shutdown.READ, 0);
            }
            finPending = true;
            flushWrites();
            if (!finPending) {
                owner.removeStream(this);
            }
        }
    }

    @Override
    protected String formatToString() {
        return "QuicheSocketFD{stream=" + streamId + ", connection=" + connection + "}";
    }

    @Override
    public boolean contains(FD fd) {
        return fd == this;
    }
}
