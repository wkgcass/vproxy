package io.vproxy.base.dns.dnsserverlistgetter;

import io.vproxy.base.dns.DnsServerListGetter;
import io.vproxy.base.dns.JDKResolverConfiguration;
import io.vproxy.base.util.Utils;
import io.vproxy.base.util.callback.Callback;
import io.vproxy.vfd.IP;
import io.vproxy.vfd.IPPort;

import java.util.ArrayList;
import java.util.List;

public class GetDnsServerListFromJdk implements DnsServerListGetter {
    @Override
    public void get(boolean firstRun, Callback<List<IPPort>, Throwable> cb) {
        var servers = JDKResolverConfiguration.open().nameservers();
        var result = new ArrayList<IPPort>(servers.size());
        for (var server : servers) {
            var bytes = IP.parseIpString(server);
            if (bytes != null) {
                var address = IP.from(bytes);
                if (Utils.isUsableNameServer(address)) {
                    result.add(new IPPort(address, 53));
                }
            }
        }
        cb.succeeded(result);
    }
}
