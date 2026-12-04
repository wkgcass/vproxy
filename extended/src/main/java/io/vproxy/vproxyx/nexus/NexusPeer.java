package io.vproxy.vproxyx.nexus;

import io.vproxy.base.quic.QuicConfig;
import io.vproxy.base.quic.QuicConnection;
import io.vproxy.base.quic.QuicEndpoint;
import io.vproxy.base.selector.PeriodicEvent;
import io.vproxy.base.selector.wrap.quic.QuicheServerSocketFD;
import io.vproxy.base.selector.wrap.quic.QuicheSocketFD;
import io.vproxy.base.util.LogType;
import io.vproxy.base.util.Logger;
import io.vproxy.base.util.coll.RingQueue;
import io.vproxy.vfd.FDProvider;
import io.vproxy.vfd.IP;
import io.vproxy.vfd.IPPort;
import io.vproxy.vproxyx.nexus.entity.LinkReq;
import io.vproxy.vproxyx.nexus.entity.PeerAddressInfo;

import java.io.IOException;
import java.nio.channels.DatagramChannel;

public class NexusPeer {
    public final NexusContext nctx;
    public final PeerAddressInfo remoteAddress;
    private boolean isServer = false;

    private volatile boolean isInitialized = false;
    private PeriodicEvent periodicEvent = null;
    private NexusNode node;
    private QuicConnection quicConn;
    private QuicheServerSocketFD streamServer;
    private QuicEndpoint clientEndpoint;

    private final RingQueue<LinkReq> linkUpdateEvents = new RingQueue<>();

    private NexusPeer(NexusContext nctx, PeerAddressInfo remoteAddress) {
        this.nctx = nctx;
        this.remoteAddress = remoteAddress;
    }

    public static NexusPeer create(NexusContext nctx, PeerAddressInfo connectTo) {
        return new NexusPeer(nctx, connectTo);
    }

    public static NexusPeer createAccepted(NexusContext nctx, QuicConnection connection) throws IOException {
        if (connection.peerCertificate() == null) {
            connection.initiateClose(0x0a, "client certificate required");
            Logger.warn(LogType.INVALID_EXTERNAL_DATA,
                "rejecting QUIC connection from " + connection.getPeerAddress() + " without a client certificate");
            return null;
        }
        var peer = new NexusPeer(nctx, new PeerAddressInfo(connection.getPeerAddress(), 0));
        peer.isServer = true;
        peer.initializeConnection(connection, false);
        return peer;
    }

    private void initializeConnection(QuicConnection connection, boolean client) {
        quicConn = connection;
        streamServer = new QuicheServerSocketFD(connection, client);
        streamServer.setAcceptListener(this::peerStreamStarted);
    }

    public void start() {
        if (isServer) {
            throw new UnsupportedOperationException();
        }
        var loop = nctx.loop.getSelectorEventLoop();
        loop.runOnLoop(() -> {
            doConnect();
            scheduleReconnect();
        });
    }

    private void scheduleReconnect() {
        var loop = nctx.loop.getSelectorEventLoop();
        periodicEvent = loop.period(5_000, () -> {
            if (quicConn == null) {
                doConnect();
            }
        });
    }

    private void doConnect() {
        if (quicConn != null || clientEndpoint != null) {
            return;
        }
        QuicConfig config = null;
        QuicEndpoint endpoint = null;
        try {
            var localAddress = routeLocalAddress(remoteAddress.target());
            if (remoteAddress.localPort() != 0) {
                localAddress = new IPPort(localAddress.getAddress(), remoteAddress.localPort());
            }
            config = nctx.configFactory.create();
            endpoint = QuicEndpoint.bind(nctx.loop.getSelectorEventLoop(), FDProvider.get().getProvided(),
                localAddress, config, false);
            config = null;
            endpoint.setConnectionListener(new QuicEndpoint.ConnectionListener() {
                @Override
                public void onProgress(QuicConnection connection) {
                    progress(connection);
                }

                @Override
                public void onEstablished(QuicConnection connection) {
                    connected(connection);
                }

                @Override
                public void onClosed(QuicConnection connection) {
                    shutdownComplete(connection);
                }
            });
            var connection = endpoint.connect(remoteAddress.target().getAddress().getHostName(), remoteAddress.target());
            clientEndpoint = endpoint;
            initializeConnection(connection, true);
            Logger.warn(LogType.ALERT, "trying to connect to " + remoteAddress + " ...");
        } catch (IOException | RuntimeException e) {
            Logger.error(LogType.CONN_ERROR, "starting QUIC connection to " + remoteAddress + " failed", e);
            if (endpoint != null) {
                endpoint.close();
            } else if (config != null) {
                config.close();
            }
        }
    }

    private static IPPort routeLocalAddress(IPPort remote) throws IOException {
        try (var channel = DatagramChannel.open()) {
            channel.connect(remote.toInetSocketAddress());
            var address = (java.net.InetSocketAddress) channel.getLocalAddress();
            return new IPPort(IP.from(address.getAddress()), 0);
        }
    }

    void progress(QuicConnection connection) {
        if (quicConn == connection && streamServer != null) {
            streamServer.progress();
        }
    }

    void connected(QuicConnection connection) {
        if (quicConn != connection) {
            return;
        }
        if (isServer) {
            Logger.alert("connection from " + remoteAddress + " established");
            return;
        }
        Logger.alert("connected to " + remoteAddress);
        try {
            var fd = streamServer.openSocketFD();
            StreamHandlers.INSTANCE.handleActiveControlStream(nctx, this, fd, true);
        } catch (IOException | RuntimeException e) {
            Logger.error(LogType.SOCKET_ERROR, "failed to create stream from " + connection, e);
            terminate(connection, "failed to initiate control stream");
        }
    }

    void shutdownComplete(QuicConnection connection) {
        if (quicConn != connection) {
            return;
        }
        streamServer.closed();
        terminate(connection, "shutdown complete", true);
    }

    private void peerStreamStarted(QuicheSocketFD fd) {
        if (isInitialized) {
            StreamHandlers.INSTANCE.handleAccepted(nctx, this, fd);
        } else if (isServer) {
            StreamHandlers.INSTANCE.handlePassiveControlStream(nctx, this, fd);
        } else {
            Logger.error(LogType.INVALID_STATE,
                "the connection " + remoteAddress + " is not initialized yet, stream will be closed");
            fd.close();
        }
    }

    public void linkUpdateEvent(LinkReq req) {
        if (!isInitialized) {
            return;
        }
        linkUpdateEvents.add(req);
    }

    public RingQueue<LinkReq> getAndClearLinkUpdateEvents() {
        var ret = new RingQueue<LinkReq>();
        for (var e : linkUpdateEvents) {
            ret.add(e);
        }
        linkUpdateEvents.clear();
        return ret;
    }

    public NexusNode getNode() {
        return node;
    }

    public boolean isInitialized() {
        return isInitialized;
    }

    public void terminate(QuicConnection terminateQuicConn, String reason) {
        terminate(terminateQuicConn, reason, false);
    }

    private void terminate(QuicConnection terminateQuicConn, String reason, boolean fromClosedCallback) {
        var quicConn = this.quicConn;
        if (quicConn != terminateQuicConn) {
            return;
        }
        var node = this.node;
        this.node = null;
        this.quicConn = null;

        isInitialized = false;

        if (node != null) {
            nctx.nexus.remove(node);
        }
        if (!quicConn.isClosed() && quicConn.isEstablished()) {
            Logger.warn(LogType.ALERT, "quic connection " + remoteAddress + " terminated: " + reason);
        } else {
            Logger.warn(LogType.ALERT, "quic connection " + remoteAddress + " terminated before connected");
        }
        if (!quicConn.isClosed() && !quicConn.isDraining()) {
            quicConn.initiateClose(0, reason);
        }
        if (streamServer != null) {
            streamServer.close();
            streamServer = null;
        }
        var endpointToClose = clientEndpoint;
        clientEndpoint = null;
        if (endpointToClose != null) {
            endpointToClose.setConnectionListener(null);
            if (fromClosedCallback) {
                nctx.loop.getSelectorEventLoop().nextTick(endpointToClose::close);
            } else {
                endpointToClose.flushNow();
                endpointToClose.close();
            }
        }
        linkUpdateEvents.clear();
        if (periodicEvent != null) {
            periodicEvent.cancel();
            scheduleReconnect();
        }
    }

    public void initialize(QuicConnection quicConn, String nodeName) {
        if (this.quicConn != quicConn) {
            Logger.error(LogType.INVALID_STATE, "the old connection is initialized, old=" + quicConn + ", now=" + this.quicConn);
            if (!quicConn.isClosed()) {
                quicConn.initiateClose(0, "stale connection");
            }
            return;
        }
        var node = nctx.nexus.getNode(nodeName);
        if (node != null) {
            if (node.peer != null || node == nctx.nexus.getSelfNode()) {
                Logger.warn(LogType.INVALID_EXTERNAL_DATA,
                    "received node " + nodeName + " from " + quicConn.getPeerAddress() +
                    ", but the node already exists");
                terminate(quicConn, "invalid node " + nodeName);
                return;
            }
            Logger.warn(LogType.ALERT, "peer " + nodeName + " replaces a non-peer node");
            nctx.nexus.remove(node);
        }
        node = new NexusNode(nodeName, this);
        this.node = node;
        var self = nctx.nexus.getSelfNode();
        nctx.nexus.addNode(self, node, Integer.MAX_VALUE);

        isInitialized = true;
        Logger.alert("connection " + remoteAddress + " is initialized");

        if (isServer) {
            initializeServerActiveControlStream();
        }
    }

    private void initializeServerActiveControlStream() {
        var quicConn = this.quicConn;
        if (quicConn == null) {
            return;
        }
        QuicheSocketFD fd;
        try {
            fd = streamServer.openSocketFD();
        } catch (IOException | RuntimeException e) {
            Logger.error(LogType.CONN_ERROR, "failed to initiate QUIC stream to " + quicConn.getPeerAddress(), e);
            terminate(quicConn, "failed to initiate QUIC stream");
            return;
        }
        StreamHandlers.INSTANCE.handleActiveControlStream(nctx, this, fd, false);
    }

    public QuicConnection getQuicConnection() {
        if (isInitialized) {
            return quicConn;
        }
        return null;
    }

    public QuicheSocketFD openStream() throws IOException {
        var connection = getQuicConnection();
        if (connection == null) {
            throw new IOException("peer is not initialized");
        }
        var fd = streamServer.openSocketFD();
        return fd;
    }

    public void close() {
        nctx.loop.getSelectorEventLoop().runOnLoop(() -> {
            if (periodicEvent != null) {
                periodicEvent.cancel();
                periodicEvent = null;
            }
            if (quicConn != null) {
                terminate(quicConn, "closed");
            }
        });
    }
}
