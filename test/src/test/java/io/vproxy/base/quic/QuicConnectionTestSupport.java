package io.vproxy.base.quic;

import io.vproxy.pni.Allocator;
import io.vproxy.pni.PNIEnv;
import io.vproxy.quiche.QuicheFunc;
import io.vproxy.quiche.QuicheHeader;
import io.vproxy.vfd.IPPort;

import java.io.IOException;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.Assert.*;

public final class QuicConnectionTestSupport {
    private static final byte[] CLIENT_CID = {0, 1, 2, 3, 4, 5, 6, 7};
    private static final byte[] SERVER_CID = {8, 9, 10, 11, 12, 13, 14, 15};

    private QuicConnectionTestSupport() {
    }

    public static void run(Path directory) throws Exception {
        var cert = directory.resolve("cert.pem").toString();
        var key = directory.resolve("key.pem").toString();
        try (var clientConfig = new QuicConfig();
             var serverConfig = new QuicConfig()) {
            clientConfig.setApplicationProtocols(java.util.List.of("quic-test"))
                .setVerifyPeer(false)
                .enableDatagram(16, 16);
            serverConfig.setApplicationProtocols(java.util.List.of("quic-test"))
                .setVerifyPeer(false)
                .enableDatagram(16, 16)
                .loadCertificateChain(cert)
                .loadPrivateKey(key);

            var clientAddress = new IPPort("127.0.0.1", 12345);
            var serverAddress = new IPPort("127.0.0.1", 443);
            QuicConnection client = null;
            QuicConnection server = null;
            try (var allocator = Allocator.ofConfined()) {
                client = QuicConnection.connect(clientConfig, "localhost", clientAddress, serverAddress, CLIENT_CID);
                assertEquals(QuicConnection.DatagramSendResult.NOT_NEGOTIATED,
                    client.trySendDatagram(ByteBuffer.wrap(new byte[]{1})));
                boolean first = true;
                for (int i = 0; i < 128; ++i) {
                    server = pump(allocator, client, server, serverConfig);
                    if (first) {
                        assertNotEquals(-1, client.timeoutAsNanos());
                        first = false;
                    }
                    pump(allocator, server, client, serverConfig);
                    if (client.isEstablished() && server.isEstablished()) {
                        break;
                    }
                }
                assertTrue(client.isEstablished());
                assertTrue(server.isEstablished());
                assertArrayEquals("quic-test".getBytes(StandardCharsets.US_ASCII), client.applicationProtocol());
                assertNotNull(client.peerCertificate());
                assertTrue(client.peerCertificate().length > 0);

                var request = "hello".getBytes(StandardCharsets.UTF_8);
                var write = client.sendStream(0, ByteBuffer.wrap(request), true);
                assertEquals(request.length, write.result());
                assertEquals(0, write.errorCode());
                assertTrue(client.sendStream(0x4000000000000000L, ByteBuffer.wrap(request), false).result() < 0);

                server = pump(allocator, client, server, serverConfig);
                assertEquals(0, server.readableStream());
                var received = ByteBuffer.allocate(16);
                var read = server.receiveStream(0, received);
                assertEquals(request.length, read.result());
                assertTrue(read.fin());
                assertArrayEquals(request, bytes(received, request.length));

                var response = "world".getBytes(StandardCharsets.UTF_8);
                assertEquals(response.length, server.sendStream(0, ByteBuffer.wrap(response), true).result());
                pump(allocator, server, client, serverConfig);
                assertEquals(0, client.readableStream());
                received.clear();
                read = client.receiveStream(0, received);
                assertEquals(response.length, read.result());
                assertTrue(read.fin());
                assertArrayEquals(response, bytes(received, response.length));

                int maximum = Math.toIntExact(client.datagramMaxWritableLength());
                assertEquals(QuicConnection.DatagramSendResult.TOO_LONG,
                    client.trySendDatagram(ByteBuffer.allocate(maximum + 1)));
                assertEquals(QuicConnection.DatagramSendResult.QUEUED,
                    client.trySendDatagram(ByteBuffer.wrap(new byte[]{42})));
                assertEquals(QuicConnection.DatagramSendResult.QUEUED,
                    client.trySendDatagram(ByteBuffer.allocate(0)));
                server = pump(allocator, client, server, serverConfig);
                assertEquals(1, server.datagramReceiveFrontLength());
                var datagram = ByteBuffer.allocate(1);
                assertEquals(1, server.receiveDatagram(datagram));
                assertEquals(42, datagram.get(0));
                assertEquals(0, server.datagramReceiveFrontLength());
                assertEquals(0, server.receiveDatagram(ByteBuffer.allocate(0)));
                assertEquals(-1, server.datagramReceiveFrontLength());

                assertEquals(0, client.initiateClose(0, "done"));
                server = pump(allocator, client, server, serverConfig);
                assertTrue(client.isDraining());
            } finally {
                if (server != null) {
                    server.close();
                }
                if (client != null) {
                    client.close();
                }
            }
        }
    }

    private static QuicConnection pump(Allocator allocator, QuicConnection source, QuicConnection destination,
                                       QuicConfig serverConfig) throws IOException {
        var packet = ByteBuffer.allocateDirect(65_535);
        var token = ByteBuffer.allocateDirect(512);
        var env = new PNIEnv(allocator);
        var header = new QuicheHeader(allocator);
        for (int i = 0; i < 128; ++i) {
            packet.clear();
            var sent = source.send(packet);
            if (sent == null) {
                return destination;
            }
            assertEquals(source.getLocalAddress(), sent.from());
            assertEquals(source.getPeerAddress(), sent.to());
            if (destination == null) {
                assertEquals(0, QuicheFunc.get().headerInfo(env, packet, packet.position(), packet.remaining(),
                    SERVER_CID.length, header, token, 0, token.capacity()));
                var originalCid = Arrays.copyOf(header.getDestinationConnectionId().toArray(ValueLayout.JAVA_BYTE),
                    Byte.toUnsignedInt(header.getDestinationConnectionIdLength()));
                destination = QuicConnection.accept(serverConfig, sent.to(), sent.from(), SERVER_CID, originalCid);
            }
            assertEquals(sent.length(), destination.receive(packet, sent.from(), sent.to()));
        }
        fail("packet pump exceeded its budget");
        return destination;
    }

    private static byte[] bytes(ByteBuffer buffer, int length) {
        var result = new byte[length];
        buffer.flip();
        buffer.get(result);
        return result;
    }
}
