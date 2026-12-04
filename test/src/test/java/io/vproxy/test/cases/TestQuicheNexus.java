package io.vproxy.test.cases;

import io.vproxy.base.connection.NetEventLoop;
import io.vproxy.base.quic.QuicConfig;
import io.vproxy.base.selector.Handler;
import io.vproxy.base.selector.HandlerContext;
import io.vproxy.base.quic.QuicConnection;
import io.vproxy.base.quic.QuicEndpoint;
import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.base.selector.wrap.quic.QuicheFDs;
import io.vproxy.base.util.thread.VProxyThread;
import io.vproxy.vfd.EventSet;
import io.vproxy.vfd.FDProvider;
import io.vproxy.vfd.SocketFD;
import io.vproxy.vfd.IPPort;
import io.vproxy.vproxyx.nexus.*;
import io.vproxy.vproxyx.nexus.entity.PeerAddressInfo;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.BindException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class TestQuicheNexus {
    @Test(timeout = 45_000)
    public void nativeMutualTlsAndProxy() throws Exception {
        requireNative();
        var directory = Files.createTempDirectory(Path.of("build"), "quiche-nexus-");
        var selector = SelectorEventLoop.open();
        var backendPool = Executors.newSingleThreadExecutor(r -> {
            var thread = new Thread(r, "quiche-nexus-backend");
            thread.setDaemon(true);
            return thread;
        });
        NexusPeer clientPeer = null;
        try {
            var certificate = directory.resolve("cert.pem");
            var privateKey = directory.resolve("key.pem");
            try (var input = TestQuicheNexus.class.getResourceAsStream("/ssl/ec.crt")) {
                assertNotNull(input);
                Files.copy(input, certificate, StandardCopyOption.REPLACE_EXISTING);
            }
            try (var input = TestQuicheNexus.class.getResourceAsStream("/ssl/ec.key")) {
                assertNotNull(input);
                Files.copy(input, privateKey, StandardCopyOption.REPLACE_EXISTING);
            }
            var wrongCertificate = directory.resolve("wrong-cert.pem");
            var wrongKey = directory.resolve("wrong-key.pem");
            try (var input = TestQuicheNexus.class.getResourceAsStream("/ssl/quic-server.crt")) {
                assertNotNull(input);
                Files.copy(input, wrongCertificate, StandardCopyOption.REPLACE_EXISTING);
            }
            try (var input = TestQuicheNexus.class.getResourceAsStream("/ssl/quic-server.key")) {
                assertNotNull(input);
                Files.copy(input, wrongKey, StandardCopyOption.REPLACE_EXISTING);
            }

            selector.loop(r -> VProxyThread.create(r, "quiche-nexus-test"));
            var loop = new NetEventLoop(selector);
            var serverNexus = new Nexus();
            serverNexus.setSelfNode(new NexusNode("server", null));
            var clientNexus = new Nexus();
            clientNexus.setSelfNode(new NexusNode("client", null));
            QuicheFDs.ConfigFactory configFactory = () -> new QuicConfig()
                .setApplicationProtocols(List.of(NexusContext.ALPN))
                .setVerifyPeer(true)
                .loadCertificateChain(certificate.toString())
                .loadPrivateKey(privateKey.toString())
                .loadVerifyLocations(certificate.toString());
            var server = call(selector, () -> {
                var config = configFactory.create();
                try {
                    return QuicEndpoint.bind(selector, FDProvider.get().getProvided(),
                        new IPPort("127.0.0.1", 0), config, true);
                } catch (Throwable t) {
                    config.close();
                    throw t;
                }
            });
            var nctx = new NexusContext("server", serverNexus, new ResHolder(), loop, configFactory, server, false);
            var clientNctx = new NexusContext("client", clientNexus, new ResHolder(), loop, configFactory, null, false);
            call(selector, () -> server.setConnectionListener(new NexusQuicListenerCallback(nctx)));

            assertConnectionRejected(selector, server, serverNexus, new QuicConfig()
                .setApplicationProtocols(List.of(NexusContext.ALPN))
                .setVerifyPeer(true)
                .loadVerifyLocations(certificate.toString()));
            assertConnectionRejected(selector, server, serverNexus, new QuicConfig()
                .setApplicationProtocols(List.of(NexusContext.ALPN))
                .setVerifyPeer(true)
                .loadCertificateChain(wrongCertificate.toString())
                .loadPrivateKey(wrongKey.toString())
                .loadVerifyLocations(certificate.toString()));

            int localPort;
            try (var socket = new DatagramSocket(0)) {
                localPort = socket.getLocalPort();
            }
            clientPeer = NexusPeer.create(clientNctx, new PeerAddressInfo(server.getLocalAddress(), localPort));
            clientPeer.start();
            var peer = clientPeer;
            await(() -> peer.isInitialized(), "Nexus control streams were not initialized");
            assertSame(peer, clientNexus.getNode("server").peer);
            var serverPeer = serverNexus.getNode("client").peer;
            assertNotNull(serverPeer);
            assertTrue(serverPeer.isInitialized());
            call(selector, () -> {
                assertEquals(localPort, peer.getQuicConnection().getLocalAddress().getPort());
                assertEquals(localPort, serverPeer.getQuicConnection().getPeerAddress().getPort());
                assertNotNull(peer.getQuicConnection().peerCertificate());
                assertNotNull(serverPeer.getQuicConnection().peerCertificate());
            });

            try (var backendListener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                var payload = new byte[128 * 1024 + 17];
                for (int i = 0; i < payload.length; ++i) {
                    payload[i] = (byte) (i * 31 + 7);
                }
                var backendResult = backendPool.submit(() -> {
                    try (var socket = backendListener.accept()) {
                        var received = socket.getInputStream().readAllBytes();
                        socket.getOutputStream().write(received);
                        socket.getOutputStream().flush();
                        return received;
                    }
                });
                var proxy = new ProxyRequest(new IPPort("127.0.0.1", backendListener.getLocalPort()), payload);
                call(selector, () -> {
                    var fd = peer.openStream();
                    fd.connect(server.getLocalAddress());
                    selector.add(fd, EventSet.write(), null, proxy);
                });
                try {
                    proxy.done.get(15, TimeUnit.SECONDS);
                } catch (TimeoutException e) {
                    throw new AssertionError("Nexus proxy timed out: responseBytes=" + proxy.received.size() +
                        ", responseComplete=" + proxy.responseComplete + ", eof=" + proxy.eof +
                        ", backendDone=" + backendResult.isDone() +
                        ", backendBytes=" + (backendResult.isDone() ?
                        backendResult.get(0, TimeUnit.NANOSECONDS).length : -1) +
                        ", failure=" + proxy.failure.get(), e);
                }
                assertNull(proxy.failure.get());
                assertTrue(proxy.responseComplete);
                assertTrue(proxy.eof);
                assertArrayEquals(payload, proxy.responsePayload());
                assertArrayEquals(payload, backendResult.get(5, TimeUnit.SECONDS));
            }

            var oldConnection = peer.getQuicConnection();
            long reconnectStarted = System.nanoTime();
            call(selector, server::shutdown);
            await(() -> !peer.isInitialized(), "Nexus peer did not leave after server shutdown");
            await(() -> clientNexus.getNode("server") == null && serverNexus.getNode("client") == null,
                "Nexus topology retained a closed peer");
            int serverPort = server.getLocalAddress().getPort();
            call(selector, server::close);
            assertTrue(server.isClosed());
            assertEquals(0, server.connectionCount());
            assertEquals(0, server.connectionIdCount());

            var restarted = call(selector, () -> {
                var config = configFactory.create();
                try {
                    return QuicEndpoint.bind(selector, FDProvider.get().getProvided(),
                        new IPPort("127.0.0.1", serverPort), config, true);
                } catch (Throwable t) {
                    config.close();
                    throw t;
                }
            });
            var restartedNctx = new NexusContext("server", serverNexus, new ResHolder(), loop, configFactory, restarted, false);
            call(selector, () -> restarted.setConnectionListener(new NexusQuicListenerCallback(restartedNctx)));
            await(() -> peer.isInitialized(), "Nexus did not reconnect after server restart");
            long reconnectMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - reconnectStarted);
            assertTrue("Nexus reconnected too early: " + reconnectMillis + "ms", reconnectMillis >= 4_000);
            var reconnectedServerPeer = serverNexus.getNode("client").peer;
            assertNotNull(reconnectedServerPeer);
            assertTrue(reconnectedServerPeer.isInitialized());
            assertNotSame(oldConnection, peer.getQuicConnection());
            call(selector, () -> {
                assertEquals(localPort, peer.getQuicConnection().getLocalAddress().getPort());
                assertNotNull(peer.getQuicConnection().peerCertificate());
                assertNotNull(reconnectedServerPeer.getQuicConnection().peerCertificate());
                assertEquals(1, restarted.connectionCount());
            });
            awaitOnLoop(selector, () -> restarted.pendingPacketCount() == 0,
                "restarted Nexus server retained queued packets");
            call(selector, restarted::close);
            assertEquals(0, restarted.connectionCount());
            assertEquals(0, restarted.connectionIdCount());

            clientPeer.close();
            clientPeer = null;
            assertPeerResourcesClosed(peer, localPort);
            assertNull(clientNexus.getNode("server"));
        } finally {
            if (clientPeer != null) {
                clientPeer.close();
            }
            call(selector, () -> {
            });
            selector.close();
            backendPool.shutdownNow();
            try (var files = Files.list(directory)) {
                for (var file : files.toList()) {
                    Files.deleteIfExists(file);
                }
            }
            Files.deleteIfExists(directory);
        }
    }

    private static void assertConnectionRejected(SelectorEventLoop selector, QuicEndpoint server, Nexus nexus,
                                                 QuicConfig config) throws Exception {
        var endpointRef = new AtomicReference<QuicEndpoint>();
        try {
            var connection = call(selector, () -> {
                var endpoint = QuicEndpoint.bind(selector, FDProvider.get().getProvided(),
                    new IPPort("127.0.0.1", 0), config, false);
                endpointRef.set(endpoint);
                return endpoint.connect("localhost", server.getLocalAddress());
            });
            awaitOnLoop(selector, () -> connection.isClosed(), "untrusted QUIC connection was not closed");
            assertNull(nexus.getNode("client"));
            awaitOnLoop(selector, () -> server.connectionCount() == 0,
                "rejected QUIC connection remains on the server");
        } finally {
            if (endpointRef.get() != null) {
                call(selector, () -> endpointRef.get().close());
            } else {
                config.close();
            }
        }
    }

    private static void awaitOnLoop(SelectorEventLoop selector, BooleanSupplier condition, String message) throws Exception {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (call(selector, condition::getAsBoolean)) {
                return;
            }
            Thread.sleep(10);
        }
        fail(message);
    }

    private static void await(BooleanSupplier condition, String message) throws InterruptedException {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(10);
        }
        fail(message);
    }

    private static final class ProxyRequest implements Handler<SocketFD> {
        final byte[] payload;
        final ByteArrayOutputStream received = new ByteArrayOutputStream();
        final CompletableFuture<Void> done = new CompletableFuture<>();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final ByteBuffer requestOutput;
        final ByteBuffer payloadOutput;
        int responseEnd;
        boolean responseComplete;
        boolean outputShutdown;
        boolean eof;

        ProxyRequest(IPPort target, byte[] payload) {
            this.payload = payload;
            requestOutput = ByteBuffer.wrap(("CONNECT " + target.formatToIPPortString() + " HTTP/1.1\r\n" +
                "Host: localhost\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            payloadOutput = ByteBuffer.wrap(payload);
        }

        @Override
        public void connected(HandlerContext<SocketFD> ctx) {
            try {
                assertTrue(ctx.getChannel().finishConnect());
                writeRequest(ctx);
            } catch (Throwable t) {
                fail(ctx, t);
            }
        }

        private void writeRequest(HandlerContext<SocketFD> ctx) throws IOException {
            var fd = ctx.getChannel();
            while (requestOutput.hasRemaining()) {
                if (fd.write(requestOutput) == 0) {
                    return;
                }
            }
            ctx.modify(responseComplete ? EventSet.readwrite() : EventSet.read());
        }

        @Override
        public void readable(HandlerContext<SocketFD> ctx) {
            try {
                var fd = ctx.getChannel();
                var buffer = ByteBuffer.allocate(16 * 1024);
                while (true) {
                    int count = fd.read(buffer);
                    if (count < 0) {
                        eof = true;
                        break;
                    }
                    if (count == 0) {
                        break;
                    }
                    received.write(buffer.array(), 0, count);
                    buffer.clear();
                }
                if (!responseComplete) {
                    responseEnd = headerEnd(received.toByteArray());
                    if (responseEnd >= 0) {
                        var headers = new String(received.toByteArray(), 0, responseEnd, StandardCharsets.ISO_8859_1);
                        assertTrue(headers, headers.startsWith("HTTP/1.1 200 "));
                        assertTrue(headers, headers.toLowerCase().contains("content-length: 6"));
                        if (received.size() >= responseEnd + 6) {
                            assertEquals("server", new String(received.toByteArray(), responseEnd, 6, StandardCharsets.UTF_8));
                            responseComplete = true;
                            ctx.addOps(EventSet.write());
                        }
                    }
                }
                if (responseComplete) {
                    var response = received.toByteArray();
                    assertTrue("Nexus proxy returned too many bytes: " + response.length,
                        response.length <= responseEnd + 6 + payload.length);
                    for (int i = responseEnd + 6; i < response.length; ++i) {
                        assertEquals("response mismatch at " + (i - responseEnd - 6),
                            payload[i - responseEnd - 6], response[i]);
                    }
                }
                if (eof) {
                    if (!responseComplete || received.size() != responseEnd + 6 + payload.length) {
                        throw new IOException("Nexus proxy closed before returning the complete response");
                    }
                    done.complete(null);
                    ctx.getChannel().close();
                }
            } catch (Throwable t) {
                fail(ctx, t);
            }
        }

        @Override
        public void writable(HandlerContext<SocketFD> ctx) {
            try {
                if (requestOutput.hasRemaining()) {
                    writeRequest(ctx);
                    return;
                }
                if (!responseComplete) {
                    ctx.rmOps(EventSet.write());
                    return;
                }
                var fd = ctx.getChannel();
                while (payloadOutput.hasRemaining()) {
                    if (fd.write(payloadOutput) == 0) {
                        return;
                    }
                }
                if (!outputShutdown) {
                    fd.shutdownOutput();
                    outputShutdown = true;
                }
                ctx.modify(EventSet.read());
            } catch (Throwable t) {
                fail(ctx, t);
            }
        }

        @Override
        public void removed(HandlerContext<SocketFD> ctx) {
            if (!done.isDone()) {
                fail(new IOException("Nexus proxy stream was removed before completion"));
            }
        }

        @Override
        public void accept(HandlerContext<SocketFD> ctx) {
        }

        byte[] responsePayload() {
            return Arrays.copyOfRange(received.toByteArray(), responseEnd + 6, received.size());
        }

        private void fail(HandlerContext<SocketFD> ctx, Throwable t) {
            try {
                ctx.getChannel().close();
            } catch (IOException closeError) {
                t.addSuppressed(closeError);
            }
            fail(t);
        }

        private void fail(Throwable t) {
            failure.compareAndSet(null, t);
            done.completeExceptionally(t);
        }

        private static int headerEnd(byte[] bytes) {
            for (int i = 0; i + 3 < bytes.length; ++i) {
                if (bytes[i] == '\r' && bytes[i + 1] == '\n' && bytes[i + 2] == '\r' && bytes[i + 3] == '\n') {
                    return i + 4;
                }
            }
            return -1;
        }
    }

    private static <T> T call(SelectorEventLoop loop, Callable<T> task) throws Exception {
        var future = new CompletableFuture<T>();
        loop.runOnLoop(() -> {
            try {
                future.complete(task.call());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        return future.get(5, TimeUnit.SECONDS);
    }

    private static void call(SelectorEventLoop loop, ExceptionRunnable task) throws Exception {
        call(loop, () -> {
            task.run();
            return null;
        });
    }

    private static void assertPeerResourcesClosed(NexusPeer peer, int localPort) throws Exception {
        call(peer.nctx.loop.getSelectorEventLoop(), () -> {
            var periodic = NexusPeer.class.getDeclaredField("periodicEvent");
            periodic.setAccessible(true);
            assertNull(periodic.get(peer));
            var endpoint = NexusPeer.class.getDeclaredField("clientEndpoint");
            endpoint.setAccessible(true);
            assertNull(endpoint.get(peer));
        });
        assertNull(peer.getQuicConnection());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (true) {
            try (var socket = new DatagramSocket(null)) {
                socket.setReuseAddress(false);
                socket.bind(new IPPort("127.0.0.1", localPort).toInetSocketAddress());
                break;
            } catch (BindException e) {
                if (System.nanoTime() >= deadline) {
                    throw e;
                }
                Thread.sleep(10);
            }
        }
    }

    @FunctionalInterface
    private interface ExceptionRunnable {
        void run() throws Exception;
    }

    private static void requireNative() {
        if (Boolean.getBoolean("vproxy.test.quiche.required")) {
            assertEquals("0.30.1", QuicConfig.nativeVersion());
        } else {
            assumeTrue(QuicConfig.isNativeSupported());
        }
    }
}
