package io.vproxy.test.cases;

import io.vproxy.base.quic.QuicConfig;
import io.vproxy.vproxyx.WebSocksProxyAgent;
import io.vproxy.vproxyx.WebSocksProxyServer;
import io.vproxy.vproxyx.websocks.ConfigLoader;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class TestQuicheWebSocks {
    @Test(timeout = 60_000)
    public void tcpProxyHalfCloseControl() throws Exception {
        var directory = Files.createTempDirectory(Path.of("build"), "websocks-tcp-control-");
        ExecutorService clients = Executors.newCachedThreadPool(TestQuicheWebSocks::daemonThread);
        try (var backend = new EchoBackend()) {
            int tcpPort = freeTcpPort();
            try (var server = WebSocksProxyServer.launch(new String[]{
                "listen", Integer.toString(tcpPort),
                "auth", "alice:secret",
                "timeout", "15",
            })) {
                withTcpAgent(directory, tcpPort, socksPort ->
                    assertConcurrentRequests(socksPort, backend, clients));
            }
        } finally {
            clients.shutdownNow();
            deleteDirectory(directory);
        }
    }

    @Test(timeout = 90_000)
    public void nativeProxyRoundTrip() throws Exception {
        requireNative();
        var directory = Files.createTempDirectory(Path.of("build"), "quiche-websocks-");
        ExecutorService clients = Executors.newCachedThreadPool(TestQuicheWebSocks::daemonThread);
        try {
            var cert = directory.resolve("cert.pem");
            var key = directory.resolve("key.pem");
            Files.writeString(cert, TestSSL.TEST_CERT);
            Files.writeString(key, TestSSL.TEST_KEY);
            int tcpPort = freeTcpPort();
            int quicPort = freeUdpPort();
            try (var backend = new EchoBackend();
                 var server = WebSocksProxyServer.launch(new String[]{
                     "listen", Integer.toString(tcpPort),
                     "auth", "alice:secret",
                     "quic", "certpem", cert.toString(), "keypem", key.toString(),
                     "quic-listen", Integer.toString(quicPort),
                     "timeout", "15",
                 })) {
                assertEquals(expectedWorkerCount(), server.workerCount());
                assertNotNull(server.getQuicLoop());
                assertNotNull(server.getQuicLoop().getRunningThread());
                withAgent(directory, quicPort, "secret", false, socksPort ->
                    assertConcurrentRequests(socksPort, backend, clients));
                withAgent(directory, quicPort, "wrong", false, socksPort -> {
                    try {
                        socksRequest(socksPort, "localhost", backend.port(), "must-not-pass".getBytes(StandardCharsets.UTF_8));
                        fail("an invalid WebSocks password was accepted");
                    } catch (IOException expected) {
                    }
                });
            }
        } finally {
            clients.shutdownNow();
            deleteDirectory(directory);
        }
    }

    @Test(timeout = 90_000)
    public void nativeDomainAndCertificateVerification() throws Exception {
        requireNative();
        var directory = Files.createTempDirectory(Path.of("build"), "quiche-websocks-tls-");
        try (var backend = new EchoBackend()) {
            var ca = copyResource(directory, "quic-ca.crt");
            var cert = copyResource(directory, "quic-server.crt");
            var key = copyResource(directory, "quic-server.key");
            var wrongCa = copyResource(directory, "ec.crt");
            int quicPort = freeUdpPort();
            try (var server = WebSocksProxyServer.launch(new String[]{
                "listen", Integer.toString(freeTcpPort()),
                "auth", "alice:secret",
                "quic", "certpem", cert.toString(), "keypem", key.toString(),
                "quic-listen", Integer.toString(quicPort),
                "timeout", "15",
            })) {
                assertNotNull(server.getQuicLoop());
                withAgent(directory, quicPort, "localhost", "secret", true, ca, socksPort ->
                    assertArrayEquals("dns-and-custom-ca".getBytes(StandardCharsets.UTF_8),
                        socksRequest(socksPort, "localhost", backend.port(), "dns-and-custom-ca".getBytes(StandardCharsets.UTF_8))));
                withAgent(directory, quicPort, "127.0.0.1", "secret", true, ca, socksPort ->
                    assertArrayEquals("ip-san".getBytes(StandardCharsets.UTF_8),
                        socksRequest(socksPort, "localhost", backend.port(), "ip-san".getBytes(StandardCharsets.UTF_8))));
                assertEquals(2, backend.accepted.get());
                assertRejected(directory, quicPort, "localhost", true, wrongCa, backend);
                assertRejected(directory, quicPort, "localhost", true, null, backend);
            }

            var wrongCert = copyResource(directory, "quic-wrong-server.crt");
            var wrongKey = copyResource(directory, "quic-wrong-server.key");
            int wrongQuicPort = freeUdpPort();
            try (var server = WebSocksProxyServer.launch(new String[]{
                "listen", Integer.toString(freeTcpPort()),
                "auth", "alice:secret",
                "quic", "certpem", wrongCert.toString(), "keypem", wrongKey.toString(),
                "quic-listen", Integer.toString(wrongQuicPort),
                "timeout", "15",
            })) {
                assertNotNull(server.getQuicLoop());
                assertRejected(directory, wrongQuicPort, "localhost", true, ca, backend);
            }
        } finally {
            deleteDirectory(directory);
        }
    }

    @Test(timeout = 10_000)
    public void configProcessorCloseDoesNotDeadlockWithWorker() throws Exception {
        requireNative();
        var elg = new io.vproxy.base.component.elgroup.EventLoopGroup("r5-test");
        elg.add("worker-0");
        var loop = elg.next().getSelectorEventLoop();
        var processor = new io.vproxy.vproxyx.websocks.ConfigProcessor(
            new io.vproxy.vproxyx.websocks.ConfigLoader(), elg, elg);
        try {
            assertNotNull(processor.getQuicheFDs(loop));
            var workerEntered = new java.util.concurrent.CountDownLatch(1);
            var releaseWorker = new java.util.concurrent.CountDownLatch(1);
            var workerResult = new java.util.concurrent.CompletableFuture<Throwable>();
            loop.runOnLoop(() -> {
                workerEntered.countDown();
                try {
                    releaseWorker.await(5, TimeUnit.SECONDS);
                    processor.getQuicheFDs(loop);
                    workerResult.complete(null);
                } catch (Throwable t) {
                    workerResult.complete(t);
                }
            });
            assertTrue(workerEntered.await(5, TimeUnit.SECONDS));
            var closeFuture = java.util.concurrent.CompletableFuture.runAsync(processor::close);
            Thread.sleep(50);
            releaseWorker.countDown();
            closeFuture.get(5, TimeUnit.SECONDS);
            var err = workerResult.get(5, TimeUnit.SECONDS);
            assertTrue("worker should see closed IOException instead of deadlocking: " + err,
                err instanceof IOException);
        } finally {
            elg.close();
        }
    }

    private static void assertConcurrentRequests(int socksPort, EchoBackend backend, ExecutorService clients) throws Exception {
        var requests = new ArrayList<java.util.concurrent.Future<byte[]>>();
        var payloads = new ArrayList<byte[]>();
        for (int i = 0; i < 4; ++i) {
            var payload = new byte[128 * 1024 + i];
            for (int j = 0; j < payload.length; ++j) {
                payload[j] = (byte) (i + j);
            }
            payloads.add(payload);
            requests.add(clients.submit(() -> socksRequest(socksPort, "localhost", backend.port(), payload)));
        }
        for (int i = 0; i < requests.size(); ++i) {
            assertArrayEquals(payloads.get(i), requests.get(i).get(30, TimeUnit.SECONDS));
        }
        assertEquals(requests.size(), backend.accepted.get());
        assertEquals(requests.size(), backend.completed.get());
        assertEquals(payloads.stream().mapToLong(p -> p.length).sum(), backend.received.get());
        assertNull(backend.failure.get());
    }

    private static void assertRejected(Path directory, int quicPort, String hostname, boolean verifyCertificate,
                                       Path ca, EchoBackend backend) throws Exception {
        int accepted = backend.accepted.get();
        withAgent(directory, quicPort, hostname, "secret", verifyCertificate, ca, socksPort -> {
            try {
                socksRequest(socksPort, "localhost", backend.port(), "must-not-pass".getBytes(StandardCharsets.UTF_8));
                fail("QUIC certificate verification accepted " + hostname);
            } catch (IOException expected) {
            }
        });
        assertEquals(accepted, backend.accepted.get());
    }

    private static Path copyResource(Path directory, String name) throws IOException {
        var target = directory.resolve(name);
        try (var input = TestQuicheWebSocks.class.getResourceAsStream("/ssl/" + name)) {
            assertNotNull(input);
            Files.copy(input, target);
        }
        return target;
    }

    private static int expectedWorkerCount() {
        int threads = Math.min(4, Runtime.getRuntime().availableProcessors());
        return threads > 3 ? threads - 1 : threads;
    }

    private static void withAgent(Path directory, int quicPort, String password,
                                  boolean verifyCertificate, AgentTest test) throws Exception {
        withAgent(directory, quicPort, "localhost", password, verifyCertificate,
            verifyCertificate ? directory.resolve("cert.pem") : null, test);
    }

    private static void withAgent(Path directory, int quicPort, String hostname, String password,
                                  boolean verifyCertificate, Path ca, AgentTest test) throws Exception {
        int socksPort = freeTcpPort();
        var config = Files.createTempFile(directory, "agent-", ".conf");
        var caConfig = ca == null ? "" : "cacerts = " + ca;
        Files.writeString(config, """
            {
            agent {
                socks5.listen = %d
                cert.verify = %s
                strict = true
                timeout = 15
                quic {
                    enabled = true
                    %s
                }
            }
            proxy {
                auth = 'alice:%s'
                hc = false
                groups = [{
                    name = DEFAULT
                    servers = ['websocks:quic://%s:%d']
                    domains = ['localhost']
                }]
            }
            }
            """.formatted(socksPort, verifyCertificate, caConfig, password, hostname, quicPort));
        var loader = new ConfigLoader();
        try {
            loader.load(config.toString());
        } catch (Exception e) {
            throw new Exception("invalid test config:\n" + Files.readString(config), e);
        }
        var agent = new WebSocksProxyAgent();
        agent.setConfigLoader(loader);
        try {
            agent.launch();
            assertEquals(expectedWorkerCount(), agent.getConfigProcessor().workerLoopGroup.list().size());
            test.run(socksPort);
        } finally {
            agent.stop();
        }
    }

    private static void withTcpAgent(Path directory, int serverPort, AgentTest test) throws Exception {
        int socksPort = freeTcpPort();
        var config = Files.createTempFile(directory, "tcp-agent-", ".conf");
        Files.writeString(config, """
            {
            agent {
                socks5.listen = %d
                strict = true
                timeout = 15
            }
            proxy {
                auth = 'alice:secret'
                hc = false
                groups = [{
                    name = DEFAULT
                    servers = ['websocks://localhost:%d']
                    domains = ['localhost']
                }]
            }
            }
            """.formatted(socksPort, serverPort));
        var loader = new ConfigLoader();
        loader.load(config.toString());
        var agent = new WebSocksProxyAgent();
        agent.setConfigLoader(loader);
        try {
            agent.launch();
            test.run(socksPort);
        } finally {
            agent.stop();
        }
    }

    private static byte[] socksRequest(int socksPort, String host, int port, byte[] payload) throws IOException {
        try (var socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", socksPort), 5_000);
            socket.setSoTimeout(15_000);
            var input = socket.getInputStream();
            var output = socket.getOutputStream();
            output.write(new byte[]{5, 1, 0});
            output.flush();
            assertArrayEquals(new byte[]{5, 0}, input.readNBytes(2));
            var hostname = host.getBytes(StandardCharsets.UTF_8);
            assertTrue(hostname.length <= 255);
            var connect = new ByteArrayOutputStream();
            connect.write(new byte[]{5, 1, 0, 3, (byte) hostname.length});
            connect.write(hostname);
            connect.write(port >>> 8);
            connect.write(port);
            output.write(connect.toByteArray());
            output.flush();
            var response = readExactly(input, 4);
            if (response[0] != 5 || response[1] != 0) {
                throw new IOException("SOCKS5 proxy rejected the request: " + (response[1] & 0xff));
            }
            int addressLength = switch (response[3]) {
                case 1 -> 4;
                case 3 -> readExactly(input, 1)[0] & 0xff;
                case 4 -> 16;
                default -> throw new IOException("invalid SOCKS5 response address type: " + response[3]);
            };
            readExactly(input, addressLength + 2);
            output.write(payload);
            output.flush();
            socket.shutdownOutput();
            var result = readExactly(input, payload.length);
            assertArrayEquals(payload, result);
            assertEquals("proxy did not propagate EOF after returning the complete response", -1, input.read());
            return result;
        }
    }

    private static byte[] readExactly(java.io.InputStream input, int length) throws IOException {
        var result = input.readNBytes(length);
        if (result.length != length) {
            throw new EOFException("expected " + length + " bytes, got " + result.length);
        }
        return result;
    }

    private static final class EchoBackend implements AutoCloseable {
        final ServerSocket listener;
        final ExecutorService executor = Executors.newCachedThreadPool(TestQuicheWebSocks::daemonThread);
        final AtomicInteger accepted = new AtomicInteger();
        final AtomicInteger completed = new AtomicInteger();
        final AtomicLong received = new AtomicLong();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final CompletableFuture<Void> done = new CompletableFuture<>();

        EchoBackend() throws IOException {
            listener = new ServerSocket();
            listener.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
            executor.submit(() -> {
                try {
                    while (!listener.isClosed()) {
                        var socket = listener.accept();
                        accepted.incrementAndGet();
                        executor.submit(() -> echo(socket));
                    }
                    done.complete(null);
                } catch (Throwable t) {
                    if (listener.isClosed()) {
                        done.complete(null);
                    } else {
                        failure.set(t);
                        done.completeExceptionally(t);
                    }
                }
            });
        }

        int port() {
            return listener.getLocalPort();
        }

        private void echo(Socket socket) {
            try (socket) {
                var input = socket.getInputStream().readAllBytes();
                received.addAndGet(input.length);
                socket.getOutputStream().write(input);
                socket.getOutputStream().flush();
                completed.incrementAndGet();
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
            }
        }

        @Override
        public void close() throws Exception {
            listener.close();
            done.get(5, TimeUnit.SECONDS);
            executor.shutdownNow();
        }
    }

    private static Thread daemonThread(Runnable runnable) {
        var thread = new Thread(runnable, "quiche-websocks-test");
        thread.setDaemon(true);
        return thread;
    }

    private static int freeTcpPort() throws IOException {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static int freeUdpPort() throws IOException {
        try (var socket = new DatagramSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static void requireNative() {
        if (Boolean.getBoolean("vproxy.test.quiche.required")) {
            assertTrue("quiche native library is required", QuicConfig.isNativeSupported());
        } else {
            assumeTrue(QuicConfig.isNativeSupported());
        }
    }

    private static void deleteDirectory(Path directory) throws IOException {
        try (var files = Files.list(directory)) {
            for (var file : files.toList()) {
                Files.deleteIfExists(file);
            }
        }
        Files.deleteIfExists(directory);
    }

    @FunctionalInterface
    private interface AgentTest {
        void run(int socksPort) throws Exception;
    }
}
