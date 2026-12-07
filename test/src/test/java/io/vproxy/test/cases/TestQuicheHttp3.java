package io.vproxy.test.cases;

import io.vproxy.base.quic.QuicConfig;
import io.vproxy.base.quic.QuicH3InteropTestSupport;
import io.vproxy.base.quic.QuicH3TestSupport;
import io.vproxy.vfd.FDProvider;
import org.junit.Test;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

public class TestQuicheHttp3 {
    private void requireNative() {
        if (Boolean.getBoolean("vproxy.test.quiche.required")) {
            assertEquals("0.30.1", QuicConfig.nativeVersion());
        } else {
            assumeTrue(QuicConfig.isNativeSupported());
        }
        assertEquals("0.30.1", QuicConfig.nativeVersion());
    }

    private void withCertificate(CertificateTest test) throws Exception {
        requireNative();
        var directory = Files.createTempDirectory(Path.of("build"), "quiche-h3-test-");
        try {
            Files.writeString(directory.resolve("cert.pem"), TestSSL.TEST_CERT);
            Files.writeString(directory.resolve("key.pem"), TestSSL.TEST_KEY);
            test.run(directory);
        } finally {
            var filesToDelete = new java.util.ArrayList<Path>();
            try (var files = Files.walk(directory)) {
                files.sorted(Comparator.reverseOrder()).forEach(filesToDelete::add);
            }
            for (var file : filesToDelete) {
                deleteWhenReleased(file);
            }
        }
    }

    private static void deleteWhenReleased(Path file) throws IOException {
        FileSystemException failure = null;
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (true) {
            try {
                Files.deleteIfExists(file);
                return;
            } catch (FileSystemException e) {
                if (failure == null) {
                    failure = e;
                }
                if (System.nanoTime() >= deadline) {
                    throw failure;
                }
                try {
                    Thread.sleep(10);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    failure.addSuppressed(interrupted);
                    throw failure;
                }
            }
        }
    }

    @Test(timeout = 30_000)
    public void nativeMemoryRequestsAndBackpressure() throws Exception {
        withCertificate(QuicH3TestSupport::runMemory);
    }

    @Test(timeout = 30_000)
    public void nativeDatagramAndReset() throws Exception {
        withCertificate(QuicH3TestSupport::runDatagramAndReset);
    }

    @Test(timeout = 30_000)
    public void nativeDatagramErrors() throws Exception {
        withCertificate(QuicH3TestSupport::runDatagramErrors);
    }

    @Test(timeout = 30_000)
    public void nativeFlowControl() throws Exception {
        withCertificate(QuicH3TestSupport::runFlowControl);
    }

    @Test(timeout = 60_000)
    public void nativeRealUdpAndWrongAlpn() throws Exception {
        withCertificate(directory -> QuicH3TestSupport.runRealUdp(directory, FDProvider.get().getProvided()));
    }

    @Test(timeout = 30_000)
    public void nativeRequestLifecycle() throws Exception {
        withCertificate(QuicH3TestSupport::runRequestLifecycle);
    }

    @Test(timeout = 30_000)
    public void nativeNoCrossStreamHolBlocking() throws Exception {
        withCertificate(QuicH3TestSupport::runNoCrossStreamHolBlocking);
    }

    @Test(timeout = 30_000)
    public void nativeAdditionalSettingsAndKeepAlive() throws Exception {
        withCertificate(QuicH3TestSupport::runAdditionalSettingsAndKeepAlive);
    }

    @Test(timeout = 60_000)
    public void nativeOfficialClient() throws Exception {
        withCertificate(QuicH3InteropTestSupport::runOfficialClient);
    }

    @Test(timeout = 60_000)
    public void nativeExtendedConnectDatagram() throws Exception {
        withCertificate(QuicH3InteropTestSupport::runExtendedConnectDatagram);
    }

    @Test(timeout = 60_000)
    public void nativeOfficialServer() throws Exception {
        withCertificate(QuicH3InteropTestSupport::runOfficialServer);
    }

    @FunctionalInterface
    private interface CertificateTest {
        void run(Path directory) throws Exception;
    }
}
