package io.vproxy.base.selector.wrap.quic;

import io.vproxy.base.selector.wrap.AbstractDelegateSocketFD;
import io.vproxy.vfd.IPPort;

import java.io.IOException;

public final class QuicheDelegateSocketFD extends AbstractDelegateSocketFD {
    private final QuicheFDs fds;
    private volatile boolean closed;

    QuicheDelegateSocketFD(QuicheFDs fds) {
        this.fds = fds;
    }

    @Override
    public void connect(IPPort remote) throws IOException {
        connect(remote.getAddress().getHostName(), remote);
    }

    public void connect(String serverName, IPPort remote) throws IOException {
        connect(serverName, remote, null);
    }

    public void connect(String serverName, IPPort remote, IPPort localAddress) throws IOException {
        fds.connect(this, serverName, remote, localAddress);
    }

    void connected(QuicheSocketFD stream) {
        if (closed) {
            stream.close();
            return;
        }
        stream.connect(getRequestedRemoteAddress());
        setDelegatingSourceFD(stream);
    }

    private IPPort requestedRemoteAddress;

    private IPPort getRequestedRemoteAddress() {
        return requestedRemoteAddress;
    }

    void setRequestedRemoteAddress(IPPort requestedRemoteAddress) {
        this.requestedRemoteAddress = requestedRemoteAddress;
    }

    void failed(IOException error) {
        if (!closed) {
            raiseError(error);
        }
    }

    @Override
    public boolean isOpen() {
        return !closed && super.isOpen();
    }

    @Override
    public void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        super.close();
    }
}
