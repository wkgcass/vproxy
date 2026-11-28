package io.vproxy.test.cases;

import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.base.util.ByteArray;
import io.vproxy.base.util.Consts;
import io.vproxy.base.util.Network;
import io.vproxy.vfd.IPPort;
import io.vproxy.vfd.MacAddress;
import io.vproxy.vfd.jdk.ChannelFDs;
import io.vproxy.vpacket.PartialPacket;
import io.vproxy.vpacket.TcpPacket;
import io.vproxy.vpacket.conntrack.tcp.*;
import io.vproxy.vswitch.*;
import io.vproxy.vswitch.node.*;
import io.vproxy.vswitch.util.SwitchUtils;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class TestTcpReset {
    @Test
    public void windowUpdateReleasesExactlyTheAdvertisedPrefix() throws Exception {
        try (var f = new Fixture(false, false, 99)) {
            var queue = f.tcp.sendingQueue;
            queue.init(0, 1000, 1);
            queue.apiWrite(java.nio.ByteBuffer.allocate(2000));
            long start = queue.getAckSeq();
            f.stack.tcpStartRetransmission(f.network, f.tcp);
            assertTrue(f.stack.output.isEmpty());
            assertNotNull(f.tcp.retransmissionTimer);
            var update = f.packet(Consts.TCP_FLAGS_ACK, 100, start, new byte[0]);
            update.tcpPkt.setWindow(17);
            f.receiveFrame(f.frameFromPeer(update));
            assertEquals(1, f.stack.output.size());
            assertEquals(17, f.stack.output.get(0).tcpPkt.getData().length());
            assertEquals(start + 17, queue.getFetchSeq());
            assertEquals(2000, queue.getCurrentSize());
            queue.ack(start + 17, 2000);
            assertEquals(1983, queue.getCurrentSize());
            assertEquals(2, queue.fetch().size());
            assertEquals(start + 2000, queue.getFetchSeq());
        }
    }

    @Test
    public void advancingAckRepairsSackHolesWithoutPostponingTheTimerOnDuplicates() throws Exception {
        try (var f = new Fixture(false, false, 99)) {
            var queue = f.tcp.sendingQueue;
            queue.init(65535, 1000, 1);
            f.tcp.setRemoteSackPermitted(true);
            long start = queue.getAckSeq();
            queue.apiWrite(java.nio.ByteBuffer.allocate(5000));
            queue.fetch();

            var incoming = f.packet(Consts.TCP_FLAGS_ACK, 100, start + 1000, new byte[0]);
            var sack = new TcpPacket.TcpOption(incoming.tcpPkt);
            sack.setKind(Consts.TCP_OPTION_SACK);
            sack.setData(ByteArray.allocate(8).int32(0, (int) (start + 3000)).int32(4, (int) (start + 4000)));
            incoming.tcpPkt.setOptions(List.of(sack));
            var frame = f.frameFromPeer(incoming);
            f.receiveFrame(frame);
            assertEquals(2, f.stack.output.size());
            assertEquals(start + 1000, f.stack.output.get(0).tcpPkt.getSeqNum());
            assertEquals(start + 2000, f.stack.output.get(1).tcpPkt.getSeqNum());
            assertEquals(4000, queue.getBytesInFlight());
            var timer = f.tcp.retransmissionTimer;
            assertNotNull(timer);

            f.receiveFrame(frame);
            assertSame(timer, f.tcp.retransmissionTimer);
        }
    }

    @Test
    public void noResetRepliesToResetAndResetWireFieldsMatchInput() throws Exception {
        for (boolean ipv6 : new boolean[]{false, true}) {
            try (var f = new Fixture(ipv6, false, 12345)) {
                var reset = new CapturingReset();
                var incoming = f.packet(Consts.TCP_FLAGS_RST | Consts.TCP_FLAGS_ACK, 9, 10, new byte[0]);
                reset.receive(incoming);
                assertTrue("never reply to RST", reset.output.isEmpty());
                var ack = f.packet(Consts.TCP_FLAGS_ACK, 99, 0x1_0000_0002L, new byte[]{1,2,3});
                reset.receive(ack);
                var reply = reset.output.removeFirst();
                var response = reply.tcpPkt;
                assertEquals(Consts.TCP_FLAGS_RST, response.getFlags());
                assertEquals(2, response.getSeqNum() & 0xffff_ffffL);
                assertEquals(0, response.getAckNum());
                assertEquals(2, reply.ipPkt.getRawPacket(io.vproxy.vpacket.AbstractPacket.FLAG_CHECKSUM_UNNECESSARY)
                    .uint32((ipv6 ? 40 : 20) + 4));
                var synFin = f.packet(Consts.TCP_FLAGS_SYN | Consts.TCP_FLAGS_FIN, 0xffff_fffdL, 88, new byte[]{1,2,3});
                reset.receive(synFin);
                reply = reset.output.removeFirst();
                response = reply.tcpPkt;
                assertEquals(Consts.TCP_FLAGS_RST | Consts.TCP_FLAGS_ACK, response.getFlags());
                assertEquals(0, response.getSeqNum());
                assertEquals(2, response.getAckNum() & 0xffff_ffffL);
                assertEquals(2, reply.ipPkt.getRawPacket(io.vproxy.vpacket.AbstractPacket.FLAG_CHECKSUM_UNNECESSARY)
                    .uint32((ipv6 ? 40 : 20) + 8));
                assertEquals(f.tcp.remote.getPort(), response.getSrcPort());
                assertEquals(f.tcp.local.getPort(), response.getDstPort());
            }
        }
    }

    @Test
    public void finPreservesUnreadPayloadAfterLocalHalfClose() throws Exception {
        for (var state : List.of(TcpState.ESTABLISHED, TcpState.FIN_WAIT_1, TcpState.FIN_WAIT_2)) {
            try (var f = new Fixture(false, false, 99)) {
                f.tcp.setState(state);
                f.tcp.receivingQueue.store(new Segment(100, ByteArray.from(1, 2)));
                f.receive(Consts.TCP_FLAGS_FIN, 102, 0, new byte[]{3, 4});
                assertEquals(105, f.tcp.receivingQueue.getExpectingSeq());
                assertEquals(100, f.tcp.receivingQueue.getReadSeq());
                assertEquals(ByteArray.from(1, 2, 3, 4), f.tcp.receivingQueue.apiRead(4));
                assertEquals(104, f.tcp.receivingQueue.getReadSeq());
                assertTrue(f.tcp.getState().remoteClosed);
            }
        }
    }

    @Test
    public void activeHandshakeParsesOptionsAndKeepsWindowOnRepeatedSynAck() throws Exception {
        for (boolean ipv6 : new boolean[]{false, true}) {
            try (var f = new Fixture(ipv6, false, 0)) {
                f.tcp.setState(TcpState.SYN_SENT);
                long ack = f.tcp.sendingQueue.getAckSeq();
                var synAck = f.packet(Consts.TCP_FLAGS_SYN | Consts.TCP_FLAGS_ACK, 99, ack, new byte[0]);
                var tcp = synAck.tcpPkt;
                tcp.setWindow(4096);
                var mss = new TcpPacket.TcpOption(tcp);
                mss.setKind(Consts.TCP_OPTION_MSS);
                mss.setData(ByteArray.allocate(2).int16(0, 1200));
                var scale = new TcpPacket.TcpOption(tcp);
                scale.setKind(Consts.TCP_OPTION_WINDOW_SCALE);
                scale.setData(ByteArray.from(6));
                var sack = new TcpPacket.TcpOption(tcp);
                sack.setKind(Consts.TCP_OPTION_SACK_PERMITTED);
                tcp.setOptions(List.of(mss, scale, sack));
                var wire = f.frameFromPeer(synAck);

                f.receiveFrame(wire);
                assertEquals(TcpState.ESTABLISHED, f.tcp.getState());
                assertEquals(1200, f.tcp.sendingQueue.getMss());
                assertEquals(64, f.tcp.sendingQueue.getWindowScale());
                assertTrue(f.tcp.isRemoteSackPermitted());
                assertEquals(4096, f.tcp.sendingQueue.getWindow());
                assertEquals(Consts.TCP_FLAGS_ACK, f.stack.output.removeFirst().tcpPkt.getFlags());

                var ordinaryAck = f.packet(Consts.TCP_FLAGS_ACK, 100, ack, new byte[0]);
                ordinaryAck.tcpPkt.setWindow(512);
                f.receiveFrame(f.frameFromPeer(ordinaryAck));
                assertEquals(512 * 64, f.tcp.sendingQueue.getWindow());
                f.receiveFrame(wire);
                assertEquals(512 * 64, f.tcp.sendingQueue.getWindow());
                var response = f.stack.output.removeFirst().tcpPkt;
                assertEquals(Consts.TCP_FLAGS_ACK, response.getFlags());
                assertEquals(100, response.getAckNum());
            }
        }
    }

    static class CapturingStack extends TcpStack {
        final List<PacketBuffer> output = new ArrayList<>();
        CapturingStack(SwitchDelegate delegate) { super(delegate); }
        void receive(PacketBuffer pkb) { handle(pkb, null); }
        @Override protected void _schedule(NodeGraphScheduler s, PacketBuffer p, NodeEgress e) { output.add(p); }
        @Override protected HandleResult _returnnext(PacketBuffer p, NodeEgress e) { output.add(p); return HandleResult.STOLEN; }
    }

    static class CapturingReset extends TcpReset {
        final List<PacketBuffer> output = new ArrayList<>();
        void receive(PacketBuffer pkb) { handle(pkb, null); }
        @Override protected HandleResult _returnnext(PacketBuffer p, NodeEgress e) { output.add(p); return HandleResult.STOLEN; }
    }

    static class Fixture implements AutoCloseable {
        final SelectorEventLoop loop = SelectorEventLoop.open(ChannelFDs.get());
        final SwitchDelegate delegate;
        final VirtualNetwork network;
        final TcpEntry tcp;
        final CapturingStack stack;
        Fixture(boolean ipv6, boolean listen, long seq) throws Exception {
            var constructor = SwitchDelegate.class.getDeclaredConstructors()[0];
            constructor.setAccessible(true);
            Object[] args = new Object[constructor.getParameterCount()];
            args[1] = new NodeGraphScheduler(new NodeGraph());
            args[6] = (SwitchDelegate.GetSelectorEventLoop) () -> loop;
            delegate = (SwitchDelegate) constructor.newInstance(args);
            network = new VirtualNetwork(delegate, 1, loop.ensureNetEventLoop(), Network.from("192.0.2.0/24"), null, 30000, 30000, null);
            IPPort remote = new IPPort(ipv6 ? "2001:db8::2" : "192.0.2.2", 1234);
            IPPort local = new IPPort(ipv6 ? "2001:db8::1" : "192.0.2.1", 80);
            var parent = listen ? network.conntrack.listenTcp(local, e -> {}) : null;
            tcp = network.conntrack.createTcp(parent, remote, local, seq);
            tcp.setState(TcpState.ESTABLISHED);
            tcp.sendingQueue.init(65535, 1400, 1);
            stack = new CapturingStack(delegate);
            delegate.scheduler.graph.addNode(stack);
        }
        PacketBuffer packet(int flags, long seq, long ack, byte[] payload) {
            var pkt = TcpUtils.buildCommonTcpResponse(tcp);
            pkt.setSeqNum(seq & 0xffff_ffffL);
            pkt.setAckNum(ack & 0xffff_ffffL);
            pkt.setFlags(flags);
            pkt.setData(ByteArray.from(payload));
            var pkb = PacketBuffer.fromPacket(network, TcpUtils.buildIpResponse(tcp, pkt));
            pkb.tcp = tcp;
            return pkb;
        }
        ByteArray frameFromPeer(PacketBuffer pkb) {
            pkb.ipPkt.swapSrcDst();
            pkb.tcpPkt.setSrcPort(tcp.remote.getPort());
            pkb.tcpPkt.setDstPort(tcp.local.getPort());
            return SwitchUtils.buildEtherIpPacket(MacAddress.ZERO, MacAddress.ZERO, pkb.ipPkt).getRawPacket(0);
        }
        void receiveFrame(ByteArray frame) {
            var pkb = PacketBuffer.fromEtherBytes(null, network.vrf, frame, 0, 0);
            assertNull(pkb.init());
            assertNotNull(pkb.pkt.getPacketBytes());
            assertFalse(pkb.ensurePartialPacketParsed(PartialPacket.LEVEL_HANDLED_FIELDS));
            pkb.setNetwork(network);
            pkb.tcp = tcp;
            stack.receive(pkb);
        }
        void receive(int flags, long seq, long ack, byte[] payload) { stack.receive(packet(flags, seq, ack, payload)); }
        public void close() throws Exception {
            network.conntrack.destroy();
            loop.close();
        }
    }
}
