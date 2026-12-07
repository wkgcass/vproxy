package io.vproxy.base.quic;

import io.vproxy.base.quic.h3.H3Session;
import io.vproxy.base.quic.h3.H3Session.EventType;
import io.vproxy.base.quic.h3.H3Session.H3Event;
import io.vproxy.base.quic.h3.H3Session.Header;
import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.test.tool.TestClockFDs;
import io.vproxy.vfd.IPPort;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

public final class QuicH3TestSupport {
    private QuicH3TestSupport() {
    }

    public static void runMemory(Path directory) throws Exception {
        try (var pair = new Pair(directory)) {
            var request = pair.clientSession.sendRequest(requestHeaders("/one", 5000), false);
            assertEquals(0, request.streamId());
            pair.clientSession.sendPriorityUpdate(0, 1, true);
            assertTrue(pair.clientSession.sendBody(0, ByteBuffer.wrap(bytes("request-one")), true));
            pair.drive(() -> pair.server.finished.contains(0L));
            assertEquals("u=1,i", string(pair.server.priorities.get(0L)));
            pair.drive(() -> pair.client.bodies.containsKey(0L));
            for (int i = 0; i < 16; ++i) {
                pair.clock.nanos += 1_000_000;
                pair.loop.onePoll();
            }
            assertFalse(pair.client.finished.contains(0L));
            assertEquals(0, pair.clientSession.queuedBodyBytes());
            pair.clientSession.resume();
            pair.drive(() -> pair.client.finished.contains(0L));
            assertEquals("request-one", pair.server.bodies.get(0L).toString(StandardCharsets.UTF_8));
            assertEquals("echo:request-one", pair.client.bodies.get(0L).toString(StandardCharsets.UTF_8));
            assertEquals(5000, pair.server.headers.get(0L).stream()
                .filter(h -> h.name().equals("x-large")).findFirst().orElseThrow().value().length());

            var second = pair.clientSession.sendRequest(requestHeaders("/two", 0), true);
            assertEquals(4, second.streamId());
            assertTrue(second.isLocalFinished());
            pair.drive(() -> pair.client.finished.contains(4L));
            assertEquals("echo:", pair.client.bodies.get(4L).toString(StandardCharsets.UTF_8));
            pair.serverSession.sendGoAway(4);
            pair.drive(() -> pair.clientSession.peerGoAwayId() != null);
            assertEquals(4L, pair.clientSession.peerGoAwayId().longValue());
            try {
                pair.clientSession.sendRequest(requestHeaders("/late", 0), true);
                fail("GOAWAY accepted a new request");
            } catch (IOException expected) {
            }
            try {
                pair.clientConnection.sendStream(0, ByteBuffer.allocate(0), false);
                fail("raw stream access was not blocked");
            } catch (IllegalStateException expected) {
            }
            try {
                pair.clientConnection.trySendDatagram(ByteBuffer.allocate(0));
                fail("raw DATAGRAM access was not blocked");
            } catch (IllegalStateException expected) {
            }

            pair.clientSession.close();
            pair.serverSession.close();
            assertTrue(pair.clientConnection.isEstablished());
            pair.clientSession.close();
        }
    }

    public static void runFlowControl(Path directory) throws Exception {
        var limits = new QuicConfig.TransportLimits(90_000, 65_536, 64, 64, 4096,
            128, 3, 65_535, 1452, 131_072, 131_072, 4);
        try (var pair = new Pair(directory, limits)) {
            pair.client.pauseFirstData = false;
            var responseBody = new byte[256 * 1024];
            for (int i = 0; i < responseBody.length; ++i) {
                responseBody[i] = (byte) (i * 31 + 17);
            }
            pair.server.responseBody = responseBody;
            var body = new byte[512];
            for (int i = 0; i < body.length; ++i) {
                body[i] = (byte) i;
            }
            pair.clientSession.sendRequest(requestHeaders("/flow", 0), false);
            assertTrue(pair.clientSession.sendBody(0, ByteBuffer.wrap(body), true));
            pair.drive(() -> pair.client.finished.contains(0L));
            assertTrue("flow control did not cause partial request writes", pair.clientSession.partialBodyWriteCount() > 0);
            assertTrue("flow control did not cause partial response writes", pair.serverSession.partialBodyWriteCount() > 0);
            assertEquals(0, pair.clientSession.queuedBodyBytes());
            assertEquals(0, pair.serverSession.queuedBodyBytes());
            assertArrayEquals(body, pair.server.bodies.get(0L).toByteArray());
            var expectedResponse = ByteBuffer.allocate(5 + responseBody.length);
            expectedResponse.put(bytes("echo:")).put(responseBody);
            assertArrayEquals(expectedResponse.array(), pair.client.bodies.get(0L).toByteArray());
        }
    }

    public static void runRealUdp(Path directory, io.vproxy.vfd.FDs fds) throws Exception {
        for (var ip : List.of("127.0.0.1", "::1")) {
            var loop = SelectorEventLoop.open(fds);
            loop.setBeforePoll(() -> 10);
            var endpoints = new ArrayList<QuicEndpoint>();
            try {
                var serverEndpoint = realEndpoint(loop, fds, new IPPort(ip, 0), directory, true, "h3", endpoints);
                var clientEndpoint = realEndpoint(loop, fds, new IPPort(ip, 0), directory, false, "h3", endpoints);
                var connection = clientEndpoint.connect("localhost", serverEndpoint.getLocalAddress());
                var accepted = new ArrayList<QuicConnection>();
                driveReal(loop, serverEndpoint, accepted, () -> connection.isEstablished() && accepted.size() == 1);
                var server = new Events(true, false);
                var client = new Events(false, false);
                var clientSession = connection.createHttp3Session(client);
                var serverSession = accepted.get(0).createHttp3Session(server);
                clientSession.sendRequest(requestHeaders("/network", 0), false);
                assertTrue(clientSession.sendBody(0, ByteBuffer.wrap(bytes("network-" + ip)), true));
                driveReal(loop, serverEndpoint, accepted, () -> client.finished.contains(0L));
                assertEquals("network-" + ip, server.bodies.get(0L).toString(StandardCharsets.UTF_8));
                assertEquals("echo:network-" + ip, client.bodies.get(0L).toString(StandardCharsets.UTF_8));
                serverSession.sendGoAway(0);
                driveReal(loop, serverEndpoint, accepted, () -> clientSession.peerGoAwayId() != null);
                assertEquals(0L, clientSession.peerGoAwayId().longValue());
                clientSession.close();
                serverSession.close();
            } finally {
                for (int i = endpoints.size() - 1; i >= 0; --i) {
                    endpoints.get(i).close();
                }
                loop.close();
            }
        }
        runWrongAlpn(directory, fds);
    }

    private static void runWrongAlpn(Path directory, io.vproxy.vfd.FDs fds) throws Exception {
        var loop = SelectorEventLoop.open(fds);
        loop.setBeforePoll(() -> 10);
        var endpoints = new ArrayList<QuicEndpoint>();
        try {
            var server = realEndpoint(loop, fds, new IPPort("127.0.0.1", 0), directory, true, "h3", endpoints);
            var client = realEndpoint(loop, fds, new IPPort("127.0.0.1", 0), directory, false, "not-h3", endpoints);
            var connection = client.connect("localhost", server.getLocalAddress());
            var accepted = new ArrayList<QuicConnection>();
            driveReal(loop, server, accepted, connection::isClosed);
            for (int i = 0; i < 32; ++i) {
                loop.onePoll();
                var connectionFromServer = server.acceptConnection();
                if (connectionFromServer != null) {
                    accepted.add(connectionFromServer);
                }
            }
            assertTrue(accepted.isEmpty());
            assertFalse(connection.isEstablished());
        } finally {
            for (int i = endpoints.size() - 1; i >= 0; --i) {
                endpoints.get(i).close();
            }
            loop.close();
        }
    }

    private static QuicEndpoint realEndpoint(SelectorEventLoop loop, io.vproxy.vfd.FDs fds, IPPort address,
                                             Path directory, boolean server, String alpn,
                                             List<QuicEndpoint> endpoints) throws IOException {
        var config = new QuicConfig().setApplicationProtocols(List.of(alpn)).setVerifyPeer(false).enableDatagram(16, 16);
        if (server) {
            config.loadCertificateChain(directory.resolve("cert.pem").toString())
                .loadPrivateKey(directory.resolve("key.pem").toString());
        }
        var endpoint = QuicEndpoint.bind(loop, fds, address, config, server);
        endpoints.add(endpoint);
        return endpoint;
    }

    private static void driveReal(SelectorEventLoop loop, QuicEndpoint server,
                                  List<QuicConnection> accepted, BooleanSupplier condition) {
        for (int i = 0; i < 2000; ++i) {
            loop.onePoll();
            var connection = server.acceptConnection();
            if (connection != null) {
                accepted.add(connection);
            }
            if (condition.getAsBoolean()) {
                return;
            }
        }
        fail("real UDP HTTP/3 did not make progress: " + server.getFailure());
    }

    public static void runDatagramAndReset(Path directory) throws Exception {
        try (var pair = new Pair(directory)) {
            var first = pair.clientSession.sendRequest(requestHeaders("/datagram/0", 0), false, true);
            assertEquals(0, first.streamId());
            assertEquals(QuicConnection.DatagramSendResult.NOT_NEGOTIATED,
                pair.clientSession.trySendDatagram(0, ByteBuffer.allocate(0)));
            for (int i = 1; i < 65; ++i) {
                var request = pair.clientSession.sendRequest(requestHeaders("/datagram/" + i, 0), false, true);
                assertEquals(i * 4L, request.streamId());
            }
            pair.drive(() -> pair.server.headers.size() == 65);
            pair.drive(() -> {
                try {
                    return pair.clientSession.trySendDatagram(0, ByteBuffer.wrap(bytes("first"))) ==
                        QuicConnection.DatagramSendResult.QUEUED;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            pair.drive(() -> pair.server.datagrams.size() >= 1);
            assertEquals(QuicConnection.DatagramSendResult.QUEUED,
                pair.clientSession.trySendDatagram(0, ByteBuffer.allocate(0)));
            pair.drive(() -> pair.server.datagrams.size() >= 2 && pair.client.datagrams.size() >= 2);
            assertEquals("first", string(pair.server.datagrams.get(0).body()));
            assertEquals(0, pair.server.datagrams.get(1).body().length);
            assertEquals("echo:first", string(pair.client.datagrams.get(0).body()));
            assertEquals(0, pair.client.datagrams.get(1).body().length);

            pair.clientSession.trySendDatagram(256, ByteBuffer.wrap(bytes("wide")));
            pair.drive(() -> pair.client.datagrams.stream().anyMatch(e -> e.streamId() == 256));
            assertEquals("wide", string(pair.server.datagrams.stream()
                .filter(e -> e.streamId() == 256).findFirst().orElseThrow().body()));
            assertTrue(pair.server.datagrams.stream().noneMatch(e -> e.streamId() != 256 && string(e.body()).equals("wide")));

            pair.drive(() -> pair.clientEndpoint.pendingPacketCount() == 0 && pair.serverEndpoint.pendingPacketCount() == 0);
            int attempts = pair.clientFD.attempts.size();
            pair.clientFD.dropNextSend = true;
            assertEquals(QuicConnection.DatagramSendResult.QUEUED,
                pair.clientSession.trySendDatagram(0, ByteBuffer.wrap(bytes("lost"))));
            pair.drive(() -> pair.clientFD.attempts.size() > attempts);
            assertEquals(QuicConnection.DatagramSendResult.QUEUED,
                pair.clientSession.trySendDatagram(0, ByteBuffer.wrap(bytes("after-loss"))));
            pair.drive(() -> pair.client.datagrams.stream().anyMatch(e -> string(e.body()).equals("echo:after-loss")));
            for (int i = 0; i < 32; ++i) {
                pair.clock.nanos += 20_000_000;
                pair.loop.onePoll();
            }
            assertTrue(pair.client.datagrams.stream().noneMatch(e -> string(e.body()).equals("echo:lost")));

            assertEquals(QuicConnection.DatagramSendResult.QUEUED,
                pair.clientSession.trySendDatagram(4, ByteBuffer.wrap(bytes("reset"))));
            pair.drive(() -> pair.client.resets.containsKey(4L));
            assertEquals(77L, pair.client.resets.get(4L).longValue());
            assertEquals(QuicConnection.DatagramSendResult.CLOSED,
                pair.clientSession.trySendDatagram(4, ByteBuffer.wrap(bytes("closed"))));

            int queued = 0;
            while (pair.clientSession.trySendDatagram(8, ByteBuffer.wrap(new byte[]{1})) ==
                   QuicConnection.DatagramSendResult.QUEUED) {
                if (++queued > 16) {
                    fail("HTTP/3 DATAGRAM queue is unbounded");
                }
            }
            assertEquals(16, queued);
            assertEquals(QuicConnection.DatagramSendResult.WOULD_BLOCK,
                pair.clientSession.trySendDatagram(8, ByteBuffer.wrap(new byte[]{1})));
        }
    }

    public static void runDatagramErrors(Path directory) throws Exception {
        try (var pair = new Pair(directory)) {
            pair.client.pauseFirstData = false;
            assertEquals(QuicConnection.DatagramSendResult.QUEUED,
                pair.clientConnection.trySendDatagramInternal(ByteBuffer.wrap(new byte[]{0x40, 0x40})));
            pair.drive(() -> pair.serverSession.droppedDatagramCount() == 1);
            assertNull(pair.serverSession.failure());

            pair.clientSession.sendRequest(requestHeaders("/datagram/closed", 0), false, true);
            pair.drive(() -> pair.server.headers.containsKey(0L));
            pair.clientSession.reset(0, 77);
            pair.drive(() -> pair.server.resets.containsKey(0L));
            assertEquals(77L, pair.server.resets.get(0L).longValue());
            assertEquals(QuicConnection.DatagramSendResult.QUEUED,
                pair.clientConnection.trySendDatagramInternal(ByteBuffer.wrap(new byte[]{0, 99})));
            pair.drive(() -> pair.serverSession.droppedDatagramCount() == 2);
            assertNull(pair.serverSession.failure());

            var plain = pair.clientSession.sendRequest(requestHeaders("/plain/4", 0), false);
            assertEquals(4, plain.streamId());
            pair.drive(() -> pair.server.headers.containsKey(4L));
            assertEquals(QuicConnection.DatagramSendResult.QUEUED,
                pair.clientConnection.trySendDatagramInternal(ByteBuffer.wrap(new byte[]{1, 42})));
            pair.drive(() -> pair.client.resets.containsKey(4L));
            assertEquals(H3Session.H3_DATAGRAM_ERROR, pair.client.resets.get(4L).longValue());
            assertEquals(H3Session.H3_DATAGRAM_ERROR, pair.server.resets.get(4L).longValue());
            assertEquals(0, pair.serverSession.receivedDatagramCount());
            assertNull(pair.clientSession.failure());
            assertNull(pair.serverSession.failure());

            var sibling = pair.clientSession.sendRequest(requestHeaders("/plain/8", 0), true);
            assertEquals(8, sibling.streamId());
            pair.drive(() -> pair.client.finished.contains(8L));
            assertEquals("echo:", pair.client.bodies.get(8L).toString(StandardCharsets.UTF_8));
        }

        var malformed = new byte[][]{
            {0x40},
            {(byte) 0xd0, 0, 0, 0, 0, 0, 0, 0},
            {(byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff,
                (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff},
        };
        for (int malformedIndex = 0; malformedIndex < malformed.length; ++malformedIndex) {
            var packet = malformed[malformedIndex];
            try (var pair = new Pair(directory)) {
                assertEquals(QuicConnection.DatagramSendResult.QUEUED,
                    pair.clientConnection.trySendDatagramInternal(ByteBuffer.wrap(packet)));
                pair.drive(() -> pair.serverSession.failure() != null || pair.serverSession.droppedDatagramCount() > 0);
                assertNotNull("malformed DATAGRAM was dropped at index " + malformedIndex,
                    pair.serverSession.failure());
                assertEquals(H3Session.H3_DATAGRAM_ERROR, pair.serverSession.failureErrorCode());
                pair.drive(() -> pair.serverEndpoint.connectionCount() == 0);
                assertTrue(pair.clientConnection.isClosed() || pair.clientConnection.isDraining());
            }
        }
    }

    public static void runAdditionalSettingsAndKeepAlive(Path directory) throws Exception {
        // SETTINGS_ENABLE_WEBTRANSPORT and SETTINGS_WEBTRANSPORT_MAX_SESSIONS
        var options = new QuicConnection.H3ConfigOptions(true, List.of(
            new long[]{0x2b603742L, 1},
            new long[]{0xc671706aL, 64}
        ));
        try (var pair = new Pair(directory, QuicConfig.DEFAULT_TRANSPORT_LIMITS, options, options)) {
            var request = pair.clientSession.sendRequest(List.of(
                new Header(":method", "CONNECT"),
                new Header(":scheme", "https"),
                new Header(":authority", "localhost"),
                new Header(":path", "/net"),
                new Header(":protocol", "webtransport")), false, true);
            assertEquals(0, request.streamId());
            pair.drive(() -> pair.server.headers.containsKey(0L));
            pair.serverSession.sendResponse(0, List.of(new Header(":status", "200")), false);
            pair.serverSession.enableDatagram(0, true);
            pair.drive(() -> pair.client.headers.containsKey(0L));
            assertEquals("200", pair.client.headers.get(0L).stream()
                .filter(h -> h.name().equals(":status")).findFirst().orElseThrow().value());

            // WT DATAGRAM round trip over the extended CONNECT stream
            pair.drive(() -> {
                try {
                    return pair.clientSession.trySendDatagram(0, ByteBuffer.wrap(bytes("wt-ping"))) ==
                        QuicConnection.DatagramSendResult.QUEUED;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            pair.drive(() -> pair.client.datagrams.stream().anyMatch(e -> string(e.body()).equals("echo:wt-ping")));

            // explicit keepalive pings on both directions must not break anything
            assertTrue(pair.clientConnection.sendAckEliciting() >= 0);
            assertTrue(pair.serverConnection.sendAckEliciting() >= 0);
            pair.drive(() -> pair.clientEndpoint.pendingPacketCount() == 0
                && pair.serverEndpoint.pendingPacketCount() == 0);
            assertNull(pair.clientSession.failure());
            assertNull(pair.serverSession.failure());
        }
    }

    public static void runNoCrossStreamHolBlocking(Path directory) throws Exception {
        var tightLimits = new QuicConfig.TransportLimits(
            30_000,
            512 * 1024,
            16 * 1024,
            16 * 1024,
            16 * 1024,
            16,
            3,
            65_535,
            1200,
            512 * 1024,
            16 * 1024,
            4
        );
        try (var pair = new Pair(directory, tightLimits)) {
            pair.client.pauseFirstData = false;
            pair.server.autoRespond = false;
            var slowReq = pair.clientSession.sendRequest(requestHeaders("/slow", 0), true);
            var fastReq = pair.clientSession.sendRequest(requestHeaders("/fast", 0), true);
            pair.drive(() -> pair.server.finished.contains(slowReq.streamId()) &&
                pair.server.finished.contains(fastReq.streamId()));

            var slowBody = new byte[128 * 1024];
            java.util.Arrays.fill(slowBody, (byte) 'S');
            var fastBody = bytes("fast-response-not-hol-blocked");
            var okHeaders = List.of(new Header(":status", "200"));
            pair.serverSession.sendResponse(slowReq.streamId(), okHeaders, false);
            assertTrue(pair.serverSession.sendBody(slowReq.streamId(), ByteBuffer.wrap(slowBody), true));
            pair.serverSession.sendResponse(fastReq.streamId(), okHeaders, false);
            assertTrue(pair.serverSession.sendBody(fastReq.streamId(), ByteBuffer.wrap(fastBody), true));

            pair.drive(() -> pair.client.finished.contains(fastReq.streamId()));
            assertArrayEquals(fastBody, pair.client.bodies.get(fastReq.streamId()).toByteArray());
            assertTrue("slow stream should have experienced partial write",
                pair.serverSession.partialBodyWriteCount() > 0);
            pair.drive(() -> pair.client.finished.contains(slowReq.streamId()));
            assertArrayEquals(slowBody, pair.client.bodies.get(slowReq.streamId()).toByteArray());
            assertEquals(0, pair.serverSession.queuedBodyBytes());
        }
    }

    public static void runRequestLifecycle(Path directory) throws Exception {
        try (var pair = new Pair(directory)) {
            pair.client.pauseFirstData = false;
            int total = 128;
            for (int first = 0; first < total; first += 8) {
                var requests = new ArrayList<H3Session.Request>();
                for (int i = first; i < first + 8; ++i) {
                    var request = pair.clientSession.sendRequest(requestHeaders("/lifecycle/" + i, 0), true);
                    assertEquals(i * 4L, request.streamId());
                    requests.add(request);
                }
                int last = first + 7;
                pair.drive(() -> pair.client.finished.contains(last * 4L));
                assertEquals(0, pair.clientSession.activeRequestCount());
                assertEquals(0, pair.serverSession.activeRequestCount());
                for (var request : requests) {
                    assertTrue(request.isLocalFinished());
                    assertTrue(request.isRemoteFinished());
                    assertNull(pair.clientSession.request(request.streamId()));
                    assertNull(pair.serverSession.request(request.streamId()));
                }
            }
            assertEquals(total, pair.client.finished.size());
            assertEquals(total, pair.server.finished.size());
            assertEquals(0, pair.clientSession.queuedBodyBytes());
            assertEquals(0, pair.serverSession.queuedBodyBytes());
        }
    }

    private static List<Header> requestHeaders(String path, int largeHeaderSize) {
        var headers = new ArrayList<>(List.of(
            new Header(":method", "POST"),
            new Header(":scheme", "https"),
            new Header(":authority", "localhost"),
            new Header(":path", path)));
        if (largeHeaderSize > 0) {
            headers.add(new Header("x-large", "x".repeat(largeHeaderSize)));
        }
        return headers;
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static String string(byte[] value) {
        return new String(value, StandardCharsets.UTF_8);
    }

    private static final class Events implements H3Session.Listener {
        final boolean server;
        boolean pauseFirstData;
        boolean autoRespond = true;
        final List<H3Event> all = new ArrayList<>();
        final List<H3Event> datagrams = new ArrayList<>();
        final List<Long> finished = new ArrayList<>();
        final Map<Long, Long> resets = new HashMap<>();
        final Map<Long, byte[]> priorities = new HashMap<>();
        final Map<Long, List<Header>> headers = new HashMap<>();
        final Map<Long, ByteArrayOutputStream> bodies = new HashMap<>();
        byte[] responseBody;

        Events(boolean server, boolean pauseFirstData) {
            this.server = server;
            this.pauseFirstData = pauseFirstData;
        }

        @Override
        public boolean onEvent(H3Session session, H3Event event) {
            all.add(event);
            try {
                if (event.type() == EventType.HEADERS) {
                    headers.put(event.streamId(), event.headers());
                    if (server && event.headers().stream().anyMatch(h -> h.name().equals(":path") && h.value().startsWith("/datagram"))) {
                        session.enableDatagram(event.streamId(), true);
                    }
                } else if (event.type() == EventType.DATA) {
                    bodies.computeIfAbsent(event.streamId(), id -> new ByteArrayOutputStream()).writeBytes(event.body());
                    if (!server && pauseFirstData) {
                        pauseFirstData = false;
                        return false;
                    }
                } else if (event.type() == EventType.DATAGRAM) {
                    datagrams.add(event);
                    if (server) {
                        var text = string(event.body());
                        if (text.equals("reset")) {
                            session.reset(event.streamId(), 77);
                        } else {
                            var response = event.body().length == 0 ? new byte[0] : bytes("echo:" + text);
                            assertEquals(QuicConnection.DatagramSendResult.QUEUED,
                                session.trySendDatagram(event.streamId(), ByteBuffer.wrap(response)));
                        }
                    }
                } else if (event.type() == EventType.FINISHED) {
                    finished.add(event.streamId());
                    if (server && autoRespond && !headers.get(event.streamId()).stream().anyMatch(h -> h.value().startsWith("/datagram"))) {
                        var body = bodies.getOrDefault(event.streamId(), new ByteArrayOutputStream()).toByteArray();
                        var content = responseBody == null ? body : responseBody;
                        var response = ByteBuffer.allocate(5 + content.length);
                        response.put(bytes("echo:")).put(content).flip();
                        session.sendResponse(event.streamId(), List.of(new Header(":status", "200")), false);
                        assertTrue(session.sendBody(event.streamId(), response, true));
                    }
                } else if (event.type() == EventType.RESET) {
                    resets.put(event.streamId(), event.errorCode());
                } else if (event.type() == EventType.PRIORITY_UPDATE) {
                    priorities.put(event.streamId(), event.priority());
                }
                return true;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

    }

    private static final class Pair implements AutoCloseable {
        final TestClockFDs clock = new TestClockFDs();
        final SelectorEventLoop loop = SelectorEventLoop.open(clock);
        final List<QuicEndpoint> endpoints = new ArrayList<>();
        final MemoryDatagramFD serverFD;
        final MemoryDatagramFD clientFD;
        final QuicEndpoint serverEndpoint;
        final QuicEndpoint clientEndpoint;
        final QuicConnection clientConnection;
        final QuicConnection serverConnection;
        final Events server = new Events(true, false);
        final Events client = new Events(false, true);
        final H3Session clientSession;
        final H3Session serverSession;

        final QuicConfig.TransportLimits limits;

        Pair(Path directory) throws Exception {
            this(directory, QuicConfig.DEFAULT_TRANSPORT_LIMITS);
        }

        Pair(Path directory, QuicConfig.TransportLimits limits) throws Exception {
            this(directory, limits, null, null);
        }

        Pair(Path directory, QuicConfig.TransportLimits limits,
             QuicConnection.H3ConfigOptions clientH3Options,
             QuicConnection.H3ConfigOptions serverH3Options) throws Exception {
            this.limits = limits;
            loop.setBeforePoll(() -> 0);
            serverFD = new MemoryDatagramFD("127.0.0.1", 443);
            serverFD.selector = loop.selector;
            clientFD = new MemoryDatagramFD("127.0.0.1", 12345);
            clientFD.selector = loop.selector;
            clientFD.link(serverFD);
            serverEndpoint = endpoint(serverFD, directory, true);
            clientEndpoint = endpoint(clientFD, directory, false);
            clientConnection = clientEndpoint.connect("localhost", serverFD.localAddress);
            var accepted = new ArrayList<QuicConnection>();
            drive(() -> {
                var connection = serverEndpoint.acceptConnection();
                if (connection != null) {
                    accepted.add(connection);
                }
                return clientConnection.isEstablished() && accepted.size() == 1;
            });
            serverConnection = accepted.get(0);
            if (clientH3Options == null) {
                clientSession = clientConnection.createHttp3Session(client);
            } else {
                clientSession = clientConnection.createHttp3Session(client, clientH3Options);
            }
            if (serverH3Options == null) {
                serverSession = serverConnection.createHttp3Session(server);
            } else {
                serverSession = serverConnection.createHttp3Session(server, serverH3Options);
            }
        }

        private QuicEndpoint endpoint(MemoryDatagramFD fd, Path directory, boolean server) throws IOException {
            var config = new QuicConfig(limits).setApplicationProtocols(List.of("h3"))
                .setVerifyPeer(false).enableDatagram(16, 16);
            if (server) {
                config.loadCertificateChain(directory.resolve("cert.pem").toString())
                    .loadPrivateKey(directory.resolve("key.pem").toString());
            }
            var endpoint = new QuicEndpoint(loop, fd, config, server, true);
            endpoints.add(endpoint);
            return endpoint;
        }

        void drive(BooleanSupplier condition) throws InterruptedException {
            for (int i = 0; i < 5000; ++i) {
                clock.nanos += 1_000_000;
                loop.onePoll();
                if (condition.getAsBoolean()) {
                    return;
                }
                Thread.sleep(1);
            }
            var error = new AssertionError("HTTP/3 memory endpoint did not make progress; client failure=" +
                (clientSession == null ? null : clientSession.failure()) +
                ", server failure=" + (serverSession == null ? null : serverSession.failure()) +
                ", client endpoint=" + clientEndpoint.getFailure() + ", server endpoint=" + serverEndpoint.getFailure() +
                ", connections=" + clientEndpoint.connectionCount() + "/" + serverEndpoint.connectionCount() +
                ", established=" + clientConnection.isEstablished() + ", closed=" + clientConnection.isClosed() +
                ", server state=" + serverConnection.isClosed() + "/" + serverConnection.isDraining() +
                "/" + serverConnection.timeoutAsNanos() + ", clock=" + clock.nanos +
                ", packets=" + clientEndpoint.receivedPacketCount() + "/" + clientEndpoint.sentPacketCount() +
                "/" + serverEndpoint.receivedPacketCount() + "/" + serverEndpoint.sentPacketCount() +
                ", server events=" + server.headers.keySet() + "/" + server.finished + "/" + server.bodies +
                ", client finished=" + client.finished + ", queued=" + clientSession.queuedBodyBytes() +
                ", pending=" + clientEndpoint.pendingPacketCount() + "/" + serverEndpoint.pendingPacketCount() +
                ", dropped=" + clientEndpoint.droppedPacketCount() + "/" + serverEndpoint.droppedPacketCount() +
                ", client events=" + client.all + ", server all=" + server.all);
            if (clientSession != null && clientSession.failure() != null) {
                error.initCause(clientSession.failure());
            } else if (serverSession != null && serverSession.failure() != null) {
                error.initCause(serverSession.failure());
            }
            throw error;
        }

        @Override
        public void close() throws Exception {
            for (int i = endpoints.size() - 1; i >= 0; --i) {
                endpoints.get(i).close();
            }
            loop.close();
        }
    }
}
