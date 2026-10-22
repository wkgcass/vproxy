package io.vproxy.vproxyx.websocks;

import io.vproxy.base.util.ByteArray;
import io.vproxy.base.util.Logger;
import io.vproxy.base.util.Network;
import io.vproxy.base.util.Utils;
import io.vproxy.base.util.promise.Promise;
import vjson.CharStream;
import vjson.JSON;
import vjson.cs.LineColCharStream;
import vjson.deserializer.DeserializeParserListener;
import vjson.parser.ParserMode;
import vjson.parser.ParserOptions;
import vjson.parser.ParserUtils;
import vjson.util.ObjectBuilder;
import io.vproxy.lib.http1.CoroutineHttp1ClientConnection;
import io.vproxy.vfd.IP;
import io.vproxy.vfd.IPPort;
import io.vproxy.vfd.MacAddress;
import io.vproxy.vproxyx.websocks.ssl.AutoSignDirectory;
import io.vproxy.vproxyx.websocks.ssl.BuiltinAutoSignCA;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class ConfigLoader {
    private int socks5ListenPort = 0;
    private int httpConnectListenPort = 0;
    private int ssListenPort = 0;
    private String ssPassword = "";
    private int dnsListenPort = 0;
    private boolean gateway = false;
    private int pacServerPort;
    private boolean udpOverTcpEnabled;
    private String udpOverTcpNic;
    private boolean quicEnabled;
    private String quicCacertsPath;
    private boolean unetEnabled;
    private String unetNic;
    private int agentTimeout = 60 * 1000;
    private final Map<String, ServerList> servers = new HashMap<>();
    private final Map<String, List<DomainChecker>> domains = new HashMap<>();
    private final Map<String, List<DomainChecker>> proxyResolves = new HashMap<>();
    private final Map<String, List<DomainChecker>> noProxyDomains = new HashMap<>();
    private final List<DomainChecker> httpsSniErasureDomains = new ArrayList<>();
    private String autoSignCert;
    private String autoSignKey;
    private File autoSignWorkingDirectory;
    private String autoSignCertificateChain;
    private final List<List<String>> httpsSniErasureCertKeyFiles = new ArrayList<>();
    private boolean directRelay = false;
    private Network directRelayIpRange = null;
    private Network directRelayIp6Range = null;
    private IPPort directRelayListen = null;
    private IPPort directRelayListen6 = null;
    private int directRelayIpBondTimeout = 10 * 60_000;
    private boolean directRelayTunEnabled = false;
    private String directRelayTunDev = "tun";
    private String directRelayTunMac = "00:00:00:05:05:05";
    private String directRelayTunPostScript = null;
    private IP directRelayTunDnsIP = null;
    private IP directRelayTunDnsIP6 = null;
    private IP directRelayTunHostIP = null;
    private IP directRelayTunHostIP6 = null;
    private String user;
    private String pass;
    private String cacertsPath;
    private String cacertsPswd;
    private boolean verifyCert = true;
    private boolean strictMode = false;
    private int poolSize = 10;
    private boolean noHealthCheck = false;
    private int unetPshMultiplier = 1;
    private int unetAckMultiplier = 1;

    public ConfigLoader() {
    }

    public int getSocks5ListenPort() {
        return socks5ListenPort;
    }

    public int getHttpConnectListenPort() {
        return httpConnectListenPort;
    }

    public int getSsListenPort() {
        return ssListenPort;
    }

    public String getSsPassword() {
        return ssPassword;
    }

    public int getDnsListenPort() {
        return dnsListenPort;
    }

    public boolean isGateway() {
        return gateway;
    }

    public int getPacServerPort() {
        return pacServerPort;
    }

    public boolean isUdpOverTcpEnabled() {
        return udpOverTcpEnabled;
    }

    public String getUdpOverTcpNic() {
        return udpOverTcpNic;
    }

    public boolean isQuicEnabled() {
        return quicEnabled;
    }

    public String getQuicCacertsPath() {
        return quicCacertsPath;
    }

    public boolean isUnetEnabled() {
        return unetEnabled;
    }

    public String getUnetNic() {
        return unetNic;
    }

    public Map<String, ServerList> getServers() {
        return servers;
    }

    private static LinkedHashMap<String, List<DomainChecker>> utilGetAlias2DomainCheckerListMap(
        Map<String, List<DomainChecker>> map
    ) {
        LinkedHashMap<String, List<DomainChecker>> ret = new LinkedHashMap<>();
        for (String key : map.keySet()) {
            if (!key.equals("DEFAULT")) {
                ret.put(key, map.get(key));
            }
        }
        // put DEFAULT to the last
        if (map.containsKey("DEFAULT")) {
            ret.put("DEFAULT", map.get("DEFAULT"));
        }
        return ret;
    }

    public LinkedHashMap<String, List<DomainChecker>> getDomains() {
        return utilGetAlias2DomainCheckerListMap(domains);
    }

    public LinkedHashMap<String, List<DomainChecker>> getProxyResolves() {
        return utilGetAlias2DomainCheckerListMap(proxyResolves);
    }

    public LinkedHashMap<String, List<DomainChecker>> getNoProxyDomains() {
        return utilGetAlias2DomainCheckerListMap(noProxyDomains);
    }

    public boolean isDirectRelay() {
        return directRelay;
    }

    public IPPort getDirectRelayListen() {
        return directRelayListen;
    }

    public Network getDirectRelayIpRange() {
        return directRelayIpRange;
    }

    public Network getDirectRelayIp6Range() {
        return directRelayIp6Range;
    }

    public IPPort getDirectRelayListen6() {
        return directRelayListen6;
    }

    public int getDirectRelayIpBondTimeout() {
        return directRelayIpBondTimeout;
    }

    public boolean isDirectRelayTunEnabled() {
        return directRelayTunEnabled;
    }

    public String getDirectRelayTunDev() {
        return directRelayTunDev;
    }

    public String getDirectRelayTunMac() {
        return directRelayTunMac;
    }

    public String getDirectRelayTunPostScript() {
        return directRelayTunPostScript;
    }

    public IP getDirectRelayTunDnsIP() {
        return directRelayTunDnsIP;
    }

    public IP getDirectRelayTunDnsIP6() {
        return directRelayTunDnsIP6;
    }

    public IP getDirectRelayTunHostIP() {
        return directRelayTunHostIP;
    }

    public IP getDirectRelayTunHostIP6() {
        return directRelayTunHostIP6;
    }

    public List<DomainChecker> getHttpsSniErasureDomains() {
        return httpsSniErasureDomains;
    }

    public String getAutoSignCert() {
        return autoSignCert;
    }

    public String getAutoSignKey() {
        return autoSignKey;
    }

    public File getAutoSignWorkingDirectory() {
        return autoSignWorkingDirectory;
    }

    public String getAutoSignCertificateChain() {
        return autoSignCertificateChain;
    }

    public List<List<String>> getHttpsSniErasureCertKeyFiles() {
        return httpsSniErasureCertKeyFiles;
    }

    public String getUser() {
        return user;
    }

    public String getPass() {
        return pass;
    }

    public String getCacertsPath() {
        return cacertsPath;
    }

    public String getCacertsPswd() {
        return cacertsPswd;
    }

    public boolean isVerifyCert() {
        return verifyCert;
    }

    public boolean isStrictMode() {
        return strictMode;
    }

    public int getPoolSize() {
        return poolSize;
    }

    public boolean isNoHealthCheck() {
        return noHealthCheck;
    }

    public int getAgentTimeout() {
        return agentTimeout;
    }

    public int getUnetPshMultiplier() {
        return unetPshMultiplier;
    }

    public int getUnetAckMultiplier() {
        return unetAckMultiplier;
    }

    private ServerList getGroup(String alias) {
        if (alias == null) {
            alias = "DEFAULT";
        }
        if (servers.containsKey(alias))
            return servers.get(alias);
        ServerList serverList = new ServerList();
        servers.put(alias, serverList);
        return serverList;
    }

    private static List<DomainChecker> utilGetDomainCheckerList(
        String alias,
        Map<String, List<DomainChecker>> domains
    ) {
        if (alias == null) {
            alias = "DEFAULT";
        }
        if (domains.containsKey(alias))
            return domains.get(alias);
        List<DomainChecker> checkers = new LinkedList<>();
        domains.put(alias, checkers);
        return checkers;
    }

    private List<DomainChecker> getDomainList(String alias) {
        return utilGetDomainCheckerList(alias, domains);
    }

    private List<DomainChecker> getProxyResolveList(String alias) {
        return utilGetDomainCheckerList(alias, proxyResolves);
    }

    private List<DomainChecker> getNoProxyDomainList(String alias) {
        return utilGetDomainCheckerList(alias, noProxyDomains);
    }

    @SuppressWarnings("ConstantConditions")
    public void load(String fileName) throws Exception {
        String content = Files.readString(Path.of(fileName));
        var listener = new DeserializeParserListener<>(VPWSAgentConfig.Companion.getRule());
        ParserUtils.buildFrom(
            new LineColCharStream(CharStream.from(content), fileName), ParserOptions.allFeatures().setListener(listener)
                .setMode(ParserMode.JAVA_OBJECT)
                .setNullArraysAndObjects(true)
        );
        var config = listener.get();
        { // indent for git diff
            agentTimeout = config.getAgent().getTimeout() * 1000;
            { // indent for git diff
                { // indent for git diff
                    socks5ListenPort = config.getAgent().getSocks5Listen();
                    if (socks5ListenPort != 0 && (socks5ListenPort < 1 || socks5ListenPort > 65535)) {
                        throw new Exception("invalid agent.listen, port number out of range");
                    }
                    httpConnectListenPort = config.getAgent().getHttpConnectListen();
                    if (httpConnectListenPort != 0 && (httpConnectListenPort < 1 || httpConnectListenPort > 65535)) {
                        throw new Exception("invalid agent.httpconnect.listen, port number out of range");
                    }
                    ssListenPort = config.getAgent().getSsListen();
                    if (ssListenPort != 0 && (ssListenPort < 1 || ssListenPort > 65535)) {
                        throw new Exception("invalid agent.ss.listen, port number out of range");
                    }
                    ssPassword = config.getAgent().getSsPassword();
                    dnsListenPort = config.getAgent().getDnsListen();
                    if (dnsListenPort != 0 && (dnsListenPort < 1 || dnsListenPort > 65535)) {
                        throw new Exception("invalid agent.dns.listen, port number out of range");
                    }
                }
                gateway = config.getAgent().getGateway();
                if (config.getAgent().getDirectRelay() != null) {
                    directRelay = config.getAgent().getDirectRelay().getEnabled();
                    var val = config.getAgent().getDirectRelay().getIpRange();
                    if (!val.isBlank()) {
                        if (!Network.validNetworkStr(val)) {
                            throw new Exception("invalid network in agent.direct-relay.ip-range: " + val);
                        }
                        directRelayIpRange = Network.from(val);
                    }
                }
                if (config.getAgent().getDirectRelay() != null) {
                    var val = config.getAgent().getDirectRelay().getIp6Range();
                    if (!val.isBlank()) {
                        if (!Network.validNetworkStr(val)) {
                            throw new Exception("invalid network in agent.direct-relay.ip6-range: " + val);
                        }
                        directRelayIp6Range = Network.from(val);
                        if (directRelayIp6Range.getMask() < 96) {
                            throw new Exception("agent.direct-relay.ip6-range mask must be >= 96: " + val);
                        }
                    }
                }
                if (config.getAgent().getDirectRelay() != null) {
                    var val = config.getAgent().getDirectRelay().getListen();
                    if (!val.isBlank()) {
                        if (!IPPort.validL4AddrStr(val)) {
                            throw new Exception("invalid binding address in agent.direct-relay.listen: " + val);
                        }
                        String host = val.substring(0, val.lastIndexOf(":"));
                        int port = Integer.parseInt(val.substring(val.lastIndexOf(":") + 1));
                        directRelayListen = new IPPort(IP.from(host), port);
                    }
                }
                if (config.getAgent().getDirectRelay() != null) {
                    var val = config.getAgent().getDirectRelay().getListen6();
                    if (!val.isBlank()) {
                        if (!IPPort.validL4AddrStr(val)) {
                            throw new Exception("invalid binding address in agent.direct-relay.listen6: " + val);
                        }
                        directRelayListen6 = new IPPort(val);
                    }
                }
                if (config.getAgent().getDirectRelay() != null) {
                    directRelayIpBondTimeout = config.getAgent().getDirectRelay().getIpBondTimeout() * 60 * 1000;
                }
                if (config.getAgent().getDirectRelay() != null && config.getAgent().getDirectRelay().getTun() != null) {
                    var tun = config.getAgent().getDirectRelay().getTun();
                    directRelayTunEnabled = tun.getEnabled();
                    if (!tun.getDev().isBlank()) {
                        directRelayTunDev = tun.getDev();
                    }
                    if (!tun.getMac().isBlank()) {
                        // validate the mac string
                        try {
                            if (!new MacAddress(tun.getMac()).isUnicast()) {
                                throw new IllegalArgumentException("tun mac must be unicast");
                            }
                        } catch (Exception e) {
                            throw new Exception("invalid mac address in agent.direct-relay.tun.mac: " + tun.getMac());
                        }
                        directRelayTunMac = tun.getMac();
                    }
                    if (!tun.getPostScript().isBlank()) {
                        directRelayTunPostScript = Utils.filename(tun.getPostScript());
                    }
                    if (!tun.getDnsIP().isBlank()) {
                        var val = tun.getDnsIP();
                        byte[] bytes;
                        try {
                            bytes = IP.parseIpString(val);
                        } catch (Exception e) {
                            throw new Exception("invalid ip in agent.direct-relay.tun.dns-ip: " + val);
                        }
                        if (bytes == null || bytes.length != 4) {
                            throw new Exception("agent.direct-relay.tun.dns-ip expects an ipv4 address, but got: " + val);
                        }
                        directRelayTunDnsIP = IP.from(bytes);
                    }
                    if (!tun.getDnsIP6().isBlank()) {
                        var val = tun.getDnsIP6();
                        byte[] bytes;
                        try {
                            bytes = IP.parseIpString(val);
                        } catch (Exception e) {
                            throw new Exception("invalid ip in agent.direct-relay.tun.dns-ip6: " + val);
                        }
                        if (bytes == null || bytes.length != 16) {
                            throw new Exception("agent.direct-relay.tun.dns-ip6 expects an ipv6 address, but got: " + val);
                        }
                        directRelayTunDnsIP6 = IP.from(bytes);
                    }
                    if (!tun.getHostIP().isBlank()) {
                        var val = tun.getHostIP();
                        byte[] bytes;
                        try {
                            bytes = IP.parseIpString(val);
                        } catch (Exception e) {
                            throw new Exception("invalid ip in agent.direct-relay.tun.host-ip: " + val);
                        }
                        if (bytes == null || bytes.length != 4) {
                            throw new Exception("agent.direct-relay.tun.host-ip expects an ipv4 address, but got: " + val);
                        }
                        directRelayTunHostIP = IP.from(bytes);
                    }
                    if (!tun.getHostIP6().isBlank()) {
                        var val = tun.getHostIP6();
                        byte[] bytes;
                        try {
                            bytes = IP.parseIpString(val);
                        } catch (Exception e) {
                            throw new Exception("invalid ip in agent.direct-relay.tun.host-ip6: " + val);
                        }
                        if (bytes == null || bytes.length != 16) {
                            throw new Exception("agent.direct-relay.tun.host-ip6 expects an ipv6 address, but got: " + val);
                        }
                        directRelayTunHostIP6 = IP.from(bytes);
                    }
                }
                {
                    var auth = config.getProxy().getAuth();
                    String[] userpass = auth.split(":");
                    if (userpass.length != 2)
                        throw new Exception("invalid proxy.server.auth: " + auth);
                    user = userpass[0].trim();
                    if (user.isEmpty())
                        throw new Exception("invalid proxy.server.auth: user is empty");
                    pass = userpass[1].trim();
                    if (pass.isEmpty())
                        throw new Exception("invalid proxy.server.auth: pass is empty");
                }
                noHealthCheck = !config.getProxy().getHc();
                if (!config.getAgent().getCacertsPath().isBlank()) {
                    cacertsPath = config.getAgent().getCacertsPath();
                }
                if (!config.getAgent().getCacertsPswd().isBlank()) {
                    cacertsPswd = config.getAgent().getCacertsPswd();
                }
                verifyCert = config.getAgent().getCertVerify();
                strictMode = config.getAgent().getStrict();
                poolSize = config.getAgent().getPool();
                pacServerPort = config.getAgent().getGatewayPacListen();
                udpOverTcpEnabled = config.getAgent().getUot().getEnabled();
                if (udpOverTcpEnabled) {
                    udpOverTcpNic = config.getAgent().getUot().getNic();
                }
                quicEnabled = config.getAgent().getQuic().getEnabled();
                if (quicEnabled) {
                    quicCacertsPath = config.getAgent().getQuic().getCacerts();
                }
                unetEnabled = config.getAgent().getUnet().getEnabled();
                if (unetEnabled) {
                    unetNic = config.getAgent().getUnet().getNic();
                }
                unetPshMultiplier = config.getAgent().getUnet().getPshMultiplier();
                if (unetPshMultiplier < 1) {
                    throw new Exception("invalid agent.multiplier.psh: " + unetPshMultiplier + ", must be >= 1");
                }
                unetAckMultiplier = config.getAgent().getUnet().getAckMultiplier();
                if (unetAckMultiplier < 1) {
                    throw new Exception("invalid agent.multiplier.ack: " + unetAckMultiplier + ", must be >= 1");
                }
            } // indent for git diff
        } // indent for git diff
        for (var group : config.getProxy().getGroups()) {
            String currentAlias = group.getName();
            for (var line : group.getServers()) {
                if (!line.startsWith("websocks://") && !line.startsWith("websockss://")
                    && !line.startsWith("websocks:kcp://") && !line.startsWith("websockss:kcp://")
                    && !line.startsWith("websocks:uot:kcp://") && !line.startsWith("websockss:uot:kcp://")
                    && !line.startsWith("websocks:quic://") && !line.startsWith("websocks:unet://")
                    && !line.startsWith("websockss:unet://")) {
                    throw new Exception("unknown protocol: " + line);
                }

                boolean useSSL = line.startsWith("websockss");
                boolean useKCP = line.contains(":kcp://");
                boolean useUOT = line.contains(":uot:");
                boolean useQuic = line.contains(":quic://");
                boolean useUNet = line.contains(":unet://");
                // format line
                if (useSSL) {
                    if (useKCP) {
                        if (useUOT) {
                            line = line.substring("websockss:uot:kcp://".length());
                        } else {
                            line = line.substring("websockss:kcp://".length());
                        }
                    } else if (useUNet) {
                        line = line.substring("websockss:unet://".length());
                    } else {
                        line = line.substring("websockss://".length());
                    }
                } else {
                    if (useKCP) {
                        if (useUOT) {
                            line = line.substring("websocks:uot:kcp://".length());
                        } else {
                            line = line.substring("websocks:kcp://".length());
                        }
                    } else if (useQuic) {
                        line = line.substring("websocks:quic://".length());
                    } else if (useUNet) {
                        line = line.substring("websocks:unet://".length());
                    } else {
                        line = line.substring("websocks://".length());
                    }
                }

                int colonIdx = line.lastIndexOf(':');
                if (colonIdx == -1)
                    throw new Exception("invalid address:port for proxy.server.list: " + line);
                String hostPart = line.substring(0, colonIdx);
                String portPart = line.substring(colonIdx + 1);
                if (hostPart.isEmpty())
                    throw new Exception("invalid host: " + line);
                int port;
                try {
                    port = Integer.parseInt(portPart);
                } catch (NumberFormatException e) {
                    throw new Exception("invalid port: " + line);
                }
                if (port < 1 || port > 65535) {
                    throw new Exception("invalid port: " + line);
                }

                getGroup(currentAlias).add(useSSL, useKCP, useUOT, useQuic, useUNet, hostPart, port);
            }
            for (var line : group.getDomains()) {
                getDomainList(currentAlias).add(formatDomainChecker(line));
            }
            for (var line : group.getResolve()) {
                getProxyResolveList(currentAlias).add(formatDomainChecker(line));
            }
            for (var line : group.getNoProxy()) {
                getNoProxyDomainList(currentAlias).add(formatDomainChecker(line));
            }
        }
        if (config.getAgent().getTlsSniErasure() != null) {
            for (var line : config.getAgent().getTlsSniErasure().getDomains()) {
                httpsSniErasureDomains.add(formatDomainChecker(line));
            }
            for (var ls : config.getAgent().getTlsSniErasure().getCertKeyList()) {
                if (ls.isEmpty())
                    continue;
                httpsSniErasureCertKeyFiles.add(ls);
            }
        }
        if (config.getAgent().getTlsSniErasure() != null) {
            var args = config.getAgent().getTlsSniErasure().getCertKeyAutoSign();
            if (args != null) configureAutoSign(args);
        }
    }

    private void configureAutoSign(List<String> args) throws Exception {
        if (!args.isEmpty() && args.size() != 2 && args.size() != 3) {
            throw new Exception("agent.tls-sni-erasure.cert-key.auto-sign should take zero, two, or three arguments");
        }
        if (!args.isEmpty()) {
            autoSignCert = Utils.filename(args.get(0));
            autoSignKey = Utils.filename(args.get(1));
            if (!new File(autoSignCert).isFile())
                throw new Exception("agent.tls-sni-erasure.cert-key.auto-sign cert is not a file");
            if (!new File(autoSignKey).isFile())
                throw new Exception("agent.tls-sni-erasure.cert-key.auto-sign key is not a file");
        }
        if (args.size() == 3) {
            autoSignWorkingDirectory = new File(Utils.filename(args.get(2)));
            if (!autoSignWorkingDirectory.isDirectory()) {
                throw new Exception("agent.tls-sni-erasure.cert-key.auto-sign tempDir is not a directory");
            }
            return;
        }
        Path directory = Files.createTempDirectory("vpws-agent-auto-sign");
        boolean initialized = false;
        try {
            if (args.isEmpty()) {
                File[] caFiles = BuiltinAutoSignCA.install(directory.toFile());
                autoSignCert = caFiles[0].getAbsolutePath();
                autoSignKey = caFiles[1].getAbsolutePath();
                autoSignCertificateChain = caFiles[2].getAbsolutePath();
            }
            Runtime.getRuntime().addShutdownHook(new Thread(() -> AutoSignDirectory.clean(directory),
                "auto-sign-directory-cleanup"));
            autoSignWorkingDirectory = directory.toFile();
            initialized = true;
        } finally {
            if (!initialized) AutoSignDirectory.clean(directory);
        }
    }

    public List<String> validate() {
        List<String> failReasons = new LinkedList<>();

        // check for variables must present
        if (user == null || pass == null)
            failReasons.add("proxy.server.auth not present");
        // check for https relay
        if (autoSignCert == null && httpsSniErasureCertKeyFiles.isEmpty()) {
            if (directRelayIpRange == null) {
                if (!httpsSniErasureDomains.isEmpty()) {
                    failReasons.add("agent.tls-sni-erasure.cert-key.list is empty and auto-sign is disabled, but agent.tls-sni-erasure.domains is not empty");
                }
                if (directRelay) {
                    failReasons.add("agent.tls-sni-erasure.cert-key.list is empty and auto-sign is disabled, but agent.direct-relay is enabled");
                }
            }
        }
        // check for direct relay switch
        if (!directRelay) {
            if (directRelayIpRange != null) {
                failReasons.add("agent.direct-relay is disabled, but agent.direct-relay.ip-range is set");
            }
            if (directRelayListen != null) {
                failReasons.add("agent.direct-relay is disabled, but agent.direct-relay.listen is set");
            }
            if (directRelayIp6Range != null) {
                failReasons.add("agent.direct-relay is disabled, but agent.direct-relay.ip6-range is set");
            }
            if (directRelayListen6 != null) {
                failReasons.add("agent.direct-relay is disabled, but agent.direct-relay.listen6 is set");
            }
        }
        // check for direct-relay.ip-range/listen
        if (!directRelayTunEnabled && directRelayIpRange != null && directRelayListen == null) {
            failReasons.add("agent.direct-relay.ip-range is set, but agent.direct-relay.listen is not set");
        }
        if (directRelayIpRange == null && directRelayListen != null) {
            failReasons.add("agent.direct-relay.ip-range is not set, but agent.direct-relay.listen is set");
        }
        // check for direct-relay.ip6-range/listen6
        if (!directRelayTunEnabled && directRelayIp6Range != null && directRelayListen6 == null) {
            failReasons.add("agent.direct-relay.ip6-range is set, but agent.direct-relay.listen6 is not set");
        }
        if (directRelayIp6Range == null && directRelayListen6 != null) {
            failReasons.add("agent.direct-relay.ip6-range is not set, but agent.direct-relay.listen6 is set");
        }
        // check for direct-relay.tun
        if (directRelayTunEnabled) {
            for (var range : new Network[]{directRelayIpRange, directRelayIp6Range}) {
                if (range != null && range.getMask() > (range.getIp().getAddress().length == 4 ? 29 : 125)) {
                    failReasons.add("agent.direct-relay.tun requires at least 8 addresses in each ip range");
                }
            }
            if (directRelayIpRange != null) {
                var hostIp = directRelayTunHostIP != null ? directRelayTunHostIP
                    : io.vproxy.vproxyx.websocks.relay.DirectRelayTunSetup.hostIP(directRelayIpRange);
                if (directRelayTunDnsIP != null && directRelayTunDnsIP.equals(hostIp)) {
                    failReasons.add("agent.direct-relay.tun.dns-ip conflicts with the reserved tun host address");
                }
                if (directRelayTunHostIP != null && !directRelayIpRange.contains(directRelayTunHostIP)) {
                    failReasons.add("agent.direct-relay.tun.host-ip " + directRelayTunHostIP.formatToIPString() + " is not inside agent.direct-relay.ip-range " + directRelayIpRange);
                }
            }
            if (!directRelay) {
                failReasons.add("agent.direct-relay.tun is enabled, but agent.direct-relay is not enabled");
            }
            if (directRelayIpRange == null) {
                failReasons.add("agent.direct-relay.tun is enabled, but agent.direct-relay.ip-range is not set");
            }
            if (directRelayListen != null) {
                failReasons.add("agent.direct-relay.tun is enabled, but agent.direct-relay.listen is set, which is only used for tproxy mode");
            }
            if (directRelayListen6 != null) {
                failReasons.add("agent.direct-relay.tun is enabled, but agent.direct-relay.listen6 is set, which is only used for tproxy mode");
            }
            if (directRelayTunDnsIP == null) {
                failReasons.add("agent.direct-relay.tun is enabled, but agent.direct-relay.tun.dns-ip is not set");
            } else if (directRelayIpRange != null && !directRelayIpRange.contains(directRelayTunDnsIP)) {
                failReasons.add("agent.direct-relay.tun.dns-ip " + directRelayTunDnsIP.formatToIPString() + " is not inside agent.direct-relay.ip-range " + directRelayIpRange);
            }
            if (directRelayIp6Range == null) {
                if (directRelayTunDnsIP6 != null) {
                    failReasons.add("agent.direct-relay.tun.dns-ip6 is set, but agent.direct-relay.ip6-range is not set");
                }
                if (directRelayTunHostIP6 != null) {
                    failReasons.add("agent.direct-relay.tun.host-ip6 is set, but agent.direct-relay.ip6-range is not set");
                }
            } else {
                var hostIp6 = directRelayTunHostIP6 != null ? directRelayTunHostIP6
                    : io.vproxy.vproxyx.websocks.relay.DirectRelayTunSetup.hostIP(directRelayIp6Range);
                if (directRelayTunDnsIP6 == null) {
                    failReasons.add("agent.direct-relay.tun is enabled with ip6-range, but agent.direct-relay.tun.dns-ip6 is not set");
                } else if (directRelayTunDnsIP6.equals(hostIp6)) {
                    failReasons.add("agent.direct-relay.tun.dns-ip6 conflicts with the reserved tun host address");
                } else if (!directRelayIp6Range.contains(directRelayTunDnsIP6)) {
                    failReasons.add("agent.direct-relay.tun.dns-ip6 " + directRelayTunDnsIP6.formatToIPString() + " is not inside agent.direct-relay.ip6-range " + directRelayIp6Range);
                }
                if (directRelayTunHostIP6 != null && !directRelayIp6Range.contains(directRelayTunHostIP6)) {
                    failReasons.add("agent.direct-relay.tun.host-ip6 " + directRelayTunHostIP6.formatToIPString() + " is not inside agent.direct-relay.ip6-range " + directRelayIp6Range);
                }
            }
            if (udpOverTcpEnabled) {
                failReasons.add("agent.direct-relay.tun and agent.uot cannot be enabled at the same time");
            }
            if (quicEnabled) {
                failReasons.add("agent.direct-relay.tun and agent.quic cannot be enabled at the same time");
            }
            if (unetEnabled) {
                failReasons.add("agent.direct-relay.tun and agent.unet cannot be enabled at the same time");
            }
        }
        // check for tls-sni-erasure and certificates configuration
        if (!httpsSniErasureDomains.isEmpty()) {
            if (autoSignCert == null && httpsSniErasureCertKeyFiles.isEmpty()) {
                failReasons.add("agent.tls-sni-erasure.domains is set, but neither agent.tls-sni-erasure.cert-key.auto-sign nor agent.tls-sni-erasure.cert-key.list set");
            }
        }
        // check for consistency of server list and domain list
        for (String k : domains.keySet()) {
            if (!servers.containsKey(k))
                failReasons.add(k + " is defined in domain list, but not in server list");
        }
        // check for consistency of server list and resolve list
        for (String k : proxyResolves.keySet()) {
            if (!servers.containsKey(k))
                failReasons.add(k + " is defined in resolve list, but not in server list");
        }
        // check for consistency of server list and no-proxy list
        for (String k : noProxyDomains.keySet()) {
            if (!servers.containsKey(k))
                failReasons.add(k + " is defined in resolve list, but not in server list");
        }
        // check for pac server
        if (pacServerPort != 0) {
            if (socks5ListenPort == 0 && httpConnectListenPort == 0) {
                failReasons.add("pac server is defined, but neither socks5-server nor http-connect-server is defined");
            }
        }
        // check for ss
        if (ssListenPort != 0 && ssPassword.isEmpty()) {
            failReasons.add("ss is enabled by agent.ss.listen, but agent.ss.password is not set");
        }
        // check udp over tcp (uot)
        if (udpOverTcpEnabled) {
            if (udpOverTcpNic == null) {
                udpOverTcpNic = "eth0";
            }
        } else {
            if (udpOverTcpNic != null) {
                failReasons.add("agent.uot is disabled but agent.uot.nic is set: " + udpOverTcpNic);
            }
        }
        // uot servers should not exist if uot not enabled
        if (!udpOverTcpEnabled) {
            out:
            for (var entry : servers.entrySet()) {
                var group = entry.getKey();
                var ls = entry.getValue().getServers();
                for (var svr : ls) {
                    if (svr.useUOT()) {
                        failReasons.add("agent.uot is not enabled, but server group " + group + " has server using uot");
                        continue out;
                    }
                }
            }
        }
        // uot and quic must not be enabled at the same time
        if (udpOverTcpEnabled && quicEnabled) {
            failReasons.add("agent.uot and agent.quic cannot be enabled at the same time");
        }
        // check unet
        if (unetEnabled) {
            if (unetNic == null) {
                unetNic = "eth0";
            }
        } else {
            if (unetNic != null) {
                failReasons.add("agent.unet is disabled but agent.unet.nic is set: " + unetNic);
            }
        }
        // unet servers should not exist if unet not enabled
        if (!unetEnabled) {
            out:
            for (var entry : servers.entrySet()) {
                var group = entry.getKey();
                var ls = entry.getValue().getServers();
                for (var svr : ls) {
                    if (svr.useUNet()) {
                        failReasons.add("agent.unet is not enabled, but server group " + group + " has server using unet");
                        continue out;
                    }
                }
            }
        }
        // unet must not be enabled with uot or quic at the same time
        if (unetEnabled && udpOverTcpEnabled) {
            failReasons.add("agent.unet and agent.uot cannot be enabled at the same time");
        }
        if (unetEnabled && quicEnabled) {
            failReasons.add("agent.unet and agent.quic cannot be enabled at the same time");
        }
        // unet and kcp must not be used together
        if (unetEnabled) {
            out:
            for (var entry : servers.entrySet()) {
                var group = entry.getKey();
                var ls = entry.getValue().getServers();
                for (var svr : ls) {
                    if (svr.useUNet() && svr.useKCP()) {
                        failReasons.add("server group " + group + " has server using both unet and kcp, which is invalid");
                        continue out;
                    }
                }
            }
        }
        // check quic related
        if (!quicEnabled) {
            out:
            for (var entry : servers.entrySet()) {
                var group = entry.getKey();
                var ls = entry.getValue().getServers();
                for (var svr : ls) {
                    if (svr.useQuic()) {
                        failReasons.add("agent.quic is not enabled, but server group " + group + " has server using quic");
                        continue out;
                    }
                }
            }
        }

        return failReasons;
    }

    public static DomainChecker formatDomainChecker(String line) throws Exception {
        if (line.startsWith(":")) {
            String portStr = line.substring(1);
            int port;
            try {
                port = Integer.parseInt(portStr);
            } catch (NumberFormatException e) {
                throw new Exception("invalid port rule: " + portStr);
            }
            return new DomainChecker.PortChecker(port);
        } else if (line.startsWith("/") && line.endsWith("/")) {
            String regexp = line.substring(1, line.length() - 1);
            return new DomainChecker.PatternDomainChecker(Pattern.compile(regexp));
        } else if (line.startsWith("[") && line.endsWith("]")) {
            final String autoProxyFile = line.substring(1, line.length() - 1).trim();
            String content;
            if (autoProxyFile.contains("://")) {
                Logger.alert("getting auto proxy from " + autoProxyFile);
                Promise<ByteArray> contentPromise = CoroutineHttp1ClientConnection.simpleGet(autoProxyFile, true);
                ByteArray contentBytes;
                try {
                    contentBytes = contentPromise.block();
                } catch (Exception e) {
                    throw e;
                } catch (Throwable t) {
                    throw new Exception(t);
                }
                content = new String(contentBytes.toJavaArray());
                content = Arrays.stream(content.split("\n")).map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.joining());
            } else {
                String filename = Utils.filename(autoProxyFile);
                try (FileReader fileAutoProxy = new FileReader(filename)) {
                    StringBuilder sb = new StringBuilder();
                    BufferedReader br2 = new BufferedReader(fileAutoProxy);
                    String line2;
                    while ((line2 = br2.readLine()) != null) {
                        sb.append(line2.trim());
                    }
                    content = sb.toString();
                }
            }

            AutoProxy autoProxy = new AutoProxy(autoProxyFile, false);
            autoProxy.addBase64(content);
            return new DomainChecker.AutoProxyDomainChecker(autoProxy);
        } else if (Network.validNetworkStr(line)) {
            return new DomainChecker.NetworkChecker(Network.from(line));
        } else {
            return new DomainChecker.SuffixDomainChecker(line);
        }
    }

    public JSON.Object toJson() {
        var builder = new ObjectBuilder();
        if (socks5ListenPort != 0) {
            builder.putObject("socks5", o -> o
                .put("enabled", true)
                .put("listen", socks5ListenPort));
        }
        if (httpConnectListenPort != 0) {
            builder.putObject("httpconnect", o -> o
                .put("enabled", true)
                .put("listen", httpConnectListenPort));
        }
        if (ssListenPort != 0) {
            builder.putObject("ss", o -> o
                .put("enabled", true)
                .put("listen", ssListenPort)
                .put("password", ssPassword));
        }
        if (dnsListenPort != 0) {
            builder.putObject("dns", o -> o
                .put("enabled", true)
                .put("listen", dnsListenPort));
        }
        if (pacServerPort != 0) {
            builder.putObject("pac", o -> o
                .put("enabled", true)
                .put("listen", pacServerPort));
        }
        if (gateway) {
            builder.putObject("gateway", o -> o
                .put("enabled", true));
        }
        if (autoSignCert != null) {
            builder.putObject("autosign", o -> o
                .put("enabled", true)
                .put("cacert", autoSignCert)
                .put("cakey", autoSignKey));
        }
        if (directRelay) {
            builder.putObject("directrelay", o -> o
                .put("enabled", true));
        }
        if (directRelayIpRange != null) {
            builder.putObject("directrelayadvanced", o -> o
                .put("enabled", true)
                .put("network", directRelayIpRange.toString())
                .put("listen", directRelayListen.formatToIPPortString())
                .put("timeout", directRelayIpBondTimeout));
        }
        if (directRelayIp6Range != null) {
            builder.putObject("directrelayadvanced6", o -> o
                .put("enabled", true)
                .put("network", directRelayIp6Range.toString())
                .put("listen", directRelayListen6.formatToIPPortString())
                .put("timeout", directRelayIpBondTimeout));
        }
        if (udpOverTcpEnabled) {
            builder.putObject("uot", o -> o
                .put("enabled", true)
                .put("nic", udpOverTcpNic));
        }
        if (quicEnabled) {
            builder.putObject("quic", o -> o
                .put("enabled", true)
                .put("cacerts", quicCacertsPath));
        }
        if (unetEnabled) {
            builder.putObject("unet", o -> o
                .put("enabled", true)
                .put("nic", unetNic));
        }
        if (user != null) {
            builder.put("serverUser", user);
        }
        if (pass != null) {
            builder.put("serverPass", pass);
        }
        builder.putObject("hc", o -> o.put("enabled", !noHealthCheck));
        builder.putObject("certauth", o -> o.put("enabled", verifyCert));
        builder.putArray("serverGroupList", a -> {
            for (var entry : servers.entrySet()) {
                var groupName = entry.getKey();
                var group = entry.getValue();
                var domainList = getDomainList(groupName);
                var noProxyList = getNoProxyDomainList(groupName);
                var resolveList = getProxyResolveList(groupName);
                a.addObject(sg -> sg
                    .put("name", groupName)
                    .putArray("serverList", ls -> {
                        for (var server : group.getServers()) {
                            ls.addObject(svr -> {
                                if (server.useSSL()) {
                                    svr.put("protocol", "websockss");
                                } else {
                                    svr.put("protocol", "websocks");
                                }
                                svr.putObject("kcp", o -> o
                                    .put("enabled", server.useKCP())
                                    .putObject("uot", o2 -> o2.put("enabled", server.useUOT()))
                                );
                                svr.putObject("quic", o -> o
                                    .put("enabled", server.useQuic()));
                                svr.putObject("unet", o -> o
                                    .put("enabled", server.useUNet()));
                                svr.put("ip", server.host);
                                svr.put("port", server.port);
                            });
                        }
                    })
                    .putArray("proxyRuleList", rules -> {
                        for (var domain : domainList) {
                            rules.addObject(rule -> rule
                                .put("rule", domain.serialize())
                                .putObject("white", w -> w.put("enabled", false))
                            );
                        }
                        for (var domain : noProxyList) {
                            rules.addObject(rule -> rule
                                .put("rule", domain.serialize())
                                .putObject("white", w -> w.put("enabled", true)));
                        }
                    })
                    .putArray("dnsRuleList", rules -> {
                        for (var rule : resolveList) {
                            rules.addObject(ruleO -> ruleO
                                .put("rule", rule.serialize()));
                        }
                    }));
            }
        });
        builder.putArray("httpsSniErasureRuleList", a -> {
            for (var domain : httpsSniErasureDomains) {
                a.addObject(o -> o
                    .put("rule", domain.serialize()));
            }
        });
        return builder.build();
    }
}
