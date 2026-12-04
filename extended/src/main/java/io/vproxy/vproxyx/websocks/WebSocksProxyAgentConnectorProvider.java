package io.vproxy.vproxyx.websocks;

import io.vproxy.base.component.pool.ConnectionPoolParams;
import io.vproxy.base.component.svrgroup.ServerGroup;
import io.vproxy.base.component.svrgroup.SvrHandleConnector;
import io.vproxy.base.connection.*;
import io.vproxy.base.connection.util.SSLHandshakeDoneConnectableConnectionHandler;
import io.vproxy.base.http.HttpRespParser;
import io.vproxy.base.processor.http1.entity.Response;
import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.base.socks.AddressType;
import io.vproxy.base.util.*;
import io.vproxy.base.util.callback.Callback;
import io.vproxy.base.util.nio.ByteArrayChannel;
import io.vproxy.base.util.ringbuffer.SSLUtils;
import io.vproxy.base.component.pool.ConnectionPool;
import io.vproxy.base.component.pool.ConnectionPoolHandler;
import io.vproxy.base.component.pool.PoolCallback;
import io.vproxy.socks.Socks5ConnectorProvider;
import io.vproxy.util.CoreUtils;
import io.vproxy.vfd.IP;
import io.vproxy.vfd.IPPort;
import io.vproxy.vproxyx.websocks.relay.HttpsSniErasureForRawAcceptedConnector;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import java.io.IOException;
import java.net.UnknownHostException;
import java.util.*;
import java.util.function.Consumer;

import static io.vproxy.vproxyx.websocks.ServerList.Server.SVR_ENCRYPTED;

public class WebSocksProxyAgentConnectorProvider implements Socks5ConnectorProvider {
    class WebSocksPoolHandler implements ConnectionPoolHandler {
        class WebSocksClientHandshakeHandler implements ConnectableConnectionHandler {
            private final String domainOfProxy;
            private final boolean isEncrypted;
            private final HttpRespParser httpRespParser = new HttpRespParser(WebSocksUtils.handshakeLimits(new HttpRespParser.Params()));

            WebSocksClientHandshakeHandler(String domainOfProxy, boolean isEncrypted) {
                this.domainOfProxy = domainOfProxy;
                this.isEncrypted = isEncrypted;
            }

            @Override
            public void connected(ConnectableConnectionHandlerContext ctx) {
                CommonProcess.sendUpgrade(ctx, domainOfProxy, user, pass, isEncrypted);
            }

            @Override
            public void readable(ConnectionHandlerContext ctx) {
                CommonProcess.parseUpgradeResp(ctx, httpRespParser,
                    /* fail */msg -> {
                        Logger.error(LogType.CONN_ERROR, "handshake for the pool failed: " + msg);
                        cb.connectionError((ConnectableConnection) ctx.connection);
                    },
                    /* succ */() -> {
                        assert Logger.lowLevelDebug("handshake for the pool succeeded");
                        cb.handshakeDone((ConnectableConnection) ctx.connection);
                    });
            }

            @Override
            public void writable(ConnectionHandlerContext ctx) {
                // do nothing, the buffer is large enough for handshaking
            }

            @Override
            public void exception(ConnectionHandlerContext ctx, IOException err) {
                Logger.error(LogType.CONN_ERROR, "conn " + ctx.connection +
                    " got exception when handshaking for the pool", err);
                cb.connectionError((ConnectableConnection) ctx.connection);
            }

            @Override
            public void remoteClosed(ConnectionHandlerContext ctx) {
                ctx.connection.close();
                closed(ctx);
            }

            @Override
            public void closed(ConnectionHandlerContext ctx) {
                Logger.error(LogType.CONN_ERROR, "conn " + ctx.connection +
                    " closed when handshaking for the pool");
                cb.connectionError((ConnectableConnection) ctx.connection);
            }

            @Override
            public void removed(ConnectionHandlerContext ctx) {
                // ignore
            }
        }

        private final String alias;
        private final PoolCallback cb;

        WebSocksPoolHandler(String alias, PoolCallback cb) {
            this.alias = alias;
            this.cb = cb;
        }

        @Override
        public ConnectableConnection provide(NetEventLoop loop) {
            SvrHandleConnector connector = servers.get(alias).next(null/*we ignore the source because it's wrr*/);
            if (connector == null) {
                assert Logger.lowLevelDebug("no available remote server connector for now");
                return null;
            }
            SharedData shared = (SharedData) connector.getData(); /*sharedData, see ConfigProcessor*/
            if (shared.svr.useQuic()) {
                return null; // no need to pool for quic connections
            }
            ConnectableConnection conn;
            try {
                if (shared.svr.useSSL()) {
                    conn = CommonProcess.makeSSLConnection(loop.getSelectorEventLoop(), connector, shared);
                } else {
                    conn = CommonProcess.makeRawConnection(loop.getSelectorEventLoop(), connector, shared);
                }
            } catch (IOException e) {
                Logger.error(LogType.CONN_ERROR, "make websocks connection for the pool failed", e);
                return null;
            }

            try {
                loop.addConnectableConnection(conn, null, new WebSocksClientHandshakeHandler(
                    connector.getHostName(), (shared.svr.flags & SVR_ENCRYPTED) != 0
                ));
            } catch (IOException e) {
                conn.close();
                return null;
            }
            return conn;
        }

        @Override
        public void keepaliveReadable(ConnectableConnection conn) {
            // do nothing, we do not expect any data
        }

        @Override
        public void keepalive(ConnectableConnection conn) {
            // PONG frame
            byte[] bytes = {
                (byte) 0b10001010, // FIN and %xA
                0, // mask=0 and paylod=0
            };
            ByteArrayChannel chnl = ByteArrayChannel.fromFull(bytes);
            conn.getOutBuffer().storeBytesFrom(chnl);
            assert Logger.lowLevelDebug("sending PONG frame");
        }
    }

    class AgentConnectableConnectionHandler implements ConnectableConnectionHandler {
        private final String domainOfProxy;
        private final AddressType addressType;
        private final String domain;
        private final int port;
        private final Consumer<Connector> providedCallback;

        private final boolean usePooledConnection;
        private final boolean isEncrypted;

        // 0: init,
        // 1: expecting http resp,
        // 2: expecting WebSocket resp,
        // 3: expecting socks5 auth method exchange
        // 4: preserved for socks5 auth result
        // 5: expecting socks5 connect result first 4 bytes
        // 6: expecting socks5 connect result
        // 7: terminal (success or failure)
        private int step = 0;
        private HttpRespParser httpRespParser;
        private ByteArrayChannel webSocketFrame;
        private ByteArrayChannel socks5AuthMethodExchange;
        private ByteArrayChannel socks5ConnectResult;

        AgentConnectableConnectionHandler(String domainOfProxy,
                                          AddressType addressType,
                                          String domain,
                                          int port,
                                          Consumer<Connector> providedCallback,
                                          boolean usePooledConnection,
                                          boolean isEncrypted) {
            this.domainOfProxy = domainOfProxy;
            this.addressType = addressType;
            this.domain = domain;
            this.port = port;
            this.providedCallback = providedCallback;

            this.usePooledConnection = usePooledConnection;
            this.isEncrypted = isEncrypted;
        }

        private void utilAlertFail(ConnectionHandlerContext ctx) {
            if (step == 7) return;
            // Complete before calling user code: it may re-enter this handler.
            step = 7;
            try {
                providedCallback.accept(null);
            } finally {
                ctx.connection.close();
            }
        }

        @Override
        public void connected(ConnectableConnectionHandlerContext ctx) {
            if (step == 7) return;
            if (!usePooledConnection) {
                // start handshaking if the connection is not pooled
                step = 1;
                httpRespParser = new HttpRespParser(WebSocksUtils.handshakeLimits(new HttpRespParser.Params()));
                CommonProcess.sendUpgrade(ctx, domainOfProxy, user, pass, isEncrypted);
            } else {
                // otherwise, send the WebSocket frame
                sendWebSocketFrame(ctx);
            }
        }

        @Override
        public void readable(ConnectionHandlerContext ctx) {
            if (step == 7) return;
            if (step == 1) {
                CommonProcess.parseUpgradeResp(ctx, httpRespParser,
                    /* fail */ msg -> utilAlertFail(ctx),
                    /* succ */ () -> {
                        // remove the parser
                        httpRespParser = null;

                        sendWebSocketFrame(ctx);
                    });
            } else if (step == 2) {
                // WebSocket
                ctx.connection.getInBuffer().writeTo(webSocketFrame);
                if (webSocketFrame.free() != 0) {
                    return; // still have data to read
                }
                // remove the chnl
                webSocketFrame = null;
                if (strictMode) {
                    // start socks5 negotiation
                    assert Logger.lowLevelDebug("strictMode is on, send socks5 auth here");
                    sendSocks5AuthMethodExchange(ctx);
                }
                step = 3;
                byte[] ex = Utils.allocateByteArrayInitZero(2);
                socks5AuthMethodExchange = ByteArrayChannel.fromEmpty(ex);
            } else if (step == 3) {
                // socks5 auth method respond
                ctx.connection.getInBuffer().writeTo(socks5AuthMethodExchange);
                if (socks5AuthMethodExchange.free() != 0) {
                    return; // still have data to read
                }
                // process the resp
                checkAndProcessAuthExchangeAndSendConnect(ctx);
            } else if (step == 5) {
                // socks5 connected respond first 5 bytes
                ctx.connection.getInBuffer().writeTo(socks5ConnectResult);
                if (socks5ConnectResult.free() != 0) {
                    return; // still have data to read
                }
                // process the resp
                checkAndProcessFirst5BytesOfConnectResult(ctx);
            } else {
                // left bytes for socks5
                ctx.connection.getInBuffer().writeTo(socks5ConnectResult);
                if (socks5ConnectResult.free() != 0) {
                    return; // still have data to read
                }
                // check inBuffer
                if (ctx.connection.getInBuffer().used() != 0) {
                    // still got data
                    Logger.error(LogType.INVALID_EXTERNAL_DATA,
                        "in buffer still have data after socks5 connect response " + ctx.connection.getInBuffer().toString());
                    utilAlertFail(ctx);
                    return;
                }
                // process done
                done(ctx);
                return;
            }

            if (!ctx.connection.isClosed() && ctx.connection.getInBuffer().used() != 0 && step != 7) {
                // we may proceed
                readable(ctx);
            }
        }

        private void sendWebSocketFrame(ConnectionHandlerContext ctx) {
            // prepare for web socket recv
            step = 2;
            // expecting to read the exactly same data as sent
            byte[] bytes = Utils.allocateByteArray(WebSocksUtils.bytesToSendForWebSocketFrame.length);
            webSocketFrame = ByteArrayChannel.fromEmpty(bytes);

            // send WebSocket frame:
            if (strictMode) {
                assert Logger.lowLevelDebug("strictMode is on, only send the websocket frame");
                WebSocksUtils.sendWebSocketFrame(ctx.connection.getOutBuffer());
            } else {
                assert Logger.lowLevelDebug("strictMode is off, send all packets");
                // if not strict, we can send socks5 negotiation also
                Set<RingBufferETHandler> handlers = ctx.connection.getOutBuffer().getHandlers();
                // remove all handlers first
                for (RingBufferETHandler h : handlers) {
                    ctx.connection.getOutBuffer().removeHandler(h);
                }
                WebSocksUtils.sendWebSocketFrame(ctx.connection.getOutBuffer());
                sendSocks5AuthMethodExchange(ctx);
                sendSocks5Connect(ctx);
                // and add them back
                for (RingBufferETHandler h : handlers) {
                    ctx.connection.getOutBuffer().addHandler(h);
                }
                // trigger the readable
                assert Logger.lowLevelDebug("manually trigger the readable event for " + handlers.size() + " times");
                for (RingBufferETHandler h : handlers) {
                    h.readableET();
                }

                // in this way, all these data will be sent in the same tcp packet
            }
        }

        private void sendSocks5AuthMethodExchange(ConnectionHandlerContext ctx) {
            byte[] toSend = {
                5, // version
                1, // cound
                0, // no auth
            };
            ByteArrayChannel chnl = ByteArrayChannel.fromFull(toSend);
            ctx.connection.getOutBuffer().storeBytesFrom(chnl);
        }

        private void sendSocks5Connect(ConnectionHandlerContext ctx) {
            // build message to send

            byte[] chars = domain.getBytes();

            int len;
            switch (addressType) {
                case ipv4:
                    len = 1 + 1 + 1 + 1 + 4 + 2;
                    break;
                case domain:
                    len = 1 + 1 + 1 + 1 + (1 + chars.length) + 2;
                    break;
                case ipv6:
                    len = 1 + 1 + 1 + 1 + 16 + 2;
                    break;
                default:
                    Logger.shouldNotHappen("unknown socks address type: " + addressType);
                    utilAlertFail(ctx);
                    return;
            }
            byte[] toSend = Utils.allocateByteArray(len);
            toSend[0] = 5; // version
            toSend[1] = 1; // connect
            toSend[2] = 0; // preserved
            toSend[3] = addressType.code; // type
            //---
            toSend[toSend.length - 2] = (byte) ((port >> 8) & 0xff);
            toSend[toSend.length - 1] = (byte) (port & 0xff);

            switch (addressType) {
                case ipv4:
                    byte[] v4 = IP.parseIpv4StringConsiderV6Compatible(domain);
                    if (v4 == null) {
                        Logger.shouldNotHappen("the socks lib produces an invalid ipv4: " + domain);
                        utilAlertFail(ctx);
                        return;
                    }
                    System.arraycopy(v4, 0, toSend, 4, 4);
                    break;
                case domain:
                    toSend[4] = (byte) domain.length(); // domain length
                    System.arraycopy(chars, 0, toSend, 5, chars.length);
                    break;
                case ipv6:
                    byte[] v6 = IP.parseIpv6String(domain);
                    if (v6 == null) {
                        Logger.shouldNotHappen("the socks lib produces an invalid ipv6: " + domain);
                        utilAlertFail(ctx);
                        return;
                    }
                    System.arraycopy(v6, 0, toSend, 4, 16);
                    break;
                default:
                    Logger.shouldNotHappen("unknown socks address type: " + addressType);
                    utilAlertFail(ctx);
                    return;
            }

            ByteArrayChannel chnl = ByteArrayChannel.fromFull(toSend);
            ctx.connection.getOutBuffer().storeBytesFrom(chnl);
        }

        private void checkAndProcessAuthExchangeAndSendConnect(ConnectionHandlerContext ctx) {
            byte[] ex = socks5AuthMethodExchange.getBytes();
            if (ex[0] != 5 || ex[1] != 0) {
                // version != 5 or meth != no_auth
                Logger.error(LogType.INVALID_EXTERNAL_DATA,
                    "response version is wrong or method is wrong: " + ex[0] + "," + ex[1]);
                utilAlertFail(ctx);
                return;
            }
            // set to null
            socks5AuthMethodExchange = null;

            if (strictMode) {
                assert Logger.lowLevelDebug("strictMode is on, send socks5 connect here");
                sendSocks5Connect(ctx);
                if (step == 7) return;
            }

            // make buffer for incoming data
            step = 5;
            byte[] connect5Bytes = Utils.allocateByteArrayInitZero(5);
            // we only need 2 bytes to check whether connection established successfully
            // and read another THREE bytes to know how long this message is
            socks5ConnectResult = ByteArrayChannel.fromEmpty(connect5Bytes);
        }

        private void checkAndProcessFirst5BytesOfConnectResult(ConnectionHandlerContext ctx) {
            byte[] connect5Bytes = socks5ConnectResult.getBytes();
            if (connect5Bytes[0] != 5 || connect5Bytes[1] != 0) {
                // version != 5 or resp != success
                Logger.error(LogType.INVALID_EXTERNAL_DATA,
                    "response version is wrong or resp is not success: " + connect5Bytes[0] + "," + connect5Bytes[1] +
                        ". handling " + domain + ":" + port);
                utilAlertFail(ctx);
                return;
            }
            // [2] is preserved, ignore that
            // check [3] for type
            int leftLen;
            switch (connect5Bytes[3]) {
                case 1: // ipv4
                    leftLen = 4 - 1 + 2;
                    break;
                case 3: // domain
                    leftLen = Utils.positive(connect5Bytes[4]) + 2;
                    break;
                case 4: // ipv6
                    leftLen = 16 - 1 + 2;
                    break;
                default:
                    Logger.error(LogType.INVALID_EXTERNAL_DATA,
                        "RESP_TYPE is invalid: " + connect5Bytes[3]);
                    utilAlertFail(ctx);
                    return;
            }

            // check the input buffer, whether already contain the left data
            if (ctx.connection.getInBuffer().used() == leftLen) {
                ctx.connection.getInBuffer().clear();
                done(ctx);
            } else if (ctx.connection.getInBuffer().used() < leftLen) {
                // read more data
                step = 6;
                byte[] foo = Utils.allocateByteArray(leftLen);
                socks5ConnectResult = ByteArrayChannel.fromEmpty(foo);
            } else {
                // more than leftLen, which is invalid
                Logger.error(LogType.INVALID_EXTERNAL_DATA,
                    "still got data after the connection response" + ctx.connection.getInBuffer().toString());
                utilAlertFail(ctx);
            }
        }

        private void done(ConnectionHandlerContext ctx) {
            if (step == 7) return;
            assert Logger.lowLevelDebug("handshake operation done " + ctx.connection + ", providedCallback = " + providedCallback);
            step = 7;

            socks5ConnectResult = null;
            // remove the connection from loop
            ctx.eventLoop.removeConnection(ctx.connection);

            // add respond to the proxy lib

            providedCallback.accept(new AlreadyConnectedConnector(
                ctx.connection.remote, (ConnectableConnection) ctx.connection, ctx.eventLoop
            ));

            // every thing is done now
        }

        @Override
        public void writable(ConnectionHandlerContext ctx) {
            // do nothing here, the out buffer is large enough
        }

        @Override
        public void exception(ConnectionHandlerContext ctx, IOException err) {
            if (step == 7) return;
            Logger.error(LogType.CONN_ERROR, "connection " + ctx.connection + " got exception", err);
            utilAlertFail(ctx);
        }

        @Override
        public void remoteClosed(ConnectionHandlerContext ctx) {
            if (step == 7) return;
            ctx.connection.close();
            closed(ctx);
        }

        @Override
        public void closed(ConnectionHandlerContext ctx) {
            if (step == 7) return;
            Logger.warn(LogType.CONN_ERROR, "connection " + ctx.connection + " closed, so the proxy cannot establish");
            utilAlertFail(ctx);
        }

        @Override
        public void removed(ConnectionHandlerContext ctx) {
            assert Logger.lowLevelDebug("connection " + ctx.connection + " removed");
        }
    }

    static class CommonProcess {
        static ConnectableConnection makeRawConnection(SelectorEventLoop loop, SvrHandleConnector connector, SharedData sharedData) throws IOException {
            if (loop == null && (sharedData.svr.useKCP() || sharedData.svr.useQuic())) {
                throw new IllegalArgumentException("loop must be specified when using kcp or quic");
            }
            if (sharedData.svr.useKCP()) {
                var fds = sharedData.fds.get(loop);
                if (fds == null) {
                    String msg = "cannot find corresponding FDs for loop " + loop;
                    Logger.shouldNotHappen(msg);
                    throw new IOException(msg);
                }
                return ConnectableConnection.createUDP(connector.remote, new ConnectionOpts(),
                    RingBuffer.allocateDirect(16384), RingBuffer.allocateDirect(16384),
                    loop, fds);
            } else if (sharedData.svr.useQuic()) {
                return connector.connect(
                    WebSocksUtils.newConnectionOpts()
                        .setFDs(sharedData.getQuicheFDs(loop))
                        .setServerName(connector.getHostName()),
                    RingBuffer.allocateDirect(16384), RingBuffer.allocateDirect(16384));
            } else if (sharedData.svr.useUNet()) {
                return connector.connect(
                    WebSocksUtils.newConnectionOpts().setFDs(sharedData.unetFDs),
                    RingBuffer.allocateDirect(16384), RingBuffer.allocateDirect(16384));
            } else {
                return connector.connect(
                    WebSocksUtils.newConnectionOpts(),
                    RingBuffer.allocateDirect(16384), RingBuffer.allocateDirect(16384));
            }
        }

        static ConnectableConnection makeSSLConnection(SelectorEventLoop loop, SvrHandleConnector connector, SharedData sharedData) throws IOException {
            if (loop == null && sharedData.svr.useKCP()) {
                throw new IllegalArgumentException("loop must be specified when using kcp");
            }
            SSLEngine engine;
            String hostname = connector.getHostName();
            if (hostname == null) {
                engine = WebSocksUtils.createEngine();
            } else {
                engine = WebSocksUtils.createEngine(hostname, connector.remote.getPort());
            }
            SSLParameters params = new SSLParameters();
            if (OS.isIOS()) {
                params.setProtocols(new String[]{"TLSv1.2"});
                params.setCipherSuites(new String[]{
                    "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256",
                    "TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256",
                });
            }
            {
                params.setApplicationProtocols(new String[]{"http/1.1"});
                if (hostname != null) {
                    assert Logger.lowLevelDebug("using hostname " + hostname + " as sni");
                    params.setServerNames(Collections.singletonList(new SNIHostName(hostname)));
                }
            }
            engine.setUseClientMode(true);
            engine.setSSLParameters(params);

            SSLUtils.SSLBufferPair pair;
            pair = SSLUtils.genbuf(
                engine,
                RingBuffer.allocate(24576),
                RingBuffer.allocate(24576),
                connector.remote);
            if (sharedData.svr.useKCP()) {
                var fds = sharedData.fds.get(loop);
                if (fds == null) {
                    String msg = "cannot find corresponding FDs for loop " + loop;
                    Logger.shouldNotHappen(msg);
                    throw new IOException(msg);
                }
                return ConnectableConnection.createUDP(connector.remote,
                    new ConnectionOpts(), pair.left, pair.right,
                    loop, fds);
            } else if (sharedData.svr.useUNet()) {
                return connector.connect(WebSocksUtils.newConnectionOpts().setFDs(sharedData.unetFDs), pair.left, pair.right);
            } else {
                return connector.connect(WebSocksUtils.newConnectionOpts(), pair.left, pair.right);
            }
        }

        static void sendUpgrade(ConnectableConnectionHandlerContext ctx, String domainOfProxy, String user, String pass, boolean useClearTextPass) {
            var password = pass;
            if (!useClearTextPass) {
                password = WebSocksUtils.calcPass(pass, Utils.currentMinute());
            }

            // send http upgrade on connection
            byte[] bytes = ("" +
                "GET / HTTP/1.1\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Host: " + domainOfProxy + "\r\n" +
                "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n" + // copied from rfc 6455, we don't care in the protocol
                "Sec-WebSocket-Version: 13\r\n" +
                "Sec-WebSocket-Protocol: socks5\r\n" + // for now, we support socks5 only
                "Authorization: Basic " +
                Base64.getEncoder().encodeToString((user + ":" + password).getBytes()) +
                "\r\n" +
                "\r\n"
            ).getBytes();
            ByteArrayChannel chnl = ByteArrayChannel.fromFull(bytes);
            ctx.connection.getOutBuffer().storeBytesFrom(chnl);
            // the out-buffer is large enough to fit the message, so no need to buffer it from here
        }

        static void parseUpgradeResp(ConnectionHandlerContext ctx, HttpRespParser httpRespParser,
                                     Consumer<String> failCallback, Runnable successCallback) {
            // http
            int res = httpRespParser.feed(ctx.connection.getInBuffer());
            if (res != 0) {
                String errMsg = httpRespParser.getErrorMessage();
                if (errMsg != null) {
                    failCallback.accept(errMsg);
                } // otherwise // want more data
                return;
            }

            Response resp = httpRespParser.getResult();
            assert Logger.lowLevelDebug("got http response: " + resp);
            if (resp.headers == null) {
                resp.headers = Collections.emptyList();
            }

            // status code should be 101
            if (resp.statusCode != 101) {
                // the server refused to upgrade to WebSocket
                failCallback.accept("statusCode " + resp.statusCode + " not 101");
                return;
            }
            // check headers
            if (!WebSocksUtils.checkUpgradeToWebSocketHeaders(resp.headers, true)) {
                failCallback.accept("invalid headers");
                return;
            }

            // done
            successCallback.run();
        }
    }

    private final boolean strictMode;
    private final LinkedHashMap<String, List<DomainChecker>> proxyDomains;
    private final LinkedHashMap<String, List<DomainChecker>> noProxyDomains;
    private final List<DomainChecker> httpsSniErasureDomains;
    private final Map<String, ServerGroup> servers;
    private final String user;
    private final String pass;
    private final Map<String, Map<SelectorEventLoop, ConnectionPool>> pool;

    public WebSocksProxyAgentConnectorProvider(ConfigProcessor config) {
        this.strictMode = config.isStrictMode();
        this.proxyDomains = config.getDomains();
        this.noProxyDomains = config.getNoProxyDomains();
        this.httpsSniErasureDomains = config.getHttpsSniErasureDomains();
        this.servers = config.getServers();
        this.user = config.getUser();
        this.pass = config.getPass();

        pool = new HashMap<>();
        for (String alias : config.getServers().keySet()) {
            final String finalAlias = alias;
            Map<SelectorEventLoop, ConnectionPool> poolMap = new HashMap<>();
            pool.put(alias, poolMap);
            for (NetEventLoop loop : config.workerLoopGroup.list()) {
                poolMap.put(loop.getSelectorEventLoop(), new ConnectionPool(loop,
                    new ConnectionPoolParams().setCapacity(config.getPoolSize()),
                    params -> new WebSocksPoolHandler(finalAlias, params.poolCallback())
                ));
            }
        }
    }

    private String getProxy(String address, int port) {
        for (Map.Entry<String, List<DomainChecker>> entry : noProxyDomains.entrySet()) {
            for (DomainChecker checker : entry.getValue()) {
                // HERE, needProxy means "DO NOT need proxy"
                if (checker.needProxy(address, port)) {
                    return null;
                }
            }
        }
        for (Map.Entry<String, List<DomainChecker>> entry : proxyDomains.entrySet()) {
            for (DomainChecker checker : entry.getValue()) {
                if (checker.needProxy(address, port)) {
                    return entry.getKey();
                }
            }
        }
        return null;
    }

    private boolean needHttpsSniErasure(String address, int port) {
        if (port != 443) { // only 443 (https)
            return false;
        }
        for (DomainChecker checker : httpsSniErasureDomains) {
            if (checker.needProxy(address, port)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void provide(Connection accepted, AddressType type, String address, int port, Consumer<Connector> providedCallback) {
        // event loop
        NetEventLoop loop = accepted.getEventLoop();
        if (loop == null) {
            Logger.shouldNotHappen("the loop should be attached to the connection");
            providedCallback.accept(null);
            return;
        }

        // check whether to do https relay
        if (needHttpsSniErasure(address, port)) {
            Logger.alert("[HTTPS SNI ERASURE] https relay for " + address + ":" + port);
            handleHttpsSniErasure(loop, address, providedCallback);
            return;
        }
        // check whether need to proxy to the WebSocks server
        String serverAlias = getProxy(address, port);
        if (serverAlias == null) {
            Logger.alert("[TCP] directly request " + address + ":" + port);
            // just directly connect to the endpoint
            CoreUtils.directConnect(type, address, port, providedCallback);
            return;
        }

        // proxy the net flow using WebSocks
        Logger.alert("[PROXY] proxy the request to " + address + ":" + port + " via " + serverAlias);

        // try to fetch an existing connection from pool
        pool.get(serverAlias).get(loop.getSelectorEventLoop()).get(loop.getSelectorEventLoop(), conn -> {
            boolean isPooledConn = conn != null;
            boolean isEncrypted = false; // would be reset only when `isPooledConn` is false
            if (conn == null) {
                // retrieve a remote connection
                SvrHandleConnector connector = servers.get(serverAlias).next(null/*we ignore the source because it's wrr*/);
                if (connector == null) {
                    // no connectors for now
                    // the process is definitely cannot proceed
                    // we do not try direct connect here
                    // (because it's specified in config file that this domain requires proxy)
                    // just raise error
                    providedCallback.accept(null);
                    return;
                }
                try {
                    SharedData sharedData = (SharedData) connector.getData(); /*sharedData, see ConfigProcessor*/
                    if (sharedData.svr.useSSL()) {
                        conn = CommonProcess.makeSSLConnection(loop.getSelectorEventLoop(), connector, sharedData);
                    } else {
                        conn = CommonProcess.makeRawConnection(loop.getSelectorEventLoop(), connector, sharedData);
                    }
                    isEncrypted = (sharedData.svr.flags & SVR_ENCRYPTED) != 0;
                } catch (IOException e) {
                    Logger.error(LogType.CONN_ERROR, "connect to " + connector + " failed", e);
                    providedCallback.accept(null);
                    return;
                }
            }

            String hostname = conn.remote.formatToIPPortString();
            try {
                loop.addConnectableConnection(conn, null, new AgentConnectableConnectionHandler(
                    hostname, type, address, port,
                    providedCallback, isPooledConn, isEncrypted));
            } catch (IOException e) {
                Logger.error(LogType.EVENT_LOOP_ADD_FAIL, "add " + conn + " to loop failed", e);
                providedCallback.accept(null);
            }
        });
    }

    private void handleHttpsSniErasure(NetEventLoop loop, String address, Consumer<Connector> cb) {
        WebSocksUtils.agentDNSServer.resolve(address, new Callback<>() {
            @Override
            protected void onSucceeded(IP value) {
                SSLEngine engine = WebSocksUtils.createEngine();
                engine.setUseClientMode(true);
                SSLParameters params = new SSLParameters();
                // we cannot get alpn from the accepted connection
                // because CLIENT_HELLO has not been sent yet (socks5 not done yet)
                // so here we assume it's h2,http/1.1
                params.setApplicationProtocols(new String[]{"h2", "http/1.1"});
                engine.setSSLParameters(params);

                var remtoe = new IPPort(value, 443);
                SSLUtils.SSLBufferPair pair = SSLUtils.genbuf(
                    engine,
                    RingBuffer.allocate(24576),
                    RingBuffer.allocate(24576),
                    remtoe);
                ConnectableConnection conn;
                try {
                    conn = ConnectableConnection.create(remtoe, new ConnectionOpts().setTimeout(60_000),
                        pair.left, pair.right);
                } catch (IOException e) {
                    Logger.error(LogType.CONN_ERROR, "connecting to " + address + "(" + value + "):443 failed");
                    cb.accept(null);
                    return;
                }
                // wait until handshake done
                try {
                    loop.addConnectableConnection(conn, null, new SSLHandshakeDoneConnectableConnectionHandler(
                        engine, new Callback<>() {
                        @Override
                        protected void onSucceeded(Void value) {
                            String selectedAlpn;
                            try {
                                selectedAlpn = engine.getApplicationProtocol();
                            } catch (UnsupportedOperationException e) {
                                String msg = "engine.getApplicationProtocol is not supported";
                                Logger.shouldNotHappen(msg, e);
                                // release the connection
                                conn.close();
                                cb.accept(null);
                                return;
                            }
                            Logger.alert("[SERVER_HELLO] from " + address + ", alpn = " + selectedAlpn);
                            cb.accept(new HttpsSniErasureForRawAcceptedConnector(conn.remote, conn, loop, selectedAlpn));
                        }

                        @Override
                        protected void onFailed(IOException err) {
                            cb.accept(null);
                        }
                    }
                    ));
                } catch (IOException e) {
                    Logger.error(LogType.EVENT_LOOP_ADD_FAIL, "adding conn for https relay into event loop failed", e);
                    cb.accept(null);
                }
            }

            @Override
            protected void onFailed(UnknownHostException err) {
                Logger.error(LogType.CONN_ERROR, "resolve for " + address + " failed in https relay", err);
                cb.accept(null);
            }
        });
    }
}
