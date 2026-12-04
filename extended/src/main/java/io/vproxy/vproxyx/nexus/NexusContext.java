package io.vproxy.vproxyx.nexus;

import io.vproxy.base.connection.NetEventLoop;
import io.vproxy.base.quic.QuicEndpoint;
import io.vproxy.base.selector.wrap.quic.QuicheFDs;

public class NexusContext {
    public static final int GENERAL_TIMEOUT = 120_000;
    public static final int CONTROL_STREAM_TIMEOUT = 10_000;
    public static final String ALPN = "proxy-nexus";

    public final String selfNodeName;
    public final Nexus nexus;
    public final ResHolder resources;
    public final NetEventLoop loop;
    public final QuicheFDs.ConfigFactory configFactory;
    public final QuicEndpoint serverEndpoint;
    public final boolean debug;

    public NexusContext(String selfNodeName, Nexus nexus, ResHolder resources, NetEventLoop loop,
                        QuicheFDs.ConfigFactory configFactory, QuicEndpoint serverEndpoint,
                        boolean debug) {
        this.selfNodeName = selfNodeName;
        this.nexus = nexus;
        this.resources = resources;
        this.loop = loop;
        this.configFactory = configFactory;
        this.serverEndpoint = serverEndpoint;
        this.debug = debug;
    }
}
