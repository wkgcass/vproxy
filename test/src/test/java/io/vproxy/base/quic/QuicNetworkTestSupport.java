package io.vproxy.base.quic;

import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.base.util.Annotations;
import io.vproxy.base.util.ByteArray;
import io.vproxy.base.util.Consts;
import io.vproxy.base.util.Network;
import io.vproxy.app.app.cmd.handle.resource.SwitchHandle;
import io.vproxy.component.secure.SecurityGroup;
import io.vproxy.vfd.FDs;
import io.vproxy.vfd.IPPort;
import io.vproxy.vfd.IPv4;
import io.vproxy.vfd.IPv6;
import io.vproxy.vfd.MacAddress;
import io.vproxy.vpacket.AbstractIpPacket;
import io.vproxy.vpacket.AbstractPacket;
import io.vproxy.vpacket.Ipv4Packet;
import io.vproxy.vpacket.Ipv6Packet;
import io.vproxy.vpacket.UdpPacket;
import io.vproxy.vswitch.Switch;
import io.vproxy.vswitch.iface.ProgramIface;
import io.vproxy.vswitch.util.SwitchUtils;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

public final class QuicNetworkTestSupport {
    private QuicNetworkTestSupport() {
    }

    public static void runRealUdp(Path directory, FDs fds) throws Exception {
        for (var ip : List.of("127.0.0.1", "::1")) {
            runRealUdp(directory, fds, ip);
        }
    }

    private static void runRealUdp(Path directory, FDs fds, String ip) throws Exception {
        var loop = SelectorEventLoop.open(fds);
        loop.setBeforePoll(() -> 10);
        var endpoints = new ArrayList<QuicEndpoint>();
        try {
            var server = bind(loop, fds, new IPPort(ip, 0), directory, true, endpoints);
            assertTrue(server.getLocalAddress().getPort() > 0);
            var client = bind(loop, fds, new IPPort(ip, 0), directory, false, endpoints);
            assertTrue(client.getLocalAddress().getPort() > 0);
            var connection = client.connect("localhost", server.getLocalAddress());
            var accepted = new ArrayList<QuicConnection>();
            drive(loop, server, accepted, () -> connection.isEstablished() && accepted.size() == 1, ip);
            var serverConnection = accepted.get(0);
            assertEquals(client.getLocalAddress(), serverConnection.getPeerAddress());
            assertTrue(connection.sourceIds().size() >= 2);
            assertTrue(serverConnection.sourceIds().size() >= 2);

            var request = "network".getBytes(StandardCharsets.UTF_8);
            assertEquals(request.length, connection.sendStream(0, ByteBuffer.wrap(request), true).result());
            drive(loop, server, accepted, () -> serverConnection.readableStream() >= 0, ip);
            assertEquals(0, serverConnection.readableStream());
            var input = ByteBuffer.allocate(request.length);
            var read = serverConnection.receiveStream(0, input);
            assertEquals(request.length, read.result());
            assertTrue(read.fin());
            assertEquals("network", string(input));

            var response = "response".getBytes(StandardCharsets.UTF_8);
            assertEquals(response.length, serverConnection.sendStream(0, ByteBuffer.wrap(response), true).result());
            drive(loop, server, accepted, () -> connection.readableStream() >= 0, ip);
            input = ByteBuffer.allocate(response.length);
            read = connection.receiveStream(0, input);
            assertEquals(response.length, read.result());
            assertTrue(read.fin());
            assertEquals("response", string(input));

            assertEquals(QuicConnection.DatagramSendResult.QUEUED,
                connection.trySendDatagram(ByteBuffer.wrap(new byte[]{9})));
            drive(loop, server, accepted, () -> serverConnection.datagramReceiveFrontLength() == 1, ip);
            var datagram = ByteBuffer.allocate(1);
            assertEquals(1, serverConnection.receiveDatagram(datagram));
            assertEquals(9, datagram.get(0));
            assertTrue(server.receivedPacketCount() > 0);
            assertTrue(client.sentPacketCount() > 0);
            assertTrue(server.sentPacketCount() > 0);
        } finally {
            for (int i = endpoints.size() - 1; i >= 0; --i) {
                endpoints.get(i).close();
            }
            loop.close();
        }
    }

    public static void runWildcard(Path directory, FDs fds) throws Exception {
        for (var ip : List.of("0.0.0.0", "::")) {
            var loop = SelectorEventLoop.open(fds);
            loop.setBeforePoll(() -> 10);
            var endpoints = new ArrayList<QuicEndpoint>();
            try {
                var server = bind(loop, fds, new IPPort(ip, 0), directory, true, endpoints);
                assertTrue(server.getLocalAddress().getAddress().isAnyLocalAddress());
                int port = server.getLocalAddress().getPort();
                assertTrue(port > 0);
                var addresses = server.getBoundLocalAddresses();
                assertFalse("no local addresses for " + ip, addresses.isEmpty());
                assertEquals(addresses.size(), addresses.stream().distinct().toList().size());
                for (var remote : addresses) {
                    assertEquals(port, remote.getPort());
                    var observedPeer = observeUdpPeer(remote);
                    var client = bind(loop, fds, new IPPort(remote.getAddress(), 0), directory, false, endpoints);
                    var connection = client.connect("localhost", remote);
                    var accepted = new ArrayList<QuicConnection>();
                    drive(loop, server, accepted, () -> connection.isEstablished() && accepted.size() == 1, ip);
                    var serverConnection = accepted.get(0);
                    var observedAddress = observedPeer.getAddress();
                    if (remote.getAddress() instanceof IPv4) {
                        observedAddress = observedAddress.to4();
                    }
                    assertEquals(remote, serverConnection.getLocalAddress());
                    assertEquals(new IPPort(observedAddress, client.getLocalAddress().getPort()),
                        serverConnection.getPeerAddress());

                    var request = ("wildcard-request-" + remote).getBytes(StandardCharsets.UTF_8);
                    assertEquals(request.length, connection.sendStream(0, ByteBuffer.wrap(request), true).result());
                    drive(loop, server, accepted, () -> serverConnection.readableStream() >= 0, ip);
                    assertEquals(0, serverConnection.pollReadableStream());
                    var input = ByteBuffer.allocate(request.length);
                    var read = serverConnection.receiveStream(0, input);
                    assertEquals(request.length, read.result());
                    assertTrue(read.fin());
                    assertArrayEquals(request, input.array());

                    var response = ("wildcard-response-" + remote).getBytes(StandardCharsets.UTF_8);
                    assertEquals(response.length, serverConnection.sendStream(0, ByteBuffer.wrap(response), true).result());
                    drive(loop, server, accepted, () -> connection.readableStream() >= 0, ip);
                    assertEquals(0, connection.pollReadableStream());
                    input = ByteBuffer.allocate(response.length);
                    read = connection.receiveStream(0, input);
                    assertEquals(response.length, read.result());
                    assertTrue(read.fin());
                    assertArrayEquals(response, input.array());
                    client.close();
                    endpoints.remove(client);
                }
                if (addresses.size() >= 2) {
                    for (var endpoint : endpoints) {
                        endpoint.close();
                    }
                    endpoints.clear();
                    loop.onePoll();
                    runWildcardBindRollback(directory, fds, ip, port, addresses);
                }
            } finally {
                for (int i = endpoints.size() - 1; i >= 0; --i) {
                    endpoints.get(i).close();
                }
                loop.close();
            }
        }
    }

    private static IPPort observeUdpPeer(IPPort remote) throws Exception {
        try (var server = new DatagramSocket(null); var client = new DatagramSocket(null)) {
            server.setSoTimeout(5_000);
            server.bind(new IPPort(remote.getAddress(), 0).toInetSocketAddress());
            client.bind(new IPPort(remote.getAddress(), 0).toInetSocketAddress());
            var target = new IPPort(remote.getAddress(), server.getLocalPort()).toInetSocketAddress();
            client.send(new DatagramPacket(new byte[]{0}, 1, target));
            var packet = new DatagramPacket(new byte[1], 1);
            server.receive(packet);
            return IPPort.from(packet.getSocketAddress());
        }
    }

    private static void runWildcardBindRollback(Path directory, FDs fds, String wildcard, int port,
                                                 List<IPPort> addresses) throws Exception {
        var blockedAddress = new IPPort(addresses.get(addresses.size() - 1).getAddress(), port);
        try (var blocker = new DatagramSocket(null)) {
            blocker.setReuseAddress(false);
            try {
                blocker.bind(blockedAddress.toInetSocketAddress());
            } catch (IOException e) {
                throw new IOException("failed to reserve " + blockedAddress + " for wildcard bind rollback", e);
            }
            var config = new QuicConfig()
                .setApplicationProtocols(List.of("quic-test"))
                .setVerifyPeer(false)
                .loadCertificateChain(directory.resolve("cert.pem").toString())
                .loadPrivateKey(directory.resolve("key.pem").toString());
            var failedEndpoint = new AtomicReference<QuicEndpoint>();
            try (config; var failedLoop = SelectorEventLoop.open(fds)) {
                try {
                    failedEndpoint.set(QuicEndpoint.bind(
                        failedLoop, fds, new IPPort(wildcard, port), config, true));
                    fail("wildcard binding unexpectedly succeeded while " + blockedAddress + " was occupied");
                } catch (IOException expected) {
                }
            } finally {
                if (failedEndpoint.get() != null) {
                    failedEndpoint.get().close();
                }
            }
            try (var probe = new DatagramSocket(null)) {
                probe.setReuseAddress(false);
                probe.bind(new IPPort(addresses.get(0).getAddress(), port).toInetSocketAddress());
            }
        }
    }

    public static void runVSwitch(Path directory) throws Exception {
        var group = new io.vproxy.base.component.elgroup.EventLoopGroup("quic-vswitch-test");
        group.add("quic");
        var sw = new Switch("quic-test", new IPPort("255.255.255.255", 65535), group,
            SwitchHandle.MAC_TABLE_TIMEOUT, SwitchHandle.ARP_TABLE_TIMEOUT, SecurityGroup.allowAll());
        var endpointRef = new AtomicReference<QuicEndpoint>();
        try {
            sw.start();
            sw.addNetwork(1, Network.from("192.168.201.0/24"), Network.from("fd00::201:0/120"), new Annotations());
            var iface = sw.addProgramIface("client", 1);
            var network = sw.getNetwork(1);
            var serverMac = new MacAddress("02:00:00:00:00:02");
            var clientMac = new MacAddress("02:00:00:00:00:03");
            var serverAddress = new IPPort("192.168.201.2", 443);
            var clientAddress = new IPPort("192.168.201.1", 4433);
            network.addIp(serverAddress.getAddress(), serverMac, null);
            network.arpTable.record(clientMac, clientAddress.getAddress());
            var loop = group.get("quic").getSelectorEventLoop();
            call(loop, () -> {
                var endpoints = new ArrayList<QuicEndpoint>();
                endpointRef.set(bind(loop, network.fds(), serverAddress, directory, true, endpoints));
            });

            var clientConfig = new QuicConfig()
                .setApplicationProtocols(List.of("quic-test"))
                .setVerifyPeer(false)
                .enableDatagram(16, 16);
            try (clientConfig;
                 var client = QuicConnection.connect(clientConfig, "localhost", clientAddress, serverAddress,
                     new byte[]{1, 2, 3, 4, 5, 6, 7, 8})) {
                var acceptedRef = new AtomicReference<QuicConnection>();
                var receivedRef = new AtomicReference<String>();
                var response = ByteBuffer.allocate(32);
                var requestSent = false;
                var responseReceived = false;
                long deadline = System.nanoTime() + 10_000_000_000L;
                while (!responseReceived && System.nanoTime() < deadline) {
                    if (client.isEstablished() && !requestSent) {
                        var request = "network".getBytes(StandardCharsets.UTF_8);
                        assertEquals(request.length, client.sendStream(0, ByteBuffer.wrap(request), true).result());
                        requestSent = true;
                    }
                    sendClientPackets(iface, client, clientAddress, serverAddress, clientMac, serverMac);
                    responseReceived = receiveServerPacket(iface.poll(), client, serverAddress, clientAddress, response);
                    call(loop, () -> {
                        var server = endpointRef.get();
                        if (server.getFailure() != null) {
                            throw new IOException("VSwitch endpoint failed", server.getFailure());
                        }
                        var serverConnection = acceptedRef.get();
                        if (serverConnection == null) {
                            serverConnection = server.acceptConnection();
                            if (serverConnection == null) {
                                return;
                            }
                            if (!acceptedRef.compareAndSet(null, serverConnection)) {
                                throw new IllegalStateException("multiple VSwitch connections accepted");
                            }
                        }
                        long stream = serverConnection.readableStream();
                        if (stream < 0) {
                            return;
                        }
                        var input = ByteBuffer.allocate(32);
                        var read = serverConnection.receiveStream(stream, input);
                        if (read.result() < 0) {
                            throw new IOException("VSwitch QUIC stream read failed: " + read.result());
                        }
                        assertEquals(0, stream);
                        assertTrue(read.fin());
                        if (!receivedRef.compareAndSet(null, string(input))) {
                            throw new IllegalStateException("multiple VSwitch request streams received");
                        }
                        var reply = "vswitch".getBytes(StandardCharsets.UTF_8);
                        assertEquals(reply.length, serverConnection.sendStream(0, ByteBuffer.wrap(reply), true).result());
                    });
                    if (client.timeoutAsNanos() == 0) {
                        client.onTimeout();
                    }
                }
                assertTrue("VSwitch QUIC handshake did not complete", client.isEstablished());
                assertTrue("VSwitch QUIC request was not sent", requestSent);
                assertTrue("VSwitch QUIC response was not received", responseReceived);
                assertEquals("network", receivedRef.get());
                assertEquals("vswitch", string(response));
                var server = endpointRef.get();
                assertTrue(server.receivedPacketCount() > 0);
                assertTrue(server.sentPacketCount() > 0);
                assertTrue(server.retryPacketCount() >= 1);
                call(loop, server::close);
                assertTrue(server.isClosed());
                assertEquals(0, server.connectionCount());
            }
        } finally {
            if (endpointRef.get() != null && !endpointRef.get().isClosed()) {
                call(group.get("quic").getSelectorEventLoop(), () -> endpointRef.get().close());
            }
            sw.stop();
            group.remove("quic");
        }
    }

    private static void sendClientPackets(ProgramIface iface, QuicConnection client, IPPort clientAddress,
                                          IPPort serverAddress, MacAddress clientMac, MacAddress serverMac) throws IOException {
        while (true) {
            var packet = ByteBuffer.allocateDirect(65_535);
            var sent = client.send(packet);
            if (sent == null) {
                return;
            }
            assertEquals(clientAddress, sent.from());
            assertEquals(serverAddress, sent.to());
            var payload = new byte[sent.length()];
            packet.get(payload);
            var udp = new UdpPacket();
            udp.setSrcPort(clientAddress.getPort());
            udp.setDstPort(serverAddress.getPort());
            udp.setData(ByteArray.from(payload));
            if (clientAddress.getAddress() instanceof IPv4) {
                var ipv4 = new Ipv4Packet();
                ipv4.setSrc((IPv4) clientAddress.getAddress());
                ipv4.setDst((IPv4) serverAddress.getAddress());
                udp.buildIPv4UdpPacket(ipv4, AbstractPacket.FLAG_CHECKSUM_UNNECESSARY);
            } else {
                var ipv6 = new Ipv6Packet();
                ipv6.setSrc((IPv6) clientAddress.getAddress());
                ipv6.setDst((IPv6) serverAddress.getAddress());
                udp.buildIPv6UdpPacket(ipv6, AbstractPacket.FLAG_CHECKSUM_UNNECESSARY);
            }
            var ip = SwitchUtils.buildIpPacket(clientAddress.getAddress(), serverAddress.getAddress(),
                Consts.IP_PROTOCOL_UDP, udp);
            iface.injectPacket(SwitchUtils.buildEtherIpPacket(serverMac, clientMac, ip));
        }
    }

    private static boolean receiveServerPacket(ProgramIface.ReceivedPacket received, QuicConnection client,
                                               IPPort serverAddress, IPPort clientAddress,
                                               ByteBuffer response) throws IOException {
        if (received == null || !(received.pkt.getPacket() instanceof AbstractIpPacket inputIp) ||
            !(inputIp.getPacket() instanceof UdpPacket inputUdp)) {
            return false;
        }
        assertEquals(serverAddress, new IPPort(inputIp.getSrc(), inputUdp.getSrcPort()));
        assertEquals(clientAddress, new IPPort(inputIp.getDst(), inputUdp.getDstPort()));
        var payload = inputUdp.getData().getRawPacket(0).toJavaArray();
        assertTrue(client.receive(ByteBuffer.wrap(payload), serverAddress, clientAddress) >= 0);
        if (client.readableStream() < 0) {
            return false;
        }
        var read = client.receiveStream(0, response);
        assertTrue(read.result() >= 0);
        return read.fin();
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
            future.get(5, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            var owner = loop.getRunningThread();
            var message = new StringBuilder("event loop did not execute the task; owner=")
                .append(owner == null ? null : owner.getState());
            if (owner != null) {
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

    static QuicEndpoint bind(SelectorEventLoop loop, FDs fds, IPPort bindAddress, Path directory,
                             boolean server, List<QuicEndpoint> endpoints) throws IOException {
        var config = new QuicConfig()
            .setApplicationProtocols(List.of("quic-test"))
            .setVerifyPeer(false)
            .enableDatagram(16, 16);
        if (server) {
            config.loadCertificateChain(directory.resolve("cert.pem").toString())
                .loadPrivateKey(directory.resolve("key.pem").toString());
        }
        try {
            var endpoint = QuicEndpoint.bind(loop, fds, bindAddress, config, server);
            endpoints.add(endpoint);
            return endpoint;
        } catch (Throwable t) {
            config.close();
            throw t;
        }
    }

    private static void drive(SelectorEventLoop loop, QuicEndpoint server, List<QuicConnection> accepted,
                              BooleanSupplier condition, String ip) {
        for (int i = 0; i < 1000; ++i) {
            loop.onePoll();
            var connection = server.acceptConnection();
            if (connection != null) {
                accepted.add(connection);
            }
            if (condition.getAsBoolean()) {
                return;
            }
        }
        fail("real UDP QUIC endpoint did not make progress on " + ip + ": " + server.getFailure());
    }

    private static String string(ByteBuffer buffer) {
        buffer.flip();
        return StandardCharsets.UTF_8.decode(buffer).toString();
    }
}
