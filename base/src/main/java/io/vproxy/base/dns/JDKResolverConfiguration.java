package io.vproxy.base.dns;

import io.vproxy.base.util.LogType;
import io.vproxy.base.util.Logger;
import io.vproxy.base.util.OS;

import java.util.List;

public interface JDKResolverConfiguration {
    static JDKResolverConfiguration open() {
        return JDKResolverConfigurationHolder.getConfiguration();
    }

    static boolean isAvailable() {
        return !(open() instanceof JDKResolverConfigurationFallback);
    }

    List<String> nameservers();
}

class JDKResolverConfigurationHolder {
    private static final JDKResolverConfiguration CONFIGURATION;

    static {
        JDKResolverConfiguration configuration;
        try {
            configuration = (JDKResolverConfiguration) Class.forName("io.vproxy.base.dns.JDKResolverConfigurationImpl")
                .getDeclaredConstructor()
                .newInstance();
        } catch (Throwable e) {
            if (OS.isWindows()) {
                var module = JDKResolverConfiguration.class.getModule();
                var target = module.isNamed() ? module.getName() : "ALL-UNNAMED";
                Logger.warn(LogType.ALERT, "Reflection failure: you may add JDK startup option '--add-exports=java.base/sun.net.dns="
                    + target + "' to enable DNS server discovery through the JDK.\nThe exception is " + e);
            }
            configuration = new JDKResolverConfigurationFallback();
        }
        CONFIGURATION = configuration;
    }

    static JDKResolverConfiguration getConfiguration() {
        return CONFIGURATION;
    }
}
