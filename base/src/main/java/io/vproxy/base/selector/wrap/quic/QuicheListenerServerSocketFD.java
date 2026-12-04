package io.vproxy.base.selector.wrap.quic;

import io.vproxy.base.quic.QuicConnection;
import io.vproxy.base.quic.QuicEndpoint;
import io.vproxy.base.selector.wrap.AbstractBaseVirtualServerSocketFD;
import io.vproxy.base.selector.wrap.VirtualFD;
import io.vproxy.vfd.FD;
import io.vproxy.vfd.FDs;
import io.vproxy.vfd.IPPort;
import io.vproxy.vfd.ServerSocketFD;

import java.io.IOException;
import java.util.IdentityHashMap;
import java.util.Map;

public final class QuicheListenerServerSocketFD extends AbstractBaseVirtualServerSocketFD<QuicheSocketFD>
    implements ServerSocketFD, VirtualFD, QuicEndpoint.ConnectionListener {
    private final QuicheFDs fds;
    private final FDs udpFDs;
    private final QuicheFDs.ConfigFactory configFactory;
    private final Map<QuicConnection, QuicheServerSocketFD> connections = new IdentityHashMap<>();
    private QuicEndpoint endpoint;

    QuicheListenerServerSocketFD(QuicheFDs fds, FDs udpFDs, QuicheFDs.ConfigFactory configFactory) {
        this.fds = fds;
        this.udpFDs = udpFDs;
        this.configFactory = configFactory;
    }

    @Override
    public void bind(IPPort address) throws IOException {
        super.bind(address);
        try {
            var config = configFactory.create();
            try {
                endpoint = QuicEndpoint.bind(fds.getLoop(), udpFDs, address, config, true);
            } catch (Throwable t) {
                config.close();
                throw t;
            }
            endpoint.setConnectionListener(this);
        } catch (Throwable t) {
            super.close();
            throw t;
        }
    }

    @Override
    public IPPort getLocalAddress() throws IOException {
        if (endpoint != null) {
            return endpoint.getLocalAddress();
        }
        return super.getLocalAddress();
    }

    public QuicEndpoint getEndpoint() {
        return endpoint;
    }

    @Override
    public void onProgress(QuicConnection connection) {
        var streamServer = connections.get(connection);
        if (streamServer != null) {
            streamServer.progress();
        }
    }

    @Override
    public void onEstablished(QuicConnection connection) {
        var streamServer = new QuicheServerSocketFD(connection);
        streamServer.setAcceptListener(this::newAcceptableFD);
        connections.put(connection, streamServer);
        streamServer.progress();
    }

    @Override
    public void onClosed(QuicConnection connection) {
        var streamServer = connections.remove(connection);
        if (streamServer != null) {
            streamServer.closed();
        }
    }

    @Override
    protected void doClose() {
        var loop = getLoop();
        if (loop != null) {
            loop.remove(this);
        }
        if (endpoint != null) {
            endpoint.setConnectionListener(null);
            endpoint.close();
            for (var connection : connections.values()) {
                connection.closed();
            }
            connections.clear();
        }
        fds.unregister(this);
    }

    @Override
    protected String formatToString() {
        return "QuicheListenerServerSocketFD{endpoint=" + endpoint + "}";
    }

    @Override
    public boolean contains(FD fd) {
        if (fd == this) {
            return true;
        }
        for (var connection : connections.values()) {
            if (connection.contains(fd)) {
                return true;
            }
        }
        return false;
    }
}
