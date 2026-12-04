package io.vproxy.base.quic;

import io.vproxy.base.selector.Handler;
import io.vproxy.base.selector.HandlerContext;
import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.base.selector.wrap.quic.QuicheFDs;
import io.vproxy.base.selector.wrap.quic.QuicheListenerServerSocketFD;
import io.vproxy.base.selector.wrap.quic.QuicheSocketFD;
import io.vproxy.base.util.thread.VProxyThread;
import io.vproxy.test.cases.TestSSL;
import io.vproxy.vfd.FD;
import io.vproxy.vfd.FDProvider;
import io.vproxy.vfd.IPPort;
import io.vproxy.vfd.ServerSocketFD;
import io.vproxy.vfd.SocketFD;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public final class QuicheVirtualFDTestSupport {
    private QuicheVirtualFDTestSupport() {
    }

    public static void run(Path directory) throws Exception {
        var certificate = directory.resolve("cert.pem").toString();
        var key = directory.resolve("key.pem").toString();
        Files.writeString(directory.resolve("cert.pem"), TestSSL.TEST_CERT);
        Files.writeString(directory.resolve("key.pem"), TestSSL.TEST_KEY);
        var loop = SelectorEventLoop.open();
        loop.loop(r -> VProxyThread.create(r, "quiche-virtual-fds"));
        var clientRef = new AtomicReference<QuicheFDs>();
        var serverRef = new AtomicReference<QuicheFDs>();
        var listenerRef = new AtomicReference<ServerSocketFD>();
        var roundRef = new AtomicReference<Round>();
        try {
            call(loop, () -> {
                var client = new QuicheFDs(loop, FDProvider.get().getProvided(), () -> new QuicConfig()
                    .setApplicationProtocols(List.of("quic-fd-test"))
                    .setVerifyPeer(false));
                clientRef.set(client);
                var server = new QuicheFDs(loop, FDProvider.get().getProvided(), () -> new QuicConfig()
                    .setApplicationProtocols(List.of("quic-fd-test"))
                    .setVerifyPeer(false)
                    .loadCertificateChain(certificate)
                    .loadPrivateKey(key));
                serverRef.set(server);
                var listener = (QuicheListenerServerSocketFD) server.openServerSocketFD();
                listenerRef.set(listener);
                listener.bind(new IPPort("127.0.0.1", 0));
                var round = new Round(loop, 4);
                roundRef.set(round);
                loop.add(listener, io.vproxy.vfd.EventSet.read(), null, round.new ListenerHandler());
                for (int i = 0; i < round.streamCount; ++i) {
                    var socket = client.openSocketFD();
                    var state = new ClientStream(socket, i);
                    round.clients.add(state);
                    socket.connect(listener.getLocalAddress());
                    loop.add(socket, io.vproxy.vfd.EventSet.write(), state, round.new ClientHandler(state));
                }
            });
            try {
                roundRef.get().done.get(10, TimeUnit.SECONDS);
            } catch (java.util.concurrent.TimeoutException e) {
                var round = roundRef.get();
                var message = new StringBuilder("QUIC virtual FD round timed out: accepted=")
                    .append(round.accepted.get()).append(", finished=").append(round.finished.get())
                    .append(", failure=").append(round.failure.get());
                for (var client : round.clients) {
                    message.append("\n  stream ").append(client.index)
                        .append(": connected=").append(client.fd.isConnected())
                        .append(", open=").append(client.fd.isOpen())
                        .append(", requestRemaining=").append(client.requestOutput.remaining())
                        .append(", outputShutdown=").append(client.outputShutdown)
                        .append(", serverBytes=").append(client.serverInput == null ? -1 : client.serverInput.length())
                        .append(", clientBytes=").append(client.clientInput.size())
                        .append(", expectedResponseBytes=").append(client.response.length())
                        .append(", eof=").append(client.eof)
                        .append(", handshakeNanos=").append(client.handshakeNanos);
                }
                var owner = loop.getRunningThread();
                if (owner != null) {
                    message.append("\nowner=").append(owner.getState());
                    for (var frame : owner.getStackTrace()) {
                        message.append("\n  ").append(frame);
                    }
                }
                throw new AssertionError(message.toString(), e);
            }
            var round = roundRef.get();
            assertNull(round.failure.get());
            assertEquals(round.streamCount, round.accepted.get());
            assertEquals(round.streamCount, round.finished.get());
            for (var client : round.clients) {
                assertEquals(client.request, client.serverInput);
                assertEquals(client.response, client.clientInput.toString(StandardCharsets.UTF_8));
                assertTrue(client.eof);
                assertTrue(client.outputShutdown);
                assertTrue(client.handshakeNanos > 0);
                System.out.println("quiche virtual FD stream=" + client.index + ", handshakeNanos=" + client.handshakeNanos);
            }
            call(loop, () -> {
                assertEquals(1, clientRef.get().cachedConnectionCount());
                assertEquals(1, clientRef.get().clientEndpointCount());
                for (var client : round.clients) {
                    assertNotNull(client.serverFd);
                    client.serverFd.close();
                    client.fd.close();
                    assertFalse("accepted stream remains registered after close",
                        loop.selector.isRegistered(client.serverFd));
                    assertFalse("client stream remains registered after close",
                        loop.selector.isRegistered(client.fd));
                }
                clientRef.get().close();
                serverRef.get().close();
                assertFalse("listener remains registered after close",
                    loop.selector.isRegistered(listenerRef.get()));
                assertTrue(((QuicheListenerServerSocketFD) listenerRef.get()).getEndpoint().isClosed());
                assertEquals(0, ((QuicheListenerServerSocketFD) listenerRef.get()).getEndpoint().connectionCount());
            });
        } finally {
            call(loop, () -> {
                if (clientRef.get() != null) {
                    clientRef.get().close();
                }
                if (serverRef.get() != null) {
                    serverRef.get().close();
                }
                if (listenerRef.get() != null) {
                    listenerRef.get().close();
                }
            });
            loop.close();
        }
    }

    private static final class Round {
        final SelectorEventLoop loop;
        final int streamCount;
        final List<ClientStream> clients = new ArrayList<>();
        final AtomicInteger accepted = new AtomicInteger();
        final AtomicInteger finished = new AtomicInteger();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final CompletableFuture<Void> done = new CompletableFuture<>();

        Round(SelectorEventLoop loop, int streamCount) {
            this.loop = loop;
            this.streamCount = streamCount;
        }

        void fail(Throwable t) {
            t.printStackTrace();
            failure.compareAndSet(null, t);
            done.completeExceptionally(t);
        }

        final class ListenerHandler extends EmptyHandler<ServerSocketFD> {
            @Override
            public void accept(HandlerContext<ServerSocketFD> ctx) {
                try {
                    while (true) {
                        var stream = ctx.getChannel().accept();
                        if (stream == null) {
                            return;
                        }
                        accepted.incrementAndGet();
                        loop.add(stream, io.vproxy.vfd.EventSet.read(), null, new ServerHandler(stream));
                    }
                } catch (Throwable t) {
                    fail(t);
                }
            }
        }

        final class ServerHandler extends EmptyHandler<SocketFD> {
            private final SocketFD fd;
            private final ByteArrayOutputStream input = new ByteArrayOutputStream();
            private ByteBuffer response;
            private boolean eof;
            private boolean outputShutdown;

            ServerHandler(SocketFD fd) {
                this.fd = fd;
            }

            @Override
            public void writable(HandlerContext<SocketFD> ctx) {
                try {
                    writeResponse(ctx);
                } catch (Throwable t) {
                    fail(t);
                }
            }

            private void writeResponse(HandlerContext<SocketFD> ctx) throws Exception {
                while (response.hasRemaining()) {
                    if (fd.write(response) == 0) {
                        ctx.modify(io.vproxy.vfd.EventSet.write());
                        return;
                    }
                }
                if (!outputShutdown) {
                    fd.shutdownOutput();
                    outputShutdown = true;
                }
                ctx.modify(io.vproxy.vfd.EventSet.none());
            }

            @Override
            public void readable(HandlerContext<SocketFD> ctx) {
                try {
                    if (read(fd, input)) {
                        eof = true;
                    }
                    if (eof) {
                        var request = input.toString(StandardCharsets.UTF_8);
                        var client = clients.stream().filter(c -> c.request.equals(request)).findFirst().orElseThrow();
                        client.serverFd = fd;
                        client.serverInput = request;
                        response = ByteBuffer.wrap(client.response.getBytes(StandardCharsets.UTF_8));
                        writeResponse(ctx);
                    }
                } catch (Throwable t) {
                    fail(t);
                }
            }
        }

        final class ClientHandler extends EmptyHandler<SocketFD> {
            private final ClientStream state;

            ClientHandler(ClientStream state) {
                this.state = state;
            }

            @Override
            public void connected(HandlerContext<SocketFD> ctx) {
                try {
                    assertTrue(ctx.getChannel().finishConnect());
                    state.handshakeNanos = System.nanoTime() - state.startedNanos;
                    writeRequest(ctx);
                } catch (Throwable t) {
                    fail(t);
                }
            }

            @Override
            public void writable(HandlerContext<SocketFD> ctx) {
                try {
                    writeRequest(ctx);
                } catch (Throwable t) {
                    fail(t);
                }
            }

            private void writeRequest(HandlerContext<SocketFD> ctx) throws Exception {
                while (state.requestOutput.hasRemaining()) {
                    if (ctx.getChannel().write(state.requestOutput) == 0) {
                        ctx.modify(io.vproxy.vfd.EventSet.readwrite());
                        return;
                    }
                }
                if (!state.outputShutdown) {
                    ctx.getChannel().shutdownOutput();
                    state.outputShutdown = true;
                }
                ctx.modify(io.vproxy.vfd.EventSet.read());
            }

            @Override
            public void readable(HandlerContext<SocketFD> ctx) {
                try {
                    if (read(ctx.getChannel(), state.clientInput)) {
                        state.eof = true;
                        assertEquals(state.response, state.clientInput.toString(StandardCharsets.UTF_8));
                        if (finished.incrementAndGet() == streamCount) {
                            done.complete(null);
                        }
                        ctx.rmOps(io.vproxy.vfd.EventSet.read());
                    }
                } catch (Throwable t) {
                    fail(t);
                }
            }
        }
    }

    private static final class ClientStream {
        final SocketFD fd;
        final int index;
        final String request;
        final String response;
        final long startedNanos = System.nanoTime();
        final ByteArrayOutputStream clientInput = new ByteArrayOutputStream();
        final ByteBuffer requestOutput;
        String serverInput;
        SocketFD serverFd;
        long handshakeNanos;
        boolean outputShutdown;
        boolean eof;

        ClientStream(SocketFD fd, int index) {
            this.fd = fd;
            this.index = index;
            if (index == 2) {
                request = "";
                response = "";
            } else if (index == 3) {
                request = "request-3-" + "x".repeat(2 * 1024 * 1024);
                response = "response-3-" + "x".repeat(2 * 1024 * 1024);
            } else {
                request = "request-" + index;
                response = "response-" + index;
            }
            requestOutput = ByteBuffer.wrap(request.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static boolean read(SocketFD fd, ByteArrayOutputStream input) throws Exception {
        var buffer = ByteBuffer.allocate(256);
        while (true) {
            int count = fd.read(buffer);
            if (count < 0) {
                return true;
            }
            if (count == 0) {
                return false;
            }
            input.write(buffer.array(), 0, count);
            buffer.clear();
        }
    }

    private static class EmptyHandler<C extends FD> implements Handler<C> {
        @Override
        public void accept(HandlerContext<C> ctx) {
        }

        @Override
        public void connected(HandlerContext<C> ctx) {
        }

        @Override
        public void readable(HandlerContext<C> ctx) {
        }

        @Override
        public void writable(HandlerContext<C> ctx) {
        }

        @Override
        public void removed(HandlerContext<C> ctx) {
        }
    }

    private static void call(SelectorEventLoop loop, LoopTask task) throws Exception {
        var future = new CompletableFuture<Void>();
        loop.runOnLoop(() -> {
            try {
                task.run();
                future.complete(null);
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        try {
            future.get(10, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            var message = new StringBuilder("event loop did not execute the task");
            var owner = loop.getRunningThread();
            if (owner != null) {
                message.append("; owner=").append(owner.getState());
                for (var frame : owner.getStackTrace()) {
                    message.append("\n  ").append(frame);
                }
            }
            throw new AssertionError(message.toString(), e);
        }
    }

    @FunctionalInterface
    private interface LoopTask {
        void run() throws Exception;
    }

    public static void runReviewRegressions(Path directory) throws Exception {
        var cert = directory.resolve("cert.pem");
        var key = directory.resolve("key.pem");
        Files.writeString(cert, io.vproxy.test.cases.TestSSL.TEST_CERT);
        Files.writeString(key, io.vproxy.test.cases.TestSSL.TEST_KEY);

        var tightLimits = new QuicConfig.TransportLimits(
            30_000,
            64 * 1024,
            16 * 1024,
            16 * 1024,
            16 * 1024,
            16,
            3,
            65_535,
            1200,
            64 * 1024,
            16 * 1024,
            4
        );

        var loop = SelectorEventLoop.open();
        loop.loop(r -> VProxyThread.create(r, "quiche-vfd-regress"));
        QuicheFDs serverFDs = null;
        QuicheFDs clientFDs = null;
        ServerSocketFD listener = null;
        try {
            serverFDs = new QuicheFDs(loop, () -> new QuicConfig(tightLimits)
                .setApplicationProtocols(List.of("quic-fd-regress"))
                .setVerifyPeer(false)
                .loadCertificateChain(cert.toString())
                .loadPrivateKey(key.toString()));
            clientFDs = new QuicheFDs(loop, () -> new QuicConfig(tightLimits)
                .setApplicationProtocols(List.of("quic-fd-regress"))
                .setVerifyPeer(false));

            var finalServerFDs = serverFDs;
            var finalClientFDs = clientFDs;
            var listenerRef = new ServerSocketFD[1];
            var acceptedCount = new AtomicInteger();
            var serverReceived = new ByteArrayOutputStream();
            var serverEof = new CompletableFuture<Void>();
            var firstStreamClosedEarly = new CompletableFuture<Void>();
            var acceptedStreamIds = Collections.synchronizedList(new java.util.ArrayList<Long>());

            call(loop, () -> {
                var srv = finalServerFDs.openServerSocketFD();
                srv.bind(new IPPort("127.0.0.1", 0));
                listenerRef[0] = srv;
                loop.add(srv, io.vproxy.vfd.EventSet.read(), null, new EmptyHandler<>() {
                    @Override
                    public void accept(HandlerContext<ServerSocketFD> ctx) {
                        try {
                            while (true) {
                                var accepted = (QuicheSocketFD) ctx.getChannel().accept();
                                if (accepted == null) {
                                    break;
                                }
                                acceptedStreamIds.add(accepted.getStreamId());
                                int seq = acceptedCount.incrementAndGet();
                                if (seq == 1) {
                                    // R1 + R2: read with small 4 KiB buffer across >1.5 MiB sustained backpressure
                                    loop.add(accepted, io.vproxy.vfd.EventSet.read(), null, new EmptyHandler<>() {
                                        final ByteBuffer small = ByteBuffer.allocate(4096);

                                        @Override
                                        public void readable(HandlerContext<QuicheSocketFD> sctx) {
                                            try {
                                                small.clear();
                                                int n = sctx.getChannel().read(small);
                                                if (n < 0) {
                                                    serverEof.complete(null);
                                                    sctx.remove();
                                                    sctx.getChannel().close();
                                                } else if (n > 0) {
                                                    serverReceived.write(small.array(), 0, n);
                                                }
                                            } catch (Throwable t) {
                                                serverEof.completeExceptionally(t);
                                            }
                                        }
                                    });
                                } else if (seq == 2) {
                                    // R3: close remote-initiated stream immediately while client keeps sending
                                    accepted.close();
                                    firstStreamClosedEarly.complete(null);
                                }
                            }
                        } catch (Throwable t) {
                            serverEof.completeExceptionally(t);
                        }
                    }
                });
            });
            listener = listenerRef[0];
            var serverAddr = listener.getLocalAddress();

            // Stream 1: write 1.5 MiB (> MAX_PENDING_WRITING = 1 MiB) under 16 KiB stream window
            byte[] payload = new byte[1536 * 1024 + 37];
            for (int i = 0; i < payload.length; ++i) {
                payload[i] = (byte) (i * 13 + 5);
            }
            var clientWriteDone = new CompletableFuture<Void>();
            var clientBuf = ByteBuffer.wrap(payload);
            call(loop, () -> {
                var fd = finalClientFDs.openSocketFD();
                fd.connect(serverAddr);
                loop.add(fd, io.vproxy.vfd.EventSet.write(), null, new EmptyHandler<>() {
                    @Override
                    public void connected(HandlerContext<SocketFD> ctx) {
                        try {
                            if (ctx.getChannel().finishConnect()) {
                                writeSome(ctx);
                            }
                        } catch (Throwable t) {
                            clientWriteDone.completeExceptionally(t);
                        }
                    }

                    @Override
                    public void writable(HandlerContext<SocketFD> ctx) {
                        try {
                            writeSome(ctx);
                        } catch (Throwable t) {
                            clientWriteDone.completeExceptionally(t);
                        }
                    }

                    private void writeSome(HandlerContext<SocketFD> ctx) throws IOException {
                        while (clientBuf.hasRemaining()) {
                            int n = ctx.getChannel().write(clientBuf);
                            if (n == 0) {
                                ctx.modify(io.vproxy.vfd.EventSet.write());
                                return;
                            }
                        }
                        ctx.getChannel().shutdownOutput();
                        ctx.rmOps(io.vproxy.vfd.EventSet.write());
                        clientWriteDone.complete(null);
                    }
                });
            });
            clientWriteDone.get(20, TimeUnit.SECONDS);
            serverEof.get(20, TimeUnit.SECONDS);
            assertArrayEquals("R1/R2 sustained backpressure & partial read data mismatch",
                payload, serverReceived.toByteArray());

            // Stream 2 (R3): client sends chunk, server closes early, client sends more -> must NOT re-accept same streamId
            var stream2Connected = new CompletableFuture<SocketFD>();
            call(loop, () -> {
                var fd = finalClientFDs.openSocketFD();
                fd.connect(serverAddr);
                loop.add(fd, io.vproxy.vfd.EventSet.write(), null, new EmptyHandler<>() {
                    @Override
                    public void connected(HandlerContext<SocketFD> ctx) {
                        try {
                            ctx.getChannel().finishConnect();
                            ctx.getChannel().write(ByteBuffer.wrap("first-chunk".getBytes(StandardCharsets.UTF_8)));
                            ctx.rmOps(io.vproxy.vfd.EventSet.write());
                            stream2Connected.complete(ctx.getChannel());
                        } catch (Throwable t) {
                            stream2Connected.completeExceptionally(t);
                        }
                    }
                });
            });
            var stream2 = stream2Connected.get(10, TimeUnit.SECONDS);
            firstStreamClosedEarly.get(10, TimeUnit.SECONDS);
            call(loop, () -> {
                try {
                    stream2.write(ByteBuffer.wrap("second-chunk-after-server-close".getBytes(StandardCharsets.UTF_8)));
                } catch (IOException ignore) {
                }
            });
            Thread.sleep(200);
            assertEquals("R3 closed remote stream must not be re-accepted", 2, acceptedStreamIds.size());
            assertNotEquals(acceptedStreamIds.get(0), acceptedStreamIds.get(1));

            // R10: closing QuicheFDs notifies active streams instead of stranding them
            var stream3Active = new CompletableFuture<SocketFD>();
            var stream3Error = new CompletableFuture<Throwable>();
            call(loop, () -> {
                var fd = finalClientFDs.openSocketFD();
                fd.connect(serverAddr);
                loop.add(fd, io.vproxy.vfd.EventSet.readwrite(), null, new EmptyHandler<>() {
                    @Override
                    public void connected(HandlerContext<SocketFD> ctx) {
                        try {
                            ctx.getChannel().finishConnect();
                            ctx.modify(io.vproxy.vfd.EventSet.read());
                            stream3Active.complete(ctx.getChannel());
                        } catch (Throwable t) {
                            stream3Active.completeExceptionally(t);
                        }
                    }

                    @Override
                    public void readable(HandlerContext<SocketFD> ctx) {
                        try {
                            ctx.getChannel().read(ByteBuffer.allocate(64));
                        } catch (Throwable t) {
                            stream3Error.complete(t);
                            ctx.remove();
                        }
                    }
                });
            });
            stream3Active.get(10, TimeUnit.SECONDS);
            call(loop, finalClientFDs::close);
            clientFDs = null;
            assertNotNull("R10 QuicheFDs.close() must notify active streams", stream3Error.get(10, TimeUnit.SECONDS));

            // R11: receiveDatagram with >64 KiB heap ByteBuffer must not throw IllegalArgumentException
            var dgramPair = new java.util.ArrayList<QuicEndpoint>();
            var clock = new io.vproxy.test.tool.TestClockFDs();
            var dLoop = SelectorEventLoop.open(clock);
            var serverUdp = new MemoryDatagramFD("127.0.0.1", 40001);
            var clientUdp = new MemoryDatagramFD("127.0.0.1", 40002);
            serverUdp.selector = dLoop.selector;
            clientUdp.selector = dLoop.selector;
            serverUdp.link(clientUdp);
            try {
                var sCfg = new QuicConfig().setApplicationProtocols(List.of("dg"))
                    .setVerifyPeer(false).enableDatagram(8, 8)
                    .loadCertificateChain(cert.toString()).loadPrivateKey(key.toString());
                var cCfg = new QuicConfig().setApplicationProtocols(List.of("dg"))
                    .setVerifyPeer(false).enableDatagram(8, 8);
                var sEp = new QuicEndpoint(dLoop, serverUdp, sCfg, true, true);
                dgramPair.add(sEp);
                var cEp = new QuicEndpoint(dLoop, clientUdp, cCfg, false, true);
                dgramPair.add(cEp);
                var accepted = new java.util.ArrayList<QuicConnection>();
                sEp.setConnectionListener(new QuicEndpoint.ConnectionListener() {
                    @Override public void onProgress(QuicConnection c) {}
                    @Override public void onEstablished(QuicConnection c) { accepted.add(c); }
                    @Override public void onClosed(QuicConnection c) {}
                });
                var cConn = cEp.connect("localhost", serverUdp.getLocalAddress());
                for (int i = 0; i < 500 && !(cConn.isEstablished() && accepted.size() == 1); ++i) {
                    clock.nanos += 1_000_000;
                    dLoop.onePoll();
                }
                assertTrue(cConn.isEstablished());
                var sConn = accepted.get(0);
                var msg = "large-heap-buf-dgram".getBytes(StandardCharsets.UTF_8);
                assertEquals(QuicConnection.DatagramSendResult.QUEUED, cConn.trySendDatagram(ByteBuffer.wrap(msg)));
                for (int i = 0; i < 200 && sConn.datagramReceiveFrontLength() < 0; ++i) {
                    clock.nanos += 1_000_000;
                    dLoop.onePoll();
                }
                var hugeHeap = ByteBuffer.allocate(128 * 1024);
                long recvd = sConn.receiveDatagram(hugeHeap);
                assertEquals(msg.length, recvd);
                hugeHeap.flip();
                var got = new byte[hugeHeap.remaining()];
                hugeHeap.get(got);
                assertArrayEquals(msg, got);
            } finally {
                for (int i = dgramPair.size() - 1; i >= 0; --i) {
                    dgramPair.get(i).close();
                }
                dLoop.close();
            }
        } finally {
            var finalListener = listener;
            var finalClientFDs = clientFDs;
            var finalServerFDs = serverFDs;
            call(loop, () -> {
                if (finalListener != null) {
                    finalListener.close();
                }
                if (finalClientFDs != null) {
                    finalClientFDs.close();
                }
                if (finalServerFDs != null) {
                    finalServerFDs.close();
                }
            });
            loop.close();
        }
    }
}
