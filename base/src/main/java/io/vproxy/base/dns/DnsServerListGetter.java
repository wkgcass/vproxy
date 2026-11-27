package io.vproxy.base.dns;

import io.vproxy.base.Config;
import io.vproxy.base.dns.dnsserverlistgetter.GetDnsServerListDefault;
import io.vproxy.base.dns.dnsserverlistgetter.GetDnsServerListFromConfigFile;
import io.vproxy.base.dns.dnsserverlistgetter.GetDnsServerListFromDhcp;
import io.vproxy.base.dns.dnsserverlistgetter.GetDnsServerListFromJdk;
import io.vproxy.base.util.callback.Callback;
import io.vproxy.vfd.IPPort;

import java.util.ArrayList;
import java.util.List;

public interface DnsServerListGetter {
    default void get(Callback<List<IPPort>, Throwable> cb) {
        get(false, cb);
    }

    void get(boolean firstRun, Callback<List<IPPort>, Throwable> cb);

    static List<DnsServerListGetter> allGetters() {
        var getters = allGettersNoDefault();
        getters.add(new GetDnsServerListDefault());
        return getters;
    }

    static List<DnsServerListGetter> allGettersNoDefault() {
        var getters = new ArrayList<DnsServerListGetter>();
        if (Config.dhcpGetDnsListEnabled) {
            getters.add(new GetDnsServerListFromDhcp());
        }
        getters.add(new GetDnsServerListFromConfigFile());
        if (JDKResolverConfiguration.isAvailable()) {
            getters.add(new GetDnsServerListFromJdk());
        }
        return getters;
    }
}
