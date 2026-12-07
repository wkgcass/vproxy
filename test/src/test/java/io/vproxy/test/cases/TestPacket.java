package io.vproxy.test.cases;

import io.vproxy.base.util.ByteArray;
import io.vproxy.base.util.Consts;
import io.vproxy.base.util.Utils;
import io.vproxy.vfd.IP;
import io.vproxy.vfd.IPv4;
import io.vproxy.vfd.IPv6;
import io.vproxy.vfd.MacAddress;
import io.vproxy.vpacket.*;
import io.vproxy.vpacket.dhcp.DHCPOption;
import io.vproxy.vpacket.dhcp.DHCPPacket;
import io.vproxy.vpacket.dhcp.options.EndOption;
import io.vproxy.vpacket.dns.DNSClass;
import io.vproxy.vpacket.dns.DNSResource;
import io.vproxy.vpacket.dns.DNSType;
import io.vproxy.vpacket.dns.Formatter;
import io.vproxy.vpacket.icmpv6.NeighborAdvertisementPacket;
import io.vproxy.vpacket.icmpv6.NeighborSolicitationPacket;
import io.vproxy.vpacket.icmpv6.NdpOption;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.junit.Assert.*;

public class TestPacket {
    @Test
    public void replacingAChildTransfersCacheInvalidation() {
        var first = genIpv4();
        var second = genIpv4();
        var moved = new PacketBytes(ByteArray.from(1));
        var replacement = new PacketBytes(ByteArray.from(2));
        first.setPacket(253, moved);
        var oldFirstRaw = first.getRawPacket(0);
        var oldSecondRaw = second.getRawPacket(0);
        var originalChild = second.getPacket();
        int originalProtocol = second.getProtocol();
        try {
            second.setPacket(253, moved);
            fail("a child must be detached before assigning it to another parent");
        } catch (IllegalStateException expected) {
            assertSame(moved, first.getPacket());
            assertSame(originalChild, second.getPacket());
            assertEquals(originalProtocol, second.getProtocol());
            assertSame(oldFirstRaw, first.getRawPacket(0));
            assertSame(oldSecondRaw, second.getRawPacket(0));
        }
        first.setPacket(253, replacement);
        second.setPacket(253, moved);
        var firstRaw = first.getRawPacket(0);
        var secondRaw = second.getRawPacket(0);
        moved.setBytes(ByteArray.from(3));
        assertSame(firstRaw, first.getRawPacket(0));
        assertNotSame(secondRaw, second.getRawPacket(0));
        replacement.setBytes(ByteArray.from(4));
        assertNotSame(firstRaw, first.getRawPacket(0));

        first.setPacket(253, new PacketBytes(ByteArray.from(5)));
        second.setPacket(null);
        second.setPacket(253, new PacketBytes(ByteArray.from(6)));
        firstRaw = first.getRawPacket(0);
        secondRaw = second.getRawPacket(0);
        replacement.setBytes(ByteArray.from(7));
        moved.setBytes(ByteArray.from(8));
        assertSame(firstRaw, first.getRawPacket(0));
        assertSame(secondRaw, second.getRawPacket(0));
    }

    @Test
    public void serializedMssFollowsOptionMutation() {
        Ipv4Packet ip = genIpv4();
        TcpPacket tcp = new TcpPacket();
        ip.setPacket(Consts.IP_PROTOCOL_TCP, tcp);
        var mss = new TcpPacket.TcpOption(tcp);
        mss.setKind(Consts.TCP_OPTION_MSS);
        mss.setData(ByteArray.allocate(2).int16(0, 1460));
        tcp.getOptions().add(mss);
        int off = ip.getHeaderSize();
        var rawBefore = ip.getRawPacket(0);
        assertEquals(1460, rawBefore.uint16(off + 22));
        mss.setData(ByteArray.allocate(2).int16(0, 1200));
        var bytes = ip.getRawPacket(0);
        assertSame(rawBefore, bytes);
        var segment = bytes.sub(off, bytes.length() - off);
        assertEquals(1200, segment.uint16(22));
        assertEquals(0, Utils.calculateChecksum(
            Utils.buildPseudoIPv4Header(ip, Consts.IP_PROTOCOL_TCP, segment.length()), segment));
    }

    @Test
    public void truncatedPacketPaddingPreservesPrefixAndRepeatsPatternAcrossBlocks() {
        byte[] prefix = {1, 2, 3};
        ByteArray padded = PacketDataBuffer.padToLength(ByteArray.from(prefix), 70_000);
        assertEquals(70_000, padded.length());
        assertArrayEquals(prefix, padded.sub(0, prefix.length).toJavaArray());
        byte[] pattern = PacketDataBuffer.TRUNCATED_PAD_SEQ;
        for (int i = prefix.length; i < padded.length(); ++i) {
            assertEquals(pattern[(i - prefix.length) % pattern.length], padded.get(i));
        }

        PacketDataBuffer packet = new PacketDataBuffer(ByteArray.from(prefix));
        packet.setAllowTruncatedPacket(true);
        PacketDataBuffer extended = packet.padTo(11);
        assertTrue(extended.allowTruncatedPacket());
        assertSame(extended.pktBuf, extended.fullbuf);
        assertEquals(11, extended.pktBuf.length());
    }

    MacAddress randomMac() {
        byte[] mac = Utils.allocateByteArrayInitZero(6);
        new Random().nextBytes(mac);
        return new MacAddress(ByteArray.from(mac));
    }

    IPv4 randomIpv4() {
        byte[] b = Utils.allocateByteArrayInitZero(4);
        new Random().nextBytes(b);
        return IP.fromIPv4(b);
    }

    IPv6 randomIpv6() {
        byte[] b = Utils.allocateByteArrayInitZero(16);
        new Random().nextBytes(b);
        return IP.fromIPv6(b);
    }

    PacketBytes randomPacket() {
        int len = new Random().nextInt(10) + 10;
        return randomPacket(len);
    }

    PacketBytes randomPacket(int len) {
        PacketBytes b = new PacketBytes();
        byte[] arr = Utils.allocateByteArray(len);
        new Random().nextBytes(arr);
        b.setBytes(ByteArray.from(arr));
        return b;
    }

    ArpPacket genArp() {
        ArpPacket arp = new ArpPacket();
        arp.setHardwareSize(0xaabb);
        arp.setProtocolType(0xccdd);
        arp.setHardwareSize(6);
        arp.setProtocolSize(4);
        arp.setOpcode(Consts.ARP_PROTOCOL_OPCODE_REQ);
        arp.setSenderMac(randomMac().bytes);
        arp.setSenderIp(randomIpv4().bytes);
        arp.setTargetMac(randomMac().bytes);
        arp.setTargetIp(randomIpv4().bytes);
        return arp;
    }

    Ipv4Packet genIpv4() {
        Ipv4Packet ipv4 = new Ipv4Packet();
        ipv4.setVersion(4);
        ipv4.setIhl(6);
        ipv4.setDscp(33);
        ipv4.setEcn(1);
        ipv4.setTotalLength(4 * 6 + 25);
        ipv4.setIdentification(456);
        ipv4.setFlags(2);
        ipv4.setFragmentOffset(4);
        ipv4.setTtl(9);
        ipv4.setProtocol(0xef);
        // cksm
        ipv4.setSrc(randomIpv4());
        ipv4.setDst(randomIpv4());
        ipv4.setOptions(randomPacket(4).getBytes());
        ipv4.setPacket(randomPacket(25));

        ipv4.setHeaderChecksum(ipv4.calculateChecksum());
        return ipv4;
    }

    Ipv6Packet genIpv6() {
        Ipv6Packet ipv6 = new Ipv6Packet();
        ipv6.setVersion(6);
        ipv6.setTrafficClass(28);
        ipv6.setFlowLabel(0x3abcd);
        ipv6.setPayloadLength(75);
        ipv6.setNextHeader(43);
        ipv6.setHopLimit(123);
        ipv6.setSrc(randomIpv6());
        ipv6.setDst(randomIpv6());
        Ipv6Packet.ExtHeader h = new Ipv6Packet.ExtHeader();
        h.setNextHeader(233);
        h.setOther(randomPacket(14).getBytes());
        ipv6.setExtHeaders(Collections.singletonList(h));
        ipv6.setPacket(randomPacket(75 - 16));
        return ipv6;
    }

    EthernetPacket genEther() {
        EthernetPacket ether = new EthernetPacket();
        ether.setType(Consts.ETHER_TYPE_ARP);
        ether.setDst(randomMac());
        ether.setSrc(randomMac());
        ether.setPacket(genArp());
        return ether;
    }

    <T extends AbstractPacket> void check(T p, Supplier<T> constructor) {
        p.clearAllRawPackets();
        ByteArray bytes = p.getRawPacket(0);
        T p2 = constructor.get();
        String err = p2.from(new PacketDataBuffer(bytes));
        assertNull(err);
        assertEquals(p, p2);
        System.out.println("expect: " + p);
        System.out.println("actual: " + p2);
        p2.clearAllRawPackets();
        ByteArray bytes2 = p2.getRawPacket(0);
        assertEquals(bytes, bytes2);

        assertEquals(p, p.copy());
        assertEquals(bytes, p.copy().getRawPacket(0));
    }

    <T extends AbstractPacket> void checkPartialAndModify(ByteArray bytes,
                                                          Supplier<T> constructor,
                                                          BiFunction<T, PacketDataBuffer, String> initPartial,
                                                          Consumer<T> func) {
        // ensure the original bytes won't be modified
        bytes = bytes.copy();

        T p = constructor.get();
        ByteArray bytesX = bytes.copy();
        String err = initPartial.apply(p, new PacketDataBuffer(bytesX));
        assertNull(err);

        // modify the partially initiated packet
        func.accept(p);
        // retrieve the bytes
        ByteArray modified = p.getRawPacket(0);
        // must be the same array
        assertSame(bytesX, modified);

        {
            T px = constructor.get();
            px.from(new PacketDataBuffer(bytesX));
            System.out.println("partial: " + px);
        }

        T p2 = constructor.get();
        err = p2.from(new PacketDataBuffer(bytes.copy()));
        assertNull(err);

        // clear raw packet to ensure a full re-gen
        p2.clearAllRawPackets();
        // modify packet field
        func.accept(p2);
        // generate the packet
        ByteArray gen = p2.getRawPacket(0);

        {
            T px = constructor.get();
            px.from(new PacketDataBuffer(gen));
            System.out.println("full   : " + px);
        }

        // the bytes should be the same
        assertEquals(gen, modified);
    }

    @Test
    public void arp() {
        ArpPacket arp = genArp();
        check(arp, ArpPacket::new);
    }

    @Test
    public void ipv4ByIcmpExample() {
        ByteArray bytes = ByteArray.from(
            0x45, 0x00, 0x00, 0x3c, 0x7c, 0x57, 0x00, 0x00,
            0x40, 0x01, 0x76, 0xb8, 0xc0, 0xa8, 0x03, 0x60,
            0xc0, 0xa8, 0x03, 0x01,
            0x08, 0x00, 0x4d, 0x5a, 0x00, 0x01, 0x00, 0x01,
            0x61, 0x62, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68,
            0x69, 0x6a, 0x6b, 0x6c, 0x6d, 0x6e, 0x6f, 0x70,
            0x71, 0x72, 0x73, 0x74, 0x75, 0x76, 0x77, 0x61,
            0x62, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69
        );
        Ipv4Packet ipv4 = new Ipv4Packet();
        String err = ipv4.initPartial(new PacketDataBuffer(bytes));
        assertNull(err);
        assertTrue(ipv4.getPacket() instanceof IcmpPacket);
        assertEquals(IP.from("192.168.3.96"), ipv4.getSrc());
        assertEquals(IP.from("192.168.3.1"), ipv4.getDst());

        ipv4 = new Ipv4Packet();
        err = ipv4.from(new PacketDataBuffer(bytes));
        assertNull(err);
        assertTrue(ipv4.getPacket() instanceof IcmpPacket);

        ipv4.clearAllRawPackets();
        ByteArray gen = ipv4.getRawPacket(0);
        assertEquals(bytes, gen);

        check(ipv4, Ipv4Packet::new);

        checkPartialAndModify(bytes, Ipv4Packet::new, Ipv4Packet::initPartial, p -> p.setSrc((IPv4) IP.from("1.2.3.4")));
        checkPartialAndModify(bytes, Ipv4Packet::new, Ipv4Packet::initPartial, p -> p.setDst((IPv4) IP.from("1.2.3.4")));
        checkPartialAndModify(bytes, Ipv4Packet::new, Ipv4Packet::initPartial, p -> p.setTtl(5));
    }

    @Test
    public void ipv4() {
        Ipv4Packet ipv4 = genIpv4();

        check(ipv4, Ipv4Packet::new);
    }

    @Test
    public void ipv6ByIcmpExample() {
        ByteArray bytes = ByteArray.from(
            0x60, 0x00, 0x00, 0x00, 0x00, 0x28, 0x3a, 0x40,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x01,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x01,

            0x80, 0x00, 0xd4, 0xec, 0x00, 0x01, 0x00, 0x0a,
            0x61, 0x62, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68,
            0x69, 0x6a, 0x6b, 0x6c, 0x6d, 0x6e, 0x6f, 0x70,
            0x71, 0x72, 0x73, 0x74, 0x75, 0x76, 0x77, 0x61,
            0x62, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69
        );
        Ipv6Packet ipv6 = new Ipv6Packet();
        String err = ipv6.initPartial(new PacketDataBuffer(bytes));
        assertNull(err);
        assertEquals(IP.from("::1"), ipv6.getSrc());
        assertEquals(IP.from("::1"), ipv6.getDst());

        ipv6 = new Ipv6Packet();
        err = ipv6.from(new PacketDataBuffer(bytes));
        assertNull(err);
        assertTrue(ipv6.getPacket() instanceof IcmpPacket);

        ipv6.clearAllRawPackets();
        ByteArray gen = ipv6.getRawPacket(0);
        assertEquals(bytes, gen);

        check(ipv6, Ipv6Packet::new);

        checkPartialAndModify(bytes, Ipv6Packet::new, Ipv6Packet::initPartial, p -> p.setSrc((IPv6) IP.from("::2")));
        checkPartialAndModify(bytes, Ipv6Packet::new, Ipv6Packet::initPartial, p -> p.setDst((IPv6) IP.from("::2")));
        checkPartialAndModify(bytes, Ipv6Packet::new, Ipv6Packet::initPartial, p -> p.setHopLimit(5));
    }

    @Test
    public void ipv6() {
        Ipv6Packet ipv6 = genIpv6();

        check(ipv6, Ipv6Packet::new);
    }

    @Test
    public void ethernet() {
        EthernetPacket ether = new EthernetPacket();
        ether.setType(0x1234);
        ether.setDst(randomMac());
        ether.setSrc(randomMac());
        ether.setPacket(randomPacket());

        check(ether, EthernetPacket::new);

        checkPartialAndModify(ether.getRawPacket(0), EthernetPacket::new, (p, b) -> p.from(b, true), p -> p.setSrc(new MacAddress("ab:cd:ef:01:23:45")));
        checkPartialAndModify(ether.getRawPacket(0), EthernetPacket::new, (p, b) -> p.from(b, true), p -> p.setDst(new MacAddress("ab:cd:ef:01:23:45")));
    }

    @Test
    public void ethernetArp() {
        EthernetPacket ether = genEther();

        check(ether, EthernetPacket::new);
    }

    @Test
    public void ethernetIpv4() {
        EthernetPacket ether = new EthernetPacket();
        ether.setType(Consts.ETHER_TYPE_IPv4);
        ether.setDst(randomMac());
        ether.setSrc(randomMac());
        ether.setPacket(genIpv4());

        check(ether, EthernetPacket::new);
    }

    @Test
    public void ethernetIpv6() {
        EthernetPacket ether = new EthernetPacket();
        ether.setType(Consts.ETHER_TYPE_IPv6);
        ether.setDst(randomMac());
        ether.setSrc(randomMac());
        ether.setPacket(genIpv6());

        check(ether, EthernetPacket::new);
    }

    @Test
    public void linuxCookedV2() {
        var sll2 = new LinuxCookedV2Packet();
        sll2.setProto(Consts.ETHER_TYPE_IPv4);
        sll2.setReserved(0);
        sll2.setIfIndex(0xfedcba98L);
        sll2.setAddrType(1);
        sll2.setType(LinuxCookedV2Packet.TYPE_SND);
        sll2.setAddr(ByteArray.fromHexString("001122334455"));
        sll2.setPayload(genIpv4());

        var bytes = sll2.getRawPacket(0);
        assertEquals(ByteArray.fromHexString("08000000fedcba98000104060011223344550000"), bytes.sub(0, 20));
        var parsed = new LinuxCookedV2Packet();
        assertNull(parsed.from(new PacketDataBuffer(bytes)));
        assertEquals(Consts.ETHER_TYPE_IPv4, parsed.getProto());
        assertEquals(0, parsed.getReserved());
        assertEquals(0xfedcba98L, parsed.getIfIndex());
        assertEquals(1, parsed.getAddrType());
        assertEquals(LinuxCookedV2Packet.TYPE_SND, parsed.getType());
        assertEquals(6, parsed.getAddrLen());
        assertEquals(ByteArray.fromHexString("0011223344550000"), parsed.getAddr());
        assertTrue(parsed.getPayload() instanceof Ipv4Packet);

        parsed.clearAllRawPackets();
        assertEquals(bytes, parsed.getRawPacket(0));
        assertEquals(bytes, parsed.copy().getRawPacket(0));

        var pcap = new PcapGlobalHeader(65_536, PcapGlobalHeader.LINKTYPE_LINUX_SLL2)
            .build().concat(new PcapPacket(1234L, sll2).build());
        var parser = new PcapParser(new ByteArrayInputStream(pcap.toJavaArray()));
        assertEquals(PcapGlobalHeader.LINKTYPE_LINUX_SLL2, parser.getGlobalHeader().dataLinkType);
        assertTrue(parser.next().getPacket() instanceof LinuxCookedV2Packet);
        assertNull(parser.next());
    }

    @Test
    public void vxlan() {
        VXLanPacket vxlan = new VXLanPacket();
        vxlan.setFlags(0b01000000);
        vxlan.setVni(1314);
        vxlan.setPacket(genEther());

        check(vxlan, VXLanPacket::new);
    }

    @Test
    public void tcpIpv4SynExample() {
        ByteArray bytes = ByteArray.from(
            0xcc, 0x70, 0xed, 0xc4, 0xe4, 0xf9, 0xf8, 0xff, 0xc2, 0x07, 0x89, 0x6e, 0x08, 0x00, 0x45, 0x00,
            0x00, 0x40, 0x00, 0x00, 0x40, 0x00, 0x40, 0x06, 0x87, 0xe4, 0x0a, 0xf2, 0xc2, 0x70, 0xb4, 0x65,
            0x31, 0x0c, 0xf5, 0x68, 0x01, 0xbb, 0xea, 0xc8, 0xfc, 0xf5, 0x00, 0x00, 0x00, 0x00, 0xb0, 0x02,
            0xff, 0xff, 0xf3, 0xff, 0x00, 0x00, 0x02, 0x04, 0x05, 0xb4, 0x01, 0x03, 0x03, 0x06, 0x01, 0x01,
            0x08, 0x0a, 0x16, 0xac, 0x9a, 0x99, 0x00, 0x00, 0x00, 0x00, 0x04, 0x02, 0x00, 0x00
        );

        EthernetPacket ether = new EthernetPacket();
        String err = ether.from(new PacketDataBuffer(bytes), true);
        assertNull(err);
        Ipv4Packet ipv4 = (Ipv4Packet) ether.getPacket();
        TcpPacket tcp = (TcpPacket) ipv4.getPacket();
        assertEquals(new MacAddress("cc:70:ed:c4:e4:f9"), ether.getDst());
        assertEquals(new MacAddress("f8:ff:c2:07:89:6e"), ether.getSrc());
        assertEquals(IP.from("10.242.194.112"), ipv4.getSrc());
        assertEquals(IP.from("180.101.49.12"), ipv4.getDst());
        assertEquals(62824, tcp.getSrcPort());
        assertEquals(443, tcp.getDstPort());

        ether = new EthernetPacket();
        err = ether.from(new PacketDataBuffer(bytes));
        assertNull(err);

        check(ether, EthernetPacket::new);

        tcp = (TcpPacket) ((Ipv4Packet) ether.getPacket()).getPacket();

        assertEquals(62824, tcp.getSrcPort());
        assertEquals(443, tcp.getDstPort());
        assertEquals(3939040501L, tcp.getSeqNum());
        assertEquals(0, tcp.getAckNum());
        assertEquals(44, tcp.getDataOffset());
        assertEquals(2, tcp.getFlags());
        assertTrue(tcp.isSyn());
        assertEquals(65535, tcp.getWindow());
        assertEquals(0xf3ff, tcp.getChecksum());
        assertEquals(8, tcp.getOptions().size());
        assertEquals(0, tcp.getData().length());

        checkPartialAndModify(bytes, EthernetPacket::new, (p, b) -> p.from(b, true),
            p -> ((Ipv4Packet) p.getPacket()).setSrc((IPv4) IP.from("1.2.3.4")));
        checkPartialAndModify(bytes, EthernetPacket::new, (p, b) -> p.from(b, true),
            p -> ((Ipv4Packet) p.getPacket()).setDst((IPv4) IP.from("1.2.3.4")));
        checkPartialAndModify(bytes, EthernetPacket::new, (p, b) -> p.from(b, true),
            p -> ((TcpPacket) ((Ipv4Packet) p.getPacket()).getPacket()).setSrcPort(121));
        checkPartialAndModify(bytes, EthernetPacket::new, (p, b) -> p.from(b, true),
            p -> ((TcpPacket) ((Ipv4Packet) p.getPacket()).getPacket()).setDstPort(121));
    }

    @Test
    public void tcpIpv4PshExample() {
        ByteArray header = ByteArray.from(
            0xcc, 0x70, 0xed, 0xc4, 0xe4, 0xf9, 0xf8, 0xff, 0xc2, 0x07, 0x89, 0x6e, 0x08, 0x00, 0x45, 0x00,
            0x02, 0x2d, 0x00, 0x00, 0x40, 0x00, 0x40, 0x06, 0x85, 0xf7, 0x0a, 0xf2, 0xc2, 0x70, 0xb4, 0x65,
            0x31, 0x0c, 0xf5, 0x68, 0x01, 0xbb, 0xea, 0xc8, 0xfc, 0xf6, 0x24, 0x77, 0x5b, 0x28, 0x50, 0x18,
            0x10, 0x00, 0x0a, 0xa9, 0x00, 0x00
        );
        ByteArray dataPart = ByteArray.from(
            0x16, 0x03, 0x01, 0x02, 0x00, 0x01, 0x00, 0x01, 0xfc, 0x03, 0x03, 0xb7, 0xc2, 0x9f, 0x2e, 0xda,
            0xed, 0x0a, 0xf4, 0x4d, 0x94, 0xdd, 0xdd, 0x32, 0xdb, 0x24, 0x73, 0x0e, 0xd8, 0xae, 0x6e, 0xd4,
            0x17, 0x0a, 0x64, 0x2d, 0x1e, 0xa9, 0xcd, 0x78, 0xa6, 0x03, 0x0f, 0x20, 0xf6, 0x7c, 0xb2, 0x99,
            0xc8, 0xfc, 0x3a, 0x70, 0xbd, 0xbb, 0x40, 0xa4, 0xcb, 0x69, 0xfb, 0x3a, 0xe1, 0xdb, 0xca, 0x58,
            0xe6, 0xe9, 0x67, 0xd4, 0x34, 0xd3, 0x8d, 0xb2, 0x0a, 0xba, 0xcc, 0x44, 0x00, 0x34, 0x13, 0x01,
            0x13, 0x02, 0x13, 0x03, 0xc0, 0x2c, 0xc0, 0x2b, 0xc0, 0x24, 0xc0, 0x23, 0xc0, 0x0a, 0xc0, 0x09,
            0xcc, 0xa9, 0xc0, 0x30, 0xc0, 0x2f, 0xc0, 0x28, 0xc0, 0x27, 0xc0, 0x14, 0xc0, 0x13, 0xcc, 0xa8,
            0x00, 0x9d, 0x00, 0x9c, 0x00, 0x3d, 0x00, 0x3c, 0x00, 0x35, 0x00, 0x2f, 0xc0, 0x08, 0xc0, 0x12,
            0x00, 0x0a, 0x01, 0x00, 0x01, 0x7f, 0xff, 0x01, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x12, 0x00,
            0x10, 0x00, 0x00, 0x0d, 0x77, 0x77, 0x77, 0x2e, 0x62, 0x61, 0x69, 0x64, 0x75, 0x2e, 0x63, 0x6f,
            0x6d, 0x00, 0x17, 0x00, 0x00, 0x00, 0x0d, 0x00, 0x18, 0x00, 0x16, 0x04, 0x03, 0x08, 0x04, 0x04,
            0x01, 0x05, 0x03, 0x02, 0x03, 0x08, 0x05, 0x08, 0x05, 0x05, 0x01, 0x08, 0x06, 0x06, 0x01, 0x02,
            0x01, 0x00, 0x05, 0x00, 0x05, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x12, 0x00, 0x00, 0x00, 0x10,
            0x00, 0x0e, 0x00, 0x0c, 0x02, 0x68, 0x32, 0x08, 0x68, 0x74, 0x74, 0x70, 0x2f, 0x31, 0x2e, 0x31,
            0x00, 0x0b, 0x00, 0x02, 0x01, 0x00, 0x00, 0x33, 0x00, 0x26, 0x00, 0x24, 0x00, 0x1d, 0x00, 0x20,
            0x30, 0x69, 0xad, 0xde, 0x96, 0x97, 0xa7, 0x85, 0x78, 0x69, 0x3c, 0x3c, 0xfb, 0x03, 0xbc, 0x87,
            0x17, 0x74, 0xaa, 0x7e, 0x91, 0x78, 0xca, 0xec, 0x23, 0x3a, 0x17, 0x30, 0x83, 0x34, 0x28, 0x07,
            0x00, 0x2d, 0x00, 0x02, 0x01, 0x01, 0x00, 0x2b, 0x00, 0x09, 0x08, 0x03, 0x04, 0x03, 0x03, 0x03,
            0x02, 0x03, 0x01, 0x00, 0x0a, 0x00, 0x0a, 0x00, 0x08, 0x00, 0x1d, 0x00, 0x17, 0x00, 0x18, 0x00,
            0x19, 0x00, 0x15, 0x00, 0xd0, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00
        );
        ByteArray bytes = header.concat(dataPart);

        EthernetPacket ether = new EthernetPacket();
        String err = ether.from(new PacketDataBuffer(bytes));
        assertNull(err);

        check(ether, EthernetPacket::new);

        TcpPacket tcp = (TcpPacket) ((Ipv4Packet) ether.getPacket()).getPacket();

        assertEquals(62824, tcp.getSrcPort());
        assertEquals(443, tcp.getDstPort());
        assertEquals(3939040502L, tcp.getSeqNum());
        assertEquals(611801896L, tcp.getAckNum());
        assertEquals(20, tcp.getDataOffset());
        assertEquals(0x018, tcp.getFlags());
        assertTrue(tcp.isPsh());
        assertTrue(tcp.isAck());
        assertEquals(4096, tcp.getWindow());
        assertEquals(0x0aa9, tcp.getChecksum());
        assertEquals(0, tcp.getOptions().size());
        assertEquals(517, tcp.getData().length());

        assertEquals(dataPart, tcp.getData());

        checkPartialAndModify(bytes, EthernetPacket::new, (p, b) -> p.from(b, true),
            p -> ((Ipv4Packet) p.getPacket()).setSrc((IPv4) IP.from("1.2.3.4")));
        checkPartialAndModify(bytes, EthernetPacket::new, (p, b) -> p.from(b, true),
            p -> ((Ipv4Packet) p.getPacket()).setDst((IPv4) IP.from("1.2.3.4")));
        checkPartialAndModify(bytes, EthernetPacket::new, (p, b) -> p.from(b, true),
            p -> ((TcpPacket) ((Ipv4Packet) p.getPacket()).getPacket()).setSrcPort(121));
        checkPartialAndModify(bytes, EthernetPacket::new, (p, b) -> p.from(b, true),
            p -> ((TcpPacket) ((Ipv4Packet) p.getPacket()).getPacket()).setDstPort(121));
    }

    @Test
    public void udpIpv4Example() {
        ByteArray header = ByteArray.fromHexString("" +
            "f8ffc207896ed66292eecebf08004500" +
            "005937bd400040117f41c0a80101c0a8" +
            "01440035c9140045df0d");
        ByteArray data = ByteArray.fromHexString("" +
            "15bb8000000100010000000003313237" +
            "013001300131077370656369616c0676" +
            "70726f78790263630000010001c00c00" +
            "01000100000bef00047f000001");
        ByteArray bytes = header.concat(data);

        EthernetPacket ether = new EthernetPacket();
        String err = ether.from(new PacketDataBuffer(bytes));
        assertNull(err);

        check(ether, EthernetPacket::new);

        UdpPacket udp = (UdpPacket) ((Ipv4Packet) ether.getPacket()).getPacket();

        assertEquals(53, udp.getSrcPort());
        assertEquals(51476, udp.getDstPort());
        assertEquals(69, udp.getLength());
        assertEquals(0xdf0d, udp.getChecksum());

        assertEquals(data, udp.getData().getRawPacket(0));

        checkPartialAndModify(bytes, EthernetPacket::new, (p, b) -> p.from(b, true),
            p -> ((Ipv4Packet) p.getPacket()).setSrc((IPv4) IP.from("1.2.3.4")));
        checkPartialAndModify(bytes, EthernetPacket::new, (p, b) -> p.from(b, true),
            p -> ((Ipv4Packet) p.getPacket()).setDst((IPv4) IP.from("1.2.3.4")));
        checkPartialAndModify(bytes, EthernetPacket::new, (p, b) -> p.from(b, true),
            p -> ((UdpPacket) ((Ipv4Packet) p.getPacket()).getPacket()).setSrcPort(121));
        checkPartialAndModify(bytes, EthernetPacket::new, (p, b) -> p.from(b, true),
            p -> ((UdpPacket) ((Ipv4Packet) p.getPacket()).getPacket()).setDstPort(121));
    }

    @Test
    public void cookedAddressLengthDistinguishesAddressesFromCaptureSlots() {
        var sll = new LinuxCookedPacket();
        sll.setPayload(new PacketBytes(ByteArray.allocate(0)));
        sll.setAddr(ByteArray.allocate(6));
        assertEquals(6, sll.getRawPacket(0).uint16(4));
        sll.setAddr(ByteArray.allocate(8));
        assertEquals(8, sll.getRawPacket(0).uint16(4));

        var sll2 = new LinuxCookedV2Packet();
        sll2.setPayload(new PacketBytes(ByteArray.allocate(0)));
        sll2.setAddrLen(20);
        sll2.setAddr(ByteArray.allocate(8));
        assertEquals(20, sll2.copy().getRawPacket(0).uint8(11));
    }

    @Test
    public void pcapLengthsFollowPacketEditsAndPreserveTruncation() {
        var payload = new PacketBytes(ByteArray.allocate(6));
        var complete = new PcapPacket(0, 0, 9, 9);
        complete.setPacket(payload);
        var saved = complete.build();
        assertEquals(6, saved.int32ReverseNetworkByteOrder(8));
        assertEquals(6, saved.int32ReverseNetworkByteOrder(12));
        var truncated = new PcapPacket(0, 0, 6, 12);
        truncated.setPacket(payload);
        assertEquals(12, truncated.build().int32ReverseNetworkByteOrder(12));
        payload.setBytes(ByteArray.allocate(15));
        saved = truncated.build();
        assertEquals(15, saved.int32ReverseNetworkByteOrder(8));
        assertEquals(15, saved.int32ReverseNetworkByteOrder(12));
    }

    @Test
    public void pcapBuild() {
        var packets = new ArrayList<AbstractPacket>();
        for (int i = 0; i < 100; ++i) {
            var rand = ThreadLocalRandom.current().nextInt(3);
            var ether = new EthernetPacket();
            if (rand == 0) {
                ether.setType(Consts.ETHER_TYPE_ARP);
                ether.setPacket(genArp());
            } else if (rand == 1) {
                ether.setType(Consts.ETHER_TYPE_IPv4);
                ether.setPacket(genIpv4());
            } else {
                ether.setType(Consts.ETHER_TYPE_IPv6);
                ether.setPacket(genIpv6());
            }
            ether.setSrc(randomMac());
            ether.setDst(randomMac());
            packets.add(ether);
        }

        var header = new PcapGlobalHeader();
        var result = header.build();
        for (var p : packets) {
            var pcapPkt = new PcapPacket(p);
            result = result.concat(pcapPkt.build());
        }

        var parser = new PcapParser(new ByteArrayInputStream(result.toJavaArray()));
        var all = parser.parseAll();
        assertEquals(packets.size(), all.size());
        for (int i = 0; i < packets.size(); ++i) {
            var expected = packets.get(i);
            var parsed = all.get(i);

            assertEquals("mismatch " + i + " expected=" + expected.description() + " actual=" + parsed,
                expected.getRawPacket(0),
                parsed.getPacket().getRawPacket(0));
        }
    }

    @Test
    public void etherip() {
        var hex = "2c27d714f107b499baba7e4408004503" +
                  "0078909c00001761fc820a0101010a01" +
                  "01013000525400025402000e0c4cf4c4" +
                  "0800450000540000400040012c7aac11" +
                  "db05ac11db060800ee4355aa412aa10f" +
                  "ef50f683010008090a0b0c0d0e0f1011" +
                  "12131415161718191a1b1c1d1e1f2021" +
                  "22232425262728292a2b2c2d2e2f3031" +
                  "323334353637";
        var bytes = ByteArray.fromHexString(hex);
        var ether = new EthernetPacket();
        var err = ether.from(new PacketDataBuffer(bytes));
        assertNull(err);

        assertTrue(ether.getPacket() instanceof Ipv4Packet);
        assertTrue(((Ipv4Packet) ether.getPacket()).getPacket() instanceof EtherIPPacket);
        var etherip = (EtherIPPacket) ((Ipv4Packet) ether.getPacket()).getPacket();
        assertEquals(3, etherip.getVersion());
        assertTrue(etherip.getPacket().getPacket() instanceof Ipv4Packet);
        assertTrue(((Ipv4Packet) etherip.getPacket().getPacket()).getPacket() instanceof IcmpPacket);
        var icmp = (IcmpPacket) ((Ipv4Packet) etherip.getPacket().getPacket()).getPacket();
        assertEquals(Consts.ICMP_PROTOCOL_TYPE_ECHO_REQ, icmp.getType());

        // build packet
        ether.clearAllRawPackets();
        var bytesGenerated = ether.getRawPacket(0);
        assertEquals(bytes, bytesGenerated);

        // test description
        assertEquals(
            "ether,dl_dst=2c:27:d7:14:f1:07,dl_src=b4:99:ba:ba:7e:44," +
            "ip,nw_src=10.1.1.1,nw_dst=10.1.1.1," +
            "etherip," +
            "ether,dl_dst=52:54:00:02:54:02,dl_src=00:0e:0c:4c:f4:c4," +
            "ip,nw_src=172.17.219.5,nw_dst=172.17.219.6,icmp",
            ether.description());
    }

    @Test
    public void ipv6MssReplacementAndPayloadGrowth() {
        var original = ByteArray.allocateInitZero(64)
            .set(0, (byte) 0x60).int16(4, 24).set(6, (byte) Consts.IP_PROTOCOL_TCP)
            .int16(52, 0x6002).int32(60, 0x020405b4);
        var ip = new Ipv6Packet();
        assertNull(ip.from(new PacketDataBuffer(original)));
        var tcp = (TcpPacket) ip.getPacket();
        tcp.getOptions().getFirst().setData(ByteArray.allocate(2).int16(0, 1200));
        var modified = ip.getRawPacket(0);
        assertEquals(1200, modified.uint16(62));
        assertEquals(24, modified.uint16(4));
        assertEquals(64, modified.length());

        tcp.setData(ByteArray.from(1, 2, 3));
        var withData = ip.getRawPacket(0);
        assertEquals(27, ip.getPayloadLength());
        assertEquals(withData.length() - 40, withData.uint16(4));
        assertNull(new Ipv6Packet().from(new PacketDataBuffer(withData)));
    }

    @Test
    public void extensionAndUdpLengthsFollowChildEdits() {
        var ip = genIpv6();
        var udp = new UdpPacket();
        var data = new PacketBytes(ByteArray.from(1, 2, 3));
        udp.setData(data);
        udp.setLength(99);
        ip.setPacket(Consts.IP_PROTOCOL_UDP, udp);
        var raw = ip.getRawPacket(0);
        assertEquals(27, raw.uint16(4)); // 16 extension + 8 UDP + 3 data
        assertEquals(1, raw.uint8(41));
        assertEquals(11, raw.uint16(60));

        var parsed = new Ipv6Packet();
        assertNull(parsed.from(new PacketDataBuffer(raw)));
        var parsedUdp = (UdpPacket) parsed.getPacket();
        ((PacketBytes) parsedUdp.getData()).setBytes(ByteArray.allocate(12));
        parsed.getExtHeaders().getFirst().setOther(ByteArray.allocate(22));
        var resized = parsed.getRawPacket(0);
        assertEquals(64, parsed.getHeaderSize());
        assertEquals(2, resized.uint8(41));
        assertEquals(20, resized.uint16(68));
        assertEquals(44, resized.uint16(4));
        assertEquals(resized.length() - 40, parsed.getPayloadLength());
        assertNull(new Ipv6Packet().from(new PacketDataBuffer(resized)));
    }

    @Test
    public void fragmentAndAuthenticationHeaderLengths() {
        var raw = ByteArray.allocateInitZero(40).set(0, (byte) 0x60).int16(4, 28).set(6, (byte) 44)
            .concat(ByteArray.allocateInitZero(8).set(0, (byte) 51))
            .concat(ByteArray.allocateInitZero(16).set(0, (byte) 50).set(1, (byte) 2))
            .concat(ByteArray.from(10, 11, 12, 13));
        var ip = new Ipv6Packet();
        assertNull(ip.from(new PacketDataBuffer(raw)));
        assertEquals(2, ip.getExtHeaders().size());
        assertEquals(64, ip.getHeaderSize());
        assertEquals(50, ip.getProtocol());
        ip.getExtHeaders().getLast().setOther(ByteArray.allocateInitZero(22));
        var rebuilt = ip.copy().getRawPacket(0);
        assertEquals(0, rebuilt.uint8(41)); // Fragment reserved byte
        assertEquals(4, rebuilt.uint8(49)); // 24 bytes / 4 - 2
        assertEquals(36, rebuilt.uint16(4));
    }

    @Test
    public void optionAndResourceLengthsFollowSerializedData() throws Exception {
        var option = new DHCPOption();
        option.deserialize(ByteArray.from(42, 3, 1, 2, 3));
        option.len = 1;
        assertEquals(ByteArray.from(42, 3, 1, 2, 3), option.serialize());

        var record = new DNSResource();
        record.name = "";
        record.type = DNSType.A;
        record.clazz = DNSClass.IN;
        record.rdataBytes = ByteArray.from(192, 0, 2, 1);
        var bytes = Formatter.formatResource(record);
        assertEquals(4, bytes.uint16(9));
        assertEquals(15, bytes.length());
    }

    @Test
    public void ipv6ChainedExtHeaders() {
        // 40B ipv6 header + 8B hop-by-hop + 8B routing + 8B icmpv6 = 64B
        byte[] src = IP.from("fe80::1").getAddress();
        byte[] dst = IP.from("fe80::2").getAddress();
        ByteArray pkt = ByteArray.allocate(0)
            .concat(ByteArray.allocate(8)
                .set(0, (byte) 0x60).set(1, (byte) 0).int16(2, (byte) 0) // version/traffic/flow
                .int16(4, 24) // payloadLength = 8+8+8
                .set(6, (byte) 0 /*HopByHop*/).set(7, (byte) 64 /*hop*/))
            .concat(ByteArray.from(src))
            .concat(ByteArray.from(dst))
            // hop-by-hop: next=Routing(43), len=0, 6 bytes padding
            .concat(ByteArray.allocate(8).set(0, (byte) 43).set(1, (byte) 0))
            // routing: next=ICMPv6(58), len=0, 6 bytes padding
            .concat(ByteArray.allocate(8).set(0, (byte) 58).set(1, (byte) 0))
            // icmpv6 echo request
            .concat(ByteArray.allocate(8).set(0, (byte) 128).set(1, (byte) 0));

        var p = new Ipv6Packet();
        var err = p.from(new PacketDataBuffer(pkt));
        assertNull(err);
        assertEquals(2, p.getExtHeaders().size());
        assertTrue(p.getPacket() instanceof IcmpPacket);
        assertEquals(128, ((IcmpPacket) p.getPacket()).getType());
    }

    @Test
    public void ndpNeighborDiscoverySerialization() {
        IPv6 target = (IPv6) IP.from("fd00::99:55");
        MacAddress mac = new MacAddress("00:00:00:00:03:04");
        String want = String.valueOf(target); // /[fd00::99:55]

        // neighbor solicitation: reserved(4) + target(16) + SLLA option(8) = 28 bytes (RFC 4861 4.3)
        var ns = new NeighborSolicitationPacket();
        ns.setTargetAddress(target);
        ns.getOptions().add(new NdpOption(Consts.ICMPv6_OPTION_TYPE_Source_Link_Layer_Address, mac.bytes));
        ByteArray nsBytes = ns.toByteArray();
        assertEquals(28, nsBytes.length());
        var ns2 = new NeighborSolicitationPacket();
        assertNull(ns2.from(nsBytes));
        assertEquals(want, String.valueOf(ns2.getTargetAddress()));
        assertEquals(mac, ns2.getSourceLinkLayerAddress());

        // neighbor advertisement: flags(4) + target(16) + TLLA option(8) = 28 bytes (RFC 4861 4.4)
        var na = new NeighborAdvertisementPacket();
        na.setSolicited(true);
        na.setOverride(true);
        na.setTargetAddress(target);
        na.getOptions().add(new NdpOption(Consts.ICMPv6_OPTION_TYPE_Target_Link_Layer_Address, mac.bytes));
        ByteArray naBytes = na.toByteArray();
        assertEquals(28, naBytes.length());
        var na2 = new NeighborAdvertisementPacket();
        assertNull(na2.from(naBytes));
        assertEquals(want, String.valueOf(na2.getTargetAddress()));
        assertTrue(na2.isSolicited());
        assertTrue(na2.isOverride());
        assertFalse(na2.isRouter());
        assertEquals(mac, na2.getTargetLinkLayerAddress());

        // toByteArray must produce exactly the RFC 4861 wire layout, and that layout must parse back
        // (regression: toByteArray used to prepend 4 extra reserved bytes, shifting the target
        // address by 4 and breaking v6 neighbor learning)
        ByteArray wire = ByteArray.allocate(4).set(0, (byte) 0x60) // solicited | override
            .concat(ByteArray.from(target.getAddress()))
            .concat(ByteArray.allocate(2).set(0, (byte) 2).set(1, (byte) 1).concat(mac.bytes));
        assertEquals(wire, naBytes);
        var na3 = new NeighborAdvertisementPacket();
        assertNull(na3.from(wire));
        assertEquals(want, String.valueOf(na3.getTargetAddress()));
    }

    private void assertWritable(ByteArray raw) {
        byte[] content = raw.toJavaArray();
        raw.byteBufferGet(ByteBuffer.wrap(content), 0, content.length);
        assertArrayEquals(content, raw.toJavaArray());
    }

    @Test
    public void builtArpRawIsWritable() {
        // genArp/genEther fill address fields with MacAddress/IP.bytes, which are unmodifiable;
        // building the raw packet must not keep references to them
        assertWritable(genArp().getRawPacket(0));
        assertWritable(genEther().getRawPacket(0));
    }

    @Test
    public void builtNdpRawIsWritable() {
        var na = new NeighborAdvertisementPacket();
        na.setSolicited(true);
        na.setTargetAddress((IPv6) IP.from("fd00::99:55"));
        MacAddress mac = new MacAddress("00:00:00:00:03:04");
        na.getOptions().add(new NdpOption(Consts.ICMPv6_OPTION_TYPE_Target_Link_Layer_Address, mac.bytes));
        assertWritable(na.toByteArray());
    }

    @Test
    public void serializedDhcpIsWritable() {
        DHCPPacket pkt = new DHCPPacket();
        pkt.op = 1;
        pkt.chaddr = new MacAddress("aa:bb:cc:dd:ee:ff");
        pkt.options.add(new EndOption());
        assertWritable(pkt.serialize());
    }

    @Test
    public void builtIpRawIsWritable() {
        assertWritable(genIpv4().getRawPacket(0));
        assertWritable(genIpv6().getRawPacket(0));
    }

    @Test
    public void tcpMssInPlaceRawAccessAndUpdate() {
        // Build an Ethernet -> IPv4 -> TCP SYN with [NOP, NOP, MSS=1460, SACK_PERM]
        var tcp0 = new TcpPacket();
        tcp0.setSrcPort(12345);
        tcp0.setDstPort(443);
        tcp0.setSeqNum(100);
        tcp0.setFlags(Consts.TCP_FLAGS_SYN);
        tcp0.setWindow(65535);
        var nop1 = new TcpPacket.TcpOption(tcp0);
        nop1.setKind(Consts.TCP_OPTION_NOP);
        var nop2 = new TcpPacket.TcpOption(tcp0);
        nop2.setKind(Consts.TCP_OPTION_NOP);
        var mssOpt = new TcpPacket.TcpOption(tcp0);
        mssOpt.setKind(Consts.TCP_OPTION_MSS);
        mssOpt.setData(ByteArray.allocate(2).int16(0, 1460));
        var sack = new TcpPacket.TcpOption(tcp0);
        sack.setKind((byte) 4); // SACK permitted
        sack.setData(ByteArray.allocate(0));
        tcp0.setOptions(List.of(nop1, nop2, mssOpt, sack));

        // 1. Before serialization (raw == null): operates on options list
        assertTrue(tcp0.hasMssOption());
        assertEquals(1460, tcp0.getMssOption());
        assertTrue(tcp0.setMssOption(1400));
        assertEquals(1400, tcp0.getMssOption());

        var ip4 = new Ipv4Packet();
        ip4.setVersion(4);
        ip4.setIhl(5);
        ip4.setTtl(64);
        ip4.setProtocol(Consts.IP_PROTOCOL_TCP);
        ip4.setSrc((IPv4) IP.from("10.0.0.1"));
        ip4.setDst((IPv4) IP.from("10.0.0.2"));
        ip4.setOptions(ByteArray.allocate(0));
        ip4.setPacket(tcp0);
        var ether0 = new EthernetPacket();
        ether0.setDst(new MacAddress("02:00:00:00:00:02"));
        ether0.setSrc(new MacAddress("02:00:00:00:00:01"));
        ether0.setType(Consts.ETHER_TYPE_IPv4);
        ether0.setPacket(ip4);
        byte[] wireBytes = ether0.getRawPacket(0).toNewJavaArray();

        // 2. Partial-parsed wire packet: setMss mutates raw bytes in-place without clearing raw
        var partialEther = new EthernetPacket();
        assertNull(partialEther.from(new PacketDataBuffer(ByteArray.from(wireBytes.clone())), true));
        var beforeRaw = partialEther.getRawPacket(AbstractPacket.FLAG_CHECKSUM_UNNECESSARY);
        var partialIp = (Ipv4Packet) partialEther.getPacket();
        var partialTcp = (TcpPacket) partialIp.getPacket();
        int origTcpCsum = beforeRaw.uint16(14 + 20 + 16);

        assertTrue(partialTcp.hasMssOption());
        assertEquals(1400, partialTcp.getMssOption());
        assertTrue(partialTcp.setMssOption(1080));
        assertEquals(1080, partialTcp.getMssOption());
        assertTrue(partialTcp.isRequireUpdatingChecksum());
        assertFalse(partialIp.isRequireUpdatingChecksum());

        // Same underlying ByteArray instance (no clearRawPacket / rebuild)
        var afterRawNoCsum = partialEther.getRawPacket(AbstractPacket.FLAG_CHECKSUM_UNNECESSARY);
        assertSame(beforeRaw, afterRawNoCsum);
        // MSS bytes updated directly in wireBytes at ether(14) + ip(20) + tcp(20) + 2*NOP(2) + kind/len(2)
        assertEquals(1080, afterRawNoCsum.uint16(14 + 20 + 20 + 2 + 2));

        // Calling getRawPacket(0) recalculates TCP checksum in place on the same buffer
        var afterRawWithCsum = partialEther.getRawPacket(0);
        assertSame(beforeRaw, afterRawWithCsum);
        assertFalse(partialTcp.isRequireUpdatingChecksum());
        assertNotEquals(origTcpCsum, afterRawWithCsum.uint16(14 + 20 + 16));

        // Full re-parse verifies valid checksum and MSS=1080
        var reparsed = new EthernetPacket();
        assertNull(reparsed.from(new PacketDataBuffer(afterRawWithCsum)));
        var reparsedIp = (Ipv4Packet) reparsed.getPacket();
        var reparsedTcp = (TcpPacket) reparsedIp.getPacket();
        assertEquals(1080, reparsedTcp.getMssOption());
        var tcpSlice = afterRawWithCsum.sub(14 + 20, afterRawWithCsum.length() - 34);
        var pseudo = Utils.buildPseudoIPv4Header(reparsedIp, Consts.IP_PROTOCOL_TCP, tcpSlice.length());
        assertEquals(0, Utils.calculateChecksum(pseudo, tcpSlice));

        // 3. Fully-parsed packet (options != null): setMssOption keeps raw AND syncs parsed TcpOption
        var fullRawBefore = reparsed.getRawPacket(AbstractPacket.FLAG_CHECKSUM_UNNECESSARY);
        assertTrue(reparsedTcp.setMssOption(900));
        assertSame(fullRawBefore, reparsed.getRawPacket(AbstractPacket.FLAG_CHECKSUM_UNNECESSARY));
        assertEquals(900, reparsedTcp.getMssOption());
        assertEquals(900, reparsedTcp.getOptions().get(2).getData().uint16(0));

        // 3b. Same-length TcpOption.setData mutates raw in place without clearing raw,
        //     and invalidates/refreshes cached MSS value
        reparsedTcp.getOptions().get(2).setData(ByteArray.allocate(2).int16(0, 777));
        assertSame(fullRawBefore, reparsed.getRawPacket(AbstractPacket.FLAG_CHECKSUM_UNNECESSARY));
        assertTrue(reparsedTcp.isRequireUpdatingChecksum());
        assertTrue(reparsedTcp.hasMssOption());
        assertEquals(777, reparsedTcp.getMssOption());
        var updatedInPlace = reparsed.getRawPacket(0);
        assertSame(fullRawBefore, updatedInPlace);
        var tcpSlice777 = updatedInPlace.sub(14 + 20, updatedInPlace.length() - 34);
        assertEquals(0, Utils.calculateChecksum(
            Utils.buildPseudoIPv4Header(reparsedIp, Consts.IP_PROTOCOL_TCP, tcpSlice777.length()), tcpSlice777));
        assertTrue(reparsedTcp.setMssOption(666));
        assertSame(fullRawBefore, reparsed.getRawPacket(AbstractPacket.FLAG_CHECKSUM_UNNECESSARY));
        assertEquals(666, reparsedTcp.getMssOption());

        // Different-length TcpOption.setData falls back to clearRawPacket() and rebuilds
        reparsedTcp.getOptions().get(3).setData(ByteArray.from(1, 2));
        assertNotSame(fullRawBefore, reparsed.getRawPacket(0));
        assertEquals(666, reparsedTcp.getMssOption());

        // Removing options via setOptions clears cached MSS state
        reparsedTcp.setOptions(Collections.emptyList());
        assertFalse(reparsedTcp.hasMssOption());
        assertEquals(-1, reparsedTcp.getMssOption());
        assertFalse(reparsedTcp.setMssOption(536));

        // Re-parsing a new raw buffer resets cached MSS offset/value
        var freshRaw = ByteArray.from(wireBytes.clone());
        assertNull(reparsedTcp.initPartial(new PacketDataBuffer(freshRaw.sub(34, freshRaw.length() - 34))));
        assertTrue(reparsedTcp.hasMssOption());
        assertEquals(1400, reparsedTcp.getMssOption());

        // 4. IPv6 partial-parsed in-place update
        var tcp6 = new TcpPacket();
        tcp6.setSrcPort(23456);
        tcp6.setDstPort(443);
        tcp6.setSeqNum(200);
        tcp6.setFlags(Consts.TCP_FLAGS_SYN);
        tcp6.setWindow(65535);
        var mss6 = new TcpPacket.TcpOption(tcp6);
        mss6.setKind(Consts.TCP_OPTION_MSS);
        mss6.setData(ByteArray.allocate(2).int16(0, 1440));
        tcp6.setOptions(List.of(mss6));
        var ip6 = new Ipv6Packet();
        ip6.setVersion(6);
        ip6.setNextHeader(Consts.IP_PROTOCOL_TCP);
        ip6.setHopLimit(64);
        ip6.setSrc((IPv6) IP.from("fd00::1"));
        ip6.setDst((IPv6) IP.from("fd00::2"));
        ip6.setExtHeaders(Collections.emptyList());
        ip6.setPacket(tcp6);
        var raw6 = ip6.getRawPacket(0).toNewJavaArray();
        var partialIp6 = new Ipv6Packet();
        assertNull(partialIp6.initPartial(new PacketDataBuffer(ByteArray.from(raw6))));
        var raw6Before = partialIp6.getRawPacket(AbstractPacket.FLAG_CHECKSUM_UNNECESSARY);
        var partialTcp6 = (TcpPacket) partialIp6.getPacket();
        assertEquals(1440, partialTcp6.getMssOption());
        assertTrue(partialTcp6.setMssOption(1080));
        assertSame(raw6Before, partialIp6.getRawPacket(0));
        var tcp6Slice = raw6Before.sub(40, raw6Before.length() - 40);
        var pseudo6 = Utils.buildPseudoIPv6Header(partialIp6, Consts.IP_PROTOCOL_TCP, tcp6Slice.length());
        assertEquals(0, Utils.calculateChecksum(pseudo6, tcp6Slice));

        // 5. Absent MSS, malformed option length=0 (no infinite loop), and invalid MSS range
        var noOptBytes = ByteArray.allocate(20).int16(12, (5 << 12) | Consts.TCP_FLAGS_SYN);
        var noOptTcp = new TcpPacket();
        assertNull(noOptTcp.initPartial(new PacketDataBuffer(noOptBytes)));
        assertFalse(noOptTcp.hasMssOption());
        assertEquals(-1, noOptTcp.getMssOption());
        assertFalse(noOptTcp.setMssOption(1080));

        var badOptBytes = ByteArray.allocate(24).int16(12, (6 << 12) | Consts.TCP_FLAGS_SYN)
            .set(20, (byte) 5).set(21, (byte) 0); // invalid optLen=0
        var badOptTcp = new TcpPacket();
        assertNull(badOptTcp.initPartial(new PacketDataBuffer(badOptBytes)));
        assertFalse(badOptTcp.hasMssOption());
        assertEquals(-1, badOptTcp.getMssOption());
        assertFalse(badOptTcp.setMssOption(1080));

        try {
            partialTcp.setMssOption(-1);
            fail("negative mss should throw");
        } catch (IllegalArgumentException ignore) {
        }
        try {
            partialTcp.setMssOption(65536);
            fail("mss > 65535 should throw");
        } catch (IllegalArgumentException ignore) {
        }
    }
}
