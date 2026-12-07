package io.vproxy.test.cases;

import io.vproxy.base.component.elgroup.EventLoopGroup;
import io.vproxy.base.quic.QuicConfig;
import io.vproxy.base.quic.QuicConnection;
import io.vproxy.base.quic.QuicEndpoint;
import io.vproxy.base.quic.h3.H3Session;
import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.base.util.Annotations;
import io.vproxy.base.util.ByteArray;
import io.vproxy.base.util.Consts;
import io.vproxy.base.util.Network;
import io.vproxy.base.util.callback.BlockCallback;
import io.vproxy.base.util.exception.AlreadyExistException;
import io.vproxy.base.util.exception.XException;
import io.vproxy.component.secure.SecurityGroup;
import io.vproxy.component.ssl.CertKey;
import io.vproxy.vfd.FDProvider;
import io.vproxy.vfd.IP;
import io.vproxy.vfd.IPPort;
import io.vproxy.vfd.MacAddress;
import io.vproxy.vpacket.AbstractIpPacket;
import io.vproxy.vpacket.EthernetPacket;
import io.vproxy.vpacket.Ipv4Packet;
import io.vproxy.vpacket.Ipv6Packet;
import io.vproxy.vpacket.PacketDataBuffer;
import io.vproxy.vpacket.TcpPacket;
import io.vproxy.vpacket.UdpPacket;
import io.vproxy.vswitch.PacketBuffer;
import io.vproxy.vswitch.Switch;
import io.vproxy.vswitch.VirtualNetwork;
import io.vproxy.vswitch.iface.Iface;
import io.vproxy.vswitch.iface.ProgramIface;
import io.vproxy.vswitch.iface.VLanAdaptorIface;
import io.vproxy.vswitch.util.CSumRecalcType;
import io.vproxy.vswitch.util.SwitchUtils;
import io.vproxy.vswitch.webtransport.WebTransport;
import io.vproxy.vswitch.webtransport.WebTransportDatagramCodec;
import io.vproxy.vswitch.webtransport.WebTransportOptions;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

public class TestWebTransportVSwitch {
    private static final MacAddress SERVER_MAC = new MacAddress("02:00:00:00:00:aa");
    private static final IP SERVER_IP = IP.from("192.168.99.1");
    private static final MacAddress PEER_MAC = new MacAddress("02:00:00:00:00:bb");
    private static final IP PEER_IP = IP.from("192.168.99.2");
    private static final MacAddress PEER2_MAC = new MacAddress("02:00:00:00:00:cc");

    private EventLoopGroup eventLoopGroup;
    private Switch sw;
    private VirtualNetwork net;

    private SelectorEventLoop clientLoop;
    private QuicEndpoint clientEndpoint;
    private QuicConnection conn;
    private H3Session session;
    private ClientEvents events;

    @Before
    public void setUp() throws Exception {
        requireNative();
        eventLoopGroup = new EventLoopGroup("elg-wt");
        eventLoopGroup.add("el");
        sw = new Switch("sw-wt", new IPPort("255.255.255.255:65535"), eventLoopGroup,
            60_000, 60_000, SecurityGroup.allowAll());
        sw.start();
        net = sw.addNetwork(1, Network.from("192.168.99.0/24"), null, new Annotations());
        net.addIp(SERVER_IP, SERVER_MAC, new Annotations());

        var certKey = new CertKey("wt-test", new String[]{TestSSL.TEST_CERT}, TestSSL.TEST_KEY);
        sw.addWebTransport("wt0", 1, new IPPort("127.0.0.1", 0), certKey, null);
    }

    @After
    public void tearDown() throws Exception {
        // clientLoop/clientEndpoint/session must only be touched by the thread
        // that created them (the test method thread); they are cleaned up in
        // the test body itself
        if (sw != null) {
            sw.destroy();
        }
        if (eventLoopGroup != null) {
            try {
                eventLoopGroup.remove("el");
            } catch (Exception ignore) {
            }
        }
    }

    private static void requireNative() {
        assertTrue("quiche native library is required", QuicConfig.isNativeSupported());
        assertEquals("0.30.1", QuicConfig.nativeVersion());
    }

    private void connectClient() throws Exception {
        var fds = FDProvider.get().getProvided();
        clientLoop = SelectorEventLoop.open(fds);
        clientLoop.setBeforePoll(() -> 10);
        var config = new QuicConfig().setApplicationProtocols(List.of("h3"))
            .setVerifyPeer(false).enableDatagram(512, 512);
        clientEndpoint = QuicEndpoint.bind(clientLoop, fds, new IPPort("127.0.0.1", 0), config, false);
        int port = sw.getWebTransport("wt0").boundAddress().getPort();
        conn = clientEndpoint.connect("localhost", new IPPort("127.0.0.1", port));
        driveClient(() -> conn.isEstablished());
        events = new ClientEvents();
        session = conn.createHttp3Session(events, true);
    }

    private void closeClient() throws IOException {
        if (session != null) {
            session.close();
            session = null;
        }
        if (clientEndpoint != null) {
            clientEndpoint.close();
            clientEndpoint = null;
        }
        if (clientLoop != null) {
            clientLoop.close();
            clientLoop = null;
        }
    }

    private void driveClient(BooleanSupplier condition) {
        for (int i = 0; i < 5000; ++i) {
            clientLoop.onePoll();
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(1);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        fail("web-transport client did not make progress; failure="
             + (session == null ? null : session.failure())
             + ", endpoint=" + clientEndpoint.getFailure()
             + ", established=" + conn.isEstablished() + ", closed=" + conn.isClosed());
    }

    private static void driveLoop(SelectorEventLoop loop, BooleanSupplier condition) {
        for (int i = 0; i < 5000; ++i) {
            loop.onePoll();
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(1);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        fail("event loop did not satisfy condition in time");
    }

    private void awaitSwitch(BooleanSupplier condition, String what) {
        for (int i = 0; i < 500; ++i) {
            // pump the client loop as well so that pending RESET/FIN/datagrams
            // actually reach the server while waiting
            if (clientLoop != null) {
                clientLoop.onePoll();
            }
            try {
                if (condition.getAsBoolean()) {
                    return;
                }
            } catch (java.util.ConcurrentModificationException ignore) {
                // the switch loop is mutating the collections; retry
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        fail("switch state did not converge: " + what);
    }

    private boolean hasIface(String name) {
        for (Iface iface : sw.getIfaces()) {
            if (iface.name().equals(name)) {
                return true;
            }
        }
        return false;
    }

    private List<H3Session.Header> requestHeaders(String path) throws Exception {
        int port = sw.getWebTransport("wt0").boundAddress().getPort();
        return List.of(
            new H3Session.Header(":method", "GET"),
            new H3Session.Header(":scheme", "https"),
            new H3Session.Header(":authority", "127.0.0.1:" + port),
            new H3Session.Header(":path", path));
    }

    private List<H3Session.Header> connectHeaders(String path) throws Exception {
        int port = sw.getWebTransport("wt0").boundAddress().getPort();
        return List.of(
            new H3Session.Header(":method", "CONNECT"),
            new H3Session.Header(":scheme", "https"),
            new H3Session.Header(":authority", "127.0.0.1:" + port),
            new H3Session.Header(":path", path),
            new H3Session.Header(":protocol", "webtransport"),
            new H3Session.Header("origin", "https://127.0.0.1:" + port),
            new H3Session.Header("sec-webtransport-http3-draft02", "1"),
            new H3Session.Header("user-agent", "vproxy-test"));
    }

    private static String headerOf(List<H3Session.Header> headers, String name) {
        for (var h : headers) {
            if (h.name().equals(name)) {
                return h.value();
            }
        }
        return null;
    }

    private long openWebTransportSession() throws Exception {
        var req = session.sendRequest(connectHeaders("/net"), false, true);
        long streamId = req.streamId();
        driveClient(() -> events.headers.containsKey(streamId));
        var headers = events.headers.get(streamId);
        assertEquals("200", headerOf(headers, ":status"));
        assertEquals("draft02", headerOf(headers, "sec-webtransport-http3-draft"));
        return streamId;
    }

    private void sendFrameToSwitch(long streamId, byte[] frame) throws Exception {
        byte[] dgram = new byte[1 + frame.length];
        dgram[0] = 0; // DGRAM_KIND_SINGLE
        System.arraycopy(frame, 0, dgram, 1, frame.length);
        driveClient(() -> {
            try {
                return session.trySendDatagram(streamId, java.nio.ByteBuffer.wrap(dgram))
                           == QuicConnection.DatagramSendResult.QUEUED;
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
    }

    private static byte[] buildArpRequest(MacAddress senderMac, IP senderIp, IP targetIp) {
        return buildArpRequest(senderMac, senderIp, targetIp, -1);
    }

    private static byte[] buildArpRequest(MacAddress senderMac, IP senderIp, IP targetIp, int vlan) {
        boolean tagged = vlan >= 0;
        int hdrLen = tagged ? 18 : 14;
        byte[] frame = new byte[hdrLen + 28];
        // ethernet
        for (int i = 0; i < 6; ++i) frame[i] = (byte) 0xff;
        for (int i = 0; i < 6; ++i) frame[6 + i] = senderMac.bytes.get(i);
        int off = 12;
        if (tagged) {
            frame[off++] = (byte) 0x81;
            frame[off++] = 0x00;
            frame[off++] = (byte) ((vlan >> 8) & 0x0f);
            frame[off++] = (byte) (vlan & 0xff);
        }
        frame[off++] = 0x08;
        frame[off++] = 0x06;
        // arp
        frame[off] = 0x00;
        frame[off + 1] = 0x01; // htype ethernet
        frame[off + 2] = 0x08;
        frame[off + 3] = 0x00; // ptype ipv4
        frame[off + 4] = 6;
        frame[off + 5] = 4;
        frame[off + 6] = 0x00;
        frame[off + 7] = 0x01; // oper request
        for (int i = 0; i < 6; ++i) frame[off + 8 + i] = senderMac.bytes.get(i);
        System.arraycopy(senderIp.getAddress(), 0, frame, off + 14, 4);
        // tha all zero
        System.arraycopy(targetIp.getAddress(), 0, frame, off + 24, 4);
        return frame;
    }

    @Test(timeout = 60_000)
    public void webTransportEndToEnd() throws Exception {
        connectClient();
        try {
            runEndToEnd();
        } finally {
            closeClient();
        }
    }

    private void runEndToEnd() throws Exception {
        final WebTransport wt0 = sw.getWebTransport("wt0");

        // ---- non-WebTransport HTTP/3 GET must be rejected (no webroot)
        var getReq = session.sendRequest(requestHeaders("/index.html"), true);
        driveClient(() -> events.finished.contains(getReq.streamId()));
        assertEquals("405", headerOf(events.headers.get(getReq.streamId()), ":status"));

        // ---- wrong WebTransport path returns 404
        var badPathReq = session.sendRequest(connectHeaders("/other"), false, true);
        driveClient(() -> events.finished.contains(badPathReq.streamId()));
        assertEquals("404", headerOf(events.headers.get(badPathReq.streamId()), ":status"));

        // ---- webtransport session 1
        long wt1 = openWebTransportSession();
        awaitSwitch(() -> hasIface("program:wt:wt0:1"), "iface for session 1 created");
        awaitSwitch(() -> wt0.sessionCount() == 1, "one wt session");

        // ---- ARP exchange over the WT session
        sendFrameToSwitch(wt1, buildArpRequest(PEER_MAC, PEER_IP, SERVER_IP));
        driveClient(() -> !events.datagrams.isEmpty());
        byte[] replyDgram = events.datagrams.get(0).body();
        assertEquals(0, replyDgram[0]); // single frame
        byte[] reply = new byte[replyDgram.length - 1];
        System.arraycopy(replyDgram, 1, reply, 0, reply.length);
        // ethernet: dst = peer mac, src = server mac, type arp
        for (int i = 0; i < 6; ++i) {
            assertEquals(PEER_MAC.bytes.get(i), reply[i]);
            assertEquals(SERVER_MAC.bytes.get(i), reply[6 + i]);
        }
        assertEquals((byte) 0x08, reply[12]);
        assertEquals((byte) 0x06, reply[13]);
        assertEquals(0x00, reply[20] & 0xff);
        assertEquals(0x02, reply[21] & 0xff); // arp reply
        // sender protocol address = server ip
        assertArrayEquals(SERVER_IP.getAddress(),
            new byte[]{reply[28], reply[29], reply[30], reply[31]});
        // peer mac learned into the mac table of vrf 1
        awaitSwitch(() -> {
            var iface = net.macTable.lookup(PEER_MAC);
            return iface != null && iface.name().equals("program:wt:wt0:1");
        }, "peer mac learned");

        // ---- second webtransport session on the same connection
        long wt2 = openWebTransportSession();
        assertNotEquals(wt1, wt2);
        awaitSwitch(() -> hasIface("program:wt:wt0:2"), "iface for session 2 created");
        awaitSwitch(() -> wt0.sessionCount() == 2, "two wt sessions");

        // session 2 also works at L2
        sendFrameToSwitch(wt2, buildArpRequest(PEER2_MAC, IP.from("192.168.99.3"), SERVER_IP));
        driveClient(() -> events.datagrams.size() >= 2);

        // ---- close session 1 with RESET: iface must disappear and mac entries removed
        session.reset(wt1, 0);
        awaitSwitch(() -> !hasIface("program:wt:wt0:1"), "iface for session 1 removed");
        awaitSwitch(() -> wt0.sessionCount() == 1, "one wt session left");
        awaitSwitch(() -> net.macTable.lookup(PEER_MAC) == null, "mac table entry removed");
        assertTrue(hasIface("program:wt:wt0:2"));

        // ---- close session 2 gracefully with FIN
        assertTrue(session.sendBody(wt2, java.nio.ByteBuffer.allocate(0), true));
        awaitSwitch(() -> !hasIface("program:wt:wt0:2"), "iface for session 2 removed");
        awaitSwitch(() -> wt0.sessionCount() == 0, "no wt sessions");
        awaitSwitch(() -> net.macTable.lookup(PEER2_MAC) == null, "mac table entry 2 removed");

        // ---- remove the web-transport: endpoint closed, no sessions
        sw.delWebTransport("wt0");
        assertTrue(wt0.isDestroyed());
        awaitSwitch(() -> wt0.connectionCount() == 0, "quic endpoint closed");
    }

    @Test(timeout = 60_000)
    public void vlanSubIfaceCascadeDeleteOnProgramIfaceRemoval() throws Exception {
        // Second VRF for VLAN sub-interfaces attached to wt ProgramIfaces
        var net2 = sw.addNetwork(2, Network.from("192.168.102.0/24"), null, new Annotations());
        var server2Mac = new MacAddress("02:00:00:00:02:aa");
        var server2Ip = IP.from("192.168.102.1");
        net2.addIp(server2Ip, server2Mac, new Annotations());

        connectClient();
        try {
            // --- Path 1: client closes WebTransport session with FIN ---
            long wt1 = openWebTransportSession();
            awaitSwitch(() -> hasIface("program:wt:wt0:1"), "session 1 iface created");
            VLanAdaptorIface vif1 = sw.addVLanAdaptor("program:wt:wt0:1", 10, 2);
            assertTrue(hasIface("vlan.10@program:wt:wt0:1"));

            // Learn MAC in VRF 1 (untagged) and VRF 2 (VLAN 10)
            sendFrameToSwitch(wt1, buildArpRequest(PEER_MAC, PEER_IP, SERVER_IP));
            sendFrameToSwitch(wt1, buildArpRequest(PEER_MAC, IP.from("192.168.102.2"), server2Ip, 10));
            awaitSwitch(() -> net.macTable.lookup(PEER_MAC) != null
                    && net2.macTable.lookup(PEER_MAC) == vif1,
                "macs learned on parent and vlan sub-iface");

            // Verify client received VLAN-10 tagged ARP reply back
            driveClient(() -> {
                for (var ev : events.datagrams) {
                    byte[] b = ev.body();
                    if (b.length >= 1 + 18 && b[0] == 0
                        && (b[1 + 12] & 0xff) == 0x81 && (b[1 + 13] & 0xff) == 0x00
                        && (((b[1 + 14] & 0x0f) << 8) | (b[1 + 15] & 0xff)) == 10) {
                        return true;
                    }
                }
                return false;
            });

            // Close session 1 from client -> parent and VLAN sub-iface both cascade-deleted
            assertTrue(session.sendBody(wt1, java.nio.ByteBuffer.allocate(0), true));
            awaitSwitch(() -> !hasIface("program:wt:wt0:1") && !hasIface("vlan.10@program:wt:wt0:1"),
                "session 1 parent and vlan sub-iface removed on client FIN");
            assertTrue(vif1.isDestroyed());
            awaitSwitch(() -> net.macTable.lookup(PEER_MAC) == null && net2.macTable.lookup(PEER_MAC) == null,
                "mac entries removed from both vrf 1 and vrf 2");

            // --- Path 2: manual off-loop remove iface (CLI `remove iface`) ---
            long wt2 = openWebTransportSession();
            awaitSwitch(() -> hasIface("program:wt:wt0:2"), "session 2 iface created");
            VLanAdaptorIface vif2 = sw.addVLanAdaptor("program:wt:wt0:2", 20, 2);
            assertTrue(hasIface("vlan.20@program:wt:wt0:2"));

            sendFrameToSwitch(wt2, buildArpRequest(PEER2_MAC, IP.from("192.168.99.3"), SERVER_IP));
            sendFrameToSwitch(wt2, buildArpRequest(PEER2_MAC, IP.from("192.168.102.3"), server2Ip, 20));
            awaitSwitch(() -> net.macTable.lookup(PEER2_MAC) != null
                    && net2.macTable.lookup(PEER2_MAC) == vif2,
                "session 2 macs learned on parent and vlan sub-iface");

            sw.delIface("program:wt:wt0:2");
            awaitSwitch(() -> !hasIface("program:wt:wt0:2") && !hasIface("vlan.20@program:wt:wt0:2"),
                "session 2 parent and vlan sub-iface removed on delIface");
            assertTrue(vif2.isDestroyed());
            awaitSwitch(() -> net.macTable.lookup(PEER2_MAC) == null && net2.macTable.lookup(PEER2_MAC) == null,
                "session 2 mac entries removed from both vrf 1 and vrf 2");
            driveClient(() -> events.finished.contains(wt2) || events.resets.containsKey(wt2));

            // --- Path 3: remove web-transport endpoint ---
            long wt3 = openWebTransportSession();
            awaitSwitch(() -> hasIface("program:wt:wt0:3"), "session 3 iface created");
            VLanAdaptorIface vif3 = sw.addVLanAdaptor("program:wt:wt0:3", 30, 2);
            assertTrue(hasIface("vlan.30@program:wt:wt0:3"));

            sw.delWebTransport("wt0");
            awaitSwitch(() -> !hasIface("program:wt:wt0:3") && !hasIface("vlan.30@program:wt:wt0:3"),
                "session 3 parent and vlan sub-iface removed on delWebTransport");
            assertTrue(vif3.isDestroyed());
        } finally {
            closeClient();
        }
    }

    @Test(timeout = 60_000)
    public void partialChecksumAndDatagramRules() throws Exception {
        connectClient();
        try {
            final WebTransport wt0 = sw.getWebTransport("wt0");
            long wt1 = openWebTransportSession();
            awaitSwitch(() -> hasIface("program:wt:wt0:1"), "iface for session 1 created");

            // attach() marks the session iface csumRecalc=all (kwnet HW_CSUM is
            // completed by the existing packet checksum algorithms), applies
            // baseMTU=1500 and sets bidirectional maxMss so TCP fits in 1 DATAGRAM
            int expectedMaxMss = WebTransportOptions.DEFAULT_MAX_DATAGRAM_PAYLOAD
                - WebTransportOptions.DEFAULT_MSS_HEADROOM;
            awaitSwitch(() -> {
                for (Iface iface : sw.getIfaces()) {
                    if (iface.name().equals("program:wt:wt0:1")) {
                        return iface.getParams().getCSumRecalc() == CSumRecalcType.all
                            && iface.getParams().getBaseMTU() == 1500
                            && iface.getParams().getMaxMss() == expectedMaxMss;
                    }
                }
                return false;
            }, "iface params csumRecalc=all baseMTU=1500 maxMss=" + expectedMaxMss);

            // an observer iface in the same vrf capturing flooded udp frames
            var observerPkts = new ConcurrentLinkedQueue<byte[]>();
            var observer = (ObserverProgramIface) sw.addProgramIface("observer", 1, (a, v) -> new ObserverProgramIface(a, v, pkb -> {
                if (pkb.ipPkt instanceof Ipv4Packet && pkb.ipPkt.getPacket() instanceof UdpPacket) {
                    observerPkts.add(pkb.pkt.getRawPacket(0).toJavaArray());
                }
            }));

            // an IPv4/UDP frame whose checksum field only carries the partial
            // pseudo-header sum, exactly what kwnet NETIF_F_HW_CSUM emits; the
            // unknown destination mac makes the switch flood it to the observer
            sendFrameToSwitch(wt1,
                buildPartialChecksumUdpFrame("wt-udp".getBytes(), PEER_MAC, PEER_IP,
                    new MacAddress("02:00:00:00:00:dd"), IP.from("192.168.99.9")));
            awaitSwitch(() -> !observerPkts.isEmpty(), "observer received the flooded udp frame");

            byte[] raw = observerPkts.poll();
            int ipOff = 14;
            int ihl = (raw[ipOff] & 0x0f) * 4;
            int udpOff = ipOff + ihl;
            int actualUdpCsum = u16(raw, udpOff + 6);
            assertNotEquals("partial checksum must have been replaced",
                pseudoOnlyUdpChecksum(raw, ipOff), actualUdpCsum);
            assertEquals("udp checksum completed by the csumRecalc mechanism",
                fullUdpChecksum(raw, ipOff), actualUdpCsum);
            assertEquals("ipv4 header checksum intact",
                ipv4HeaderChecksum(raw, ipOff, ihl), u16(raw, ipOff + 10));

            // peer -> switch 1500-MTU (1514B) UDP frame sent as 2 out-of-order 0x01 chunks
            byte[] bigUplinkPayload = new byte[1472]; // 14 + 20 + 8 + 1472 = 1514B
            for (int i = 0; i < bigUplinkPayload.length; ++i) {
                bigUplinkPayload[i] = (byte) (i * 17 + 3);
            }
            byte[] bigUplinkFrame = buildPartialChecksumUdpFrame(bigUplinkPayload,
                PEER_MAC, PEER_IP, new MacAddress("02:00:00:00:00:dd"), IP.from("192.168.99.9"));
            var clientCodec = new WebTransportDatagramCodec();
            byte[][] uplinkChunks = clientCodec.encode(bigUplinkFrame,
                WebTransportOptions.DEFAULT_MAX_DATAGRAM_PAYLOAD);
            assertNotNull(uplinkChunks);
            assertEquals(2, uplinkChunks.length);
            // Send chunk 1 before chunk 0 to verify out-of-order reassembly
            sendRawDatagram(wt1, uplinkChunks[1]);
            sendRawDatagram(wt1, uplinkChunks[0]);
            awaitSwitch(() -> !observerPkts.isEmpty(), "observer received 2-chunk reassembled 1514B frame");
            byte[] rxBig = observerPkts.poll();
            assertEquals(1514, rxBig.length);
            assertEquals(fullUdpChecksum(rxBig, 14), u16(rxBig, 14 + 20 + 6));
            byte[] rxBigPayload = new byte[bigUplinkPayload.length];
            System.arraycopy(rxBig, 14 + 20 + 8, rxBigPayload, 0, bigUplinkPayload.length);
            assertArrayEquals(bigUplinkPayload, rxBigPayload);

            // invalid 0x01 datagram (total=3 > MAX_CHUNKS=2) is dropped
            sendRawDatagram(wt1, new byte[]{0x01, 0, 9, 0, 3, 0x55});
            awaitSwitch(() -> wt0.sessions().iterator().next().rxDropCount() == 1,
                "invalid >2-chunk datagram dropped");

            // switch -> peer 1500-MTU (1514B) frame is automatically split into 2 0x01 chunks
            int dgramsBefore = events.datagrams.size();
            byte[] bigDownlinkPayload = new byte[1472];
            for (int i = 0; i < bigDownlinkPayload.length; ++i) {
                bigDownlinkPayload[i] = (byte) (i * 13 + 5);
            }
            byte[] bigDownlinkFrame = buildPartialChecksumUdpFrame(bigDownlinkPayload,
                new MacAddress("02:00:00:00:00:ee"), IP.from("192.168.99.10"), PEER_MAC, PEER_IP);
            var injectDone = new BlockCallback<Void, RuntimeException>();
            sw.getEventLoop().getSelectorEventLoop().runOnLoop(() -> {
                observer.injectRawFrameOnLoop(bigDownlinkFrame);
                injectDone.succeeded(null);
            });
            injectDone.block();
            driveClient(() -> events.datagrams.size() >= dgramsBefore + 2);
            byte[] d0 = events.datagrams.get(dgramsBefore).body();
            byte[] d1 = events.datagrams.get(dgramsBefore + 1).body();
            assertEquals(WebTransportDatagramCodec.DGRAM_KIND_CHUNK, d0[0] & 0xff);
            assertEquals(WebTransportDatagramCodec.DGRAM_KIND_CHUNK, d1[0] & 0xff);
            assertEquals(2, d0[4] & 0xff);
            assertEquals(2, d1[4] & 0xff);
            assertTrue(d0.length <= WebTransportOptions.DEFAULT_MAX_DATAGRAM_PAYLOAD);
            assertTrue(d1.length <= WebTransportOptions.DEFAULT_MAX_DATAGRAM_PAYLOAD);
            assertEquals(WebTransportDatagramCodec.DecodeStatus.PENDING, clientCodec.decode(d0, 1000).status());
            var downlinkDecoded = clientCodec.decode(d1, 1001);
            assertEquals(WebTransportDatagramCodec.DecodeStatus.COMPLETE, downlinkDecoded.status());
            assertEquals(1514, downlinkDecoded.frame().length);
            byte[] gotDownPayload = new byte[bigDownlinkPayload.length];
            System.arraycopy(downlinkDecoded.frame(), 14 + 20 + 8, gotDownPayload, 0, bigDownlinkPayload.length);
            assertArrayEquals(bigDownlinkPayload, gotDownPayload);

            // frame too large even for 2 chunks (> 2350B) is dropped and counted
            byte[] hugePayload = new byte[2500];
            byte[] hugeFrame = buildPartialChecksumUdpFrame(hugePayload,
                new MacAddress("02:00:00:00:00:ee"), IP.from("192.168.99.10"), PEER_MAC, PEER_IP);
            var hugeDone = new BlockCallback<Void, RuntimeException>();
            sw.getEventLoop().getSelectorEventLoop().runOnLoop(() -> {
                observer.injectRawFrameOnLoop(hugeFrame);
                hugeDone.succeeded(null);
            });
            hugeDone.block();
            awaitSwitch(() -> wt0.sessions().iterator().next().txDropCount() == 1,
                "frame exceeding 2-chunk budget dropped");
        } finally {
            closeClient();
        }
    }

    private void sendRawDatagram(long streamId, byte[] dgram) {
        driveClient(() -> {
            try {
                return session.trySendDatagram(streamId, java.nio.ByteBuffer.wrap(dgram))
                    == QuicConnection.DatagramSendResult.QUEUED;
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
    }

    private static final class ObserverProgramIface extends ProgramIface {
        private final java.util.function.Consumer<PacketBuffer> onSend;

        ObserverProgramIface(String alias, int vrf, java.util.function.Consumer<PacketBuffer> onSend) {
            super(alias, vrf, false);
            this.onSend = onSend;
        }

        @Override
        public void sendPacket(PacketBuffer pkb) {
            onSend.accept(pkb);
        }

        void injectRawFrameOnLoop(byte[] frame) {
            int head = SwitchUtils.RCV_HEAD_PRESERVE_LEN;
            byte[] buf = new byte[head + frame.length];
            System.arraycopy(frame, 0, buf, head, frame.length);
            PacketBuffer pkb = PacketBuffer.fromEtherBytes(this, vrf, ByteArray.from(buf), head, 0);
            assertNull(pkb.init());
            received(pkb);
            callback.alertPacketsArrive(this);
        }
    }

    private static byte[] buildPartialChecksumUdpFrame(byte[] udpPayload,
                                                       MacAddress srcMac, IP srcIp,
                                                       MacAddress dstMac, IP dstIp) {
        int ipOff = 14;
        int udpOff = ipOff + 20;
        byte[] frame = new byte[udpOff + 8 + udpPayload.length];
        // ethernet
        for (int i = 0; i < 6; ++i) frame[i] = dstMac.bytes.get(i);
        for (int i = 0; i < 6; ++i) frame[6 + i] = srcMac.bytes.get(i);
        frame[12] = 0x08;
        frame[13] = 0x00;
        // ipv4
        frame[ipOff] = 0x45;
        int totalLen = 20 + 8 + udpPayload.length;
        put16(frame, ipOff + 2, totalLen);
        put16(frame, ipOff + 4, 0x1234); // id
        frame[ipOff + 8] = 64; // ttl
        frame[ipOff + 9] = 17; // udp
        System.arraycopy(srcIp.getAddress(), 0, frame, ipOff + 12, 4);
        System.arraycopy(dstIp.getAddress(), 0, frame, ipOff + 16, 4);
        put16(frame, ipOff + 10, ipv4HeaderChecksum(frame, ipOff, 20));
        // udp
        put16(frame, udpOff, 12345);
        put16(frame, udpOff + 2, 53);
        put16(frame, udpOff + 4, 8 + udpPayload.length);
        // kwnet NETIF_F_HW_CSUM semantics: only the pseudo-header sum in the field
        put16(frame, udpOff + 6, pseudoOnlyUdpChecksum(frame, ipOff));
        System.arraycopy(udpPayload, 0, frame, udpOff + 8, udpPayload.length);
        return frame;
    }

    private static int pseudoOnlyUdpChecksum(byte[] raw, int ipOff) {
        int udpLen = u16(raw, ipOff + 20 + 4);
        long sum = 0;
        for (int i = 12; i < 20; i += 2) {
            sum += u16(raw, ipOff + i);
        }
        sum += 17 + udpLen;
        return fold(sum);
    }

    private static int fullUdpChecksum(byte[] raw, int ipOff) {
        int ihl = (raw[ipOff] & 0x0f) * 4;
        int udpOff = ipOff + ihl;
        int udpLen = u16(raw, udpOff + 4);
        long sum = 0;
        for (int i = 12; i < 20; i += 2) {
            sum += u16(raw, ipOff + i);
        }
        sum += 17 + udpLen;
        for (int i = 0; i + 1 < udpLen; i += 2) {
            if (i == 6) {
                continue; // checksum field treated as zero
            }
            sum += u16(raw, udpOff + i);
        }
        if (udpLen % 2 == 1) {
            sum += (raw[udpOff + udpLen - 1] & 0xff) << 8;
        }
        int c = fold(sum);
        return c == 0 ? 0xffff : c;
    }

    private static int ipv4HeaderChecksum(byte[] raw, int ipOff, int ihl) {
        long sum = 0;
        for (int i = 0; i + 1 < ihl; i += 2) {
            if (i == 10) {
                continue; // checksum field treated as zero
            }
            sum += u16(raw, ipOff + i);
        }
        return fold(sum);
    }

    private static int fold(long sum) {
        while (sum > 0xffff) {
            sum = (sum & 0xffff) + (sum >> 16);
        }
        return (int) ((~sum) & 0xffff);
    }

    private static int u16(byte[] b, int off) {
        return ((b[off] & 0xff) << 8) | (b[off + 1] & 0xff);
    }

    private static void put16(byte[] b, int off, int value) {
        b[off] = (byte) (value >> 8);
        b[off + 1] = (byte) value;
    }

    @Test(timeout = 60_000)
    public void webTransportValidation() throws Exception {
        // duplicate alias
        try {
            sw.addWebTransport("wt0", 1, new IPPort("127.0.0.1", 0),
                new CertKey("wt-test-2", new String[]{TestSSL.TEST_CERT}, TestSSL.TEST_KEY), null);
            fail("duplicate alias should fail");
        } catch (AlreadyExistException ignore) {
        }
        // port conflict
        int port = sw.getWebTransport("wt0").boundAddress().getPort();
        try {
            sw.addWebTransport("wt-conflict", 1, new IPPort("127.0.0.1", port),
                new CertKey("wt-test-4", new String[]{TestSSL.TEST_CERT}, TestSSL.TEST_KEY), null);
            fail("conflicting bind port should fail");
        } catch (XException ignore) {
        }
        assertEquals(1, sw.getWebTransports().size());
    }

    @Test(timeout = 60_000)
    public void offLoopIfaceRemovalClosesWebTransportSession() throws Exception {
        connectClient();
        try {
            final WebTransport wt0 = sw.getWebTransport("wt0");
            long wt1 = openWebTransportSession();
            awaitSwitch(() -> hasIface("program:wt:wt0:1"), "iface created");
            awaitSwitch(() -> wt0.sessionCount() == 1, "session count 1");

            // Remove iface from off-loop thread (mirrors CLI IfaceHandle.remove on controlEventLoop)
            sw.delIface("program:wt:wt0:1");

            awaitSwitch(() -> !hasIface("program:wt:wt0:1"), "iface removed");
            awaitSwitch(() -> wt0.sessionCount() == 0, "session count 0");
            driveClient(() -> events.finished.contains(wt1) || events.resets.containsKey(wt1));
        } finally {
            closeClient();
        }
    }

    @Test(timeout = 60_000)
    public void peerToPeerL2Forwarding() throws Exception {
        connectClient();
        try {
            long wt1 = openWebTransportSession();
            long wt2 = openWebTransportSession();
            awaitSwitch(() -> hasIface("program:wt:wt0:1") && hasIface("program:wt:wt0:2"),
                "both ifaces created");

            // Learn both MACs via ARP to server
            sendFrameToSwitch(wt1, buildArpRequest(PEER_MAC, PEER_IP, SERVER_IP));
            sendFrameToSwitch(wt2, buildArpRequest(PEER2_MAC, IP.from("192.168.99.3"), SERVER_IP));
            awaitSwitch(() -> net.macTable.lookup(PEER_MAC) != null && net.macTable.lookup(PEER2_MAC) != null,
                "both peer macs learned");

            // Drain earlier datagrams (ARP replies + flooded ARP requests)
            driveClient(() -> events.datagrams.size() >= 2);
            int before = events.datagrams.size();

            // Send unicast UDP frame from wt1 (PEER_MAC) -> wt2 (PEER2_MAC)
            byte[] payload = "hello-peer-wt".getBytes();
            byte[] unicast = buildPartialChecksumUdpFrame(
                payload, PEER_MAC, PEER_IP, PEER2_MAC, IP.from("192.168.99.3"));
            sendFrameToSwitch(wt1, unicast);

            driveClient(() -> {
                for (int i = before; i < events.datagrams.size(); ++i) {
                    var ev = events.datagrams.get(i);
                    if (ev.streamId() == wt2 && ev.body().length > 1 + 14 + 20 + 8) {
                        return true;
                    }
                }
                return false;
            });

            // Verify wt2 received the frame with valid completed UDP checksum
            byte[] received = null;
            for (int i = before; i < events.datagrams.size(); ++i) {
                var ev = events.datagrams.get(i);
                if (ev.streamId() == wt2 && ev.body().length > 1 + 14 + 20 + 8) {
                    byte[] dg = ev.body();
                    assertEquals(0, dg[0]);
                    received = new byte[dg.length - 1];
                    System.arraycopy(dg, 1, received, 0, received.length);
                    break;
                }
            }
            assertNotNull(received);
            int ipOff = 14;
            int udpOff = ipOff + (received[ipOff] & 0x0f) * 4;
            assertEquals(fullUdpChecksum(received, ipOff), u16(received, udpOff + 6));
            byte[] gotPayload = new byte[payload.length];
            System.arraycopy(received, udpOff + 8, gotPayload, 0, payload.length);
            assertArrayEquals(payload, gotPayload);
        } finally {
            closeClient();
        }
    }

    @Test(timeout = 60_000)
    public void idleTimeoutRemovesIfaceVlanAndMac() throws Exception {
        var opts = new WebTransportOptions();
        opts.idleTimeoutMs = 1500;
        opts.keepAliveMs = 0;
        var certKey = new CertKey("wt-idle-ck", new String[]{TestSSL.TEST_CERT}, TestSSL.TEST_KEY);
        WebTransport wtIdle = sw.addWebTransport("wt-idle", 1, new IPPort("127.0.0.1", 0), certKey, opts);

        var fds = FDProvider.get().getProvided();
        var idleLoop = SelectorEventLoop.open(fds);
        idleLoop.setBeforePoll(() -> 10);
        QuicEndpoint idleEp = null;
        H3Session idleH3 = null;
        try {
            var config = new QuicConfig().setApplicationProtocols(List.of("h3"))
                .setVerifyPeer(false).enableDatagram(512, 512);
            idleEp = QuicEndpoint.bind(idleLoop, fds, new IPPort("127.0.0.1", 0), config, false);
            int port = wtIdle.boundAddress().getPort();
            var idleConn = idleEp.connect("localhost", new IPPort("127.0.0.1", port));
            for (int i = 0; i < 5000 && !idleConn.isEstablished(); ++i) {
                idleLoop.onePoll();
                Thread.sleep(1);
            }
            assertTrue(idleConn.isEstablished());
            var idleEvents = new ClientEvents();
            idleH3 = idleConn.createHttp3Session(idleEvents, true);
            var req = idleH3.sendRequest(List.of(
                new H3Session.Header(":method", "CONNECT"),
                new H3Session.Header(":scheme", "https"),
                new H3Session.Header(":authority", "127.0.0.1:" + port),
                new H3Session.Header(":path", "/net"),
                new H3Session.Header(":protocol", "webtransport"),
                new H3Session.Header("origin", "https://127.0.0.1:" + port)), false, true);
            long streamId = req.streamId();
            for (int i = 0; i < 5000 && !idleEvents.headers.containsKey(streamId); ++i) {
                idleLoop.onePoll();
                Thread.sleep(1);
            }
            assertEquals("200", headerOf(idleEvents.headers.get(streamId), ":status"));
            awaitSwitch(() -> hasIface("program:wt:wt-idle:1"), "idle iface created");
            VLanAdaptorIface vif = sw.addVLanAdaptor("program:wt:wt-idle:1", 40, 1);
            assertTrue(hasIface("vlan.40@program:wt:wt-idle:1"));

            // Send an ARP frame so MAC is learned, then stop polling client to simulate timeout
            byte[] arp = buildArpRequest(PEER_MAC, PEER_IP, SERVER_IP);
            byte[] dg = new byte[1 + arp.length];
            dg[0] = 0;
            System.arraycopy(arp, 0, dg, 1, arp.length);
            for (int i = 0; i < 1000; ++i) {
                if (idleH3.trySendDatagram(streamId, java.nio.ByteBuffer.wrap(dg))
                    == QuicConnection.DatagramSendResult.QUEUED) {
                    break;
                }
                idleLoop.onePoll();
                Thread.sleep(1);
            }
            for (int i = 0; i < 100 && net.macTable.lookup(PEER_MAC) == null; ++i) {
                idleLoop.onePoll();
                Thread.sleep(5);
            }
            assertNotNull("mac should be learned before timeout", net.macTable.lookup(PEER_MAC));

            // Stop polling idleLoop: server QUIC idle timer (1.5s) must fire and clean up
            awaitSwitch(() -> !hasIface("program:wt:wt-idle:1") && !hasIface("vlan.40@program:wt:wt-idle:1"),
                "idle iface and vlan sub-iface removed after timeout");
            assertTrue(vif.isDestroyed());
            awaitSwitch(() -> wtIdle.sessionCount() == 0, "idle session count 0");
            awaitSwitch(() -> net.macTable.lookup(PEER_MAC) == null, "mac removed after timeout");
        } finally {
            if (idleH3 != null) {
                idleH3.close();
            }
            if (idleEp != null) {
                idleEp.close();
            }
            idleLoop.close();
            try {
                sw.delWebTransport("wt-idle");
            } catch (Exception ignore) {
            }
        }
    }

    @Test(timeout = 60_000)
    public void eventLoopGroupCloseTearsDownCleanly() throws Exception {
        var elg = new EventLoopGroup("elg-close-test");
        elg.add("el");
        var sw2 = new Switch("sw-close-test", new IPPort("255.255.255.255:65534"), elg,
            60_000, 60_000, SecurityGroup.allowAll());
        sw2.start();
        sw2.addNetwork(2, Network.from("192.168.100.0/24"), null, new Annotations());
        var certKey = new CertKey("wt-close-ck", new String[]{TestSSL.TEST_CERT}, TestSSL.TEST_KEY);
        WebTransport wt2 = sw2.addWebTransport("wt-close", 2, new IPPort("127.0.0.1", 0), certKey, null);

        // EventLoopGroup.close() closes SelectorEventLoop BEFORE invoking Switch.destroy() -> WebTransport.destroy()
        elg.close();
        assertTrue(wt2.isDestroyed());
    }

    @Test(timeout = 60_000)
    public void tcpSynMssClampedBothDirectionsOverWebTransport() throws Exception {
        connectClient();
        try {
            long wt1 = openWebTransportSession();
            awaitSwitch(() -> hasIface("program:wt:wt0:1"), "iface created");
            int expectedMaxMss = WebTransportOptions.DEFAULT_MAX_DATAGRAM_PAYLOAD
                - WebTransportOptions.DEFAULT_MSS_HEADROOM;

            var peerMac = new MacAddress("02:00:00:00:00:dd");
            var peerIp4 = IP.from("192.168.99.9");
            var guestIp6 = IP.from("fd00:10:10::2");
            var peerIp6 = IP.from("fd00:10:10::9");
            var observerSyns = new ConcurrentLinkedQueue<byte[]>();
            var observer = (ObserverProgramIface) sw.addProgramIface("syn-observer", 1, (a, v) -> new ObserverProgramIface(a, v, pkb -> {
                if (pkb.ipPkt != null && pkb.ipPkt.getPacket() instanceof TcpPacket) {
                    observerSyns.add(pkb.pkt.getRawPacket(0).toJavaArray());
                }
            }));

            // 1. Peer -> switch IPv4 TCP SYN (MSS=1460) must be clamped to expectedMaxMss
            byte[] v4Syn = buildTcpSynFrame(PEER_MAC, PEER_IP, 40000, peerMac, peerIp4, 80, 1460, false);
            sendFrameToSwitch(wt1, v4Syn);
            awaitSwitch(() -> !observerSyns.isEmpty(), "observer received IPv4 SYN");
            assertEquals(expectedMaxMss, parseSynMss(observerSyns.poll()));

            // 2. Switch -> peer IPv4 TCP SYN-ACK (MSS=1460) must be clamped to expectedMaxMss
            //    and delivered in a single 0x00 datagram
            int dgramsBefore = events.datagrams.size();
            byte[] v4SynAck = buildTcpSynFrame(peerMac, peerIp4, 80, PEER_MAC, PEER_IP, 40000, 1460, true);
            var cb1 = new BlockCallback<Void, RuntimeException>();
            sw.getEventLoop().getSelectorEventLoop().runOnLoop(() -> {
                observer.injectRawFrameOnLoop(v4SynAck);
                cb1.succeeded(null);
            });
            cb1.block();
            driveClient(() -> events.datagrams.size() > dgramsBefore);
            byte[] dg1 = events.datagrams.get(dgramsBefore).body();
            assertEquals(WebTransportDatagramCodec.DGRAM_KIND_SINGLE, dg1[0] & 0xff);
            assertEquals(expectedMaxMss, parseSynMss(java.util.Arrays.copyOfRange(dg1, 1, dg1.length)));

            // 3. Peer -> switch IPv6 TCP SYN (MSS=1440) must also be clamped to expectedMaxMss
            byte[] v6Syn = buildTcpSynFrame(PEER_MAC, guestIp6, 40001, peerMac, peerIp6, 443, 1440, false);
            sendFrameToSwitch(wt1, v6Syn);
            awaitSwitch(() -> !observerSyns.isEmpty(), "observer received IPv6 SYN");
            assertEquals(expectedMaxMss, parseSynMss(observerSyns.poll()));

            // 4. Switch -> peer IPv6 TCP SYN-ACK (MSS=1440) must also be clamped to expectedMaxMss
            int dgramsBefore6 = events.datagrams.size();
            byte[] v6SynAck = buildTcpSynFrame(peerMac, peerIp6, 443, PEER_MAC, guestIp6, 40001, 1440, true);
            var cb2 = new BlockCallback<Void, RuntimeException>();
            sw.getEventLoop().getSelectorEventLoop().runOnLoop(() -> {
                observer.injectRawFrameOnLoop(v6SynAck);
                cb2.succeeded(null);
            });
            cb2.block();
            driveClient(() -> events.datagrams.size() > dgramsBefore6);
            byte[] dg2 = events.datagrams.get(dgramsBefore6).body();
            assertEquals(WebTransportDatagramCodec.DGRAM_KIND_SINGLE, dg2[0] & 0xff);
            assertEquals(expectedMaxMss, parseSynMss(java.util.Arrays.copyOfRange(dg2, 1, dg2.length)));
        } finally {
            closeClient();
        }
    }

    private static byte[] buildTcpSynFrame(MacAddress srcMac, IP srcIp, int srcPort,
                                           MacAddress dstMac, IP dstIp, int dstPort,
                                           int mss, boolean ack) {
        var tcp = new TcpPacket();
        tcp.setSrcPort(srcPort);
        tcp.setDstPort(dstPort);
        tcp.setSeqNum(1000);
        tcp.setAckNum(ack ? 1001 : 0);
        tcp.setFlags(Consts.TCP_FLAGS_SYN | (ack ? Consts.TCP_FLAGS_ACK : 0));
        tcp.setWindow(65535);
        var opt = new TcpPacket.TcpOption(tcp);
        opt.setKind(Consts.TCP_OPTION_MSS);
        opt.setData(ByteArray.allocate(2).int16(0, mss));
        tcp.setOptions(List.of(opt));
        if (srcIp instanceof io.vproxy.vfd.IPv4) {
            var v4 = new Ipv4Packet();
            v4.setSrc((io.vproxy.vfd.IPv4) srcIp);
            v4.setDst((io.vproxy.vfd.IPv4) dstIp);
            tcp.buildIPv4TcpPacket(v4, 0);
        } else {
            var v6 = new Ipv6Packet();
            v6.setSrc((io.vproxy.vfd.IPv6) srcIp);
            v6.setDst((io.vproxy.vfd.IPv6) dstIp);
            tcp.buildIPv6TcpPacket(v6, 0);
        }
        var ip = SwitchUtils.buildIpPacket(srcIp, dstIp, Consts.IP_PROTOCOL_TCP, tcp);
        var ether = SwitchUtils.buildEtherIpPacket(dstMac, srcMac, ip);
        return ether.getRawPacket(0).toJavaArray();
    }

    private static int parseSynMss(byte[] rawEther) {
        var ether = new EthernetPacket();
        assertNull(ether.from(new PacketDataBuffer(ByteArray.from(rawEther))));
        var ip = (AbstractIpPacket) ether.getPacket();
        var tcp = (TcpPacket) ip.getPacket();
        assertTrue(tcp.isSyn());
        for (var opt : tcp.getOptions()) {
            if (opt.getKind() == Consts.TCP_OPTION_MSS) {
                return opt.getData().uint16(0);
            }
        }
        fail("TCP SYN missing MSS option");
        return -1;
    }

    @Test(timeout = 60_000)
    public void packetSizeMatrixIpv4AndIpv6Bidirectional() throws Exception {
        connectClient();
        try {
            long wt1 = openWebTransportSession();
            awaitSwitch(() -> hasIface("program:wt:wt0:1"), "iface for session 1 created");

            // Learn peer MAC on wt1 so downlink frames unicast to wt1
            sendFrameToSwitch(wt1, buildArpRequest(PEER_MAC, PEER_IP, SERVER_IP));
            driveClient(() -> !events.datagrams.isEmpty());
            awaitSwitch(() -> {
                var iface = net.macTable.lookup(PEER_MAC);
                return iface != null && iface.name().equals("program:wt:wt0:1");
            }, "peer mac learned");

            var observerPkts = new ConcurrentLinkedQueue<byte[]>();
            var observer = (ObserverProgramIface) sw.addProgramIface("observer-matrix", 1,
                (a, v) -> new ObserverProgramIface(a, v, pkb -> {
                    if ((pkb.ipPkt instanceof Ipv4Packet || pkb.ipPkt instanceof Ipv6Packet)
                        && pkb.ipPkt.getPacket() instanceof UdpPacket) {
                        observerPkts.add(pkb.pkt.getRawPacket(0).toJavaArray());
                    }
                }));

            // Effective single-datagram payload budget on this live QUIC connection
            int clientMaxDgram = session.maxDatagramPayloadLength(wt1);
            int effectiveBudget = Math.min(WebTransportOptions.DEFAULT_MAX_DATAGRAM_PAYLOAD, clientMaxDgram);
            assertTrue("unexpectedly small datagram budget: " + effectiveBudget, effectiveBudget >= 1000);
            int singleMaxFrameLen = effectiveBudget - WebTransportDatagramCodec.SINGLE_HDR_LEN;
            int splitMinFrameLen = singleMaxFrameLen + 1;

            // (64B min frame, exact single-dgram boundary, exact split boundary, 1400B IP, 1500B full MTU)
            int[] frameSizes = new int[]{
                64,
                singleMaxFrameLen,
                splitMinFrameLen,
                14 + 1400, // 1400B IP packet (1414B L2 frame)
                14 + 1500  // 1500B full MTU IP packet (1514B L2 frame)
            };
            boolean[] expectSplit = new boolean[]{
                false,
                false,
                true,
                true,
                true
            };

            var clientCodec = new WebTransportDatagramCodec();
            var v4Peer = PEER_IP;
            var v4Other = IP.from("192.168.99.9");
            var v6Peer = IP.from("fd00:99::2");
            var v6Other = IP.from("fd00:99::9");
            var otherMac = new MacAddress("02:00:00:00:00:dd");
            var srcDownMac = new MacAddress("02:00:00:00:00:ee");

            for (boolean ipv6 : new boolean[]{false, true}) {
                int hdrLen = 14 + (ipv6 ? 40 : 20) + 8;
                IP peerIp = ipv6 ? v6Peer : v4Peer;
                IP otherIp = ipv6 ? v6Other : v4Other;

                for (int idx = 0; idx < frameSizes.length; ++idx) {
                    int frameLen = frameSizes[idx];
                    boolean split = expectSplit[idx];
                    int payloadLen = frameLen - hdrLen;
                    assertTrue("payload must be positive for frameLen=" + frameLen, payloadLen > 0);
                    String label = (ipv6 ? "IPv6" : "IPv4") + " frameLen=" + frameLen;

                    // ---- Uplink: client -> switch (with partial checksum; out-of-order chunks when split) ----
                    byte[] upPayload = deterministicPayload(payloadLen, (ipv6 ? 31 : 17) + idx);
                    byte[] upFrame = ipv6
                        ? buildPartialChecksumIpv6UdpFrame(upPayload, PEER_MAC, peerIp, otherMac, otherIp)
                        : buildPartialChecksumUdpFrame(upPayload, PEER_MAC, peerIp, otherMac, otherIp);
                    assertEquals(label + " uplink frame size", frameLen, upFrame.length);

                    byte[][] upDgrams = clientCodec.encode(upFrame, effectiveBudget);
                    assertNotNull(label + " encode failed", upDgrams);
                    assertEquals(label + " uplink datagram count", split ? 2 : 1, upDgrams.length);
                    if (split) {
                        assertEquals(WebTransportDatagramCodec.DGRAM_KIND_CHUNK, upDgrams[0][0] & 0xff);
                        assertEquals(WebTransportDatagramCodec.DGRAM_KIND_CHUNK, upDgrams[1][0] & 0xff);
                        // Reverse order to verify reassembly across all split sizes
                        sendRawDatagram(wt1, upDgrams[1]);
                        sendRawDatagram(wt1, upDgrams[0]);
                    } else {
                        assertEquals(WebTransportDatagramCodec.DGRAM_KIND_SINGLE, upDgrams[0][0] & 0xff);
                        sendRawDatagram(wt1, upDgrams[0]);
                    }

                    awaitSwitch(() -> !observerPkts.isEmpty(), label + " uplink received by observer");
                    byte[] rxUp = observerPkts.poll();
                    assertEquals(label + " uplink received length", frameLen, rxUp.length);
                    if (ipv6) {
                        int actualCsum = u16(rxUp, 14 + 40 + 6);
                        assertEquals(label + " IPv6 UDP checksum", fullIpv6UdpChecksum(rxUp, 14), actualCsum);
                    } else {
                        assertEquals(label + " IPv4 hdr checksum", ipv4HeaderChecksum(rxUp, 14, 20), u16(rxUp, 14 + 10));
                        assertEquals(label + " IPv4 UDP checksum", fullUdpChecksum(rxUp, 14), u16(rxUp, 14 + 20 + 6));
                    }
                    byte[] rxUpPayload = java.util.Arrays.copyOfRange(rxUp, hdrLen, rxUp.length);
                    assertArrayEquals(label + " uplink payload", upPayload, rxUpPayload);

                    // ---- Downlink: switch -> client ----
                    int dgramsBefore = events.datagrams.size();
                    byte[] downPayload = deterministicPayload(payloadLen, (ipv6 ? 53 : 29) + idx);
                    byte[] downFrame = ipv6
                        ? buildPartialChecksumIpv6UdpFrame(downPayload, srcDownMac, otherIp, PEER_MAC, peerIp)
                        : buildPartialChecksumUdpFrame(downPayload, srcDownMac, otherIp, PEER_MAC, peerIp);
                    assertEquals(label + " downlink frame size", frameLen, downFrame.length);

                    var injectDone = new BlockCallback<Void, RuntimeException>();
                    sw.getEventLoop().getSelectorEventLoop().runOnLoop(() -> {
                        observer.injectRawFrameOnLoop(downFrame);
                        injectDone.succeeded(null);
                    });
                    injectDone.block();

                    int expectedCount = split ? 2 : 1;
                    driveClient(() -> events.datagrams.size() >= dgramsBefore + expectedCount);
                    byte[] rxDown;
                    if (split) {
                        byte[] d0 = events.datagrams.get(dgramsBefore).body();
                        byte[] d1 = events.datagrams.get(dgramsBefore + 1).body();
                        assertEquals(label + " downlink chunk 0 kind", WebTransportDatagramCodec.DGRAM_KIND_CHUNK, d0[0] & 0xff);
                        assertEquals(label + " downlink chunk 1 kind", WebTransportDatagramCodec.DGRAM_KIND_CHUNK, d1[0] & 0xff);
                        assertTrue(label + " chunk 0 fits budget", d0.length <= effectiveBudget);
                        assertTrue(label + " chunk 1 fits budget", d1.length <= effectiveBudget);
                        assertEquals(WebTransportDatagramCodec.DecodeStatus.PENDING, clientCodec.decode(d0, 1000L + idx * 2L).status());
                        var decoded = clientCodec.decode(d1, 1001L + idx * 2L);
                        assertEquals(WebTransportDatagramCodec.DecodeStatus.COMPLETE, decoded.status());
                        rxDown = decoded.frame();
                    } else {
                        byte[] d0 = events.datagrams.get(dgramsBefore).body();
                        assertEquals(label + " downlink single kind", WebTransportDatagramCodec.DGRAM_KIND_SINGLE, d0[0] & 0xff);
                        assertTrue(label + " single fits budget", d0.length <= effectiveBudget);
                        var decoded = clientCodec.decode(d0, 1000L + idx);
                        assertEquals(WebTransportDatagramCodec.DecodeStatus.COMPLETE, decoded.status());
                        rxDown = decoded.frame();
                    }
                    assertEquals(label + " downlink received length", frameLen, rxDown.length);
                    byte[] rxDownPayload = java.util.Arrays.copyOfRange(rxDown, hdrLen, rxDown.length);
                    assertArrayEquals(label + " downlink payload", downPayload, rxDownPayload);
                }
            }
        } finally {
            closeClient();
        }
    }

    @Test(timeout = 60_000)
    public void clientQuicConnectionCloseCleansAllSessionsIfacesVlansAndMacs() throws Exception {
        final WebTransport wt0 = sw.getWebTransport("wt0");
        var fds = FDProvider.get().getProvided();
        var otherLoop = SelectorEventLoop.open(fds);
        otherLoop.setBeforePoll(() -> 10);
        var otherCfg = new QuicConfig().setApplicationProtocols(List.of("h3"))
            .setVerifyPeer(false).enableDatagram(512, 512);
        var otherEp = QuicEndpoint.bind(otherLoop, fds, new IPPort("127.0.0.1", 0), otherCfg, false);
        QuicConnection otherConn = null;
        H3Session otherH3 = null;

        connectClient();
        try {
            // Connection 1 opens two sessions, learns two MACs, and attaches VLAN sub-ifaces to both
            long wt1 = openWebTransportSession();
            long wt2 = openWebTransportSession();
            awaitSwitch(() -> hasIface("program:wt:wt0:1") && hasIface("program:wt:wt0:2"),
                "both sessions on conn 1 created");

            sendFrameToSwitch(wt1, buildArpRequest(PEER_MAC, PEER_IP, SERVER_IP));
            sendFrameToSwitch(wt2, buildArpRequest(PEER2_MAC, IP.from("192.168.99.3"), SERVER_IP));
            driveClient(() -> events.datagrams.size() >= 2);
            awaitSwitch(() -> net.macTable.lookup(PEER_MAC) != null && net.macTable.lookup(PEER2_MAC) != null,
                "both peer MACs learned");

            sw.addNetwork(10, Network.from("10.10.10.0/24"), null, new Annotations());
            sw.addNetwork(20, Network.from("10.20.20.0/24"), null, new Annotations());
            sw.addVLanAdaptor("program:wt:wt0:1", 10, 10);
            sw.addVLanAdaptor("program:wt:wt0:2", 20, 20);
            awaitSwitch(() -> hasIface("vlan.10@program:wt:wt0:1") && hasIface("vlan.20@program:wt:wt0:2"),
                "vlan sub-ifaces attached to both sessions");

            // Independent connection 2 opens a third session that must survive conn 1 closing
            int port = wt0.boundAddress().getPort();
            otherConn = otherEp.connect("localhost", new IPPort("127.0.0.1", port));
            final QuicConnection c2 = otherConn;
            driveLoop(otherLoop, () -> c2.isEstablished());
            var otherEvents = new ClientEvents();
            otherH3 = otherConn.createHttp3Session(otherEvents, true);
            var req3 = otherH3.sendRequest(connectHeaders(WebTransportOptions.DEFAULT_WT_PATH), false, true);
            driveLoop(otherLoop, () -> otherEvents.headers.containsKey(req3.streamId()));
            assertEquals("200", headerOf(otherEvents.headers.get(req3.streamId()), ":status"));
            awaitSwitch(() -> hasIface("program:wt:wt0:3") && wt0.connectionCount() == 2 && wt0.sessionCount() == 3,
                "conn 2 session active alongside conn 1");

            // Client initiates QUIC-level CONNECTION_CLOSE on conn 1 (no individual stream FIN/RESET)
            conn.initiateClose(0, "client connection close");
            clientEndpoint.flushNow();
            driveClient(() -> conn.isClosed() || conn.isDraining());

            // All sessions, VLAN sub-ifaces, and MACs of conn 1 must disappear; conn 2 must stay intact
            awaitSwitch(() -> !hasIface("program:wt:wt0:1")
                    && !hasIface("program:wt:wt0:2")
                    && !hasIface("vlan.10@program:wt:wt0:1")
                    && !hasIface("vlan.20@program:wt:wt0:2"),
                "conn 1 ifaces and vlan sub-ifaces removed on QUIC CONNECTION_CLOSE");
            awaitSwitch(() -> net.macTable.lookup(PEER_MAC) == null && net.macTable.lookup(PEER2_MAC) == null,
                "conn 1 MAC entries removed on QUIC CONNECTION_CLOSE");
            awaitSwitch(() -> wt0.connectionCount() == 1 && wt0.sessionCount() == 1,
                "only conn 2 remains after conn 1 closed");
            assertTrue("conn 2 iface must remain intact", hasIface("program:wt:wt0:3"));
        } finally {
            closeClient();
            if (otherH3 != null) {
                otherH3.close();
            }
            otherEp.close();
            otherLoop.close();
        }
    }

    @Test(timeout = 60_000)
    public void ipv6QuicTransportEndToEndAndDisconnectCleanup() throws Exception {
        var certKey = new CertKey("wt-v6-test", new String[]{TestSSL.TEST_CERT}, TestSSL.TEST_KEY);
        WebTransport wtV6 = sw.addWebTransport("wt-v6", 1, new IPPort("::1", 0), certKey, null);
        var fds = FDProvider.get().getProvided();
        var v6Loop = SelectorEventLoop.open(fds);
        v6Loop.setBeforePoll(() -> 10);
        var v6Cfg = new QuicConfig().setApplicationProtocols(List.of("h3"))
            .setVerifyPeer(false).enableDatagram(512, 512);
        var v6Ep = QuicEndpoint.bind(v6Loop, fds, new IPPort("::1", 0), v6Cfg, false);
        H3Session v6H3 = null;
        try {
            int port = wtV6.boundAddress().getPort();
            var v6Conn = v6Ep.connect("localhost", new IPPort("::1", port));
            driveLoop(v6Loop, v6Conn::isEstablished);
            var v6Events = new ClientEvents();
            v6H3 = v6Conn.createHttp3Session(v6Events, true);

            var req = v6H3.sendRequest(connectHeaders(WebTransportOptions.DEFAULT_WT_PATH), false, true);
            driveLoop(v6Loop, () -> v6Events.headers.containsKey(req.streamId()));
            assertEquals("200", headerOf(v6Events.headers.get(req.streamId()), ":status"));
            long streamId = req.streamId();
            awaitSwitch(() -> hasIface("program:wt:wt-v6:1"), "ipv6 transport session iface created");

            // Exchange 64B and full 1500-MTU frames over IPv6 QUIC transport
            var observerPkts = new ConcurrentLinkedQueue<byte[]>();
            sw.addProgramIface("observer-v6-transport", 1, (a, v) -> new ObserverProgramIface(a, v, pkb -> {
                if (pkb.ipPkt instanceof Ipv6Packet && pkb.ipPkt.getPacket() instanceof UdpPacket) {
                    observerPkts.add(pkb.pkt.getRawPacket(0).toJavaArray());
                }
            }));

            var codec = new WebTransportDatagramCodec();
            int budget = Math.min(WebTransportOptions.DEFAULT_MAX_DATAGRAM_PAYLOAD,
                v6H3.maxDatagramPayloadLength(streamId));
            var v6Src = IP.from("fd00:99::20");
            var v6Dst = IP.from("fd00:99::21");
            var dstMac = new MacAddress("02:00:00:00:00:dd");
            final H3Session h3Ref = v6H3;
            for (int frameLen : new int[]{64, 14 + 1500}) {
                byte[] payload = deterministicPayload(frameLen - 62, frameLen);
                byte[] frame = buildPartialChecksumIpv6UdpFrame(payload, PEER_MAC, v6Src, dstMac, v6Dst);
                byte[][] dgrams = codec.encode(frame, budget);
                assertNotNull(dgrams);
                for (byte[] dg : dgrams) {
                    driveLoop(v6Loop, () -> {
                        try {
                            return h3Ref.trySendDatagram(streamId, java.nio.ByteBuffer.wrap(dg))
                                == QuicConnection.DatagramSendResult.QUEUED;
                        } catch (IOException e) {
                            throw new RuntimeException(e);
                        }
                    });
                    v6Ep.flushNow();
                    v6Loop.onePoll();
                }
                driveLoop(v6Loop, () -> !observerPkts.isEmpty());
                byte[] rx = observerPkts.poll();
                assertEquals(frameLen, rx.length);
                assertEquals(fullIpv6UdpChecksum(rx, 14), u16(rx, 14 + 40 + 6));
                assertArrayEquals(payload, java.util.Arrays.copyOfRange(rx, 62, rx.length));
            }

            // Close QUIC connection and confirm iface + MAC cleaned up
            v6Conn.initiateClose(0, "v6 done");
            v6Ep.flushNow();
            driveLoop(v6Loop, () -> v6Conn.isClosed() || v6Conn.isDraining());
            for (int i = 0; i < 10; ++i) {
                v6Loop.onePoll();
            }
            awaitSwitch(() -> !hasIface("program:wt:wt-v6:1") && wtV6.sessionCount() == 0 && wtV6.connectionCount() == 0,
                "ipv6 transport iface and connection cleaned up");
            awaitSwitch(() -> net.macTable.lookup(PEER_MAC) == null, "ipv6 transport MAC cleaned up");
        } finally {
            if (v6H3 != null) {
                v6H3.close();
            }
            v6Ep.close();
            v6Loop.close();
            if (!wtV6.isDestroyed()) {
                sw.delWebTransport("wt-v6");
            }
        }
    }

    private static byte[] deterministicPayload(int len, int seed) {
        byte[] data = new byte[len];
        for (int i = 0; i < len; ++i) {
            data[i] = (byte) (i * 31 + seed);
        }
        return data;
    }

    private static byte[] buildPartialChecksumIpv6UdpFrame(byte[] udpPayload,
                                                           MacAddress srcMac, IP srcIp,
                                                           MacAddress dstMac, IP dstIp) {
        int ipOff = 14;
        int udpOff = ipOff + 40;
        int udpLen = 8 + udpPayload.length;
        byte[] frame = new byte[udpOff + udpLen];
        // ethernet
        for (int i = 0; i < 6; ++i) frame[i] = dstMac.bytes.get(i);
        for (int i = 0; i < 6; ++i) frame[6 + i] = srcMac.bytes.get(i);
        frame[12] = (byte) 0x86;
        frame[13] = (byte) 0xdd;
        // ipv6
        frame[ipOff] = 0x60; // version 6
        put16(frame, ipOff + 4, udpLen); // payload length
        frame[ipOff + 6] = 17; // next header = UDP
        frame[ipOff + 7] = 64; // hop limit
        System.arraycopy(srcIp.getAddress(), 0, frame, ipOff + 8, 16);
        System.arraycopy(dstIp.getAddress(), 0, frame, ipOff + 24, 16);
        // udp
        put16(frame, udpOff, 12345);
        put16(frame, udpOff + 2, 53);
        put16(frame, udpOff + 4, udpLen);
        put16(frame, udpOff + 6, pseudoOnlyIpv6UdpChecksum(frame, ipOff));
        System.arraycopy(udpPayload, 0, frame, udpOff + 8, udpPayload.length);
        return frame;
    }

    private static int pseudoOnlyIpv6UdpChecksum(byte[] raw, int ipOff) {
        int udpLen = u16(raw, ipOff + 40 + 4);
        long sum = 0;
        for (int i = 8; i < 40; i += 2) {
            sum += u16(raw, ipOff + i);
        }
        sum += udpLen + 17;
        return fold(sum);
    }

    private static int fullIpv6UdpChecksum(byte[] raw, int ipOff) {
        int udpOff = ipOff + 40;
        int udpLen = u16(raw, udpOff + 4);
        long sum = 0;
        for (int i = 8; i < 40; i += 2) {
            sum += u16(raw, ipOff + i);
        }
        sum += udpLen + 17;
        for (int i = 0; i + 1 < udpLen; i += 2) {
            if (i == 6) {
                continue;
            }
            sum += u16(raw, udpOff + i);
        }
        if (udpLen % 2 == 1) {
            sum += (raw[udpOff + udpLen - 1] & 0xff) << 8;
        }
        int c = fold(sum);
        return c == 0 ? 0xffff : c;
    }

    private static final class ClientEvents implements H3Session.Listener {
        final Map<Long, List<H3Session.Header>> headers = new HashMap<>();
        final Map<Long, ByteArrayOutputStream> bodies = new HashMap<>();
        final List<Long> finished = new ArrayList<>();
        final Map<Long, Long> resets = new HashMap<>();
        final List<H3Session.H3Event> datagrams = new ArrayList<>();

        @Override
        public boolean onEvent(H3Session session, H3Session.H3Event event) {
            switch (event.type()) {
                case HEADERS -> headers.put(event.streamId(), event.headers());
                case DATA -> bodies.computeIfAbsent(event.streamId(), id -> new ByteArrayOutputStream())
                    .writeBytes(event.body());
                case DATAGRAM -> datagrams.add(event);
                case FINISHED -> finished.add(event.streamId());
                case RESET -> resets.put(event.streamId(), event.errorCode());
                default -> {
                }
            }
            return true;
        }
    }
}
