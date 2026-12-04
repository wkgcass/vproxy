package io.vproxy.base.selector.wrap.quic;

import io.vproxy.base.quic.QuicConfig;
import io.vproxy.base.quic.QuicConnection;
import io.vproxy.base.quic.QuicEndpoint;
import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.vfd.DatagramFD;
import io.vproxy.vfd.FDProvider;
import io.vproxy.vfd.FDSelector;
import io.vproxy.vfd.FDs;
import io.vproxy.vfd.IP;
import io.vproxy.vfd.IPPort;
import io.vproxy.vfd.ServerSocketFD;
import io.vproxy.vfd.SocketFD;

import java.io.IOException;
import java.nio.channels.DatagramChannel;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class QuicheFDs implements FDs, AutoCloseable {
    @FunctionalInterface
    public interface ConfigFactory {
        QuicConfig create() throws IOException;
    }

    private final SelectorEventLoop loop;
    private final FDs udpFDs;
    private final ConfigFactory configFactory;
    private Thread owner;
    private final Map<ConnectionKey, QuicheServerSocketFD> connections = new HashMap<>();
    private final List<ClientTransport> transports = new ArrayList<>();
    private final List<QuicheListenerServerSocketFD> listeners = new ArrayList<>();
    private boolean closed;

    public QuicheFDs(SelectorEventLoop loop, FDs udpFDs, ConfigFactory configFactory) {
        this.loop = Objects.requireNonNull(loop, "loop");
        this.udpFDs = Objects.requireNonNull(udpFDs, "udpFDs");
        this.configFactory = Objects.requireNonNull(configFactory, "configFactory");
        owner = loop.getRunningThread();
    }

    public QuicheFDs(SelectorEventLoop loop, ConfigFactory configFactory) {
        this(loop, FDProvider.get().getProvided(), configFactory);
    }

    private void checkOwner() {
        var running = loop.getRunningThread();
        if (running != null) {
            owner = running;
        } else if (owner == null) {
            owner = Thread.currentThread();
        }
        if (Thread.currentThread() != owner) {
            throw new IllegalStateException("QUIC FDs called from a non-owner thread");
        }
    }

    @Override
    public SocketFD openSocketFD() throws IOException {
        if (closed) {
            throw new IOException("QUIC FDs is closed");
        }
        return new QuicheDelegateSocketFD(this);
    }

    @Override
    public ServerSocketFD openServerSocketFD() throws IOException {
        checkOwner();
        if (closed) {
            throw new IOException("QUIC FDs is closed");
        }
        var listener = new QuicheListenerServerSocketFD(this, udpFDs, configFactory);
        listeners.add(listener);
        return listener;
    }

    void connect(QuicheDelegateSocketFD socket, String serverName, IPPort remote, IPPort localAddress) {
        socket.setRequestedRemoteAddress(remote);
        loop.runOnLoop(() -> {
            try {
                connectOnLoop(socket, serverName, remote, localAddress);
            } catch (IOException | RuntimeException e) {
                socket.failed(e instanceof IOException ? (IOException) e : new IOException(e));
            }
        });
    }

    private void connectOnLoop(QuicheDelegateSocketFD socket, String serverName,
                               IPPort remote, IPPort localAddress) throws IOException {
        checkOwner();
        if (!socket.isOpen()) {
            return;
        }
        if (closed) {
            socket.failed(new IOException("QUIC FDs is closed"));
            return;
        }
        Objects.requireNonNull(remote, "remote");
        if (localAddress == null) {
            localAddress = routeLocalAddress(remote);
        }
        if (localAddress.getAddress().isAnyLocalAddress()) {
            throw new IOException("QUIC client requires a concrete local address");
        }
        String sni = serverName == null ? remote.getAddress().formatToIPString() : serverName;
        var key = new ConnectionKey(remote, sni, localAddress);
        var existing = connections.get(key);
        if (existing != null) {
            existing.connect(socket);
            return;
        }
        ClientTransport transport = null;
        for (var candidate : transports) {
            if (candidate.bindAddress.equals(localAddress)) {
                transport = candidate;
                break;
            }
        }
        if (transport == null) {
            transport = new ClientTransport(localAddress);
            transports.add(transport);
        }
        var connection = transport.endpoint.connect(sni, remote);
        var streamServer = new QuicheServerSocketFD(connection, true, closed -> connections.remove(key, closed));
        transport.connections.put(connection, streamServer);
        connections.put(key, streamServer);
        streamServer.connect(socket);
    }

    private IPPort routeLocalAddress(IPPort remote) throws IOException {
        try (var channel = DatagramChannel.open()) {
            channel.connect(remote.toInetSocketAddress());
            return new IPPort(IP.from(((java.net.InetSocketAddress) channel.getLocalAddress()).getAddress()), 0);
        }
    }

    SelectorEventLoop getLoop() {
        return loop;
    }

    void unregister(QuicheListenerServerSocketFD listener) {
        checkOwner();
        listeners.remove(listener);
    }

    @Override
    public DatagramFD openDatagramFD() throws IOException {
        throw new UnsupportedOperationException("QUIC FDs only provides virtual stream sockets");
    }

    @Override
    public FDSelector openSelector() {
        throw new UnsupportedOperationException("QUIC FDs only provides virtual stream sockets");
    }

    @Override
    public boolean isV4V6DualStack() {
        return udpFDs.isV4V6DualStack();
    }

    public int cachedConnectionCount() {
        checkOwner();
        return connections.size();
    }

    public int clientEndpointCount() {
        checkOwner();
        return transports.size();
    }

    @Override
    public void close() {
        checkOwner();
        if (closed) {
            return;
        }
        closed = true;
        for (var listener : new ArrayList<>(listeners)) {
            listener.close();
        }
        listeners.clear();
        connections.clear();
        for (var transport : transports) {
            transport.endpoint.setConnectionListener(null);
            var streamServers = new ArrayList<>(transport.connections.values());
            transport.connections.clear();
            for (var streamServer : streamServers) {
                streamServer.closed();
            }
            transport.endpoint.close();
        }
        transports.clear();
    }

    private final class ClientTransport implements QuicEndpoint.ConnectionListener {
        final IPPort bindAddress;
        final QuicEndpoint endpoint;
        final Map<QuicConnection, QuicheServerSocketFD> connections = new IdentityHashMap<>();

        ClientTransport(IPPort bindAddress) throws IOException {
            this.bindAddress = bindAddress;
            var config = configFactory.create();
            try {
                endpoint = QuicEndpoint.bind(loop, udpFDs, bindAddress, config, false);
            } catch (Throwable t) {
                config.close();
                throw t;
            }
            endpoint.setConnectionListener(this);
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
        }

        @Override
        public void onClosed(QuicConnection connection) {
            var streamServer = connections.remove(connection);
            if (streamServer != null) {
                streamServer.closed();
            }
        }
    }

    private record ConnectionKey(IPPort remote, String serverName, IPPort localAddress) {
    }
}
