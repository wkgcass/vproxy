package io.vproxy.base.dns;

import sun.net.dns.ResolverConfiguration;

import java.util.List;

public class JDKResolverConfigurationImpl implements JDKResolverConfiguration {
    private static final ResolverConfiguration CONFIGURATION = ResolverConfiguration.open();

    @Override
    public List<String> nameservers() {
        return CONFIGURATION.nameservers();
    }
}
