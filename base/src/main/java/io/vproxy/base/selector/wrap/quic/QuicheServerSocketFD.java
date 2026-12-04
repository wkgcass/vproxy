package io.vproxy.base.selector.wrap.quic;

import io.vproxy.base.quic.QuicConnection;
import io.vproxy.base.selector.wrap.AbstractBaseVirtualServerSocketFD;
import io.vproxy.base.selector.wrap.VirtualFD;
import io.vproxy.vfd.FD;
import io.vproxy.vfd.SocketFD;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

public final class QuicheServerSocketFD extends AbstractBaseVirtualServerSocketFD<QuicheSocketFD> implements VirtualFD {
    private final QuicConnection connection;
    private final boolean client;
    private final Consumer<QuicheServerSocketFD> closeListener;
    private final Map<Long, QuicheSocketFD> streams = new HashMap<>();
    private final Set<Long> closedRemoteStreams = new HashSet<>();
    private final Set<QuicheDelegateSocketFD> pending = Collections.newSetFromMap(new IdentityHashMap<>());
    private Consumer<QuicheSocketFD> acceptListener = this::newAcceptableFD;
    private long nextStreamId;
    private boolean ready;
    private boolean closed;

    public QuicheServerSocketFD(QuicConnection connection, boolean client) {
        this(connection, client, _ -> {
        });
    }

    QuicheServerSocketFD(QuicConnection connection, boolean client, Consumer<QuicheServerSocketFD> closeListener) {
        this.connection = connection;
        this.client = client;
        this.closeListener = closeListener;
        nextStreamId = client ? 0 : 1;
        ready = connection.isEstablished();
    }

    public QuicheServerSocketFD(QuicConnection connection) {
        this(connection, false, _ -> {
        });
    }

    public QuicConnection getConnection() {
        return connection;
    }

    public boolean isReady() {
        return ready && isOpen() && !isTerminated();
    }

    private boolean isTerminated() {
        return connection.isClosed() || connection.isDraining();
    }

    public void setAcceptListener(Consumer<QuicheSocketFD> acceptListener) {
        this.acceptListener = acceptListener;
    }

    void connect(QuicheDelegateSocketFD socket) throws IOException {
        if (!isOpen() || isTerminated()) {
            throw new IOException("QUIC connection is closed");
        }
        if (socket.isConnected() || !pending.add(socket)) {
            return;
        }
        progress();
    }

    public QuicheSocketFD openSocketFD() throws IOException {
        if (!isReady()) {
            throw new IOException("QUIC connection is not established");
        }
        if (connection.peerBidirectionalStreamsLeft() <= 0) {
            throw new IOException("no bidirectional stream credit available");
        }
        return newStream();
    }

    private QuicheSocketFD newStream() {
        long id = nextStreamId;
        nextStreamId += 4;
        var socket = new QuicheSocketFD(this, connection, id, false);
        streams.put(id, socket);
        return socket;
    }

    public void progress() {
        if (!isOpen()) {
            return;
        }
        if (!isTerminated()) {
            if (!ready && connection.isEstablished()) {
                ready = true;
            }
            if (ready) {
                while (!pending.isEmpty() && connection.peerBidirectionalStreamsLeft() > 0) {
                    var iterator = pending.iterator();
                    var socket = iterator.next();
                    iterator.remove();
                    if (socket.isConnected() || !socket.isOpen()) {
                        continue;
                    }
                    var stream = newStream();
                    socket.connected(stream);
                }
                while (true) {
                    long id = connection.pollReadableStream();
                    if (id < 0) {
                        break;
                    }
                    if ((id & 2) != 0) {
                        continue;
                    }
                    boolean remoteInitiated = isRemoteInitiated(id);
                    var stream = streams.get(id);
                    if (stream == null && remoteInitiated && !closedRemoteStreams.contains(id)) {
                        stream = new QuicheSocketFD(this, connection, id, true);
                        streams.put(id, stream);
                        stream.markReadable();
                        acceptListener.accept(stream);
                    } else if (stream != null) {
                        stream.markReadable();
                    }
                }
                while (true) {
                    long id = connection.pollWritableStream();
                    if (id < 0) {
                        break;
                    }
                    var stream = streams.get(id);
                    if (stream != null) {
                        stream.flushWrites();
                    }
                }
            }
        }
        if (isTerminated()) {
            closed();
        }
    }

    private void failPending() {
        for (var socket : pending) {
            socket.failed(new IOException("QUIC connection closed"));
        }
        pending.clear();
    }

    public void closed() {
        if (closed) {
            return;
        }
        closed = true;
        if (closeListener != null) {
            closeListener.accept(this);
        }
        failPending();
        for (var stream : streams.values()) {
            stream.connectionClosed();
        }
        streams.clear();
        closedRemoteStreams.clear();
        if (isOpen()) {
            raiseErrorOneTime(new IOException("QUIC connection closed"));
        }
    }

    private boolean isRemoteInitiated(long streamId) {
        return client ? (streamId & 1) == 1 : (streamId & 1) == 0;
    }

    void removeStream(QuicheSocketFD stream) {
        long id = stream.getStreamId();
        if (streams.remove(id, stream) && isRemoteInitiated(id)) {
            closedRemoteStreams.add(id);
        }
    }

    @Override
    protected void doClose() {
        var loop = getLoop();
        if (loop != null) {
            loop.remove(this);
        }
        failPending();
        for (var stream : new ArrayList<>(streams.values())) {
            stream.close();
        }
        streams.clear();
        closedRemoteStreams.clear();
        if (closeListener != null) {
            closeListener.accept(this);
        }
        if (!isTerminated()) {
            connection.initiateClose(0, "QUIC stream listener closed");
        }
    }

    @Override
    protected String formatToString() {
        return "QuicheServerSocketFD{connection=" + connection + "}";
    }

    @Override
    public boolean contains(FD fd) {
        if (fd == this) {
            return true;
        }
        for (var stream : streams.values()) {
            if (stream.contains(fd)) {
                return true;
            }
        }
        return false;
    }
}
