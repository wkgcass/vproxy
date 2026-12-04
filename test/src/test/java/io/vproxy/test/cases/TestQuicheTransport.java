package io.vproxy.test.cases;

import io.vproxy.base.quic.QuicConfig;
import io.vproxy.base.quic.QuicEndpoint;
import io.vproxy.base.quic.QuicConnectionTestSupport;
import io.vproxy.base.quic.QuicEndpointTestSupport;
import io.vproxy.base.quic.QuicNetworkTestSupport;
import io.vproxy.base.quic.QuicPerformanceTestSupport;
import io.vproxy.base.quic.QuicheVirtualFDTestSupport;
import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.base.util.thread.VProxyThread;
import io.vproxy.vfd.FDProvider;
import io.vproxy.vfd.IPPort;
import org.junit.Test;

import java.net.DatagramSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class TestQuicheTransport {
    private void requireNative() {
        if (Boolean.getBoolean("vproxy.test.quiche.required")) {
            assertEquals("0.30.1", QuicConfig.nativeVersion());
        } else {
            assumeTrue(QuicConfig.isNativeSupported());
        }
        assertEquals("0.30.1", QuicConfig.nativeVersion());
    }

    private void withCertificate(CertificateTest test) throws Exception {
        var tempDir = Files.createTempDirectory(Path.of("build"), "quiche-test-");
        try {
            Files.writeString(tempDir.resolve("cert.pem"), TestSSL.TEST_CERT);
            Files.writeString(tempDir.resolve("key.pem"), TestSSL.TEST_KEY);
            test.run(tempDir);
        } finally {
            try (var files = Files.list(tempDir)) {
                for (var file : files.toList()) {
                    Files.deleteIfExists(file);
                }
            }
            Files.deleteIfExists(tempDir);
        }
    }

    @FunctionalInterface
    private interface CertificateTest {
        void run(Path directory) throws Exception;
    }

    @Test
    public void nativeConfigLifecycle() throws Exception {
        requireNative();
        assertTrue(QuicConfig.isVersionSupported(1));
        assertFalse(QuicConfig.isVersionSupported(0x0a0a0a0a));
        withCertificate(directory -> {
            var cert = directory.resolve("cert.pem").toString();
            var key = directory.resolve("key.pem").toString();
            try (var config = new QuicConfig()) {
                assertFalse(config.isClosed());
                assertSame(config, config.setApplicationProtocols(List.of("quic-test")));
                assertSame(config, config.setVerifyPeer(false));
                assertSame(config, config.loadCertificateChain(cert));
                assertSame(config, config.loadPrivateKey(key));
                assertSame(config, config.loadVerifyLocations(cert));
                assertSame(config, config.enableDatagram(16, 16));
                config.close();
                assertTrue(config.isClosed());
                config.close();
            }
        });
    }

    @Test(timeout = 20_000)
    public void nativeConnectionPair() throws Exception {
        requireNative();
        withCertificate(QuicConnectionTestSupport::run);
    }

    @Test(timeout = 30_000)
    public void nativeMemoryEndpoint() throws Exception {
        requireNative();
        withCertificate(QuicEndpointTestSupport::run);
    }

    @Test(timeout = 30_000)
    public void nativeDatagramLossAndClose() throws Exception {
        requireNative();
        withCertificate(QuicEndpointTestSupport::runLossAndClose);
    }

    @Test(timeout = 30_000)
    public void nativeBlockedStreamTimeout() throws Exception {
        requireNative();
        withCertificate(QuicEndpointTestSupport::runBlockedStreamTimeout);
    }

    @Test(timeout = 30_000)
    public void nativeRealUdp() throws Exception {
        requireNative();
        withCertificate(directory -> QuicNetworkTestSupport.runRealUdp(directory, FDProvider.get().getProvided()));
    }

    @Test(timeout = 60_000)
    public void nativeWildcardUdp() throws Exception {
        requireNative();
        withCertificate(directory -> QuicNetworkTestSupport.runWildcard(directory, FDProvider.get().getProvided()));
    }

    @Test(timeout = 30_000)
    public void nativeVirtualFDs() throws Exception {
        requireNative();
        var directory = Files.createTempDirectory(Path.of("build"), "quiche-fd-test-");
        try {
            QuicheVirtualFDTestSupport.run(directory);
        } finally {
            try (var files = Files.list(directory)) {
                for (var file : files.toList()) {
                    Files.deleteIfExists(file);
                }
            }
            Files.deleteIfExists(directory);
        }
    }

    @Test(timeout = 120_000)
    public void nativePerformance() throws Exception {
        requireNative();
        withCertificate(directory -> QuicPerformanceTestSupport.run(directory, FDProvider.get().getProvided()));
    }

    @Test(timeout = 30_000)
    public void nativeVSwitchEndpoint() throws Exception {
        requireNative();
        withCertificate(QuicNetworkTestSupport::runVSwitch);
    }

    @Test(timeout = 60_000)
    public void nativeVirtualFDRegressions() throws Exception {
        requireNative();
        withCertificate(QuicheVirtualFDTestSupport::runReviewRegressions);
    }

    @Test(timeout = 10_000)
    public void nativeEndpointCloseOnLoopShutdown() throws Exception {
        requireNative();
        var loop = SelectorEventLoop.open();
        QuicEndpoint endpoint;
        try {
            loop.loop(r -> VProxyThread.create(r, "quiche-loop-shutdown"));
            var task = new FutureTask<>(() -> {
                var config = new QuicConfig()
                    .setApplicationProtocols(List.of("quic-test"))
                    .setVerifyPeer(false);
                try {
                    return QuicEndpoint.bind(loop, FDProvider.get().getProvided(),
                        new IPPort("127.0.0.1", 0), config, false);
                } catch (Throwable t) {
                    config.close();
                    throw t;
                }
            });
            loop.runOnLoop(task);
            endpoint = task.get(5, TimeUnit.SECONDS);
        } finally {
            loop.close();
        }
        assertTrue(endpoint.isClosed());
        try (var socket = new DatagramSocket(null)) {
            socket.setReuseAddress(false);
            socket.bind(endpoint.getLocalAddress().toInetSocketAddress());
        }
    }
}
