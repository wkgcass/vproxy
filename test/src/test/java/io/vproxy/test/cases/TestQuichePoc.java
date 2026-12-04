package io.vproxy.test.cases;

import io.vproxy.base.component.check.HealthCheckConfig;
import io.vproxy.base.component.elgroup.EventLoopGroup;
import io.vproxy.base.component.svrgroup.Method;
import io.vproxy.base.component.svrgroup.ServerGroup;
import io.vproxy.base.connection.*;
import io.vproxy.base.quic.QuicConfig;
import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.base.selector.wrap.quic.QuicheFDs;
import io.vproxy.base.util.RingBuffer;
import io.vproxy.base.util.nio.ByteArrayChannel;
import io.vproxy.base.util.thread.VProxyThread;
import io.vproxy.component.secure.SecurityGroup;
import io.vproxy.component.ssl.CertKey;
import io.vproxy.component.svrgroup.Upstream;
import io.vproxy.vfd.IPPort;
import io.vproxy.poc.QuicGateway;
import org.junit.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class TestQuichePoc {
    @Test(timeout = 30_000)
    public void nativeGatewayEcho() throws Exception {
        requireNative();
        var group = new EventLoopGroup("quiche-poc-gateway");
        group.add("worker");
        var selector = SelectorEventLoop.open();
        selector.loop(r -> VProxyThread.create(r, "quiche-poc-client"));
        var loop = new NetEventLoop(selector);
        var backendPool = Executors.newSingleThreadExecutor(r -> {
            var thread = new Thread(r, "quiche-poc-backend");
            thread.setDaemon(true);
            return thread;
        });
        QuicheFDs clientFDs = null;
        try (var backendListener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            var upstream = new Upstream("quiche-poc-upstream");
            var backend = new ServerGroup("quiche-poc-backend", group, HealthCheckConfig.ofNone(), Method.wrr);
            upstream.add(backend, 10);
            backend.add("echo", new IPPort("127.0.0.1", backendListener.getLocalPort()), 10);
            QuicGateway gateway = null;
            try {
            var certKey = new CertKey("quiche-poc-cert", new String[]{TestSSL.TEST_CERT}, TestSSL.TEST_KEY);
            gateway = new QuicGateway("quiche-poc", group, new IPPort("127.0.0.1", 0), upstream,
                15_000, 16_384, 16_384, List.of("proto-x"), certKey, SecurityGroup.allowAll());
            gateway.start();
            assertTrue(gateway.getLocalAddress().getPort() > 0);

            clientFDs = new QuicheFDs(selector, () -> new QuicConfig()
                .setApplicationProtocols(List.of("proto-x"))
                .setVerifyPeer(false));
            var payload = new byte[128 * 1024 + 23];
            for (int i = 0; i < payload.length; ++i) {
                payload[i] = (byte) (i * 17 + 3);
            }
            var result = backendPool.submit(() -> {
                while (true) {
                    try (var socket = backendListener.accept()) {
                        var input = socket.getInputStream().readAllBytes();
                        if (input.length == 0) {
                            continue;
                        }
                        socket.getOutputStream().write(input);
                        socket.getOutputStream().flush();
                        return input;
                    }
                }
            });
            var client = new Client(payload);
            var fds = clientFDs;
            var gatewayAddress = gateway.getLocalAddress();
            call(selector, () -> {
                var fd = fds.openSocketFD();
                fd.connect(gatewayAddress);
                var connection = ConnectableConnection.wrap(fd, gatewayAddress,
                    new ConnectionOpts().setTimeout(15_000),
                    RingBuffer.allocateDirect(64 * 1024), RingBuffer.allocateDirect(64 * 1024));
                loop.addConnectableConnection(connection, null, client);
            });
            client.done.get(15, TimeUnit.SECONDS);
            assertNull(client.failure.get());
            assertArrayEquals(payload, client.received.toByteArray());
            assertTrue(client.eof);
            assertArrayEquals(payload, result.get(5, TimeUnit.SECONDS));
            } finally {
                if (gateway != null) {
                    gateway.stop();
                }
            }
        } finally {
            if (clientFDs != null) {
                var fds = clientFDs;
                call(selector, fds::close);
            }
            selector.close();
            group.close();
            backendPool.shutdownNow();
        }
    }

    private static final class Client implements ConnectableConnectionHandler {
        final byte[] payload;
        final java.io.ByteArrayOutputStream received = new java.io.ByteArrayOutputStream();
        final CompletableFuture<Void> done = new CompletableFuture<>();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        boolean eof;
        int requestOffset;

        Client(byte[] payload) {
            this.payload = payload;
        }

        @Override
        public void connected(ConnectableConnectionHandlerContext ctx) {
            writeRequest(ctx.connection);
        }

        private void writeRequest(Connection connection) {
            connection.runNoQuickWrite(c -> {
                if (requestOffset < payload.length) {
                    var input = ByteArrayChannel.fromFull(payload);
                    input.setReadOff(requestOffset);
                    requestOffset += c.getOutBuffer().storeBytesFrom(input);
                }
            });
            if (requestOffset == payload.length) {
                connection.closeWrite();
            }
        }

        @Override
        public void readable(ConnectionHandlerContext ctx) {
            try {
                var bytes = ctx.connection.getInBuffer().getBytes();
                ctx.connection.getInBuffer().clear();
                received.write(bytes, 0, bytes.length);
                if (received.size() > payload.length) {
                    throw new IOException("gateway returned more bytes than sent: received=" + received.size());
                }
            } catch (Throwable t) {
                fail(t);
            }
        }

        @Override
        public void writable(ConnectionHandlerContext ctx) {
            writeRequest(ctx.connection);
        }

        @Override
        public void exception(ConnectionHandlerContext ctx, IOException err) {
            fail(err);
        }

        @Override
        public void remoteClosed(ConnectionHandlerContext ctx) {
            eof = true;
            if (received.size() != payload.length) {
                fail(new IOException("gateway closed after " + received.size() + " bytes instead of " + payload.length));
                return;
            }
            done.complete(null);
        }

        @Override
        public void closed(ConnectionHandlerContext ctx) {
        }

        @Override
        public void removed(ConnectionHandlerContext ctx) {
            if (!done.isDone()) {
                fail(new IOException("gateway client was removed before completion"));
            }
        }

        private void fail(Throwable t) {
            failure.compareAndSet(null, t);
            done.completeExceptionally(t);
        }
    }

    private static void call(SelectorEventLoop loop, ExceptionRunnable runnable) throws Exception {
        var future = new CompletableFuture<Void>();
        loop.runOnLoop(() -> {
            try {
                runnable.run();
                future.complete(null);
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        future.get(5, TimeUnit.SECONDS);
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
