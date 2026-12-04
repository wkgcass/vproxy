package io.vproxy.vproxyx;

import io.vproxy.base.component.elgroup.EventLoopGroup;
import io.vproxy.base.quic.QuicConfig;
import io.vproxy.base.quic.QuicEndpoint;
import io.vproxy.base.selector.wrap.quic.QuicheFDs;
import io.vproxy.base.util.Logger;
import io.vproxy.base.util.Utils;
import io.vproxy.vfd.FDProvider;
import io.vproxy.vfd.IPPort;
import io.vproxy.vproxyx.nexus.*;
import io.vproxy.vproxyx.nexus.entity.PeerAddressInfo;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public class ProxyNexus {
    private static final String HELP_STR = """
        Usage:
                   -h|-help|--help|help                    Show this help message
                   node=<nodeName>                         Name of the current node
                   listen=<adminPort>                      Admin listening port
        [optional] load=<path>                             Load configuration from a local file
        [optional] server=<serverPort>                     Node listening port
        [optional] connect=<host:port[@local_port]>[,<host2:port2[@local_port]>]
                                                           Network addresses of nodes to connect to
                   certificate=<cert-pem-path>             Certificate used by the QUIC
                   privatekey=<key-pem-path>               Private key used by the QUIC
                   cacert=<ca-cert-pem-path>               Ca-certificate used by the QUIC
                   debug=<on|off>                          Enable or disable debug logging
        Api:
            curl -X POST   /apis/v1.0/proxies --data '{"node":"{nodeName}", "target":"{host}:{port}", "listen":"{port}"}'
            curl -X GET    /apis/v1.0/proxies
            curl -X DELETE /apis/v1.0/proxies/{id}
        Configuration:
            {
                "proxies": [ {"node":"{nodeName}", "target":"{host}:{port}", "listen":"{port}"} ]
            }
        """;

    public static void main0(String[] args) throws Exception {
        if (args.length == 0) {
            System.out.println(HELP_STR);
            return;
        }
        String nodeName = null;
        int adminPort = 0;
        int serverPort = 0;
        String loadPath = null;
        var existingConnectTargets = new HashSet<IPPort>();
        var connect = new ArrayList<PeerAddressInfo>();
        var certificatePath = "";
        var privateKeyPath = "";
        var cacertPath = "";
        var debug = false;
        for (var arg : args) {
            if (arg.equals("-h") || arg.equals("--help") || arg.equals("-help") || arg.equals("help")) {
                System.out.println(HELP_STR);
                return;
            }
            if (arg.startsWith("node=")) {
                var value = arg.substring("node=".length()).trim();
                if (value.isEmpty()) {
                    throw new IllegalArgumentException("node name is an empty string");
                }
                nodeName = value;
            } else if (arg.startsWith("listen=")) {
                var value = arg.substring("listen=".length()).trim();
                if (!Utils.isPortInteger(value)) {
                    throw new IllegalArgumentException("listen=" + value + " is not a valid port");
                }
                adminPort = Integer.parseInt(value);
            } else if (arg.startsWith("load=")) {
                var value = arg.substring("load=".length()).trim();
                if (value.isEmpty()) {
                    throw new IllegalArgumentException("load=`...` is an empty string");
                }
                loadPath = value;
            } else if (arg.startsWith("server=")) {
                var value = arg.substring("server=".length()).trim();
                if (!Utils.isPortInteger(value)) {
                    throw new IllegalArgumentException("server=" + value + " is not a valid port");
                }
                serverPort = Integer.parseInt(value);
            } else if (arg.startsWith("connect=")) {
                var value = arg.substring("connect=".length()).trim();
                var connectSplit = value.split(",");
                for (var s : connectSplit) {
                    var localPort = 0;
                    if (s.contains("@")) {
                        var localPortStr = s.substring(s.indexOf("@") + 1);
                        try {
                            localPort = Integer.parseInt(localPortStr);
                        } catch (NumberFormatException e) {
                            throw new IllegalArgumentException("local port inside " + s + " is not a valid number");
                        }
                        if (localPort < 1 || localPort > 65535) {
                            throw new IllegalArgumentException("local port inside " + s + " is out of range");
                        }
                        s = s.substring(0, s.indexOf("@"));
                    }
                    if (!IPPort.validL4AddrStr(s)) {
                        throw new IllegalArgumentException(s + " is not valid ipport in `connect`");
                    }
                    var ipport = new IPPort(s);
                    var info = new PeerAddressInfo(ipport, localPort);
                    if (existingConnectTargets.contains(ipport)) {
                        throw new IllegalArgumentException(s + " is already specified in `connect`");
                    }
                    existingConnectTargets.add(ipport);
                    connect.add(info);
                }
            } else if (arg.startsWith("certificate=")) {
                certificatePath = arg.substring("certificate=".length()).trim();
            } else if (arg.startsWith("privatekey=")) {
                privateKeyPath = arg.substring("privatekey=".length()).trim();
            } else if (arg.startsWith("cacert=")) {
                cacertPath = arg.substring("cacert=".length()).trim();
            } else if (arg.startsWith("debug=")) {
                var value = arg.substring("debug=".length()).trim();
                if (value.equals("on")) {
                    debug = true;
                } else if (value.equals("off")) {
                    debug = false;
                } else {
                    throw new IllegalArgumentException("debug=" + value + " is not valid");
                }
            } else {
                throw new IllegalArgumentException("unknown argument: " + arg);
            }
        }
        if (nodeName == null) {
            throw new IllegalArgumentException("node name is not specified");
        }
        if (NexusUtils.isNotValidNodeName(nodeName)) {
            throw new IllegalArgumentException("node name is not valid: " + nodeName);
        }
        if (adminPort == 0) {
            throw new IllegalArgumentException("`listen=...` is not specified");
        }
        if (loadPath != null) {
            loadPath = Utils.filename(loadPath);
            if (!new File(loadPath).isFile())
                throw new IllegalArgumentException("`load=" + loadPath + "` is not a file");
        }
        if (serverPort == 0 && connect.isEmpty()) {
            throw new IllegalArgumentException("at least one of `server=` or `connect=` should be specified");
        }
        if (certificatePath.isEmpty())
            throw new IllegalArgumentException("`certificate=` is not specified");
        if (privateKeyPath.isEmpty())
            throw new IllegalArgumentException("`privatekey=` is not specified");
        certificatePath = Utils.filename(certificatePath);
        privateKeyPath = Utils.filename(privateKeyPath);
        if (cacertPath.isEmpty())
            throw new IllegalArgumentException("`cacert=` is not specified");
        cacertPath = Utils.filename(cacertPath);

        if (!QuicConfig.isNativeSupported()) {
            throw new IllegalStateException("quiche is not supported: the vpquiche native library is unavailable");
        }

        var elg = new EventLoopGroup("worker-elg");
        elg.add("worker");
        var loop = elg.list().getFirst();

        var defaults = QuicConfig.DEFAULT_TRANSPORT_LIMITS;
        final var certificateFile = certificatePath;
        final var privateKeyFile = privateKeyPath;
        final var caCertificateFile = cacertPath;
        final var node = nodeName;
        final var listenPort = serverPort;
        final var debugEnabled = debug;
        var limits = new QuicConfig.TransportLimits(
            NexusContext.GENERAL_TIMEOUT,
            defaults.maxData(),
            defaults.maxStreamDataBidiLocal(),
            defaults.maxStreamDataBidiRemote(),
            defaults.maxStreamDataUni(),
            32767,
            defaults.maxStreamsUni(),
            defaults.maxReceiveUdpPayloadSize(),
            defaults.maxSendUdpPayloadSize(),
            defaults.maxConnectionWindow(),
            defaults.maxStreamWindow(),
            defaults.activeConnectionIdLimit()
        );
        QuicheFDs.ConfigFactory configFactory = () -> {
            var config = new QuicConfig(limits);
            try {
                return config
                    .setApplicationProtocols(java.util.List.of(NexusContext.ALPN))
                    .setVerifyPeer(true)
                    .loadCertificateChain(certificateFile)
                    .loadPrivateKey(privateKeyFile)
                    .loadVerifyLocations(caCertificateFile);
            } catch (Throwable t) {
                config.close();
                throw t;
            }
        };

        var nexus = new Nexus();
        var self = new NexusNode(nodeName, null);
        nexus.setSelfNode(self);
        var resources = new ResHolder();
        var startup = new CompletableFuture<NexusContext>();
        loop.getSelectorEventLoop().runOnLoop(() -> {
            try {
                QuicEndpoint serverEndpoint = null;
                if (listenPort > 0) {
                    var config = configFactory.create();
                    try {
                        serverEndpoint = QuicEndpoint.bind(loop.getSelectorEventLoop(), FDProvider.get().getProvided(),
                            new IPPort("0.0.0.0", listenPort), config, true);
                    } catch (Throwable t) {
                        config.close();
                        throw t;
                    }
                }
                var nctx = new NexusContext(node, nexus, resources, loop, configFactory, serverEndpoint, debugEnabled);
                if (serverEndpoint != null) {
                    serverEndpoint.setConnectionListener(new NexusQuicListenerCallback(nctx));
                }
                startup.complete(nctx);
            } catch (Throwable t) {
                startup.completeExceptionally(t);
            }
        });
        NexusContext nctx;
        try {
            nctx = startup.get(10, TimeUnit.SECONDS);
        } catch (Throwable t) {
            elg.close();
            throw t;
        }

        for (var target : connect) {
            var peer = NexusPeer.create(nctx, target);
            peer.start();
        }
        if (nctx.serverEndpoint != null) {
            Logger.alert("quic server listens on port " + serverPort);
        }

        var adminServer = new AdminServer(nctx, adminPort);
        adminServer.start();
        Logger.alert("admin server listens on port " + adminPort);
        if (loadPath == null) {
            Logger.alert("no configuration will be loaded");
        } else {
            adminServer.loadConfigOrExit(loadPath);
        }
        Logger.alert("proxy nexus launched");
    }
}
