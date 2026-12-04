package io.vproxy.vproxyx.websocks;

import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.base.selector.wrap.h2streamed.H2StreamedClientFDs;
import io.vproxy.base.selector.wrap.quic.QuicheFDs;
import io.vproxy.vfd.FDs;

import java.io.IOException;

import java.util.Collections;
import java.util.Map;

public class SharedData {
    public final ServerList.Server svr;
    public final Map<SelectorEventLoop, H2StreamedClientFDs> fds;
    public final ConfigProcessor config;
    public final FDs unetFDs;

    public SharedData(ServerList.Server svr, Map<SelectorEventLoop, H2StreamedClientFDs> fds,
                      ConfigProcessor config, FDs unetFDs) {
        this.svr = svr;
        this.fds = Collections.unmodifiableMap(fds);
        this.config = config;
        this.unetFDs = unetFDs;
    }

    public QuicheFDs getQuicheFDs(SelectorEventLoop loop) throws IOException {
        return config.getQuicheFDs(loop);
    }
}
