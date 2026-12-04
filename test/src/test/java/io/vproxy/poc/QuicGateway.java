package io.vproxy.poc;

import io.vproxy.base.component.elgroup.EventLoopGroup;
import io.vproxy.base.component.elgroup.EventLoopWrapper;
import io.vproxy.base.connection.NetEventLoop;
import io.vproxy.base.connection.ServerSock;
import io.vproxy.base.quic.QuicConfig;
import io.vproxy.base.quic.QuicConnection;
import io.vproxy.base.quic.QuicEndpoint;
import io.vproxy.base.selector.wrap.quic.QuicheServerSocketFD;
import io.vproxy.base.util.LogType;
import io.vproxy.base.util.Logger;
import io.vproxy.component.proxy.Proxy;
import io.vproxy.component.proxy.ProxyEventHandler;
import io.vproxy.component.proxy.ProxyNetConfig;
import io.vproxy.component.secure.SecurityGroup;
import io.vproxy.component.ssl.CertKey;
import io.vproxy.component.svrgroup.Upstream;
import io.vproxy.vfd.FDProvider;
import io.vproxy.vfd.IPPort;

import java.io.IOException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

public class QuicGateway {
    public final String alias;
    public final EventLoopGroup workerGroup;
    public final IPPort bindAddress;
    public final Upstream backend;
    public final int timeout;
    private int inBufferSize;
    private int outBufferSize;
    public final List<String> alpn;
    private final CertKey certKey;
    public SecurityGroup securityGroup;

    private final EventLoopWrapper loop;
    private final Map<QuicConnection, QuicheServerSocketFD> connections = new IdentityHashMap<>();
    private final Map<QuicConnection, Proxy> proxies = new IdentityHashMap<>();
    private volatile boolean isStarted;
    private volatile QuicEndpoint endpoint;

    public QuicGateway(String alias,
                       EventLoopGroup workerGroup,
                       IPPort bindAddress,
                       Upstream backend,
                       int timeout,
                       int inBufferSize, int outBufferSize,
                       List<String> alpn,
                       CertKey certKey,
                       SecurityGroup securityGroup) throws Exception {
        this.alias = alias;
        this.workerGroup = workerGroup;
        this.bindAddress = bindAddress;
        this.backend = backend;
        this.timeout = timeout;
        this.inBufferSize = inBufferSize;
        this.outBufferSize = outBufferSize;
        this.alpn = Collections.unmodifiableList(alpn);
        this.certKey = certKey;
        this.securityGroup = securityGroup;
        if (workerGroup.list().isEmpty()) {
            throw new IOException("event loop group " + workerGroup.alias + " has no worker");
        }
        loop = workerGroup.list().getFirst();
        assert Logger.lowLevelDebug("starting quic gateway");
    }

    public void start() throws IOException {
        synchronized (this) {
            if (isStarted) {
                return;
            }
            isStarted = true;
        }
        var started = new CompletableFuture<Void>();
        loop.getSelectorEventLoop().runOnLoop(() -> {
            try {
                start0();
                started.complete(null);
            } catch (Throwable t) {
                started.completeExceptionally(t);
            }
        });
        try {
            started.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while starting quic gateway " + alias, e);
        } catch (ExecutionException e) {
            isStarted = false;
            var cause = e.getCause();
            if (cause instanceof IOException io) {
                throw io;
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IOException("failed to start quic gateway " + alias, cause);
        }
    }

    private void start0() throws Exception {
        var defaults = QuicConfig.DEFAULT_TRANSPORT_LIMITS;
        var limits = new QuicConfig.TransportLimits(
            timeout,
            defaults.maxData(),
            defaults.maxStreamDataBidiLocal(),
            defaults.maxStreamDataBidiRemote(),
            defaults.maxStreamDataUni(),
            4096,
            defaults.maxStreamsUni(),
            defaults.maxReceiveUdpPayloadSize(),
            defaults.maxSendUdpPayloadSize(),
            defaults.maxConnectionWindow(),
            defaults.maxStreamWindow(),
            defaults.activeConnectionIdLimit()
        );
        var files = certKey.ensureCertKeyFile();
        var config = new QuicConfig(limits)
            .setApplicationProtocols(alpn)
            .setVerifyPeer(false)
            .loadCertificateChain(files.left)
            .loadPrivateKey(files.right);
        try {
            endpoint = QuicEndpoint.bind(loop.getSelectorEventLoop(), FDProvider.get().getProvided(),
                bindAddress, config, true);
        } catch (Throwable t) {
            config.close();
            throw t;
        }
        endpoint.setConnectionListener(new QuicEndpoint.ConnectionListener() {
            @Override
            public void onProgress(QuicConnection connection) {
                var streamServer = connections.get(connection);
                if (streamServer != null) {
                    streamServer.progress();
                }
            }

            @Override
            public void onEstablished(QuicConnection connection) {
                acceptConnection(connection);
            }

            @Override
            public void onClosed(QuicConnection connection) {
                var streamServer = connections.remove(connection);
                if (streamServer != null) {
                    streamServer.closed();
                    streamServer.close();
                }
                var proxy = proxies.remove(connection);
                if (proxy != null) {
                    proxy.stop();
                }
            }
        });
    }

    private void acceptConnection(QuicConnection connection) {
        if (!isStarted) {
            connection.initiateClose(0, "gateway stopped");
            return;
        }
        if (securityGroup != null &&
            !securityGroup.allow(io.vproxy.base.connection.Protocol.UDP,
                connection.getPeerAddress().getAddress(), connection.getLocalAddress().getPort())) {
            connection.initiateClose(0, "blocked by security group");
            return;
        }
        try {
            var streamServer = new QuicheServerSocketFD(connection);
            var server = ServerSock.wrap(streamServer, connection.getLocalAddress(), new ServerSock.BindOptions());
            var proxy = new Proxy(
                new ProxyNetConfig()
                    .setAcceptLoop(loop)
                    .setServer(server)
                    .setConnGen(backend)
                    .setTimeout(timeout)
                    .setInBufferSize(inBufferSize)
                    .setOutBufferSize(outBufferSize)
                    .setHandleLoopProvider(_ -> loop),
                new ProxyEventHandler() {
                    @Override
                    public void serverRemoved(ServerSock server) {
                        server.close();
                    }
                });
            connections.put(connection, streamServer);
            proxies.put(connection, proxy);
            proxy.handle();
            streamServer.progress();
        } catch (IOException | RuntimeException e) {
            Logger.error(LogType.SYS_ERROR, "failed to start proxy for QuicGateway: " + alias, e);
            connection.initiateClose(0, "failed to initialize gateway connection");
        }
    }

    public void stop() {
        isStarted = false;
        var selector = loop.getSelectorEventLoop();
        if (selector.isClosed()) {
            return;
        }
        if (Thread.currentThread() == selector.getRunningThread()) {
            cleanup();
            return;
        }
        var done = new CompletableFuture<Void>();
        selector.runOnLoop(() -> {
            try {
                cleanup();
                done.complete(null);
            } catch (Throwable t) {
                done.completeExceptionally(t);
            }
        });
        try {
            done.get(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            Logger.error(LogType.SYS_ERROR, "failed to stop QuicGateway: " + alias, e);
        }
    }

    public void destroy() {
        stop();
    }

    private void cleanup() {
        if (endpoint != null) {
            endpoint.setConnectionListener(null);
            endpoint.close();
            endpoint = null;
        }
        for (var proxy : proxies.values()) {
            proxy.stop();
        }
        for (var streamServer : connections.values()) {
            streamServer.close();
        }
        proxies.clear();
        connections.clear();
    }

    public IPPort getLocalAddress() {
        var endpoint = this.endpoint;
        return endpoint == null ? bindAddress : endpoint.getLocalAddress();
    }

    public CertKey getCertKey() {
        return certKey;
    }

    public int getInBufferSize() {
        return inBufferSize;
    }

    public void setInBufferSize(int inBufferSize) {
        this.inBufferSize = inBufferSize;
    }

    public int getOutBufferSize() {
        return outBufferSize;
    }

    public void setOutBufferSize(int outBufferSize) {
        this.outBufferSize = outBufferSize;
    }

    @Override
    public String toString() {
        return alias + " -> worker " + workerGroup.alias +
               " bind " + bindAddress.formatToIPPortString() +
               " backend " + backend.alias + " cert-key " + getCertKey().alias +
               " timeout " + timeout +
               " in-buffer-size " + getInBufferSize() +
               " out-buffer-size " + getOutBufferSize() +
               " alpn " + String.join(",", alpn) +
               " security-group " + securityGroup.alias;
    }
}
