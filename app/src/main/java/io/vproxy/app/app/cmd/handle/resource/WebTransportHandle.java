package io.vproxy.app.app.cmd.handle.resource;

import io.vproxy.app.app.Application;
import io.vproxy.app.app.cmd.Command;
import io.vproxy.app.app.cmd.Param;
import io.vproxy.app.app.cmd.Resource;
import io.vproxy.app.app.cmd.handle.param.VrfParamHandle;
import io.vproxy.base.util.exception.XException;
import io.vproxy.component.ssl.CertKey;
import io.vproxy.vfd.IPPort;
import io.vproxy.vswitch.Switch;
import io.vproxy.vswitch.webtransport.WebTransport;
import io.vproxy.vswitch.webtransport.WebTransportOptions;

import java.util.List;
import java.util.stream.Collectors;

public class WebTransportHandle {
    private WebTransportHandle() {
    }

    public static void checkBind(String bind) throws Exception {
        if (bind.startsWith("sock:")) {
            throw new XException("unix domain socket is not supported for " + Param.bind.fullname);
        }
        IPPort ipport;
        try {
            ipport = new IPPort(bind);
        } catch (RuntimeException e) {
            throw new XException("invalid format for " + Param.bind.fullname + ": " + bind);
        }
        int port = ipport.getPort();
        if (port < 1 || port > 65535) {
            throw new XException("port of " + Param.bind.fullname + " should be in range 1..65535");
        }
    }

    public static void checkTimeout(String timeout) throws Exception {
        int t;
        try {
            t = Integer.parseInt(timeout);
        } catch (NumberFormatException e) {
            throw new XException("invalid format for " + Param.timeout.fullname + ": " + timeout);
        }
        if (t < 5000) {
            throw new XException(Param.timeout.fullname + " should be at least 5000 (ms)");
        }
    }

    public static void add(Command cmd) throws Exception {
        String alias = cmd.resource.alias;
        Switch sw = Application.get().switchHolder.get(cmd.prepositionResource.alias);

        int vrf = VrfParamHandle.get(cmd);
        IPPort bind = new IPPort(cmd.args.get(Param.bind));
        CertKey certKey = Application.get().certKeyHolder.get(cmd.args.get(Param.ck));

        var options = new WebTransportOptions();
        if (cmd.args.containsKey(Param.timeout)) {
            options.idleTimeoutMs = Integer.parseInt(cmd.args.get(Param.timeout));
        }
        sw.addWebTransport(alias, vrf, bind, certKey, options);
    }

    public static List<String> names(Resource parent) throws Exception {
        Switch sw = Application.get().switchHolder.get(parent.alias);
        return sw.getWebTransports().stream().map(wt -> wt.alias).collect(Collectors.toList());
    }

    public static List<WebTransport> list(Resource parent) throws Exception {
        Switch sw = Application.get().switchHolder.get(parent.alias);
        return sw.getWebTransports();
    }

    public static void remove(Command cmd) throws Exception {
        Switch sw = Application.get().switchHolder.get(cmd.prepositionResource.alias);
        sw.delWebTransport(cmd.resource.alias);
    }
}
