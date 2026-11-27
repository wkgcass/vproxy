package io.vproxy.base.dns;

import java.util.List;

public class JDKResolverConfigurationFallback implements JDKResolverConfiguration {
    @Override
    public List<String> nameservers() {
        return List.of();
    }
}
