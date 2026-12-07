package io.vproxy.vswitch.webtransport;

import io.vproxy.base.quic.QuicConfig;
import io.vproxy.base.quic.QuicConnection;
import io.vproxy.base.quic.QuicEndpoint;
import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.base.util.ByteArray;
import io.vproxy.base.util.LogType;
import io.vproxy.base.util.Logger;
import io.vproxy.base.util.Utils;
import io.vproxy.base.util.callback.BlockCallback;
import io.vproxy.base.util.coll.Tuple;
import io.vproxy.base.util.exception.XException;
import io.vproxy.component.ssl.CertKey;
import io.vproxy.vfd.FDProvider;
import io.vproxy.vfd.IPPort;
import io.vproxy.vswitch.SwitchDelegate;
import io.vproxy.vswitch.util.SwitchUtils;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A WebTransport L2 endpoint attached to a {@link io.vproxy.vswitch.Switch}:
 * terminates HTTP/3 WebTransport sessions on a single UDP {@link IPPort} and
 * bridges each session into the configured VRF as a 1:1
 * {@link io.vproxy.vswitch.iface.ProgramIface}.
 */
public final class WebTransport {
    static final long SETTINGS_ENABLE_WEBTRANSPORT = 0x2b603742L;
    static final long SETTINGS_WEBTRANSPORT_MAX_SESSIONS = 0xc671706aL;
    static final long WEBTRANSPORT_MAX_SESSIONS_PER_CONN = 64;

    public final String alias;
    public final int vrf;
    public final IPPort bindAddress;
    public final CertKey certKey;
    public final WebTransportOptions options;

    private final SwitchDelegate swCtx;
    private final SelectorEventLoop loop;
    private final Set<WebTransportH3Conn> connections = ConcurrentHashMap.newKeySet();
    private final AtomicInteger activeSessionCount = new AtomicInteger();
    private final AtomicBoolean destroyed = new AtomicBoolean(false);
    private QuicEndpoint endpoint;
    private long sessionSeq;

    // Reusable single-threaded switch-loop scratch buffers shared across all
    // sessions of this endpoint to avoid per-packet heap allocations on RX/TX.
    final byte[] rxScratch = new byte[SwitchUtils.TOTAL_RCV_BUF_LEN];
    final ByteArray rxScratchRaw = ByteArray.from(rxScratch);
    private byte[] txScratch = new byte[WebTransportDatagramCodec.MAX_REASM_FRAME_SIZE
        + WebTransportDatagramCodec.CHUNK_HDR_LEN];
    private ByteBuffer txScratchBuf = ByteBuffer.wrap(txScratch);

    byte[] txScratch(int minLen) {
        if (txScratch.length < minLen) {
            txScratch = new byte[minLen];
            txScratchBuf = ByteBuffer.wrap(txScratch);
        }
        return txScratch;
    }

    ByteBuffer txScratchSlice(int len) {
        txScratchBuf.clear().limit(len);
        return txScratchBuf;
    }

    public WebTransport(SwitchDelegate swCtx, String alias, int vrf,
                        IPPort bindAddress, CertKey certKey,
                        WebTransportOptions options) throws XException {
        this.swCtx = swCtx;
        this.alias = alias;
        this.vrf = vrf;
        this.bindAddress = bindAddress;
        this.certKey = certKey;
        this.options = options == null ? new WebTransportOptions() : options.copy();
        var netEventLoop = swCtx.sw.getEventLoop();
        if (netEventLoop == null) {
            throw new XException("the switch " + swCtx.sw.alias
                + " is not bond to any event loop, cannot add web-transport");
        }
        this.loop = netEventLoop.getSelectorEventLoop();
    }

    /**
     * Binds the UDP HTTP/3 endpoint. May be called from any thread; the actual
     * binding always happens on the switch event loop.
     */
    public void start() throws XException, IOException {
        if (!QuicConfig.isNativeSupported()) {
            throw new XException("cannot start web-transport " + alias +
                ": the vpquiche native library is not available");
        }
        if (SelectorEventLoop.current() == loop) {
            startOnLoop();
            return;
        }
        var cb = new BlockCallback<Object, Exception>();
        loop.runOnLoop(() -> {
            try {
                startOnLoop();
                cb.succeeded(null);
            } catch (Exception e) {
                cb.failed(e);
            }
        });
        try {
            cb.block();
        } catch (IOException | XException e) {
            throw e;
        } catch (Exception e) {
            throw new XException(Utils.formatErr(e));
        }
    }

    private void startOnLoop() throws IOException {
        var limits = new QuicConfig.TransportLimits(
            options.idleTimeoutMs,
            16L * 1024 * 1024,
            4L * 1024 * 1024,
            4L * 1024 * 1024,
            4L * 1024 * 1024,
            128,
            100,
            65_535,
            1452,
            16L * 1024 * 1024,
            6L * 1024 * 1024,
            4);
        var config = new QuicConfig(limits);
        QuicEndpoint ep;
        try {
            config.setApplicationProtocols(List.of("h3"))
                .setVerifyPeer(false)
                .enableDatagram(512, 512);
            Tuple<String, String> ck = certKey.ensureCertKeyFile();
            String certPath = ck.left;
            String keyPath = ck.right;
            boolean certTemp = certKey.certPaths == null || certKey.certPaths.length != 1
                || !certPath.equals(certKey.certPaths[0]);
            boolean keyTemp = certKey.keyPath == null || !keyPath.equals(certKey.keyPath);
            try {
                config.loadCertificateChain(certPath);
                config.loadPrivateKey(keyPath);
            } finally {
                try {
                    if (certTemp) {
                        Files.deleteIfExists(Path.of(certPath));
                    }
                } finally {
                    if (keyTemp) {
                        Files.deleteIfExists(Path.of(keyPath));
                    }
                }
            }
            ep = QuicEndpoint.bind(loop, FDProvider.get().getProvided(), bindAddress, config, true);
        } catch (Throwable t) {
            config.close();
            throw t;
        }
        endpoint = ep;
        endpoint.setConnectionListener(new QuicEndpoint.ConnectionListener() {
            @Override
            public void onProgress(QuicConnection connection) {
            }

            @Override
            public void onEstablished(QuicConnection connection) {
                var conn = new WebTransportH3Conn(WebTransport.this, connection);
                connections.add(conn);
                try {
                    conn.start();
                } catch (Exception e) {
                    connections.remove(conn);
                    Logger.error(LogType.CONN_ERROR,
                        "failed to initialize HTTP/3 session for web-transport " + alias, e);
                    connection.initiateClose(0x100, "h3 init failed");
                }
            }

            @Override
            public void onClosed(QuicConnection connection) {
                var conn = findConn(connection);
                if (conn != null) {
                    connections.remove(conn);
                    conn.close();
                }
            }
        });
        Logger.alert("web-transport " + alias + " (vrf " + vrf + ") bound to "
            + endpoint.getLocalAddress().formatToIPPortString());
    }

    private WebTransportH3Conn findConn(QuicConnection connection) {
        for (var conn : connections) {
            if (conn.matches(connection)) {
                return conn;
            }
        }
        return null;
    }

    SelectorEventLoop loop() {
        return loop;
    }

    SwitchDelegate switchContext() {
        return swCtx;
    }

    long nextSessionSeq() {
        return ++sessionSeq;
    }

    void incrActiveSessions() {
        activeSessionCount.incrementAndGet();
    }

    void decrActiveSessions() {
        activeSessionCount.decrementAndGet();
    }

    public int connectionCount() {
        return connections.size();
    }

    public int sessionCount() {
        return activeSessionCount.get();
    }

    public Collection<WebTransportSession> sessions() {
        var ret = new ArrayList<WebTransportSession>();
        for (var conn : connections) {
            ret.addAll(conn.sessions());
        }
        return ret;
    }

    public boolean isOnLoop() {
        return SelectorEventLoop.current() == loop;
    }

    public boolean isDestroyed() {
        return destroyed.get();
    }

    public IPPort boundAddress() {
        return endpoint == null ? bindAddress : endpoint.getLocalAddress();
    }

    /**
     * Stops the HTTP/3 endpoint, closes all WebTransport sessions and removes
     * all automatically created {@code ProgramIface}s (cascading to any
     * sub-interfaces such as VLAN adaptors). Idempotent; may be called from
     * any thread.
     */
    public void destroy() {
        if (!destroyed.compareAndSet(false, true)) {
            return;
        }
        if (SelectorEventLoop.current() == loop || loop.isClosed()) {
            destroyOnLoop();
            return;
        }
        var cb = new BlockCallback<Object, RuntimeException>();
        loop.runOnLoop(() -> {
            try {
                destroyOnLoop();
                cb.succeeded(null);
            } catch (RuntimeException e) {
                cb.failed(e);
            }
        });
        cb.block();
    }

    private void destroyOnLoop() {
        boolean onLoop = SelectorEventLoop.current() == loop;
        for (var conn : new ArrayList<>(connections)) {
            conn.closeAllSessions("web-transport destroyed");
        }
        for (var conn : new ArrayList<>(connections)) {
            conn.close();
        }
        connections.clear();
        var ep = endpoint;
        endpoint = null;
        if (ep != null) {
            if (onLoop) {
                ep.shutdown();
                try {
                    ep.flushNow();
                } catch (Throwable ignore) {
                }
            }
            ep.close();
        }
        Logger.alert("web-transport " + alias + " on " + bindAddress.formatToIPPortString() + " destroyed");
    }

    @Override
    public String toString() {
        return alias + " -> vrf " + vrf
            + " bind " + bindAddress.formatToIPPortString()
            + " cert-key " + certKey.alias
            + " wt-path " + options.wtPath
            + " timeout " + options.idleTimeoutMs
            + " sessions " + sessionCount();
    }
}
