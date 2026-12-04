package io.vproxy.vproxyx.websocks;

import io.vproxy.vswitch.stack.fd.VSwitchFDs;
import io.vproxy.base.component.check.CheckProtocol;
import io.vproxy.base.component.check.HealthCheckConfig;
import io.vproxy.base.component.elgroup.EventLoopGroup;
import io.vproxy.base.component.svrgroup.Method;
import io.vproxy.base.component.svrgroup.ServerGroup;
import io.vproxy.base.connection.NetEventLoop;
import io.vproxy.base.dns.Resolver;
import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.base.selector.wrap.h2streamed.H2StreamedClientFDs;
import io.vproxy.base.selector.wrap.kcp.KCPFDs;
import io.vproxy.base.selector.wrap.quic.QuicheFDs;
import io.vproxy.base.selector.wrap.udp.UDPFDs;
import io.vproxy.base.util.LogType;
import io.vproxy.base.util.Logger;
import io.vproxy.base.util.Network;
import io.vproxy.base.util.callback.BlockCallback;
import io.vproxy.component.ssl.CertKey;
import io.vproxy.util.CoreUtils;
import io.vproxy.vfd.FDs;
import io.vproxy.vfd.IP;
import io.vproxy.vfd.IPPort;
import io.vproxy.vproxyx.websocks.uot.UdpOverTcpSetup;
import io.vproxy.vproxyx.websocks.unet.UNetSetup;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public class ConfigProcessor {
    public final ConfigLoader configLoader;
    public final EventLoopGroup hcLoopGroup;
    public final EventLoopGroup workerLoopGroup;
    private final Map<String, ServerGroup> servers = new HashMap<>();
    private final List<CertKey> httpsSniErasureCertKeys = new ArrayList<>();
    private final Map<SelectorEventLoop, QuicheFDs> quicFDs = new HashMap<>();
    private boolean closed;

    public ConfigProcessor(ConfigLoader configLoader, EventLoopGroup hcLoopGroup, EventLoopGroup workerLoopGroup) {
        this.configLoader = configLoader;
        this.hcLoopGroup = hcLoopGroup;
        this.workerLoopGroup = workerLoopGroup;
    }

    public synchronized QuicheFDs getQuicheFDs(SelectorEventLoop loop) throws IOException {
        if (closed) {
            throw new IOException("config processor is closed");
        }
        var fds = quicFDs.get(loop);
        if (fds == null) {
            fds = WebSocksQuicHelper.initClientQuic(loop, configLoader);
            quicFDs.put(loop, fds);
        }
        return fds;
    }

    public int getSocks5ListenPort() {
        return configLoader.getSocks5ListenPort();
    }

    public int getHttpConnectListenPort() {
        return configLoader.getHttpConnectListenPort();
    }

    public int getSsListenPort() {
        return configLoader.getSsListenPort();
    }

    public String getSsPassword() {
        return configLoader.getSsPassword();
    }

    public int getDnsListenPort() {
        return configLoader.getDnsListenPort();
    }

    public boolean isGateway() {
        return configLoader.isGateway();
    }

    public Map<String, ServerGroup> getServers() {
        return servers;
    }

    public LinkedHashMap<String, List<DomainChecker>> getDomains() {
        return configLoader.getDomains();
    }

    public LinkedHashMap<String, List<DomainChecker>> getProxyResolves() {
        return configLoader.getProxyResolves();
    }

    public LinkedHashMap<String, List<DomainChecker>> getNoProxyDomains() {
        return configLoader.getNoProxyDomains();
    }

    public boolean isDirectRelay() {
        return configLoader.isDirectRelay();
    }

    public IPPort getDirectRelayListen() {
        return configLoader.getDirectRelayListen();
    }

    public Network getDirectRelayIpRange() {
        return configLoader.getDirectRelayIpRange();
    }

    public Network getDirectRelayIp6Range() {
        return configLoader.getDirectRelayIp6Range();
    }

    public IPPort getDirectRelayListen6() {
        return configLoader.getDirectRelayListen6();
    }

    public int getDirectRelayIpBondTimeout() {
        return configLoader.getDirectRelayIpBondTimeout();
    }

    public boolean isDirectRelayTunEnabled() {
        return configLoader.isDirectRelayTunEnabled();
    }

    public String getDirectRelayTunDev() {
        return configLoader.getDirectRelayTunDev();
    }

    public String getDirectRelayTunMac() {
        return configLoader.getDirectRelayTunMac();
    }

    public String getDirectRelayTunPostScript() {
        return configLoader.getDirectRelayTunPostScript();
    }

    public IP getDirectRelayTunDnsIP() {
        return configLoader.getDirectRelayTunDnsIP();
    }

    public IP getDirectRelayTunDnsIP6() {
        return configLoader.getDirectRelayTunDnsIP6();
    }

    public IP getDirectRelayTunHostIP() {
        return configLoader.getDirectRelayTunHostIP();
    }

    public IP getDirectRelayTunHostIP6() {
        return configLoader.getDirectRelayTunHostIP6();
    }

    // the relay http/https servers (80/443) are launched for direct-relay in non-tun mode
    public boolean isRelayHttpHttpsLaunched() {
        return isDirectRelay() && !isDirectRelayTunEnabled();
    }

    public List<DomainChecker> getHttpsSniErasureDomains() {
        return configLoader.getHttpsSniErasureDomains();
    }

    public String getAutoSignCert() {
        return configLoader.getAutoSignCert();
    }

    public String getAutoSignKey() {
        return configLoader.getAutoSignKey();
    }

    public File getAutoSignWorkingDirectory() {
        return configLoader.getAutoSignWorkingDirectory();
    }

    public String getAutoSignCertificateChain() {
        return configLoader.getAutoSignCertificateChain();
    }

    public List<CertKey> getHttpsSniErasureRelayCertKeys() {
        return httpsSniErasureCertKeys;
    }

    public String getUser() {
        return configLoader.getUser();
    }

    public String getPass() {
        return configLoader.getPass();
    }

    public String getCacertsPath() {
        return configLoader.getCacertsPath();
    }

    public String getCacertsPswd() {
        return configLoader.getCacertsPswd();
    }

    public boolean isVerifyCert() {
        return configLoader.isVerifyCert();
    }

    public boolean isStrictMode() {
        return configLoader.isStrictMode();
    }

    public int getPoolSize() {
        return configLoader.getPoolSize();
    }

    public int getPacServerPort() {
        return configLoader.getPacServerPort();
    }

    public int getAgentTimeout() {
        return configLoader.getAgentTimeout();
    }

    public int getPshMultiplier() {
        return configLoader.getUnetPshMultiplier();
    }

    public int getAckMultiplier() {
        return configLoader.getUnetAckMultiplier();
    }

    private ServerGroup getGroup(String alias) throws Exception {
        if (alias == null) {
            alias = "DEFAULT";
        }
        if (servers.containsKey(alias))
            return servers.get(alias);
        ServerGroup grp = new ServerGroup(alias, hcLoopGroup,
            new HealthCheckConfig(5_000, 30_000, 1, 2, configLoader.isNoHealthCheck() ? CheckProtocol.none : CheckProtocol.tcp)
            , Method.wrr);
        servers.put(alias, grp);
        return grp;
    }

    public void parse() throws Exception {
        List<String> errList = configLoader.validate();
        if (!errList.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            boolean isFirst = true;
            for (String s : errList) {
                if (isFirst) {
                    isFirst = false;
                } else {
                    sb.append("\n");
                }
                sb.append(s);
            }
            throw new Exception(sb.toString());
        }

        // handle servers
        var serverListMap = configLoader.getServers();
        String nic = configLoader.getUdpOverTcpNic();
        boolean hasUOT = false;
        FDs uotFDs = null;
        String unetNic = configLoader.getUnetNic();
        FDs unetFDs = null;
        boolean hasUNet = false;
        for (String alias : serverListMap.keySet()) {
            ServerList serverList = serverListMap.get(alias);
            for (ServerList.Server svr : serverList.getServers()) {
                KCPFDs kcpFDs;
                if (svr.useUOT()) {
                    hasUOT = true;
                    if (uotFDs == null) {
                        uotFDs = UdpOverTcpSetup.setup(true, -1, nic, workerLoopGroup);
                    }
                    kcpFDs = new KCPFDs(KCPFDs.optionsClientFast4(), new UDPFDs(uotFDs));
                } else {
                    kcpFDs = KCPFDs.getClientDefault();
                }
                if (svr.useUNet()) {
                    hasUNet = true;
                    if (unetFDs == null) {
                        unetFDs = UNetSetup.setup(true, -1, unetNic, workerLoopGroup);
                    }
                }
                var handle = addIntoServerGroup(alias, svr);
                initSharedData(handle, svr, kcpFDs, svr.useUNet() ? unetFDs : null);
            }
        }
        if (hasUOT) {
            Logger.alert("enhancing kcp with uot on " + nic);
        }
        if (hasUNet) {
            Logger.alert("enhancing with unet on " + unetNic);
            if (unetFDs instanceof VSwitchFDs vsFDs) {
                vsFDs.setPshMultiplier(configLoader.getUnetPshMultiplier());
                vsFDs.setAckMultiplier(configLoader.getUnetAckMultiplier());
            }
        }
        // check for https relay
        if (!configLoader.getHttpsSniErasureCertKeyFiles().isEmpty()) {
            int idx = 0;
            for (List<String> files : configLoader.getHttpsSniErasureCertKeyFiles()) {
                String[] certs = new String[files.size() - 1];
                for (int i = 0; i < certs.length; ++i) {
                    certs[i] = files.get(i);
                }
                String key = files.get(files.size() - 1);
                CertKey certKey = CoreUtils.readCertKeyFromFile("agent.tls-sni-erasure.cert-key." + idx, certs, key);
                httpsSniErasureCertKeys.add(certKey);
                ++idx;
            }
        }
        // load cert-key(s) in autoSignWorkingDirectory
        if (configLoader.getAutoSignWorkingDirectory() != null) {
            File[] files = configLoader.getAutoSignWorkingDirectory().listFiles();
            if (files == null) {
                throw new Exception("cannot list files under " + configLoader.getAutoSignWorkingDirectory().getAbsolutePath());
            }
            Set<String> crt = new HashSet<>();
            Set<String> key = new HashSet<>();
            for (File f : files) {
                String name = f.getName();
                if (!name.endsWith(".key") && !name.endsWith(".crt")) {
                    continue;
                }
                String domain = name.substring(0, name.length() - 4);
                if (name.endsWith(".key")) {
                    key.add(domain);
                    if (!crt.contains(domain)) {
                        continue;
                    }
                } else if (name.endsWith(".crt")) {
                    crt.add(domain);
                    if (!key.contains(domain)) {
                        continue;
                    }
                } else {
                    continue;
                }
                loadCertKeyInAutoSignWorkingDirectory(configLoader.getAutoSignWorkingDirectory(), domain);
            }
        }
    }

    private ServerGroup.ServerHandle addIntoServerGroup(String currentAlias, ServerList.Server svr) throws Exception {
        ServerGroup.ServerHandle handle;
        if (IP.isIpLiteral(svr.host)) {
            IP inet = IP.from(svr.host);
            handle = getGroup(currentAlias).add(svr.toString(), new IPPort(inet, svr.port), 10);
        } else {
            BlockCallback<IP, IOException> cb = new BlockCallback<>();
            Resolver.getDefault().resolveV4(svr.host, cb);
            IP inet = cb.block();
            handle = getGroup(currentAlias).add(svr.toString(), svr.host, new IPPort(inet, svr.port), 10);
        }
        return handle;
    }

    private void initSharedData(ServerGroup.ServerHandle handle, ServerList.Server svr, KCPFDs kcpFDs, FDs unetFDs) throws Exception {
        // init streamed fds
        Map<SelectorEventLoop, H2StreamedClientFDs> fds = new HashMap<>();
        if (svr.useKCP()) {
            {
                // build fds map
                Set<NetEventLoop> set = new HashSet<>();
                while (true) {
                    NetEventLoop l = workerLoopGroup.next();
                    if (!set.add(l)) {
                        // all loops visited
                        break;
                    }
                    // build for this remote server
                    H2StreamedClientFDs h2sFDs = new H2StreamedClientFDs(kcpFDs, l.getSelectorEventLoop(),
                        handle.server);
                    fds.put(l.getSelectorEventLoop(), h2sFDs);
                }
            }
        }
        // this will be used when connection establishes to remote
        // in WebSocksProxyAgentConnectorProvider.java
        // also in HttpDNSServer.java
        handle.data = new SharedData(svr, fds, this, unetFDs);
    }

    public void close() {
        List<Map.Entry<SelectorEventLoop, QuicheFDs>> toClose;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            toClose = new ArrayList<>(quicFDs.entrySet());
            quicFDs.clear();
        }
        for (var entry : toClose) {
            var loop = entry.getKey();
            var fds = entry.getValue();
            if (loop.isClosed()) {
                continue;
            }
            var future = new CompletableFuture<Void>();
            loop.runOnLoop(() -> {
                try {
                    fds.close();
                    future.complete(null);
                } catch (Throwable t) {
                    future.completeExceptionally(t);
                }
            });
            try {
                future.get(10, TimeUnit.SECONDS);
            } catch (Exception e) {
                Logger.error(LogType.SYS_ERROR, "failed to close QUIC FDs on " + loop, e);
            }
        }
    }

    private void loadCertKeyInAutoSignWorkingDirectory(File autoSignWorkingDirectory, String domain) throws Exception {
        String crt = Path.of(autoSignWorkingDirectory.getAbsolutePath(), domain + ".crt").toString();
        String key = Path.of(autoSignWorkingDirectory.getAbsolutePath(), domain + ".key").toString();
        CertKey ck = CoreUtils.readCertKeyFromFile("agent.auto-sign." + domain, new String[]{crt}, key);
        addCertKeyToAllLists(ck);
    }

    private void addCertKeyToAllLists(CertKey ck) {
        httpsSniErasureCertKeys.add(ck);
    }
}
