package io.vproxy.base.quic;

import io.vproxy.base.quic.h3.H3Session;
import io.vproxy.base.quic.h3.H3Session.H3Event;
import io.vproxy.base.quic.h3.H3Session.Header;
import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.base.util.OS;
import io.vproxy.base.util.thread.VProxyThread;
import io.vproxy.vfd.FDProvider;
import io.vproxy.vfd.FDs;
import io.vproxy.vfd.IPPort;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.junit.Assert.*;

public final class QuicH3InteropTestSupport {
    private static final int REQUEST_COUNT = 4;
    private static final int REQUEST_BODY_SIZE = 128 * 1024;
    private static final int RESPONSE_BODY_SIZE = 256 * 1024;
    private static final Set<Long> STREAM_IDS = Set.of(0L, 4L, 8L, 12L);
    private static final Pattern LISTENING = Pattern.compile("listening on 127\\.0\\.0\\.1:(\\d+)");

    private QuicH3InteropTestSupport() {
    }

    public static void runOfficialClient(Path directory) throws Exception {
        var client = app("quiche-client");
        var requestBody = new byte[REQUEST_BODY_SIZE];
        for (int i = 0; i < requestBody.length; ++i) {
            requestBody[i] = (byte) (i * 13 + 7);
        }
        var bodyFile = directory.resolve("request-body.bin");
        Files.write(bodyFile, requestBody);
        var responses = Files.createDirectory(directory.resolve("responses"));

        try (var server = new JavaServer(directory, false)) {
            var log = directory.resolve("official-client.log");
            var process = new ProcessBuilder(client.toString(),
                "--no-verify", "--wire-version", "1", "--http-version", "HTTP/3",
                "--connect-to", server.endpoint.getLocalAddress().formatToIPPortString(),
                "--method", "POST", "--body", bodyFile.toString(),
                "--requests", Integer.toString(REQUEST_COUNT),
                "--dump-responses", responses.toString(),
                "-H", "x-client: official",
                "https://localhost/interop");
            process.environment().put("RUST_LOG", "info");
            var running = process.redirectErrorStream(true).redirectOutput(log.toFile()).start();
            try {
                if (!running.waitFor(25, TimeUnit.SECONDS)) {
                    fail("official quiche client did not finish\n" + readLog(log));
                }
                assertEquals("official quiche client failed\n" + readLog(log) + "\n" + server.diagnostics(), 0, running.exitValue());
                onLoop(server.loop, () -> {
                    server.assertSuccessful();
                    return null;
                });
                var names = new ArrayList<String>();
                try (var files = Files.list(responses)) {
                    for (var file : files.toList()) {
                        names.add(file.getFileName().toString());
                    }
                }
                names.sort(null);
                assertEquals(List.of("interop", "interop.2", "interop.3", "interop.4"), names);
                for (var name : names) {
                    assertArrayEquals(expectedResponseBody(), Files.readAllBytes(responses.resolve(name)));
                }
            } finally {
                stopProcess(running);
            }
        }
    }

    public static void runExtendedConnectDatagram(Path directory) throws Exception {
        var client = app("vproxy-h3-interop");
        try (var server = new JavaServer(directory, true)) {
            var log = directory.resolve("rust-h3-interop.log");
            var process = new ProcessBuilder(client.toString(),
                server.endpoint.getLocalAddress().formatToIPPortString());
            var running = process.redirectErrorStream(true).redirectOutput(log.toFile()).start();
            try {
                if (!running.waitFor(25, TimeUnit.SECONDS)) {
                    fail("Rust Extended CONNECT-UDP client did not finish\n" + readLog(log));
                }
                assertEquals("Rust Extended CONNECT-UDP client failed\n" + readLog(log) + "\n" + server.diagnostics(),
                    0, running.exitValue());
                onLoop(server.loop, () -> {
                    server.assertSuccessful();
                    return null;
                });
            } finally {
                stopProcess(running);
            }
        }
    }

    public static void runOfficialServer(Path directory) throws Exception {
        var server = app("quiche-server");
        var root = Files.createDirectory(directory.resolve("www"));
        var log = directory.resolve("official-server.log");
        var process = new ProcessBuilder(server.toString(),
            "--listen", "127.0.0.1:0", "--cert", directory.resolve("cert.pem").toString(),
            "--key", directory.resolve("key.pem").toString(), "--root", root.toString(),
            "--http-version", "HTTP/3", "--disable-gso", "--disable-pacing");
        process.environment().put("RUST_LOG", "info");
        var running = process.redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            var remote = waitForListening(running, log);
            runJavaClient(directory, remote, log);
        } finally {
            stopProcess(running);
        }
    }

    private static void runJavaClient(Path directory, IPPort remote, Path serverLog) throws Exception {
        FDs fds = FDProvider.get().getProvided();
        var loop = SelectorEventLoop.open(fds);
        loop.setBeforePoll(() -> 10);
        QuicEndpoint endpoint = null;
        try {
            var config = new QuicConfig().setApplicationProtocols(List.of("h3"))
                .setVerifyPeer(true).loadVerifyLocations(directory.resolve("cert.pem").toString());
            endpoint = QuicEndpoint.bind(loop, fds, new IPPort("127.0.0.1", 0), config, false);
            var connection = endpoint.connect("vproxy.cassite.net", remote);
            drive(loop, () -> connection.isEstablished() || connection.isClosed(),
                "Java HTTP/3 client handshake failed", endpoint, null, serverLog);
            assertFalse("Java HTTP/3 client failed to establish\n" + readLog(serverLog), connection.isClosed());
            var events = new ClientEvents();
            var session = connection.createHttp3Session(events);
            for (int i = 0; i < REQUEST_COUNT; ++i) {
                var request = session.sendRequest(List.of(
                    new Header(":method", "GET"),
                    new Header(":scheme", "https"),
                    new Header(":authority", "localhost"),
                    new Header(":path", "/stream-bytes/" + RESPONSE_BODY_SIZE)), true);
                assertEquals(i * 4L, request.streamId());
                assertTrue(request.isLocalFinished());
            }
            drive(loop, () -> events.finished.size() == REQUEST_COUNT || connection.isClosed(),
                "Java HTTP/3 client did not receive four complete responses", endpoint, session, serverLog);
            assertNull(session.failure());
            assertTrue(events.resets.isEmpty());
            assertEquals(STREAM_IDS, events.headers.keySet());
            assertEquals(STREAM_IDS, events.finished);
            for (long streamId : STREAM_IDS) {
                var headers = events.headers.get(streamId);
                assertEquals("200", header(headers, ":status"));
                assertEquals("quiche", header(headers, "server"));
                assertEquals(Integer.toString(RESPONSE_BODY_SIZE), header(headers, "content-length"));
                var body = events.bodies.get(streamId).toByteArray();
                assertEquals(RESPONSE_BODY_SIZE, body.length);
                for (byte value : body) {
                    assertEquals(0x57, value);
                }
            }
        } finally {
            if (endpoint != null) {
                endpoint.close();
            }
            loop.close();
        }
    }

    private static void drive(SelectorEventLoop loop, java.util.function.BooleanSupplier condition, String message,
                              QuicEndpoint endpoint, H3Session session, Path serverLog) {
        long deadline = System.nanoTime() + 25_000_000_000L;
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            loop.onePoll();
        }
        if (!condition.getAsBoolean()) {
            fail(message + "; endpoint failure=" + endpoint.getFailure() +
                ", session failure=" + (session == null ? null : session.failure()) +
                "\n" + readLog(serverLog));
        }
    }

    private static IPPort waitForListening(Process process, Path log) throws Exception {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < deadline) {
            var matcher = LISTENING.matcher(readLog(log));
            if (matcher.find()) {
                return new IPPort("127.0.0.1", Integer.parseInt(matcher.group(1)));
            }
            if (!process.isAlive()) {
                fail("official quiche server exited with " + process.exitValue() + "\n" + readLog(log));
            }
            Thread.sleep(5);
        }
        fail("official quiche server did not report its listening address\n" + readLog(log));
        return null;
    }

    private static Path app(String name) {
        var executable = OS.isWindows() ? name + ".exe" : name;
        var property = System.getProperty("vproxy.test.quiche.apps");
        if (property != null && !property.isBlank()) {
            var path = Path.of(property).resolve(executable);
            assertTrue("official quiche application is missing or not executable: " + path,
                Files.isRegularFile(path) && Files.isExecutable(path));
            return path;
        }
        var target = defaultQuicheTarget();
        if (target != null) {
            for (var base : List.of(Path.of("build", "quiche"), Path.of("..", "build", "quiche"))) {
                var candidate = base.resolve(target).resolve("target").resolve(target).resolve("release").resolve(executable);
                if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                    return candidate.toAbsolutePath().normalize();
                }
            }
        }
        var buildCmd = OS.isWindows()
            ? ".\\make.ps1 quiche-interop"
            : "bash misc/quiche/build.sh --interop";
        fail("official quiche application " + executable
            + " is required; build it with `" + buildCmd + "`"
            + " or pass -Dvproxy.test.quiche.apps=<dir>");
        return null;
    }

    private static String defaultQuicheTarget() {
        var arch = OS.arch();
        if (OS.isWindows()) {
            return arch + "-pc-windows-msvc";
        }
        if (OS.isMac()) {
            return arch + "-apple-darwin";
        }
        if (OS.isLinux()) {
            return arch + "-unknown-linux-gnu";
        }
        return null;
    }

    private static String readLog(Path log) {
        try {
            return Files.exists(log) ? Files.readString(log) : "no process log";
        } catch (IOException e) {
            return "failed to read process log " + log + ": " + e;
        }
    }

    private static void stopProcess(Process process) throws InterruptedException {
        if (!process.isAlive()) {
            return;
        }
        process.destroy();
        if (process.waitFor(2, TimeUnit.SECONDS)) {
            return;
        }
        process.destroyForcibly();
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            throw new AssertionError("external quiche process did not terminate: " + process);
        }
    }

    private static <T> T onLoop(SelectorEventLoop loop, Callable<T> callable) throws Exception {
        var task = new FutureTask<>(callable);
        loop.runOnLoop(task);
        return task.get(10, TimeUnit.SECONDS);
    }

    private static String header(List<Header> headers, String name) {
        return headers.stream().filter(h -> h.name().equals(name)).map(Header::value)
            .reduce((a, b) -> {
                throw new AssertionError("duplicate HTTP/3 header " + name);
            }).orElse(null);
    }

    private static byte[] expectedResponseBody() {
        var body = new byte[RESPONSE_BODY_SIZE];
        for (int i = 0; i < body.length; ++i) {
            body[i] = (byte) (i * 31 + 17);
        }
        return body;
    }

    private static final class JavaServer implements AutoCloseable {
        final SelectorEventLoop loop;
        final QuicEndpoint endpoint;
        final ServerEvents events;
        H3Session session;

        JavaServer(Path directory, boolean datagram) throws Exception {
            events = new ServerEvents(datagram);
            FDs fds = FDProvider.get().getProvided();
            loop = SelectorEventLoop.open(fds);
            loop.setBeforePoll(() -> 10);
            try {
                loop.loop(r -> VProxyThread.create(r, "quiche-h3-interop-server"));
                endpoint = onLoop(loop, () -> {
                    var config = new QuicConfig().setApplicationProtocols(List.of("h3"))
                        .setVerifyPeer(false)
                        .loadCertificateChain(directory.resolve("cert.pem").toString())
                        .loadPrivateKey(directory.resolve("key.pem").toString());
                    if (datagram) {
                        config.enableDatagram(16, 16);
                    }
                    var result = QuicEndpoint.bind(loop, fds, new IPPort("127.0.0.1", 0), config, true);
                    events.endpoint = result;
                    result.setConnectionListener(new QuicEndpoint.ConnectionListener() {
                        @Override
                        public void onProgress(QuicConnection connection) {
                            if (events.resumeReset && session != null &&
                                endpoint.receivedPacketCount() > events.resetPacketCount) {
                                events.resumeReset = false;
                                session.resume();
                            }
                        }

                        @Override
                        public void onEstablished(QuicConnection connection) {
                            if (session != null) {
                                throw new IllegalStateException("unexpected second HTTP/3 connection");
                            }
                            try {
                                session = connection.createHttp3Session(events, events.datagram);
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                        }

                        @Override
                        public void onClosed(QuicConnection connection) {
                        }
                    });
                    return result;
                });
            } catch (Throwable t) {
                loop.close();
                throw t;
            }
        }

        String diagnostics() throws Exception {
            return onLoop(loop, () -> {
                var s = session;
                return "server active=" + (s == null ? -1 : s.activeRequestCount()) +
                    ", queuedBody=" + (s == null ? -1 : s.queuedBodyBytes()) +
                    ", partialBodyWrites=" + (s == null ? -1 : s.partialBodyWriteCount()) +
                    ", headers=" + events.headers.keySet() + ", finished=" + events.finished +
                    ", responses=" + events.responseFinished + ", endpointFailure=" + endpoint.getFailure() +
                    ", receivedPackets=" + endpoint.receivedPacketCount() + ", sentPackets=" + endpoint.sentPacketCount() +
                    ", pendingPackets=" + endpoint.pendingPacketCount() + ", blockedSends=" + endpoint.blockedSendCount();
            });
        }

        void assertSuccessful() {
            assertNull("Java server endpoint failed", endpoint.getFailure());
            assertNotNull("Java server did not accept an HTTP/3 connection", session);
            assertNull("Java server HTTP/3 session failed", session.failure());
            assertEquals(0, session.activeRequestCount());
            if (events.datagram) {
                assertEquals("received=" + session.receivedDatagramCount() +
                    ", dropped=" + session.droppedDatagramCount(), 6, events.datagrams.size());
            }
            events.assertSuccessful();
        }

        @Override
        public void close() throws Exception {
            try {
                onLoop(loop, () -> {
                    endpoint.close();
                    return null;
                });
            } finally {
                loop.close();
            }
        }
    }

    private static final class ServerEvents implements H3Session.Listener {
        QuicEndpoint endpoint;
        final boolean datagram;
        final Map<Long, List<Header>> headers = new HashMap<>();
        final Map<Long, ByteArrayOutputStream> bodies = new HashMap<>();
        final Set<Long> finished = new HashSet<>();
        final Set<Long> responseFinished = new HashSet<>();
        final List<H3Event> datagrams = new ArrayList<>();
        final Map<Long, Long> resets = new HashMap<>();
        boolean resumeReset;
        long resetPacketCount;
        boolean goAway;

        ServerEvents(boolean datagram) {
            this.datagram = datagram;
        }

        @Override
        public boolean onEvent(H3Session session, H3Event event) {
            try {
                switch (event.type()) {
                    case HEADERS -> {
                        assertNull(headers.put(event.streamId(), event.headers()));
                        var received = event.headers();
                        assertEquals(datagram ? "CONNECT" : "POST", header(received, ":method"));
                        assertEquals("https", header(received, ":scheme"));
                        assertEquals("localhost", header(received, ":authority"));
                        if (datagram) {
                            assertEquals("connect-udp", header(received, ":protocol"));
                            assertEquals("/udp", header(received, ":path"));
                            assertEquals("interop", header(received, "x-rust-client"));
                            session.enableDatagram(event.streamId(), true);
                            session.sendResponse(event.streamId(), List.of(
                                new Header(":status", "200"),
                                new Header("content-length", "0"),
                                new Header("x-java-server", "quiche-interop")),
                                !isDatagramStream(event.streamId()) && event.streamId() != 4);
                            if (!isDatagramStream(event.streamId()) && event.streamId() != 4) {
                                responseFinished.add(event.streamId());
                            }
                        } else {
                            assertEquals("/interop", header(received, ":path"));
                            assertEquals("official", header(received, "x-client"));
                            assertEquals(Integer.toString(REQUEST_BODY_SIZE), header(received, "content-length"));
                        }
                    }
                    case DATA -> {
                        assertTrue(headers.containsKey(event.streamId()));
                        bodies.computeIfAbsent(event.streamId(), id -> new ByteArrayOutputStream())
                            .writeBytes(event.body());
                        if (datagram && event.streamId() == 4 && resetPacketCount == 0) {
                            assertTrue(bodies.get(4L).size() > 0);
                            var signal = "reset-now".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                            assertEquals(QuicConnection.DatagramSendResult.QUEUED,
                                session.trySendDatagram(0, ByteBuffer.wrap(signal)));
                            resetPacketCount = endpoint.receivedPacketCount();
                            resumeReset = true;
                            return false;
                        }
                    }
                    case DATAGRAM -> {
                        assertTrue(datagram);
                        assertTrue(isDatagramStream(event.streamId()));
                        int index = (int) datagrams.stream().filter(e -> e.streamId() == event.streamId()).count();
                        assertEquals("request-" + event.streamId() + "-" + index,
                            new String(event.body(), java.nio.charset.StandardCharsets.UTF_8));
                        datagrams.add(event);
                        var response = ("reply-" + event.streamId() + "-" + index)
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        assertEquals(QuicConnection.DatagramSendResult.QUEUED,
                            session.trySendDatagram(event.streamId(), ByteBuffer.wrap(response)));
                    }
                    case FINISHED -> {
                        assertTrue(finished.add(event.streamId()));
                        assertTrue(headers.containsKey(event.streamId()));
                        if (datagram) {
                            if (responseFinished.contains(event.streamId())) {
                                return true;
                            }
                            assertTrue(isDatagramStream(event.streamId()));
                            assertEquals(3, (int) datagrams.stream().filter(e -> e.streamId() == event.streamId()).count());
                            assertTrue(session.sendBody(event.streamId(), ByteBuffer.allocate(0), true));
                            responseFinished.add(event.streamId());
                            continueNormalResponse(session, event);
                        } else {
                            continueNormalResponse(session, event);
                        }
                    }
                    case RESET -> {
                        assertTrue(datagram);
                        assertEquals(4, event.streamId());
                        assertEquals(91, event.errorCode());
                        resets.put(event.streamId(), event.errorCode());
                        responseFinished.add(event.streamId());
                    }
                    case GOAWAY -> {
                        assertTrue(datagram);
                        assertEquals(0, event.streamId());
                        goAway = true;
                    }
                }
                return true;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        private void continueNormalResponse(H3Session session, H3Event event) throws IOException {
            var body = bodies.getOrDefault(event.streamId(), new ByteArrayOutputStream()).toByteArray();
            assertEquals(datagram ? 0 : REQUEST_BODY_SIZE, body.length);
            if (!datagram) {
                for (int i = 0; i < body.length; ++i) {
                    assertEquals((byte) (i * 13 + 7), body[i]);
                }
                session.sendResponse(event.streamId(), List.of(
                    new Header(":status", "200"),
                    new Header("content-length", Integer.toString(RESPONSE_BODY_SIZE)),
                    new Header("x-java-server", "quiche-interop")), false);
                assertTrue(session.sendBody(event.streamId(), ByteBuffer.wrap(expectedResponseBody()), true));
                responseFinished.add(event.streamId());
            }
        }

        private static boolean isDatagramStream(long streamId) {
            return streamId == 0 || streamId == 256;
        }

        void assertSuccessful() {
            Set<Long> expected = STREAM_IDS;
            Set<Long> expectedFinished = STREAM_IDS;
            if (datagram) {
                expected = new HashSet<>();
                for (long i = 0; i < 65; ++i) {
                    expected.add(i * 4);
                }
                expectedFinished = new HashSet<>(expected);
                expectedFinished.remove(4L);
            }
            assertEquals(expected, headers.keySet());
            assertEquals(expectedFinished, finished);
            assertEquals(expected, responseFinished);
            if (datagram) {
                assertEquals(6, datagrams.size());
                assertEquals(Map.of(4L, 91L), resets);
                assertTrue(goAway);
            } else {
                assertTrue(datagrams.isEmpty());
                assertTrue(resets.isEmpty());
                assertFalse(goAway);
                assertEquals(expected, bodies.keySet());
            }
        }
    }

    private static final class ClientEvents implements H3Session.Listener {
        final Map<Long, List<Header>> headers = new HashMap<>();
        final Map<Long, ByteArrayOutputStream> bodies = new HashMap<>();
        final Set<Long> finished = new HashSet<>();
        final Map<Long, Long> resets = new HashMap<>();

        @Override
        public boolean onEvent(H3Session session, H3Event event) {
            switch (event.type()) {
                case HEADERS -> assertNull(headers.put(event.streamId(), event.headers()));
                case DATA -> {
                    assertTrue(headers.containsKey(event.streamId()));
                    bodies.computeIfAbsent(event.streamId(), id -> new ByteArrayOutputStream())
                        .writeBytes(event.body());
                }
                case FINISHED -> {
                    assertTrue(headers.containsKey(event.streamId()));
                    assertTrue(finished.add(event.streamId()));
                }
                case RESET -> resets.put(event.streamId(), event.errorCode());
            }
            return true;
        }
    }
}
