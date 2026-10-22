package io.vproxy.test.cases;

import io.vproxy.base.util.ringbuffer.ssl.VSSLContext;
import io.vproxy.component.ssl.CertKey;
import io.vproxy.util.CoreUtils;
import io.vproxy.vproxyx.websocks.ssl.AutoSignSSLContextHolder;
import io.vproxy.vproxyx.websocks.ssl.BuiltinAutoSignCA;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.net.ssl.*;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.InvalidKeyException;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class TestCertKey {
    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private String fixture(String name) throws Exception {
        var path = temporaryFolder.newFile(name).toPath();
        try (var in = TestCertKey.class.getResourceAsStream("/ssl/" + name)) {
            assertNotNull(in);
            Files.write(path, in.readAllBytes());
        }
        return path.toString();
    }

    @Test
    public void leafKeyPairValidation() throws Exception {
        for (String algorithm : List.of("RSA", "EC")) {
            String name = algorithm.toLowerCase(Locale.ROOT);
            var certFile = fixture(name + ".crt");
            var correct = CoreUtils.readCertKeyFromFile(name, new String[]{certFile}, fixture(name + ".key"));
            correct.validate();
            var generator = KeyPairGenerator.getInstance(algorithm);
            if (algorithm.equals("EC")) {
                try (var input = Files.newInputStream(Path.of(certFile))) {
                    var cert = CertificateFactory.getInstance("X.509").generateCertificate(input);
                    generator.initialize(((ECPublicKey) cert.getPublicKey()).getParams());
                }
            } else {
                generator.initialize(2048);
            }
            var other = generator.generateKeyPair().getPrivate();
            String pem = "-----BEGIN PRIVATE KEY-----\n" + Base64.getEncoder().encodeToString(other.getEncoded())
                + "\n-----END PRIVATE KEY-----";
            var mismatch = new CertKey("wrong-" + name, correct.certs, pem);
            try {
                mismatch.validate();
                fail("accepted unrelated " + algorithm + " key");
            } catch (InvalidKeyException expected) {
                assertTrue(expected.getMessage().contains(mismatch.alias));
            }
        }
    }

    @Test
    public void unsupportedPkcs8AlgorithmIsRejected() throws Exception {
        var dir = temporaryFolder.newFolder("unsupported-algorithm").toPath();
        var key = dir.resolve("ed25519.key");
        var cert = dir.resolve("ed25519.crt");
        var process = new ProcessBuilder("openssl", "req", "-x509", "-newkey", "ed25519", "-nodes",
            "-subj", "/CN=localhost", "-keyout", key.toString(), "-out", cert.toString()).start();
        assertEquals(new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8), 0, process.waitFor());
        try {
            new CertKey("ed25519", new String[]{Files.readString(cert)}, Files.readString(key)).validate();
            fail("expected an unsupported leaf algorithm");
        } catch (InvalidKeyException expected) {
            assertTrue(expected.getMessage().contains("unsupported leaf public key algorithm"));
        }
    }

    @Test
    public void ecdsaPem() throws Exception {
        var ck = CoreUtils.readCertKeyFromFile("ec", new String[]{fixture("ec.crt")}, fixture("ec.key"));
        verify(ck, "EC");
    }

    @Test
    public void rsaSignedByEcCa() throws Exception {
        var ck = CoreUtils.readCertKeyFromFile("rsa-ec", new String[]{fixture("rsa.crt"), fixture("ec.crt")}, fixture("rsa.key"));
        var store = KeyStore.getInstance("JKS");
        store.load(null);
        var chain = ck.setInto(store);
        assertEquals("SHA256withECDSA", chain[0].getSigAlgName());
        chain[0].verify(chain[1].getPublicKey());
        verify(ck, "RSA");
    }

    @Test
    public void existingRsa() throws Exception {
        verify(new CertKey("rsa", new String[]{TestSSL.TEST_CERT}, TestSSL.TEST_KEY), "RSA");
    }

    @Test
    public void rsaPkcs1Pem() throws Exception {
        verify(CoreUtils.readCertKeyFromFile("pkcs1", new String[]{fixture("rsa.crt")}, fixture("rsa-pkcs1.key")), "RSA");
    }

    @Test
    public void ecSec1Pem() throws Exception {
        verify(CoreUtils.readCertKeyFromFile("sec1", new String[]{fixture("ec.crt")}, fixture("ec-sec1.key")), "EC");
    }

    @Test
    public void ecSec1WithoutParameters() throws Exception {
        String pem = Files.readString(java.nio.file.Path.of(fixture("ec-sec1.key")));
        byte[] sec1 = java.util.Base64.getDecoder().decode(pem
            .replace("-----BEGIN EC PRIVATE KEY-----", "")
            .replace("-----END EC PRIVATE KEY-----", "").replaceAll("\\s", ""));
        // P-256 fixture: short-form sequence, version 1, then 32-byte scalar.
        assertEquals(0x04, sec1[5]);
        assertEquals(32, sec1[6]);
        byte[] scalarOnly = java.util.Arrays.copyOf(sec1, 39);
        scalarOnly[1] = 37;
        String key = "-----BEGIN EC PRIVATE KEY-----\n"
            + java.util.Base64.getEncoder().encodeToString(scalarOnly)
            + "\n-----END EC PRIVATE KEY-----\n";
        verify(new CertKey("sec1-no-params", new String[]{Files.readString(java.nio.file.Path.of(fixture("ec.crt")))}, key), "EC");
    }

    @Test(expected = java.security.spec.InvalidKeySpecException.class)
    public void ecSec1WrongCurve() throws Exception {
        String pem = Files.readString(java.nio.file.Path.of(fixture("ec-sec1.key")));
        byte[] sec1 = java.util.Base64.getDecoder().decode(pem
            .replace("-----BEGIN EC PRIVATE KEY-----", "")
            .replace("-----END EC PRIVATE KEY-----", "").replaceAll("\\s", ""));
        assertEquals(0xa0, sec1[39] & 0xff);
        assertEquals(7, sec1[50]); // last byte of prime256v1 OID
        sec1[50] = 8;
        new CertKey("wrong-curve", new String[]{Files.readString(java.nio.file.Path.of(fixture("ec.crt")))},
            "-----BEGIN EC PRIVATE KEY-----\n" + java.util.Base64.getEncoder().encodeToString(sec1)
                + "\n-----END EC PRIVATE KEY-----").validate();
    }

    @Test(expected = java.security.spec.InvalidKeySpecException.class)
    public void truncatedSec1() throws Exception {
        new CertKey("truncated", new String[]{Files.readString(java.nio.file.Path.of(fixture("ec.crt")))},
            "-----BEGIN EC PRIVATE KEY-----\nMP8=\n-----END EC PRIVATE KEY-----").validate();
    }

    @Test
    public void mixedPemKeysRejected() throws Exception {
        String rsa = fixture("rsa-pkcs1.key");
        String ec = fixture("ec-sec1.key");
        Files.writeString(java.nio.file.Path.of(rsa), Files.readString(java.nio.file.Path.of(rsa))
            + Files.readString(java.nio.file.Path.of(ec)));
        try {
            CoreUtils.readCertKeyFromFile("multiple", new String[]{fixture("rsa.crt")}, rsa);
            fail("multiple private keys must be rejected");
        } catch (Exception e) {
            assertTrue(e.getMessage().contains("multiple keys"));
        }
    }

    @Test(expected = java.security.spec.InvalidKeySpecException.class)
    public void encryptedPemRejected() throws Exception {
        new CertKey("encrypted", new String[]{TestSSL.TEST_CERT},
            "-----BEGIN ENCRYPTED PRIVATE KEY-----\nAA==\n-----END ENCRYPTED PRIVATE KEY-----").validate();
    }

    @Test
    public void builtinAutoSignCA() throws Exception {
        var files = BuiltinAutoSignCA.install(temporaryFolder.newFolder("ca material"));
        var ck = CoreUtils.readCertKeyFromFile("builtin-ca", new String[]{files[0].getAbsolutePath()}, files[1].getAbsolutePath());
        var store = KeyStore.getInstance("JKS");
        store.load(null);
        var certificate = ck.setInto(store)[0];
        assertEquals("EC", store.getKey("key:builtin-ca", "changeit".toCharArray()).getAlgorithm());
        assertEquals("EC", certificate.getPublicKey().getAlgorithm());
        assertTrue("signing certificate must be a CA", certificate.getBasicConstraints() >= 0);
        if (certificate.getKeyUsage() != null) {
            assertTrue("CA must permit certificate signing", certificate.getKeyUsage()[5]);
        }
        var signature = Signature.getInstance("SHA256withECDSA");
        signature.initSign((java.security.PrivateKey) store.getKey("key:builtin-ca", "changeit".toCharArray()));
        byte[] message = "vproxy builtin CA key-pair test".getBytes(StandardCharsets.UTF_8);
        signature.update(message);
        byte[] signed = signature.sign();
        signature.initVerify(certificate.getPublicKey());
        signature.update(message);
        assertTrue("built-in CA private key must match its certificate", signature.verify(signed));
        X509Certificate[] chain;
        try (var in = Files.newInputStream(files[2].toPath())) {
            chain = CertificateFactory.getInstance("X.509").generateCertificates(in).toArray(new X509Certificate[0]);
        }
        assertTrue(chain.length > 0);
        // A TLS chain may omit its root, but adjacent certificates must form a path.
        for (int i = 0; i < chain.length - 1; ++i) {
            assertEquals("bundled certificate " + (i + 1) + " must be issued by certificate " + (i + 2),
                chain[i + 1].getSubjectX500Principal(), chain[i].getIssuerX500Principal());
            chain[i].verify(chain[i + 1].getPublicKey());
        }
    }

    @Test
    public void ownedDirectoryCleanupRemovesNestedFiles() throws Exception {
        var parent = temporaryFolder.newFolder("cleanup").toPath();
        var owned = Files.createDirectory(parent.resolve("owned"));
        var nested = Files.createDirectories(owned.resolve("ca/chain"));
        Files.writeString(nested.resolve("fixture"), "data");
        var external = Files.writeString(parent.resolve("keep"), "data");
        io.vproxy.vproxyx.websocks.ssl.AutoSignDirectory.clean(owned);
        assertFalse(Files.exists(owned));
        assertTrue(Files.exists(external));
    }

    // Integration test: requires openssl, rm and mv on the Java process PATH,
    // just like the production auto-sign implementation. Do not silently skip failures.
    @Test
    public void signsRsaCertificateAndLoadsChain() throws Exception {
        var directory = temporaryFolder.newFolder("auto sign");
        var files = BuiltinAutoSignCA.install(directory);
        var holder = new AutoSignSSLContextHolder(files[0].getAbsolutePath(), files[1].getAbsolutePath(),
            directory, files[2].getAbsolutePath());
        String domain = "builtin-ca-test.example.test";
        var context = holder.choose(domain);
        assertNotNull("actual OpenSSL auto-sign and SSLContext loading must succeed", context);
        assertSame("second request should reuse the cached context", context, holder.choose(domain));

        var certPath = directory.toPath().resolve(domain + ".crt");
        var keyPath = directory.toPath().resolve(domain + ".key");
        var ck = CoreUtils.readCertKeyFromFile("signed", new String[]{certPath.toString()}, keyPath.toString());
        var store = KeyStore.getInstance("JKS");
        store.load(null);
        var chain = ck.setInto(store);
        int caChainSize;
        try (var in = Files.newInputStream(files[2].toPath())) {
            caChainSize = CertificateFactory.getInstance("X.509").generateCertificates(in).size();
        }
        assertEquals("generated leaf must be followed by the complete bundled chain", caChainSize + 1, chain.length);
        var leaf = chain[0];
        assertEquals("RSA", leaf.getPublicKey().getAlgorithm());
        assertEquals("RSA", store.getKey("key:signed", "changeit".toCharArray()).getAlgorithm());
        assertEquals("SHA256withECDSA", leaf.getSigAlgName());
        assertEquals(-1, leaf.getBasicConstraints());
        assertTrue(leaf.getSubjectAlternativeNames().contains(List.of(2, domain)));
        leaf.checkValidity();
        assertEquals(chain[1].getSubjectX500Principal(), leaf.getIssuerX500Principal());
        leaf.verify(chain[1].getPublicKey());
        assertNotNull(ck.buildSSLContext());
    }

    @Test(expected = java.security.spec.InvalidKeySpecException.class)
    public void incompatiblePrivateKey() throws Exception {
        CoreUtils.readCertKeyFromFile("mismatch", new String[]{fixture("ec.crt")}, fixture("rsa.key"));
    }

    @Test
    public void builtinCaWithJdkTrustStore() throws Exception {
        var directory = temporaryFolder.newFolder("jdk trust auto sign");
        var files = BuiltinAutoSignCA.install(directory);
        var holder = new AutoSignSSLContextHolder(files[0].getAbsolutePath(), files[1].getAbsolutePath(),
            directory, files[2].getAbsolutePath());
        String domain = "builtin-ca-test.example.test";
        var serverContext = holder.choose(domain);
        assertNotNull("actual auto-sign must succeed", serverContext);
        X509Certificate leaf;
        try (var in = Files.newInputStream(directory.toPath().resolve(domain + ".crt"))) {
            leaf = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in);
        }

        // Load only the running JDK's bundled roots, ignoring user trust-store overrides.
        var cacerts = java.nio.file.Path.of(System.getProperty("java.home"), "lib", "security", "cacerts");
        var trustStore = KeyStore.getInstance(cacerts.toFile(), "changeit".toCharArray());
        var tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trustStore);
        var clientContext = SSLContext.getInstance("TLS");
        clientContext.init(null, tmf.getTrustManagers(), null);
        System.out.println("JDK " + System.getProperty("java.runtime.version") + ", trust store: " + cacerts);
        handshake(serverContext, leaf, clientContext, domain);
    }

    private void verify(CertKey ck, String algorithm) throws Exception {
        ck.validate();
        var store = KeyStore.getInstance("JKS");
        store.load(null);
        var chain = ck.setInto(store);
        assertEquals(algorithm, store.getKey("key:" + ck.alias, "changeit".toCharArray()).getAlgorithm());
        assertEquals(algorithm, chain[0].getPublicKey().getAlgorithm());

        // Exercise both context construction paths used by TLS servers and SNI relay.
        handshake(ck.buildSSLContext(), chain[0]);
        var contexts = new VSSLContext();
        ck.setInto(contexts);
        handshake(contexts.sslContextHolder.choose("localhost"), chain[0]);
    }

    private void handshake(SSLContext serverContext, java.security.cert.X509Certificate certificate) throws Exception {
        var trustStore = KeyStore.getInstance("JKS");
        trustStore.load(null);
        trustStore.setCertificateEntry("server", certificate);
        var tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trustStore);
        var clientContext = SSLContext.getInstance("TLS");
        clientContext.init(null, tmf.getTrustManagers(), null);

        handshake(serverContext, certificate, clientContext, null);
    }

    private void handshake(SSLContext serverContext, X509Certificate certificate,
                           SSLContext clientContext, String hostname) throws Exception {
        try (var server = (SSLServerSocket) serverContext.getServerSocketFactory()
            .createServerSocket(0, 1, InetAddress.getLoopbackAddress());
             var executor = Executors.newSingleThreadExecutor()) {
            server.setSoTimeout(5_000);
            server.setEnabledProtocols(new String[]{"TLSv1.2"});
            var response = executor.submit(() -> {
                try (var socket = (SSLSocket) server.accept()) {
                    socket.setSoTimeout(5_000);
                    socket.startHandshake();
                    int request = socket.getInputStream().read();
                    socket.getOutputStream().write(request + 1);
                    return request;
                }
            });
            // Connect locally while retaining the signed DNS name for SNI and HTTPS verification.
            try (var tcp = new java.net.Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
                 var client = (SSLSocket) clientContext.getSocketFactory()
                     .createSocket(tcp, hostname == null ? "localhost" : hostname, server.getLocalPort(), true)) {
                client.setSoTimeout(5_000);
                client.setEnabledProtocols(new String[]{"TLSv1.2"});
                if (hostname != null) {
                    var parameters = client.getSSLParameters();
                    parameters.setEndpointIdentificationAlgorithm("HTTPS");
                    client.setSSLParameters(parameters);
                }
                client.startHandshake();
                assertEquals(certificate, client.getSession().getPeerCertificates()[0]);
                client.getOutputStream().write(41);
                assertEquals(42, client.getInputStream().read());
            }
            assertEquals(Integer.valueOf(41), response.get(5, TimeUnit.SECONDS));
        }
    }
}
