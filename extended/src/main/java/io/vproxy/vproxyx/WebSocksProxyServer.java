package io.vproxy.vproxyx;

import io.vproxy.vswitch.stack.fd.VSwitchFDs;
import io.vproxy.base.component.elgroup.EventLoopGroup;
import io.vproxy.base.connection.*;
import io.vproxy.base.processor.Hint;
import io.vproxy.base.protocol.ProtocolHandler;
import io.vproxy.base.protocol.ProtocolServerConfig;
import io.vproxy.base.protocol.ProtocolServerHandler;
import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.base.selector.wrap.VirtualFD;
import io.vproxy.base.selector.wrap.h2streamed.H2StreamedServerFDs;
import io.vproxy.base.selector.wrap.kcp.KCPFDs;
import io.vproxy.base.selector.wrap.quic.QuicheFDs;
import io.vproxy.base.selector.wrap.quic.QuicheListenerServerSocketFD;
import io.vproxy.base.selector.wrap.udp.UDPFDs;
import io.vproxy.base.util.LogType;
import io.vproxy.base.util.Logger;
import io.vproxy.base.util.Utils;
import io.vproxy.base.util.callback.Callback;
import io.vproxy.base.util.coll.Tuple;
import io.vproxy.base.util.functional.BooleanFunction;
import io.vproxy.component.proxy.ConnectorGen;
import io.vproxy.component.proxy.NetEventLoopProvider;
import io.vproxy.component.proxy.Proxy;
import io.vproxy.component.proxy.ProxyNetConfig;
import io.vproxy.base.quic.QuicConfig;
import io.vproxy.vfd.FDs;
import io.vproxy.vfd.IP;
import io.vproxy.vfd.IPPort;
import io.vproxy.vproxyx.websocks.*;
import io.vproxy.vproxyx.websocks.uot.UdpOverTcpSetup;
import io.vproxy.vproxyx.websocks.unet.UNetSetup;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

@SuppressWarnings("unused")
public class WebSocksProxyServer {
    private static final String HELP_STR = """
        argument: listen {} auth {} \\
                  [quic certpem {} keypem {} [quic-listen]] \\
                  [ssl (pkcs12 {} pkcs12pswd {})|(certpem {} keypem {})] [domain {}] \\
                  [redirectport {}] [kcp [uot.port {} [uot.nic {eth0}]]] \\
                  [webroot {}] [target-limit {}] [timeout {secs}] \\
                  [multiplier.psh {1}] [multiplier.ack {1}]
        examples: listen 443 auth alice:pasSw0rD ssl pkcs12 ~/my.p12 pkcs12pswd paSsWorD domain example.com redirectport 80
                  listen 443 auth alice:pasSw0rD ssl \\
                          certpem /etc/letsencrypt/live/example.com/cert.pem,/etc/letsencrypt/live/example.com/chain.pem \\
                          keypem /etc/letsencrypt/live/example.com/privkey.pem \\
                          domain example.com redirectport 80
         [no ssl] listen 80 auth alice:pasSw0rD,bob:pAssW0Rd target-limit 10.1.0.0/16,www.example.com""";

    public static void main0(String[] args) throws Exception {
        launch(args);
    }

    public static RunningServer launch(String[] args) throws Exception {
        Map<String, String> auth = new HashMap<>();
        int port = -1;
        boolean useQuic = false;
        int quicPort = -1;
        boolean ssl = false;
        String pkcs12 = null;
        String pkcs12pswd = null;
        String certpem = null;
        String keypem = null;
        String domain = null;
        int redirectPort = -1;
        boolean useKcp = false;
        int udpOverTcpPort = -1;
        String udpOverTcpNic = "eth0";
        int unetPort = -1;
        String unetNic = "eth0";
        String webroot = null;
        List<DomainChecker> targetLimits = null;
        int timeout = 60 * 1000;
        int pshMultiplier = 1;
        int ackMultiplier = 1;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            String next = i == args.length - 1 ? null : args[i + 1];
            //noinspection IfCanBeSwitch
            if (arg.equals("listen")) {
                if (next == null) {
                    throw new IllegalArgumentException("`listen` should be followed with a port argument");
                }
                try {
                    port = Integer.parseInt(next);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("port is not a number");
                }
                if (port < 1 || port > 65535) {
                    throw new IllegalArgumentException("port is not valid");
                }
                ++i;
            } else if (arg.equals("auth")) {
                if (next == null) {
                    throw new IllegalArgumentException("`auth` should be followed with a sequence of `user:password`");
                }
                String[] pairs = next.split(",");
                for (String pair : pairs) {
                    String[] userpass = pair.split(":");
                    if (userpass.length != 2 || userpass[0].trim().isEmpty() || userpass[1].trim().isEmpty())
                        throw new IllegalArgumentException("invalid user:password pair: " + pair);
                    auth.put(userpass[0].trim(), userpass[1].trim());
                }
                ++i;
            } else if (arg.equals("quic")) {
                useQuic = true;
            } else if (arg.equals("quic-listen")) {
                if (next == null)
                    throw new IllegalArgumentException("`quic-listen` should be followed with a port argument");
                try {
                    quicPort = Integer.parseInt(next);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("quic-port is not a number");
                }
                if (quicPort < 1 || quicPort > 65535) {
                    throw new IllegalArgumentException("quic-port is not valid");
                }
                ++i;
            } else if (arg.equals("ssl")) {
                ssl = true;
            } else if (arg.equals("pkcs12")) {
                if (next == null) {
                    throw new IllegalArgumentException("`pkcs12` should be followed with a pkcs12 file");
                }
                pkcs12 = next;
                ++i;
            } else if (arg.equals("pkcs12pswd")) {
                if (next == null) {
                    throw new IllegalArgumentException("`pkcs12pswd` should be followed with the password of pkcs12 file");
                }
                pkcs12pswd = next;
                ++i;
            } else if (arg.equals("certpem")) {
                if (next == null) {
                    throw new IllegalArgumentException("`certpem` should be followed with the cert file path, separated with `,`");
                }
                certpem = next;
                ++i;
            } else if (arg.equals("keypem")) {
                if (next == null) {
                    throw new IllegalArgumentException("`keypem` should be followed with the key file path");
                }
                keypem = next;
                ++i;
            } else if (arg.equals("domain")) {
                if (next == null) {
                    throw new IllegalArgumentException("`domain` should be followed with the domain name");
                }
                domain = next;
                ++i;
            } else if (arg.equals("redirectport")) {
                if (next == null) {
                    throw new IllegalArgumentException("`redirectport` should be followed with a port argument");
                }
                try {
                    redirectPort = Integer.parseInt(next);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("redirectport is not a number");
                }
                if (redirectPort < 1 || redirectPort > 65535) {
                    throw new IllegalArgumentException("redirectport is not valid");
                }
                ++i;
            } else if (arg.equals("kcp")) {
                useKcp = true;
            } else if (arg.equals("uot.port")) {
                if (next == null) {
                    throw new IllegalArgumentException("`uot.port` should be followed with a port number");
                }
                try {
                    udpOverTcpPort = Integer.parseInt(next);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("uot.port is not a number");
                }
                if (udpOverTcpPort < 1 || udpOverTcpPort > 65535) {
                    throw new IllegalArgumentException("uot.port is not valid");
                }
                ++i;
            } else if (arg.equals("uot.nic")) {
                if (next == null) {
                    throw new IllegalArgumentException("`uot.nic` should be followed with nic to bind");
                }
                udpOverTcpNic = next;
                ++i;
            } else if (arg.equals("unet.port")) {
                if (next == null) {
                    throw new IllegalArgumentException("`unet.port` should be followed with a port number");
                }
                try {
                    unetPort = Integer.parseInt(next);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("unet.port is not a number");
                }
                if (unetPort < 1 || unetPort > 65535) {
                    throw new IllegalArgumentException("unet.port is not valid");
                }
                ++i;
            } else if (arg.equals("unet.nic")) {
                if (next == null) {
                    throw new IllegalArgumentException("`unet.nic` should be followed with nic to bind");
                }
                unetNic = next;
                ++i;
            } else if (arg.equals("webroot")) {
                if (next == null) {
                    throw new IllegalArgumentException("`webroot` should be followed with a directory path");
                }
                if (!Files.isDirectory(Path.of(next))) {
                    throw new IllegalArgumentException("webroot is not a directory");
                }
                webroot = next;
                ++i;
            } else if (arg.equals("target-limit")) {
                if (next == null) {
                    throw new IllegalArgumentException("`target-limit` should be followed with domain checker expressions");
                }
                targetLimits = new ArrayList<>();
                var split = next.split(",");
                for (var s : split) {
                    s = s.trim();
                    if (s.isEmpty())
                        continue;
                    var domainChecker = ConfigLoader.formatDomainChecker(s);
                    targetLimits.add(domainChecker);
                }
                ++i;
            } else if (arg.equals("timeout")) {
                if (next == null) {
                    throw new IllegalArgumentException("`timeout` should be followed with an integer");
                }
                if (!Utils.isInteger(next)) {
                    throw new IllegalArgumentException("`timeout` should be an integer");
                }
                timeout = Integer.parseInt(next) * 1000;
                if (timeout <= 0) {
                    throw new IllegalArgumentException("`timeout` must be a positive integer");
                }
                ++i;
            } else if (arg.equals("multiplier.psh")) {
                if (next == null) {
                    throw new IllegalArgumentException("`multiplier.psh` should be followed with an integer");
                }
                if (!Utils.isInteger(next)) {
                    throw new IllegalArgumentException("`multiplier.psh` should be an integer");
                }
                pshMultiplier = Integer.parseInt(next);
                if (pshMultiplier < 1) {
                    throw new IllegalArgumentException("`multiplier.psh` must be >= 1");
                }
                ++i;
            } else if (arg.equals("multiplier.ack")) {
                if (next == null) {
                    throw new IllegalArgumentException("`multiplier.ack` should be followed with an integer");
                }
                if (!Utils.isInteger(next)) {
                    throw new IllegalArgumentException("`multiplier.ack` should be an integer");
                }
                ackMultiplier = Integer.parseInt(next);
                if (ackMultiplier < 1) {
                    throw new IllegalArgumentException("`multiplier.ack` must be >= 1");
                }
                ++i;
            } else
                throw new IllegalArgumentException("unknown argument: " + arg + ".\n" + HELP_STR);
        }
        if (port == -1)
            throw new IllegalArgumentException("listening port is not specified. `listen $PORT`, " +
                "example: listen 443");
        if (auth.isEmpty())
            throw new IllegalArgumentException("authentication not specified. `auth $USER:$PASS[,$USER2:$PASS2[,...]]`, " +
                "example: auth alice:pasSw0rD,bob:PaSsw0Rd");
        if (useQuic) {
            if (quicPort == -1)
                quicPort = port;
            if (certpem == null) {
                throw new IllegalArgumentException("quic mode is enabled, but certpem not specified. `certpem $file1,$file2,...`");
            }
            if (keypem == null) {
                throw new IllegalArgumentException("quic mode is enabled, but keypem not specified. `keypem $file_path`");
            }
        } else {
            if (quicPort != -1)
                throw new IllegalArgumentException("cannot specify quic-listen when quic is not enabled");
        }
        if (useKcp && useQuic) {
            if (quicPort == port) {
                throw new IllegalArgumentException("kcp and quic are both using port " + port);
            }
        }
        if (ssl) {
            if (pkcs12 != null) {
                if (pkcs12pswd == null)
                    throw new IllegalArgumentException("ssl mode is enabled and pkcs12 is set, but password of pkcs12 file not specified. " +
                        "`pkcs12pswd $password`, example: pkcs12pswd pasSw0rD");
            } else if (certpem != null) {
                if (keypem == null)
                    throw new IllegalArgumentException("ssl mode is enabled and keypem is set, but keypem file not specified. " +
                        "`keypem $file_path`, example: keypem /etc/letsencrypt/live/example.com/privkey.pem");
            } else {
                throw new IllegalArgumentException("ssl mode is enabled, but neither pkcs12 and certpem not specified. " +
                    "`pkcs12 $file_path`, or, `certpem $file1,$file2,...`");
            }
        }
        if (!ssl && !useQuic) {
            if (pkcs12 != null || pkcs12pswd != null || certpem != null || keypem != null)
                throw new IllegalArgumentException("pkcs12 or pem info specified but no `ssl` nor `quic` flag set.");
        }
        if (pkcs12 != null) {
            pkcs12 = Utils.filename(pkcs12);
        }
        if (pkcs12 != null) {
            if (certpem != null || keypem != null) {
                throw new IllegalArgumentException("pkcs12 and pem cannot be used together");
            }
        }
        if (certpem != null) {
            //noinspection ConstantConditions
            if (pkcs12 != null || pkcs12pswd != null) {
                throw new IllegalArgumentException("pkcs12 and pem cannot be used together");
            }
        }
        if (port == redirectPort) {
            throw new IllegalArgumentException("listen port and redirectport are the same.");
        }
        if (!useKcp && udpOverTcpPort != -1) {
            throw new IllegalArgumentException("kcp is not enabled but uot is set");
        }
        if (unetPort != -1 && useQuic) {
            throw new IllegalArgumentException("unet and quic cannot be used together");
        }
        if (unetPort != -1 && udpOverTcpPort != -1) {
            throw new IllegalArgumentException("unet and uot cannot be used together");
        }

        assert Logger.lowLevelDebug("listen: " + port);
        assert Logger.lowLevelDebug("auth: " + auth);
        assert Logger.lowLevelDebug("quic: " + useQuic);
        assert Logger.lowLevelDebug("quic-port: " + quicPort);
        assert Logger.lowLevelDebug("ssl: " + ssl);
        assert Logger.lowLevelDebug("pkcs12: " + pkcs12);
        assert Logger.lowLevelDebug("pkcs12pswd: " + pkcs12pswd);
        assert Logger.lowLevelDebug("certpem: " + certpem);
        assert Logger.lowLevelDebug("keypem: " + keypem);
        assert Logger.lowLevelDebug("domain: " + domain);
        assert Logger.lowLevelDebug("redirectport: " + redirectPort);
        assert Logger.lowLevelDebug("useKcp: " + useKcp);
        assert Logger.lowLevelDebug("uot.port: " + udpOverTcpPort);
        assert Logger.lowLevelDebug("uot.nic: " + udpOverTcpNic);
        assert Logger.lowLevelDebug("unet.port: " + unetPort);
        assert Logger.lowLevelDebug("unet.nic: " + unetNic);
        assert Logger.lowLevelDebug("webroot: " + webroot);
        assert Logger.lowLevelDebug("target-limits: " + targetLimits);
        assert Logger.lowLevelDebug("timeout: " + timeout);
        assert Logger.lowLevelDebug("multiplier.psh: " + pshMultiplier);
        assert Logger.lowLevelDebug("multiplier.ack: " + ackMultiplier);

        // init event loops
        int threads = Math.min(4, Runtime.getRuntime().availableProcessors());
        int workers = threads;
        if (threads > 3) {
            workers -= 1; // one core for acceptor if there are at least 4 processors
        }
        if (udpOverTcpPort != -1) {
            workers = 1;
        }
        if (useQuic && !QuicConfig.isNativeSupported()) {
            throw new IllegalStateException("quiche is not supported: the vpquiche native library is unavailable");
        }

        // initiate the acceptor event loop(s)
        EventLoopGroup acceptor = new EventLoopGroup("acceptor-group");
        EventLoopGroup worker = new EventLoopGroup("worker-group");
        NetEventLoop quicLoop = null;
        FDs quicFDs = null;
        Path tempCertFile = null;
        List<ServerSock> servers = new LinkedList<>();
        List<Proxy> proxies = new LinkedList<>();
        ServerSock redirectServer = null;
        boolean launched = false;
        try {
        acceptor.add("acceptor-loop");
        NetEventLoop acceptorEventLoop = acceptor.next();
        SelectorEventLoop loopForKcp = acceptorEventLoop.getSelectorEventLoop();
        // initiate the worker event loop(s)
        for (int i = 0; i < workers; ++i) {
            worker.add("worker-loop-" + i);
        }
        if (useQuic) {
            tempCertFile = Files.createTempFile("vpwscert", ".pem");
            var file = tempCertFile.toFile();
            file.deleteOnExit();
            for (var f : certpem.split(",")) {
                var s = Files.readString(Path.of(Utils.filename(f.trim())));
                Files.writeString(tempCertFile, s, StandardOpenOption.APPEND);
                Files.writeString(tempCertFile, "\n", StandardOpenOption.APPEND);
            }
            quicLoop = worker.next();
            quicFDs = WebSocksQuicHelper.initServerQuic(quicLoop.getSelectorEventLoop(), file.getAbsolutePath(), Utils.filename(keypem));
        }

        // init the listening server
        var listeningServerL4addr = new IPPort(IP.from(new byte[]{0, 0, 0, 0}), port);
        IPPort listeningServerQuicL4addr = null;
        if (quicPort != -1) {
            listeningServerQuicL4addr = new IPPort("0.0.0.0", quicPort);
        }
        {
            ServerSock.checkBind(listeningServerL4addr);
            ServerSock server = ServerSock.create(listeningServerL4addr);
            servers.add(server);
        }
        if (useKcp) {
            ServerSock.checkBind(Protocol.UDP, listeningServerL4addr);
            KCPFDs kcpFDs = KCPFDs.getDefault();
            H2StreamedServerFDs serverFds = new H2StreamedServerFDs(kcpFDs, loopForKcp, listeningServerL4addr);
            ServerSock server = ServerSock.createUDP(listeningServerL4addr, loopForKcp, serverFds);
            servers.add(server);
        }
        if (useQuic) {
            assert listeningServerQuicL4addr != null;
            assert quicFDs != null;

            servers.add(createQuicServer(quicLoop.getSelectorEventLoop(), listeningServerQuicL4addr, quicFDs));
        }
        if (udpOverTcpPort != -1) {
            var ipv4v6 = UdpOverTcpSetup.chooseIPs(udpOverTcpNic);
            var fds = UdpOverTcpSetup.setup(false, udpOverTcpPort, udpOverTcpNic, acceptor);
            // v4
            var v4ipport = new IPPort(ipv4v6.left, udpOverTcpPort);
            KCPFDs kcpFDs = new KCPFDs(KCPFDs.optionsFast4(), new UDPFDs(fds));
            H2StreamedServerFDs serverFds = new H2StreamedServerFDs(kcpFDs, loopForKcp, v4ipport);
            ServerSock server = ServerSock.createUDP(v4ipport, loopForKcp, serverFds);
            servers.add(server);
            // v6
            if (ipv4v6.right != null) {
                var v6ipport = new IPPort(ipv4v6.right, udpOverTcpPort);
                kcpFDs = new KCPFDs(KCPFDs.optionsFast4(), new UDPFDs(fds));
                serverFds = new H2StreamedServerFDs(kcpFDs, loopForKcp, v6ipport);
                server = ServerSock.createUDP(v6ipport, loopForKcp, serverFds);
                servers.add(server);
            }
        }
        if (unetPort != -1) {
            var ipv4v6 = UNetSetup.chooseIPs(unetNic);
            var fds = UNetSetup.setup(false, unetPort, unetNic, acceptor);
            if (fds instanceof VSwitchFDs vsFDs) {
                vsFDs.setPshMultiplier(pshMultiplier);
                vsFDs.setAckMultiplier(ackMultiplier);
            }
            // v4
            var v4ipport = new IPPort(ipv4v6.left, unetPort);
            ServerSock server = ServerSock.create(v4ipport, fds);
            servers.add(server);
            // v6
            if (ipv4v6.right != null) {
                var v6ipport = new IPPort(ipv4v6.right, unetPort);
                server = ServerSock.create(v6ipport, fds);
                servers.add(server);
            }
        }
        if (redirectPort != -1) {
            var l4addr = new IPPort(IP.from(new byte[]{0, 0, 0, 0}), redirectPort);
            redirectServer = ServerSock.create(l4addr);
        }

        // build ssl engine supplier (or maybe null)
        Supplier<SSLEngine> engineSupplier = null;
        if (ssl) {
            // init the ssl context
            if (certpem == null) {
                WebSocksUtils.initSslContext(pkcs12, pkcs12pswd,
                    "PKCS12", true, false);
            } else {
                String[] certs = certpem.split(",");
                for (String c : certs) {
                    if (c.isBlank()) {
                        throw new IllegalArgumentException("invalid input: cert file path is empty");
                    }
                }
                WebSocksUtils.initServerSslContextWithPem(certs, keypem);
            }

            // ssl params
            SSLParameters params = new SSLParameters();
            {
                params.setApplicationProtocols(new String[]{"http/1.1"});
                if (domain != null) {
                    String reg = "^" + domain.replaceAll("\\.", "\\\\.") + "$";
                    assert Logger.lowLevelDebug("the sni matcher regexp is " + reg);
                    params.setSNIMatchers(Collections.singletonList(SNIHostName.createSNIMatcher(reg)));
                }
            }

            // set some final variables for the lambda to use
            final String finalDomain = domain;
            final int finalPort = port;

            // only use one cert, so directly constructing the engine is ok
            if (domain == null) {
                engineSupplier = () -> {
                    SSLEngine engine = WebSocksUtils.createEngine();
                    engine.setUseClientMode(false);
                    engine.setSSLParameters(params);
                    return engine;
                };
            } else {
                engineSupplier = () -> {
                    SSLEngine engine = WebSocksUtils.createEngine(finalDomain, finalPort);
                    engine.setUseClientMode(false);
                    engine.setSSLParameters(params);
                    return engine;
                };
            }
        }
        // init the proxy server
        RedirectBaseInfo redirectBaseInfo = new RedirectBaseInfo(ssl ? "https" : "http", domain, port);
        final var ftargetLimits = targetLimits;
        final var fwebroot = webroot;
        final var fengineSupplier = engineSupplier;
        BooleanFunction<WebSocksProtocolHandler > webSocksProtocolHandler = isEncrypted -> new WebSocksProtocolHandler(auth, ftargetLimits, isEncrypted, fengineSupplier, fwebroot == null ? null : new WebRootPageProvider(fwebroot, redirectBaseInfo));
        BooleanFunction<ConnectorGen<WebSocksProxyContext>> connGen = isEncrypted -> new WebSocksConnGen(webSocksProtocolHandler.apply(isEncrypted));
        BooleanFunction<ConnectorGen<WebSocksProxyContext>> noSSLConnGen;
        if (ssl) {
            BooleanFunction<WebSocksProtocolHandler> noSSLWebSocksProtocolHandler = isEncrypted -> new WebSocksProtocolHandler(auth, ftargetLimits, isEncrypted, null, fwebroot == null ? null : new WebRootPageProvider(fwebroot, redirectBaseInfo));
            noSSLConnGen = isEncrypted -> new WebSocksConnGen(noSSLWebSocksProtocolHandler.apply(isEncrypted));
        } else {
            noSSLConnGen = connGen;
        }
        for (ServerSock server : servers) {
            NetEventLoopProvider loopProvider;
            NetEventLoop acceptorLoop;

            // FIXME: ugly check
            boolean isQuic = server.channel instanceof QuicheListenerServerSocketFD;
            boolean isKCP = !isQuic && server.channel instanceof VirtualFD;

            if (isQuic) {
                final var quicHandleLoop = quicLoop;
                acceptorLoop = quicHandleLoop;
                loopProvider = v -> quicHandleLoop;
            } else if (isKCP) {
                acceptorLoop = acceptorEventLoop;
                loopProvider = v -> acceptorEventLoop;
            } else {
                acceptorLoop = acceptorEventLoop;
                loopProvider = worker::next;
            }
            Proxy proxy = new Proxy(
                new ProxyNetConfig()
                    .setAcceptLoop(acceptorLoop)
                    .setInBufferSize(24576)
                    .setOutBufferSize(24576)
                    .setHandleLoopProvider(loopProvider)
                    .setServer(server)
                    .setTimeout(timeout)
                    .setConnGen(isQuic ? noSSLConnGen.apply(true) : connGen.apply(ssl)),
                s -> {
                    // do nothing, won't happen
                    // when terminating, user should simply kill this process and won't close server
                });

            // start the proxy server
            proxy.handle();
            proxies.add(proxy);
        }

        if (redirectServer != null) {
            ProtocolServerHandler.apply(acceptor.get("acceptor-loop"), redirectServer,
                new ProtocolServerConfig().setInBufferSize(512).setOutBufferSize(512),
                new RedirectHandler(redirectBaseInfo));
        }

        Logger.alert("server started on " + port);
        if (redirectPort != -1) {
            Logger.alert("redirect server started on " + redirectPort);
        }
        if (useQuic) {
            Logger.alert("quic server started on " + quicPort);
        }
        if (useKcp) {
            Logger.alert("kcp server started on " + port);
        }
        if (udpOverTcpPort != -1) {
            Logger.alert("uot kcp server started on " + udpOverTcpPort);
        }
        if (unetPort != -1) {
            Logger.alert("unet server started on " + unetPort);
        }
        var running = new RunningServer(acceptor, worker, servers, proxies, redirectServer, quicFDs, quicLoop, tempCertFile);
        launched = true;
        return running;
        } finally {
            if (!launched) {
                try {
                    new RunningServer(acceptor, worker, servers, proxies, redirectServer, quicFDs, quicLoop, tempCertFile).close();
                } catch (Throwable cleanupError) {
                    Logger.error(LogType.SYS_ERROR, "failed to clean up WebSocksProxyServer after startup failure", cleanupError);
                }
            }
        }
    }

    public static final class RunningServer implements AutoCloseable {
        private final EventLoopGroup acceptor;
        private final EventLoopGroup worker;
        private final List<ServerSock> servers;
        private final List<Proxy> proxies;
        private final ServerSock redirectServer;
        private final FDs quicFDs;
        private final NetEventLoop quicLoop;
        private final Path tempCertFile;
        private boolean closed;

        private RunningServer(EventLoopGroup acceptor, EventLoopGroup worker, List<ServerSock> servers,
                              List<Proxy> proxies, ServerSock redirectServer, FDs quicFDs, NetEventLoop quicLoop,
                              Path tempCertFile) {
            this.acceptor = acceptor;
            this.worker = worker;
            this.servers = List.copyOf(servers);
            this.proxies = List.copyOf(proxies);
            this.redirectServer = redirectServer;
            this.quicFDs = quicFDs;
            this.quicLoop = quicLoop;
            this.tempCertFile = tempCertFile;
        }

        public int workerCount() {
            return worker.list().size();
        }

        public SelectorEventLoop getQuicLoop() {
            return quicLoop == null ? null : quicLoop.getSelectorEventLoop();
        }

        @Override
        public synchronized void close() throws Exception {
            if (closed) {
                return;
            }
            closed = true;
            for (var proxy : proxies) {
                try {
                    proxy.stop();
                } catch (Throwable t) {
                    Logger.error(LogType.EVENT_LOOP_CLOSE_FAIL, "failed to stop " + proxy.config.getServer(), t);
                }
            }
            if (redirectServer != null) {
                redirectServer.close();
            }
            try {
                if (quicLoop != null) {
                    var loop = quicLoop.getSelectorEventLoop();
                    if (!loop.isClosed()) {
                        var future = new CompletableFuture<Void>();
                        loop.runOnLoop(() -> {
                            try {
                                for (var server : servers) {
                                    if (server.channel instanceof QuicheListenerServerSocketFD) {
                                        server.close();
                                    }
                                }
                                if (quicFDs instanceof QuicheFDs fds) {
                                    fds.close();
                                }
                                future.complete(null);
                            } catch (Throwable t) {
                                future.completeExceptionally(t);
                            }
                        });
                        try {
                            future.get(10, java.util.concurrent.TimeUnit.SECONDS);
                        } catch (java.util.concurrent.ExecutionException e) {
                            if (e.getCause() instanceof Exception cause) {
                                throw cause;
                            }
                            throw e;
                        }
                    }
                }
            } finally {
                for (var server : servers) {
                    if (!(server.channel instanceof QuicheListenerServerSocketFD)) {
                        server.close();
                    }
                }
                if (tempCertFile != null) {
                    try {
                        Files.deleteIfExists(tempCertFile);
                    } catch (IOException ignore) {
                    }
                }
                acceptor.close();
                worker.close();
            }
        }
    }

    private static ServerSock createQuicServer(SelectorEventLoop loop, IPPort address, FDs fds) throws Exception {
        var future = new CompletableFuture<ServerSock>();
        loop.runOnLoop(() -> {
            try {
                future.complete(ServerSock.create(address, fds));
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        try {
            return future.get(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            if (e.getCause() instanceof Exception cause) {
                throw cause;
            }
            throw e;
        }
    }

    private record WebSocksConnGen(WebSocksProtocolHandler webSocksProtocolHandler)
        implements ConnectorGen<WebSocksProxyContext> {
        @Override
        public Type type() {
            return Type.handler;
        }

        @Override
        public ProtocolHandler<Tuple<WebSocksProxyContext, Callback<Connector, IOException>>> handler() {
            return webSocksProtocolHandler;
        }

        @Override
        public Connector genConnector(Connection accepted, Hint hint) {
            return null; // will not be called because type is `handler`
        }
    }
}
