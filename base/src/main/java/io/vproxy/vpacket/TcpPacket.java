package io.vproxy.vpacket;

import io.vproxy.base.util.ByteArray;
import io.vproxy.base.util.Consts;
import io.vproxy.base.util.Logger;
import io.vproxy.base.util.LogType;
import io.vproxy.base.util.Utils;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Objects;

public class TcpPacket extends TransportPacket {
    private int srcPort;
    private int dstPort;
    private long seqNum;
    private long ackNum;
    private int dataOffset;
    private int flags;
    private int window;
    private int checksum;
    private int urgentPointer;
    private List<TcpOption> options;
    private ByteArray data;

    private static final int MSS_CACHE_UNSET = -2;
    private static final int MSS_CACHE_ABSENT = -1;
    private PacketDataBuffer mssCacheRaw;
    private int mssCacheOffset = MSS_CACHE_UNSET;
    private int mssCacheValue = MSS_CACHE_ABSENT;

    @Override
    public int getSrcPort() {
        return srcPort;
    }

    @Override
    public void setSrcPort(int srcPort) {
        if (raw != null) {
            raw.pktBuf.int16(0, srcPort);
            checksumSkipped();
        }
        this.srcPort = srcPort;
    }

    @Override
    public int getDstPort() {
        return dstPort;
    }

    @Override
    public void setDstPort(int dstPort) {
        if (raw != null) {
            raw.pktBuf.int16(2, dstPort);
            checksumSkipped();
        }
        this.dstPort = dstPort;
    }

    public long getSeqNum() {
        return seqNum;
    }

    public void setSeqNum(long seqNum) {
        if (raw != null) {
            raw.pktBuf.int32(4, (int) seqNum);
            checksumSkipped();
        }
        this.seqNum = seqNum;
    }

    public long getAckNum() {
        return ackNum;
    }

    public void setAckNum(long ackNum) {
        if (raw != null) {
            raw.pktBuf.int32(8, (int) ackNum);
            checksumSkipped();
        }
        this.ackNum = ackNum;
    }

    public int getDataOffset() {
        return dataOffset;
    }

    public void setDataOffset(int dataOffset) {
        clearRawPacket();
        this.dataOffset = dataOffset;
    }

    public int getFlags() {
        return flags;
    }

    public void setFlags(int flags) {
        if (raw != null) {
            raw.pktBuf.int16(12, (raw.pktBuf.uint16(12) & 0b1111_1111_1100_0000) | (flags & 0b0011_1111));
            checksumSkipped();
        }
        this.flags = flags;
    }

    public int getWindow() {
        return window;
    }

    public void setWindow(int window) {
        clearRawPacket();
        this.window = window;
    }

    public int getChecksum() {
        return checksum;
    }

    public void setChecksum(int checksum) {
        clearRawPacket();
        this.checksum = checksum;
    }

    public int getUrgentPointer() {
        return urgentPointer;
    }

    public void setUrgentPointer(int urgentPointer) {
        clearRawPacket();
        this.urgentPointer = urgentPointer;
    }

    public List<TcpOption> getOptions() {
        if (options == null) {
            options = new LinkedList<>();
        }
        return options;
    }

    public void setOptions(List<TcpOption> options) {
        clearRawPacket();
        this.options = options;
    }

    /**
     * Checks whether this TCP packet carries a valid 4-byte MSS option without
     * parsing {@link #options} or invalidating the underlying raw buffer.
     */
    public boolean hasMssOption() {
        if (raw != null) {
            ensureMssCacheInRaw();
            return mssCacheOffset >= 0;
        }
        return findMssOption() != null;
    }

    /**
     * Reads the 16-bit MSS option value directly from raw bytes when available
     * (falling back to {@link #options} when {@code raw == null}).
     *
     * @return MSS value in {@code 0..65535}, or {@code -1} if no valid MSS option is present
     */
    public int getMssOption() {
        if (raw != null) {
            ensureMssCacheInRaw();
            return mssCacheValue;
        }
        var opt = findMssOption();
        return opt != null ? opt.data.uint16(0) : -1;
    }

    /**
     * Updates an existing MSS option value in place directly in the underlying
     * raw bytes when {@code raw != null}, without calling
     * {@link #clearRawPacket()} or allocating option metadata, and marks the
     * TCP checksum for recalculation.
     *
     * @param mss new 16-bit MSS value in {@code 0..65535}
     * @return {@code true} if an existing MSS option was updated, {@code false} if no valid MSS option exists
     */
    public boolean setMssOption(int mss) {
        if (mss < 0 || mss > 0xffff) {
            throw new IllegalArgumentException("invalid mss: " + mss);
        }
        if (raw != null) {
            ensureMssCacheInRaw();
            if (mssCacheOffset < 0) {
                return false;
            }
            raw.pktBuf.int16(mssCacheOffset, mss);
            mssCacheValue = mss;
            checksumSkipped();
            if (options != null) {
                var opt = findMssOption();
                if (opt != null) {
                    opt.bindToParentRaw(raw, raw.pktBuf.sub(mssCacheOffset - 2, 4));
                }
            }
            return true;
        }
        var opt = findMssOption();
        if (opt == null) {
            return false;
        }
        opt.setData(ByteArray.allocate(2).int16(0, mss));
        return true;
    }

    private void ensureMssCacheInRaw() {
        if (mssCacheRaw == raw && mssCacheOffset != MSS_CACHE_UNSET) {
            return;
        }
        int off = findMssValueOffsetInRaw();
        mssCacheRaw = raw;
        if (off >= 0) {
            mssCacheOffset = off;
            mssCacheValue = raw.pktBuf.uint16(off);
        } else {
            mssCacheOffset = MSS_CACHE_ABSENT;
            mssCacheValue = MSS_CACHE_ABSENT;
        }
    }

    private void clearMssCache() {
        mssCacheRaw = null;
        mssCacheOffset = MSS_CACHE_UNSET;
        mssCacheValue = MSS_CACHE_ABSENT;
    }

    @Override
    protected void onClearRawPacket() {
        clearMssCache();
    }

    private int findMssValueOffsetInRaw() {
        if (raw == null) {
            return -1;
        }
        var bytes = raw.pktBuf;
        int len = bytes.length();
        if (len < 24) {
            return -1;
        }
        int hdrLen = ((bytes.uint16(12) >> 12) & 0xf) * 4;
        if (hdrLen < 24 || hdrLen > len) {
            return -1;
        }
        int off = 20;
        while (off < hdrLen) {
            int kind = bytes.get(off) & 0xff;
            if (kind == Consts.TCP_OPTION_END) {
                return -1;
            }
            if (kind == Consts.TCP_OPTION_NOP) {
                off += 1;
                continue;
            }
            if (off + 1 >= hdrLen) {
                return -1;
            }
            int optLen = bytes.uint8(off + 1);
            if (optLen < 2 || off + optLen > hdrLen) {
                return -1;
            }
            if (kind == Consts.TCP_OPTION_MSS) {
                return optLen == 4 ? off + 2 : -1;
            }
            off += optLen;
        }
        return -1;
    }

    private TcpOption findMssOption() {
        if (options == null) {
            return null;
        }
        for (var opt : options) {
            if (opt.kind == Consts.TCP_OPTION_END) {
                return null;
            }
            if (opt.kind == Consts.TCP_OPTION_MSS) {
                if (opt.data != null && opt.data.length() >= 2) {
                    return opt;
                }
                return null;
            }
        }
        return null;
    }

    public ByteArray getData() {
        return data;
    }

    public void setData(ByteArray data) {
        clearRawPacket();
        this.data = data;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        TcpPacket tcpPacket = (TcpPacket) o;
        return srcPort == tcpPacket.srcPort &&
            dstPort == tcpPacket.dstPort &&
            seqNum == tcpPacket.seqNum &&
            ackNum == tcpPacket.ackNum &&
            dataOffset == tcpPacket.dataOffset &&
            flags == tcpPacket.flags &&
            window == tcpPacket.window &&
            checksum == tcpPacket.checksum &&
            urgentPointer == tcpPacket.urgentPointer &&
            Objects.equals(options, tcpPacket.options) &&
            Objects.equals(data, tcpPacket.data);
    }

    @Override
    public int hashCode() {
        return Objects.hash(srcPort, dstPort, seqNum, ackNum, dataOffset, flags, window, checksum, urgentPointer, options, data);
    }

    @Override
    public String toString() {
        return "TcpPacket{" +
            "srcPort=" + srcPort +
            ", dstPort=" + dstPort +
            ", seqNum=" + seqNum +
            ", ackNum=" + ackNum +
            ", dataOffset=" + dataOffset +
            ", flags=" + flags +
            ", window=" + window +
            ", checksum=" + checksum +
            ", urgentPointer=" + urgentPointer +
            ", options=" + options +
            ", data=" + data +
            '}';
    }

    @Override
    public String initPartial(PacketDataBuffer raw) {
        ByteArray bytes = raw.pktBuf;
        if (bytes.length() < 20) {
            return "input packet length too short for a tcp packet";
        }
        srcPort = bytes.uint16(0);
        dstPort = bytes.uint16(2);
        var dataOffsetReservedFlags = bytes.uint16(12);
        flags = (dataOffsetReservedFlags & 0b0011_1111);

        this.raw = raw;
        clearMssCache();
        return null;
    }

    @Override
    public String initPartial(int level) {
        ByteArray bytes = raw.pktBuf;
        var dataOffsetReservedFlags = bytes.uint16(12);
        flags = (dataOffsetReservedFlags & 0b0011_1111);
        if (level > LEVEL_KEY_FIELDS) {
            seqNum = bytes.uint32(4);
            ackNum = bytes.uint32(8);

            dataOffset = ((dataOffsetReservedFlags >> 12) & 0xf) * 4;

            window = bytes.uint16(14);

            if (bytes.length() > dataOffset) {
                data = bytes.sub(dataOffset, bytes.length() - dataOffset);
            } else {
                data = ByteArray.allocate(0);
            }
        }
        return null;
    }

    @Override
    public String from(PacketDataBuffer raw) {
        ByteArray bytes = raw.pktBuf;
        if (bytes.length() < 20) {
            return "input packet length too short for a tcp packet";
        }

        srcPort = bytes.uint16(0);
        dstPort = bytes.uint16(2);
        seqNum = bytes.uint32(4);
        ackNum = bytes.uint32(8);
        var dataOffsetReservedFlags = bytes.uint16(12);
        dataOffset = ((dataOffsetReservedFlags >> 12) & 0xf) * 4;
        flags = (dataOffsetReservedFlags & 0b0011_1111);
        window = bytes.uint16(14);
        checksum = bytes.uint16(16);
        urgentPointer = bytes.uint16(18);

        if (dataOffset > bytes.length()) {
            if (!raw.allowTruncatedPacket()) {
                return "dataOffset too big";
            }
            Logger.warn(LogType.INVALID_EXTERNAL_DATA, "truncated tcp packet: dataOffset="
                + dataOffset + " > captured=" + bytes.length() + "; padding missing bytes with repeating 0xFF..0xFA");
            raw = raw.padTo(dataOffset);
            bytes = raw.pktBuf;
        }

        if (bytes.length() > dataOffset) {
            data = bytes.sub(dataOffset, bytes.length() - dataOffset);
        } else {
            data = ByteArray.allocate(0);
        }

        this.raw = raw;
        clearMssCache();
        return ensureOptions();
    }

    public String ensureOptions() {
        if (options != null) {
            return null;
        }
        var bytes = raw.pktBuf;
        options = new LinkedList<>();
        if (dataOffset > 20) {
            // parse tcp options
            int off = 20;
            while (off < dataOffset) {
                byte kind = bytes.get(off);
                if (TcpOption.CASE_1_OPTION_KINDS[kind & 0xff]) {
                    var opt = new TcpOption(this);
                    var err = opt.from(ByteArray.from(kind));
                    if (err != null) {
                        return err;
                    }
                    options.add(opt);
                    off += 1;
                    if (opt.kind == Consts.TCP_OPTION_END) {
                        break;
                    }
                } else {
                    if (off + 1 >= dataOffset) {
                        return "invalid tcp option, reaches dataOffset";
                    }
                    int len = bytes.uint8(off + 1);
                    if (off + len > dataOffset) {
                        return "invalid tcp option, length is too long";
                    }
                    var opt = new TcpOption(this);
                    var err = opt.from(bytes.sub(off, len));
                    if (err != null) {
                        return err;
                    }
                    opt.boundParentRaw = this.raw;
                    options.add(opt);
                    off += len;
                }
            }
        }
        return null;
    }

    public boolean isSyn() {
        return (flags & Consts.TCP_FLAGS_SYN) == Consts.TCP_FLAGS_SYN;
    }

    public boolean isAck() {
        return (flags & Consts.TCP_FLAGS_ACK) == Consts.TCP_FLAGS_ACK;
    }

    public boolean isRst() {
        return (flags & Consts.TCP_FLAGS_RST) == Consts.TCP_FLAGS_RST;
    }

    public boolean isPsh() {
        return (flags & Consts.TCP_FLAGS_PSH) == Consts.TCP_FLAGS_PSH || (data != null && data.length() > 0);
    }

    public boolean isFin() {
        return (flags & Consts.TCP_FLAGS_FIN) == Consts.TCP_FLAGS_FIN;
    }

    @Override
    protected ByteArray buildPacket(int flags) {
        throw new UnsupportedOperationException();
    }

    @Override
    protected void __updateChecksum() {
        throw new UnsupportedOperationException();
    }

    @Override
    protected void __updateChildrenChecksum() {
        // do nothing
    }

    @Override
    public TcpPacket copy() {
        var ret = new TcpPacket();
        ret.srcPort = srcPort;
        ret.dstPort = dstPort;
        ret.seqNum = seqNum;
        ret.ackNum = ackNum;
        ret.dataOffset = dataOffset;
        ret.flags = flags;
        ret.window = window;
        ret.checksum = checksum;
        ret.urgentPointer = urgentPointer;
        if (options != null) {
            ret.options = new ArrayList<>(options.size());
            for (var o : options) {
                var x = o.copy(ret);
                ret.options.add(x);
            }
        }
        ret.data = data;
        return ret;
    }

    @Override
    public void clearAllRawPackets() {
        super.clearAllRawPackets();
        if (options != null) {
            for (var opt : options) {
                opt.clearAllRawPackets();
            }
        }
    }

    @Override
    public String description() {
        return "tcp"
            + ",flags=" + formatFlagsDesc(flags)
            + ",tp_src=" + (srcPort == 0 ? "not-parsed-yet" : srcPort)
            + ",tp_dst=" + (dstPort == 0 ? "not-parsed-yet" : dstPort)
            + ",data=" + (data == null ? 0 : data.length());
    }

    private String formatFlagsDesc(int flags) {
        var flagList = new ArrayList<String>();
        if ((flags & Consts.TCP_FLAGS_SYN) != 0) {
            flagList.add("SYN");
        }
        if ((flags & Consts.TCP_FLAGS_PSH) != 0) {
            flagList.add("PSH");
        }
        if ((flags & Consts.TCP_FLAGS_FIN) != 0) {
            flagList.add("FIN");
        }
        if ((flags & Consts.TCP_FLAGS_RST) != 0) {
            flagList.add("RST");
        }
        if ((flags & Consts.TCP_FLAGS_ACK) != 0) {
            flagList.add("ACK");
        }
        if ((flags & Consts.TCP_FLAGS_URG) != 0) {
            flagList.add("URG");
        }
        return String.join(",", flagList) + "(" + Integer.toBinaryString(flags) + ")";
    }

    private ByteArray buildCommonPart() {
        int optionsLen = 0;
        if (options != null && !options.isEmpty()) {
            for (var o : options) {
                optionsLen += o.getRawPacket(0).length();
            }
            if (optionsLen % 4 != 0 && options.get(options.size() - 1).kind != Consts.TCP_OPTION_END) {
                var end = new TcpOption(this);
                end.kind = Consts.TCP_OPTION_END;
                options = new ArrayList<>(options);
                options.add(end);
                ++optionsLen;
            }
        }
        int padding = (4 - optionsLen % 4) % 4;
        dataOffset = 20 + optionsLen + padding;
        if (dataOffset > 60) throw new IllegalArgumentException("TCP header too large");
        int dataOffsetReservedFlags = ((dataOffset / 4) << 12) | flags;
        ByteArray base = ByteArray.allocate(dataOffset);
        base.int16(0, srcPort);
        base.int16(2, dstPort);
        base.int32(4, (int) seqNum);
        base.int32(8, (int) ackNum);
        base.int16(12, dataOffsetReservedFlags);
        base.int16(14, window);
        // checksum bytes 16-17 stay zero
        base.int16(18, urgentPointer);
        if (optionsLen > 0) {
            int off = 20;
            for (var option : options) {
                ByteArray optionBytes = option.getRawPacket(0);
                optionBytes.toNewJavaArray(base.toJavaArray(), off);
                off += optionBytes.length();
            }
        }

        if (data == null || data.length() == 0) {
            return base;
        } else {
            return base.concat(data);
        }
    }

    public ByteArray buildIPv4TcpPacket(Ipv4Packet ipv4, int flags) {
        var common = buildCommonPart();

        var pseudo = Utils.buildPseudoIPv4Header(ipv4, Consts.IP_PROTOCOL_TCP, common.length());

        if ((flags & FLAG_CHECKSUM_UNNECESSARY) == 0) {
            checksum = Utils.calculateChecksum(pseudo, common);

            // build checksum
            common.int16(16, checksum);
            checksumCalculated();
        } else {
            checksumSkipped();
        }

        // done
        this.raw = new PacketDataBuffer(common);
        bindOptionsToRaw(this.raw);
        clearMssCache();
        return common;
    }

    private void bindOptionsToRaw(PacketDataBuffer targetRaw) {
        if (options == null || options.isEmpty()) {
            return;
        }
        int off = 20;
        for (var option : options) {
            int optLen = option.getRawPacket(0).length();
            if (off + optLen > dataOffset) {
                break;
            }
            option.bindToParentRaw(targetRaw, targetRaw.pktBuf.sub(off, optLen));
            off += optLen;
        }
    }

    protected void updateChecksumWithIPv4(Ipv4Packet ipv4) {
        raw.pktBuf.int16(16, 0);
        var pseudo = Utils.buildPseudoIPv4Header(ipv4, Consts.IP_PROTOCOL_TCP, raw.pktBuf.length());
        var cksum = Utils.calculateChecksum(pseudo, raw.pktBuf);

        checksum = cksum;
        raw.pktBuf.int16(16, cksum);

        checksumCalculated();
    }

    public ByteArray buildIPv6TcpPacket(Ipv6Packet ipv6, int flags) {
        var common = buildCommonPart();

        var pseudo = Utils.buildPseudoIPv6Header(ipv6, Consts.IP_PROTOCOL_TCP, common.length());

        if ((flags & FLAG_CHECKSUM_UNNECESSARY) == 0) {
            checksum = Utils.calculateChecksum(pseudo, common);

            // build checksum
            common.int16(16, checksum);
            checksumCalculated();
        } else {
            checksumSkipped();
        }

        // done
        this.raw = new PacketDataBuffer(common);
        bindOptionsToRaw(this.raw);
        clearMssCache();
        return common;
    }

    protected void updateChecksumWithIPv6(Ipv6Packet ipv6) {
        raw.pktBuf.int16(16, 0);
        var pseudo = Utils.buildPseudoIPv6Header(ipv6, Consts.IP_PROTOCOL_TCP, raw.pktBuf.length());
        var cksum = Utils.calculateChecksum(pseudo, raw.pktBuf);

        checksum = cksum;
        raw.pktBuf.int16(16, cksum);

        checksumCalculated();
    }

    public static class TcpOption extends AbstractPacket {
        // Case 1:  A single octet of option-kind.
        public static final boolean[] CASE_1_OPTION_KINDS = new boolean[256];

        static {
            for (byte b : List.of(Consts.TCP_OPTION_END, Consts.TCP_OPTION_NOP)) {
                CASE_1_OPTION_KINDS[b & 0xff] = true;
            }
        }

        private final TcpPacket tcpPacket;
        private PacketDataBuffer boundParentRaw;
        private byte kind;
        private int length;
        private ByteArray data;

        public TcpOption(TcpPacket tcp) {
            this.tcpPacket = tcp;
            recordParent(tcp);
        }

        public byte getKind() {
            return kind;
        }

        public void setKind(byte kind) {
            clearRawPacket();
            this.kind = kind;
        }

        public int getLength() {
            return length;
        }

        public void setLength(int length) {
            clearRawPacket();
            this.length = length;
        }

        public ByteArray getData() {
            return data;
        }

        public void setData(ByteArray data) {
            if (!CASE_1_OPTION_KINDS[kind & 0xff]
                && raw != null
                && tcpPacket != null
                && tcpPacket.raw != null
                && tcpPacket.raw == boundParentRaw
                && data != null
                && data.length() == raw.pktBuf.length() - 2) {
                for (int i = 0; i < data.length(); ++i) {
                    raw.pktBuf.set(2 + i, data.get(i));
                }
                this.data = raw.pktBuf.sub(2, data.length());
                tcpPacket.checksumSkipped();
                if (kind == Consts.TCP_OPTION_MSS) {
                    tcpPacket.clearMssCache();
                }
                return;
            }
            clearRawPacket();
            this.data = data;
        }

        private void bindToParentRaw(PacketDataBuffer parentRaw, ByteArray optBytes) {
            this.raw = new PacketDataBuffer(optBytes);
            this.boundParentRaw = parentRaw;
            if (!CASE_1_OPTION_KINDS[kind & 0xff] && optBytes.length() > 2) {
                this.data = optBytes.sub(2, optBytes.length() - 2);
            }
        }

        @Override
        protected void onClearRawPacket() {
            boundParentRaw = null;
        }

        @Override
        public String toString() {
            return "TcpOption{" +
                "kind=" + kind +
                ", length=" + length +
                ", data=" + data +
                '}';
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;
            TcpOption tcpOption = (TcpOption) o;
            return kind == tcpOption.kind &&
                length == tcpOption.length &&
                Objects.equals(data, tcpOption.data);
        }

        @Override
        public int hashCode() {
            return Objects.hash(kind, length, data);
        }

        @Override
        public String from(PacketDataBuffer raw) {
            throw new UnsupportedOperationException("use from(ByteArray) instead");
        }

        public String from(ByteArray bytes) {
            kind = bytes.get(0);
            if (CASE_1_OPTION_KINDS[kind & 0xff]) {
                data = ByteArray.allocate(0);
                return null;
            }
            length = bytes.uint8(1);
            if (bytes.length() > 2) {
                data = bytes.sub(2, bytes.length() - 2);
            } else {
                data = ByteArray.allocate(0);
            }
            var err = check();
            if (err != null) {
                return err;
            }

            raw = new PacketDataBuffer(bytes);
            return null;
        }

        private String check() {
            switch (kind) {
                case Consts.TCP_OPTION_WINDOW_SCALE:
                    if (length != 3) {
                        return "invalid tcp option length for kind=window_scale";
                    }
                    break;
                case Consts.TCP_OPTION_MSS:
                    if (length != 4) {
                        return "invalid tcp option length for kind=mss";
                    }
                    break;
            }
            return null;
        }

        @Override
        protected ByteArray buildPacket(int flags) {
            if (CASE_1_OPTION_KINDS[kind & 0xff]) {
                return ByteArray.from(new byte[]{kind});
            }
            length = 2 + (data == null ? 0 : data.length());
            if (length > 255) throw new IllegalArgumentException("TCP option too large");
            var o = ByteArray.allocate(2);
            o.set(0, kind);
            o.set(1, (byte) length);
            if (data == null) {
                return o;
            } else {
                return o.concat(data);
            }
        }

        @Override
        protected void __updateChecksum() {
            // do nothing
        }

        @Override
        protected void __updateChildrenChecksum() {
            // do nothing
        }

        @Override
        public TcpOption copy() {
            throw new UnsupportedOperationException();
        }

        public TcpOption copy(TcpPacket tcp) {
            var ret = new TcpOption(tcp);
            ret.kind = kind;
            ret.length = length;
            ret.data = data;
            return ret;
        }

        @Override
        public String description() {
            throw new UnsupportedOperationException();
        }
    }
}
