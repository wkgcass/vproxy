package io.vproxy.vproxyx.nexus;

import io.vproxy.base.quic.QuicConnection;
import io.vproxy.base.quic.QuicEndpoint;
import io.vproxy.base.util.LogType;
import io.vproxy.base.util.Logger;

import java.io.IOException;
import java.util.IdentityHashMap;
import java.util.Map;

public class NexusQuicListenerCallback implements QuicEndpoint.ConnectionListener {
    private final NexusContext nctx;
    private final Map<QuicConnection, NexusPeer> peers = new IdentityHashMap<>();

    public NexusQuicListenerCallback(NexusContext nctx) {
        this.nctx = nctx;
    }

    @Override
    public void onProgress(QuicConnection connection) {
        var peer = peers.get(connection);
        if (peer != null) {
            peer.progress(connection);
        }
    }

    @Override
    public void onEstablished(QuicConnection connection) {
        try {
            var peer = NexusPeer.createAccepted(nctx, connection);
            if (peer != null) {
                peers.put(connection, peer);
                peer.progress(connection);
                peer.connected(connection);
            }
        } catch (IOException | RuntimeException e) {
            Logger.error(LogType.CONN_ERROR, "failed to accept Nexus QUIC connection from " + connection.getPeerAddress(), e);
            connection.initiateClose(0x0a, "failed to authenticate client");
        }
    }

    @Override
    public void onClosed(QuicConnection connection) {
        var peer = peers.remove(connection);
        if (peer != null) {
            peer.shutdownComplete(connection);
        }
    }
}
