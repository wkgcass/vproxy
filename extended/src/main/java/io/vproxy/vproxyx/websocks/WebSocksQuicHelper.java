package io.vproxy.vproxyx.websocks;

import io.vproxy.base.component.elgroup.EventLoopGroup;
import io.vproxy.base.quic.QuicConfig;
import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.base.selector.wrap.quic.QuicheFDs;
import io.vproxy.base.util.Utils;
import io.vproxy.vfd.FDProvider;

import java.io.IOException;
import java.util.List;

public class WebSocksQuicHelper {
    private WebSocksQuicHelper() {
    }

    public static QuicheFDs initClientQuic(EventLoopGroup loop, ConfigLoader loader) throws IOException {
        return initClientQuic(loop.next().getSelectorEventLoop(), loader);
    }

    public static QuicheFDs initClientQuic(SelectorEventLoop loop, ConfigLoader loader) throws IOException {
        if (!QuicConfig.isNativeSupported()) {
            throw new IOException("quiche is not supported: the vpquiche native library is unavailable");
        }
        return new QuicheFDs(loop, FDProvider.get().getProvided(), () -> {
            var config = new QuicConfig();
            try {
                config.setApplicationProtocols(List.of("h3"))
                    .setVerifyPeer(loader.isVerifyCert());
                var cacerts = loader.getQuicCacertsPath();
                if (cacerts != null && !cacerts.isBlank()) {
                    config.loadVerifyLocations(Utils.filename(cacerts));
                }
                return config;
            } catch (Throwable t) {
                config.close();
                throw t;
            }
        });
    }

    public static QuicheFDs initServerQuic(EventLoopGroup loop, String certPem, String keyPem) throws IOException {
        return initServerQuic(loop.next().getSelectorEventLoop(), certPem, keyPem);
    }

    public static QuicheFDs initServerQuic(SelectorEventLoop loop, String certPem, String keyPem) throws IOException {
        if (!QuicConfig.isNativeSupported()) {
            throw new IOException("quiche is not supported: the vpquiche native library is unavailable");
        }
        var certPath = Utils.filename(certPem);
        var keyPath = Utils.filename(keyPem);
        return new QuicheFDs(loop, FDProvider.get().getProvided(), () -> {
            var config = new QuicConfig();
            try {
                return config
                    .setApplicationProtocols(List.of("h3"))
                    .setVerifyPeer(false)
                    .loadCertificateChain(certPath)
                    .loadPrivateKey(keyPath);
            } catch (Throwable t) {
                config.close();
                throw t;
            }
        });
    }
}
