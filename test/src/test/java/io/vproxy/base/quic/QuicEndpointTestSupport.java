package io.vproxy.base.quic;

import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.test.tool.TestClockFDs;
import io.vproxy.vfd.Event;
import io.vproxy.vfd.IPPort;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

public final class QuicEndpointTestSupport {
    private QuicEndpointTestSupport() {
    }

    public static void run(Path directory) throws Exception {
        var clock = new TestClockFDs();
        var loop = SelectorEventLoop.open(clock);
        loop.setBeforePoll(() -> 0);
        var endpoints = new ArrayList<QuicEndpoint>();
        try {
            var serverFD = fd(loop, "127.0.0.1", 443);
            var server = endpoint(loop, serverFD, directory, true, endpoints);
            var clientFD1 = fd(loop, "127.0.0.1", 12345);
            clientFD1.link(serverFD);
            var client1 = endpoint(loop, clientFD1, directory, false, endpoints);
            var connection1 = client1.connect("localhost", serverFD.localAddress);
            var accepted = new ArrayList<QuicConnection>();
            drive(loop, clock, server, accepted, () -> connection1.isEstablished() && accepted.size() == 1);
            assertEquals(1, client1.connectionCount());
            assertEquals(1, server.connectionCount());
            long dropped = server.droppedPacketCount();
            var invalidToken = new byte[1200];
            invalidToken[0] = (byte) 0xc0;
            invalidToken[4] = 1;
            invalidToken[5] = 8;
            Arrays.fill(invalidToken, 6, 14, (byte) 71);
            invalidToken[14] = 8;
            Arrays.fill(invalidToken, 15, 23, (byte) 72);
            invalidToken[23] = 1;
            server.receive(new IPPort("127.0.0.1", 54321), ByteBuffer.wrap(invalidToken));
            assertEquals(1, server.connectionCount());
            assertEquals(dropped + 1, server.droppedPacketCount());
            var serverConnection = accepted.get(0);
            assertEquals(4, connection1.sourceIds().size());
            assertEquals(4, serverConnection.sourceIds().size());
            assertEquals(4, client1.connectionIdCount());
            assertEquals(4, server.connectionIdCount());
            var firstCid = connection1.sourceIds().get(0);
            var replacementCid = new byte[]{99, 98, 97, 96, 95, 94, 93, 92};
            assertEquals(4, connection1.addSourceId(replacementCid, new byte[16]));
            drive(loop, clock, server, accepted, () -> {
                try {
                    return client1.connectionIdCount() == 4 &&
                        connection1.sourceIds().stream().noneMatch(cid -> Arrays.equals(cid, firstCid));
                } catch (IOException e) {
                    throw new AssertionError(e);
                }
            });
            assertEquals(4, connection1.sourceIds().size());
            assertEquals(4, server.connectionIdCount());
            assertEquals(1, server.connectionCount());

            assertEquals(3, connection1.sendStream(16, ByteBuffer.wrap("cid".getBytes(StandardCharsets.UTF_8)), true).result());
            drive(loop, clock, server, accepted, () -> serverConnection.readableStream() >= 0);
            assertEquals(16, serverConnection.readableStream());
            var cidBuffer = ByteBuffer.allocate(3);
            assertEquals(3, serverConnection.receiveStream(16, cidBuffer).result());
            assertEquals("cid", string(cidBuffer));

            String[] messages = {"first", "second", "third"};
            for (int i = 0; i < messages.length; ++i) {
                assertEquals(messages[i].length(), connection1.sendStream(i * 4L,
                    ByteBuffer.wrap(messages[i].getBytes(StandardCharsets.UTF_8)), true).result());
            }
            var streams = new HashMap<Long, String>();
            for (int i = 0; i < messages.length; ++i) {
                drive(loop, clock, server, accepted, () -> serverConnection.readableStream() >= 0);
                long stream = serverConnection.readableStream();
                var readBuffer = ByteBuffer.allocate(64);
                var read = serverConnection.receiveStream(stream, readBuffer);
                assertTrue(read.result() > 0);
                assertTrue(read.fin());
                streams.put(stream, string(readBuffer));
            }
            assertEquals("first", streams.get(0L));
            assertEquals("second", streams.get(4L));
            assertEquals("third", streams.get(8L));

            assertEquals(6, serverConnection.sendStream(0, ByteBuffer.wrap("answer".getBytes(StandardCharsets.UTF_8)), true).result());
            drive(loop, clock, server, accepted, () -> connection1.readableStream() >= 0);
            var answerBuffer = ByteBuffer.allocate(16);
            var answer = connection1.receiveStream(0, answerBuffer);
            assertEquals(6, answer.result());
            assertTrue(answer.fin());
            assertEquals("answer", string(answerBuffer));

            assertEquals(QuicConnection.DatagramSendResult.QUEUED,
                connection1.trySendDatagram(ByteBuffer.wrap(new byte[]{42})));
            drive(loop, clock, server, accepted, () -> serverConnection.datagramReceiveFrontLength() == 1);
            var datagram = ByteBuffer.allocate(1);
            assertEquals(1, serverConnection.receiveDatagram(datagram));
            assertEquals(42, datagram.get(0));

            clientFD1.setBlocked(true);
            connection1.sendStream(12, ByteBuffer.wrap("blocked".getBytes(StandardCharsets.UTF_8)), false);
            drive(loop, clock, server, accepted, () -> client1.blockedSendCount() > 0);
            assertTrue(client1.pendingPacketCount() > 0);
            assertTrue(loop.getOps(clientFD1).have(Event.WRITABLE));
            var blockedPacket = clientFD1.attempts.getLast();
            int attempts = clientFD1.attempts.size();
            int pendingBytes = client1.pendingPacketBytes();
            for (int i = 0; i < 3; ++i) {
                loop.onePoll();
            }
            assertEquals(attempts, clientFD1.attempts.size());
            assertEquals(pendingBytes, client1.pendingPacketBytes());
            clientFD1.setBlocked(false);
            drive(loop, clock, server, accepted, () -> client1.pendingPacketCount() == 0);
            assertArrayEquals(blockedPacket, clientFD1.attempts.getLast());
            drive(loop, clock, server, accepted, () -> serverConnection.readableStream() >= 0);
            assertEquals(12, serverConnection.readableStream());
            var unblockedBuffer = ByteBuffer.allocate(16);
            var unblocked = serverConnection.receiveStream(12, unblockedBuffer);
            assertEquals(7, unblocked.result());
            assertEquals("blocked", string(unblockedBuffer));

            var clientFD2 = fd(loop, "127.0.0.1", 12346);
            clientFD2.link(serverFD);
            clientFD2.duplicateNextSend = true;
            var client2 = endpoint(loop, clientFD2, directory, false, endpoints);
            var connection2 = client2.connect("localhost", serverFD.localAddress);
            drive(loop, clock, server, accepted, () -> connection2.isEstablished() && accepted.size() == 2);
            assertEquals(2, server.connectionCount());
            var retries = serverFD.delivered.stream().map(MemoryDatagramFD.Packet::bytes)
                .filter(p -> (p[0] & 0xf0) == 0xf0).toList();
            assertTrue(retries.size() >= 2);
            assertArrayEquals(retries.get(0), retries.get(1));

            var clientFD3 = fd(loop, "127.0.0.1", 12347);
            clientFD3.link(serverFD);
            serverFD.dropIncoming = true;
            var client3 = endpoint(loop, clientFD3, directory, false, endpoints);
            var connection3 = client3.connect("localhost", serverFD.localAddress);
            drive(loop, clock, server, accepted, () -> !clientFD3.attempts.isEmpty());
            assertEquals(2, server.connectionCount());
            long nativeTimeout = connection3.timeoutAsNanos();
            assertTrue(nativeTimeout >= 0);
            Thread.sleep(Math.min(3000, nativeTimeout / 1_000_000 + 50));
            serverFD.dropIncoming = false;
            drive(loop, clock, server, accepted, () -> connection3.isEstablished() && accepted.size() == 3);
            assertEquals(3, server.connectionCount());

            clientFD3.shortWriteOnce = true;
            connection3.sendStream(0, ByteBuffer.wrap(new byte[]{1}), false);
            drive(loop, clock, server, accepted, client3::isClosed);
            assertNotNull(client3.getFailure());
            assertTrue(client3.getFailure().getMessage().contains("short UDP"));
        } finally {
            for (int i = endpoints.size() - 1; i >= 0; --i) {
                endpoints.get(i).close();
            }
            loop.close();
        }
    }

    public static void runLossAndClose(Path directory) throws Exception {
        var clock = new TestClockFDs();
        var loop = SelectorEventLoop.open(clock);
        loop.setBeforePoll(() -> 0);
        var endpoints = new ArrayList<QuicEndpoint>();
        try {
            var serverFD = fd(loop, "127.0.0.1", 443);
            var server = endpoint(loop, serverFD, directory, true, endpoints);
            var clientFD = fd(loop, "127.0.0.1", 12345);
            clientFD.link(serverFD);
            var client = endpoint(loop, clientFD, directory, false, endpoints);
            var connection = client.connect("localhost", serverFD.localAddress);
            var accepted = new ArrayList<QuicConnection>();
            drive(loop, clock, server, accepted, () -> connection.isEstablished() && accepted.size() == 1);
            var serverConnection = accepted.get(0);
            assertTrue(server.retryPacketCount() >= 1);
            drive(loop, clock, server, accepted, () -> client.pendingPacketCount() == 0 && server.pendingPacketCount() == 0);

            int attempts = clientFD.attempts.size();
            clientFD.dropNextSend = true;
            assertEquals(QuicConnection.DatagramSendResult.QUEUED,
                connection.trySendDatagram(ByteBuffer.wrap(new byte[]{1})));
            drive(loop, clock, server, accepted, () -> clientFD.attempts.size() > attempts);
            assertEquals(-1, serverConnection.datagramReceiveFrontLength());

            var reliable = "reliable".getBytes(StandardCharsets.UTF_8);
            assertEquals(reliable.length, connection.sendStream(0, ByteBuffer.wrap(reliable), false).result());
            assertEquals(QuicConnection.DatagramSendResult.QUEUED,
                connection.trySendDatagram(ByteBuffer.wrap(new byte[]{2})));
            drive(loop, clock, server, accepted, () -> serverConnection.readableStream() >= 0 &&
                serverConnection.datagramReceiveFrontLength() >= 0);
            var input = ByteBuffer.allocate(reliable.length);
            assertEquals(reliable.length, serverConnection.receiveStream(0, input).result());
            assertEquals("reliable", string(input));
            assertEquals(1, serverConnection.datagramReceiveFrontLength());
            var datagram = ByteBuffer.allocate(1);
            assertEquals(1, serverConnection.receiveDatagram(datagram));
            assertEquals(2, datagram.get(0));
            assertEquals(-1, serverConnection.datagramReceiveFrontLength());

            long timeout = connection.timeoutAsNanos();
            if (timeout >= 0) {
                Thread.sleep(Math.min(250, timeout / 1_000_000 + 50));
            }
            for (int i = 0; i < 32; ++i) {
                clock.nanos += 1_000_000;
                loop.onePoll();
                assertNull(server.acceptConnection());
            }
            assertEquals(-1, serverConnection.datagramReceiveFrontLength());
            assertEquals(QuicConnection.DatagramSendResult.QUEUED,
                connection.trySendDatagram(ByteBuffer.wrap(new byte[]{3})));
            drive(loop, clock, server, accepted, () -> serverConnection.datagramReceiveFrontLength() >= 0);
            datagram.clear();
            assertEquals(1, serverConnection.receiveDatagram(datagram));
            assertEquals(3, datagram.get(0));
            assertEquals(-1, serverConnection.datagramReceiveFrontLength());

            assertEquals(0, connection.initiateClose(23, "done"));
            assertEquals(1, client.connectionCount());
            assertTrue(client.connectionIdCount() > 0);
            drive(loop, clock, server, accepted,
                () -> connection.isDraining() && serverConnection.isDraining());
            assertTrue(connection.isDraining());
            assertTrue(serverConnection.isDraining());
            assertEquals(1, server.connectionCount());
            assertTrue(server.connectionIdCount() > 0);
            assertNull(server.acceptConnection());
            server.shutdown();
            assertFalse(server.isClosed());
            assertEquals(1, server.connectionCount());
            assertNull(server.acceptConnection());
            long deadline = System.nanoTime() + 10_000_000_000L;
            while (client.connectionCount() != 0 || server.connectionCount() != 0) {
                if (System.nanoTime() >= deadline) {
                    fail("QUIC draining did not finish: client=" + client.connectionCount() +
                        ", server=" + server.connectionCount());
                }
                clock.nanos += 1_000_000;
                loop.onePoll();
                assertNull(server.acceptConnection());
                Thread.sleep(1);
            }
            assertTrue(connection.isClosed());
            assertTrue(serverConnection.isClosed());
            assertEquals(0, client.connectionIdCount());
            assertEquals(0, server.connectionIdCount());
            assertEquals(0, client.pendingPacketCount());
            assertEquals(0, server.pendingPacketCount());
        } finally {
            for (int i = endpoints.size() - 1; i >= 0; --i) {
                endpoints.get(i).close();
            }
            loop.close();
        }
    }

    public static void runBlockedStreamTimeout(Path directory) throws Exception {
        var clock = new TestClockFDs();
        var loop = SelectorEventLoop.open(clock);
        loop.setBeforePoll(() -> 0);
        var endpoints = new ArrayList<QuicEndpoint>();
        try {
            var serverFD = fd(loop, "127.0.0.1", 443);
            var server = endpoint(loop, serverFD, directory, true, endpoints);
            var clientFD = fd(loop, "127.0.0.1", 12345);
            clientFD.link(serverFD);
            var client = endpoint(loop, clientFD, directory, false, endpoints);
            var connection = client.connect("localhost", serverFD.localAddress);
            var accepted = new ArrayList<QuicConnection>();
            drive(loop, clock, server, accepted, () -> connection.isEstablished() && accepted.size() == 1);
            var serverConnection = accepted.get(0);

            var expected = new byte[256 * 1024];
            for (int i = 0; i < expected.length; ++i) {
                expected[i] = (byte) i;
            }
            var output = ByteBuffer.wrap(expected);
            serverFD.dropIncoming = true;
            assertTrue(connection.sendStream(0, output, false).result() > 0);
            assertTrue(output.hasRemaining());
            for (int i = 0; i < 4; ++i) {
                clock.nanos += 1_000_000;
                loop.onePoll();
            }
            int attempts = clientFD.attempts.size();
            assertTrue(attempts > 0);
            long flushes = client.flushCount();

            long deadline = System.nanoTime() + 5_000_000_000L;
            while (clientFD.attempts.size() == attempts) {
                assertTrue("a blocked stream postponed QUIC retransmission", System.nanoTime() < deadline);
                long result = connection.sendStream(0, output, false).result();
                assertTrue(result >= 0 || result == -1);
                clock.nanos += 1_000_000;
                loop.onePoll();
                if (clientFD.attempts.size() == attempts && result == -1) {
                    assertEquals("a blocked write requested another packet flush", flushes, client.flushCount());
                }
                flushes = client.flushCount();
                Thread.sleep(1);
            }
            serverFD.dropIncoming = false;

            var received = new ByteArrayOutputStream();
            boolean finSent = false;
            boolean finReceived = false;
            for (int i = 0; i < 10_000 && (received.size() != expected.length || !finReceived); ++i) {
                if (output.hasRemaining()) {
                    long result = connection.sendStream(0, output, false).result();
                    assertTrue(result >= 0 || result == -1);
                } else if (!finSent) {
                    assertEquals(0, connection.sendStream(0, ByteBuffer.allocate(0), true).result());
                    finSent = true;
                }
                clock.nanos += 1_000_000;
                loop.onePoll();
                while (serverConnection.pollReadableStream() >= 0) {
                    var input = ByteBuffer.allocate(65_535);
                    while (true) {
                        var read = serverConnection.receiveStream(0, input);
                        if (read.result() < 0) {
                            break;
                        }
                        input.flip();
                        received.write(input.array(), 0, Math.toIntExact(read.result()));
                        if (read.fin()) {
                            finReceived = true;
                            break;
                        }
                        if (read.result() == 0) {
                            break;
                        }
                        input.clear();
                    }
                }
                Thread.sleep(1);
            }
            assertFalse(output.hasRemaining());
            assertTrue(finSent);
            assertTrue(finReceived);
            assertArrayEquals(expected, received.toByteArray());
        } finally {
            for (int i = endpoints.size() - 1; i >= 0; --i) {
                endpoints.get(i).close();
            }
            loop.close();
        }
    }

    private static MemoryDatagramFD fd(SelectorEventLoop loop, String ip, int port) {
        var fd = new MemoryDatagramFD(ip, port);
        fd.selector = loop.selector;
        return fd;
    }

    private static QuicEndpoint endpoint(SelectorEventLoop loop, MemoryDatagramFD fd, Path directory,
                                         boolean server, List<QuicEndpoint> endpoints) throws IOException {
        var config = new QuicConfig()
            .setApplicationProtocols(List.of("quic-test"))
            .setVerifyPeer(false)
            .enableDatagram(16, 16);
        if (server) {
            config.loadCertificateChain(directory.resolve("cert.pem").toString())
                .loadPrivateKey(directory.resolve("key.pem").toString());
        }
        var endpoint = new QuicEndpoint(loop, fd, config, server, true);
        endpoints.add(endpoint);
        return endpoint;
    }

    private static void drive(SelectorEventLoop loop, TestClockFDs clock, QuicEndpoint server,
                              List<QuicConnection> accepted, BooleanSupplier condition) {
        for (int i = 0; i < 5000; ++i) {
            clock.nanos += 1_000_000;
            loop.onePoll();
            var connection = server.acceptConnection();
            if (connection != null) {
                accepted.add(connection);
            }
            if (condition.getAsBoolean()) {
                return;
            }
        }
        fail("memory QUIC endpoint did not make progress");
    }

    private static String string(ByteBuffer buffer) {
        buffer.flip();
        return StandardCharsets.UTF_8.decode(buffer).toString();
    }
}
