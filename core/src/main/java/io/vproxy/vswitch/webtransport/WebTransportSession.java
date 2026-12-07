package io.vproxy.vswitch.webtransport;

import io.vproxy.base.quic.QuicConnection;
import io.vproxy.base.quic.h3.H3Session;
import io.vproxy.base.util.ByteArray;
import io.vproxy.base.util.LogType;
import io.vproxy.base.util.Logger;
import io.vproxy.vfd.FDProvider;
import io.vproxy.vswitch.PacketBuffer;
import io.vproxy.vswitch.iface.ProgramIface;
import io.vproxy.vswitch.util.CSumRecalcType;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * The 1:1 binding between one WebTransport session and one automatically
 * created {@link ProgramIface} ({@code program:wt:<alias>:<seq>}):
 * peer-originated L2 frames are injected into the switch and
 * switch-originated frames are sent as unreliable QUIC DATAGRAMs without
 * retransmission. Frames that fit in a single DATAGRAM use the {@code 0x00}
 * single-frame header; larger frames (up to 1500 MTU) are automatically split
 * into 2 chunks using the {@code 0x01} private header via
 * {@link WebTransportDatagramCodec}. Bidirectional TCP SYN/SYN-ACK MSS clamping
 * on the {@link ProgramIface} ({@link io.vproxy.vswitch.iface.IfaceParams#setMaxMss(int)})
 * keeps TCP traffic within a single DATAGRAM so TCP never needs chunking.
 * Checksum offloading of guests (such as kwnet {@code NETIF_F_HW_CSUM}) is
 * handled by the existing {@link CSumRecalcType#all} iface flag.
 * <p>
 * All methods run on the switch event loop thread.
 */
public final class WebTransportSession {
    private static final int MAX_CAPSULE_BUFFER = 4 * 1024;
    private static final long CAPSULE_CLOSE_WEBTRANSPORT_SESSION = 0x2843;

    private final WebTransport wt;
    private final WebTransportH3Conn conn;
    private final H3Session h3;
    private final long streamId;
    private final long sessionSeq;
    private WebTransportIface iface;
    private final WebTransportDatagramCodec codec = new WebTransportDatagramCodec();
    private byte[] capsuleBuf = new byte[0];
    private boolean closed;

    private long txDrops;
    private long rxDrops;
    private long rxFrames;
    private long txFrames;

    WebTransportSession(WebTransport wt, WebTransportH3Conn conn, H3Session h3, long streamId) {
        this.wt = wt;
        this.conn = conn;
        this.h3 = h3;
        this.streamId = streamId;
        this.sessionSeq = wt.nextSessionSeq();
    }

    /**
     * Inserts the 1:1 {@link WebTransportIface} into the switch. Called right after
     * the 200 response of the WebTransport handshake.
     */
    void attach() throws Exception {
        this.iface = (WebTransportIface) wt.switchContext().sw.addProgramIface(
            "wt:" + wt.alias + ":" + sessionSeq, wt.vrf,
            (alias, vrf) -> new WebTransportIface(alias, vrf, this));
        var params = iface.getParams();
        // guest packets may carry partial (pseudo-header only) checksums: let
        // the standard packet classes recalculate them on egress serialization
        params.setCSumRecalc(CSumRecalcType.all);
        params.setBaseMTU(wt.options.mtu);
        // clamp TCP SYN/SYN-ACK MSS in both directions so TCP segments always
        // fit into a single QUIC DATAGRAM without 2-chunk splitting
        int dgramBudget = effectiveMaxDatagramPayload();
        int maxMss = wt.options.maxMss > 0
            ? wt.options.maxMss
            : Math.max(536, dgramBudget - WebTransportOptions.DEFAULT_MSS_HEADROOM);
        params.setMaxMss(maxMss);
        Logger.alert("web-transport session " + sessionSeq + " of " + wt.alias
            + " established, iface " + iface.name() + " attached (vrf=" + wt.vrf
            + ", mtu=" + wt.options.mtu + ", max-mss=" + maxMss + ")");
    }

    public long streamId() {
        return streamId;
    }

    public long sessionSeq() {
        return sessionSeq;
    }

    public ProgramIface iface() {
        return iface;
    }

    public boolean isClosed() {
        return closed;
    }

    public long txDropCount() {
        return txDrops;
    }

    public long rxDropCount() {
        return rxDrops;
    }

    public long rxFrameCount() {
        return rxFrames;
    }

    public long txFrameCount() {
        return txFrames;
    }

    // ----- peer -> switch -----

    void onDatagram(byte[] payload) {
        if (closed || iface == null) {
            return;
        }
        // Fast path for single-datagram frames (including all MSS-clamped TCP traffic)
        if (payload.length >= 2 && (payload[0] & 0xff) == WebTransportDatagramCodec.DGRAM_KIND_SINGLE) {
            ++rxFrames;
            iface.injectEtherFrameOnLoop(payload, 1, payload.length - 1, wt.rxScratch, wt.rxScratchRaw);
            return;
        }
        var decoded = codec.decode(payload, FDProvider.get().currentTimeMillis());
        switch (decoded.status()) {
            case COMPLETE -> {
                ++rxFrames;
                iface.injectEtherFrameOnLoop(decoded.frame(), 0, decoded.frame().length, wt.rxScratch, wt.rxScratchRaw);
            }
            case PENDING -> {
                // first chunk of a 2-chunk frame buffered; waiting for the second chunk
            }
            case DROPPED -> ++rxDrops;
        }
    }

    // ----- switch -> peer -----

    private int effectiveMaxDatagramPayload() {
        int max = h3.maxDatagramPayloadLength(streamId);
        if (max <= 0) {
            return wt.options.maxDatagramPayload;
        }
        return Math.min(wt.options.maxDatagramPayload, max);
    }

    void sendToPeer(PacketBuffer pkb) {
        if (closed) {
            return;
        }
        ByteArray raw = pkb.pkt.getRawPacket(0);
        int frameLen = raw.length();
        if (frameLen == 0) {
            ++txDrops;
            iface.statistics.incrTxErr();
            return;
        }
        int effectiveMax = effectiveMaxDatagramPayload();
        if (effectiveMax < 69) {
            ++txDrops;
            iface.statistics.incrTxErr();
            return;
        }
        if (frameLen + WebTransportDatagramCodec.SINGLE_HDR_LEN <= effectiveMax) {
            int total = WebTransportDatagramCodec.SINGLE_HDR_LEN + frameLen;
            byte[] buf = wt.txScratch(total);
            buf[0] = (byte) WebTransportDatagramCodec.DGRAM_KIND_SINGLE;
            raw.toNewJavaArray(buf, WebTransportDatagramCodec.SINGLE_HDR_LEN, 0, frameLen);
            if (!sendDatagramSlice(wt.txScratchSlice(total))) {
                return;
            }
            ++txFrames;
            iface.statistics.incrTxBytes(frameLen);
            return;
        }
        int maxChunkPayload = effectiveMax - WebTransportDatagramCodec.CHUNK_HDR_LEN;
        if (frameLen > maxChunkPayload * WebTransportDatagramCodec.MAX_CHUNKS) {
            ++txDrops;
            iface.statistics.incrTxErr();
            return;
        }
        int mid = (frameLen + 1) / 2;
        int tail = frameLen - mid;
        int id = codec.nextFrameId();
        int hdr = WebTransportDatagramCodec.CHUNK_HDR_LEN;
        byte[] buf = wt.txScratch(hdr + mid);
        buf[0] = (byte) WebTransportDatagramCodec.DGRAM_KIND_CHUNK;
        buf[1] = (byte) (id >>> 8);
        buf[2] = (byte) id;
        buf[3] = 0;
        buf[4] = (byte) WebTransportDatagramCodec.MAX_CHUNKS;
        raw.toNewJavaArray(buf, hdr, 0, mid);
        if (!sendDatagramSlice(wt.txScratchSlice(hdr + mid))) {
            return;
        }
        buf[3] = 1;
        raw.toNewJavaArray(buf, hdr, mid, tail);
        if (!sendDatagramSlice(wt.txScratchSlice(hdr + tail))) {
            return;
        }
        ++txFrames;
        iface.statistics.incrTxBytes(frameLen);
    }

    private boolean sendDatagramSlice(ByteBuffer slice) {
        QuicConnection.DatagramSendResult result;
        try {
            result = h3.trySendDatagram(streamId, slice);
        } catch (IOException e) {
            ++txDrops;
            iface.statistics.incrTxErr();
            return false;
        }
        if (result != QuicConnection.DatagramSendResult.QUEUED) {
            ++txDrops;
            iface.statistics.incrTxErr();
            if (result == QuicConnection.DatagramSendResult.CLOSED) {
                close("datagram send closed", false);
            }
            return false;
        }
        return true;
    }

    void onIfaceDestroyed() {
        if (wt.isOnLoop()) {
            close("iface removed", true);
        } else {
            wt.loop().runOnLoop(() -> close("iface removed", true));
        }
    }

    // ----- capsules on the CONNECT stream -----

    void onCapsuleData(byte[] body) {
        if (closed) {
            return;
        }
        if (body.length > MAX_CAPSULE_BUFFER - capsuleBuf.length) {
            close("capsule buffer overflow", false);
            return;
        }
        var merged = Arrays.copyOf(capsuleBuf, capsuleBuf.length + body.length);
        System.arraycopy(body, 0, merged, capsuleBuf.length, body.length);
        capsuleBuf = merged;
        int off = 0;
        while (off < capsuleBuf.length) {
            int typeLen = varintLength(capsuleBuf, off);
            if (typeLen < 0 || off + typeLen > capsuleBuf.length) {
                break;
            }
            long type = getVarint(capsuleBuf, off, typeLen);
            int lenOff = off + typeLen;
            int lenLen = varintLength(capsuleBuf, lenOff);
            if (lenLen < 0 || lenOff + lenLen > capsuleBuf.length) {
                break;
            }
            long len = getVarint(capsuleBuf, lenOff, lenLen);
            if (len > MAX_CAPSULE_BUFFER || lenOff + lenLen + len > capsuleBuf.length) {
                if (len > MAX_CAPSULE_BUFFER) {
                    close("capsule too large", false);
                    return;
                }
                break;
            }
            int valueOff = lenOff + lenLen;
            if (type == CAPSULE_CLOSE_WEBTRANSPORT_SESSION) {
                long errorCode = 0;
                if (len >= 4) {
                    errorCode = ((long) (capsuleBuf[valueOff] & 0xff) << 24)
                        | ((long) (capsuleBuf[valueOff + 1] & 0xff) << 16)
                        | ((long) (capsuleBuf[valueOff + 2] & 0xff) << 8)
                        | (capsuleBuf[valueOff + 3] & 0xff);
                }
                String reason = len > 4
                    ? new String(capsuleBuf, valueOff + 4, (int) len - 4, StandardCharsets.UTF_8)
                    : "";
                capsuleBuf = new byte[0];
                close("peer close capsule: code=" + errorCode + " reason=" + reason, false);
                return;
            }
            off = (int) (valueOff + len);
        }
        if (off > 0) {
            capsuleBuf = Arrays.copyOfRange(capsuleBuf, off, capsuleBuf.length);
        }
    }

    // ----- lifecycle -----

    /**
     * Idempotent close covering all teardown paths (FIN / RESET / close
     * capsule / QUIC timeout / iface removal / web-transport destruction).
     */
    public void close(String reason, boolean fromIfaceDestroy) {
        if (closed) {
            return;
        }
        closed = true;
        capsuleBuf = new byte[0];
        codec.clear();
        conn.removeSession(this);
        if (!fromIfaceDestroy && iface != null) {
            iface.triggerDownOnLoop();
        } else if (fromIfaceDestroy) {
            try {
                h3.enableDatagram(streamId, false);
                var capsule = buildCloseCapsule(0, reason);
                boolean accepted = h3.sendBody(streamId, ByteBuffer.wrap(capsule), true);
                if (!accepted) {
                    h3.reset(streamId, 0);
                }
            } catch (IOException | RuntimeException e) {
                try {
                    h3.reset(streamId, 0);
                } catch (IOException | RuntimeException ignore) {
                }
            }
        }
        Logger.alert("web-transport session " + sessionSeq + " of " + wt.alias
            + " closed: " + reason);
    }

    private static byte[] buildCloseCapsule(long errorCode, String reason) {
        byte[] reasonBytes = reason == null ? new byte[0]
            : reason.getBytes(StandardCharsets.UTF_8);
        int valueLen = 4 + reasonBytes.length;
        var buf = ByteBuffer.allocate(8 + valueLen);
        putVarint(buf, CAPSULE_CLOSE_WEBTRANSPORT_SESSION);
        putVarint(buf, valueLen);
        buf.putInt((int) errorCode);
        buf.put(reasonBytes);
        return Arrays.copyOf(buf.array(), buf.position());
    }

    private static int varintLength(byte[] buf, int off) {
        if (off >= buf.length) {
            return -1;
        }
        return 1 << ((buf[off] & 0xff) >>> 6);
    }

    private static long getVarint(byte[] buf, int off, int len) {
        long value = buf[off] & 0x3f;
        for (int i = 1; i < len; ++i) {
            value = (value << 8) | (buf[off + i] & 0xff);
        }
        return value;
    }

    private static void putVarint(ByteBuffer buf, long value) {
        if (value < (1L << 6)) {
            buf.put((byte) value);
        } else if (value < (1L << 14)) {
            buf.put((byte) (0x40 | (value >> 8)));
            buf.put((byte) value);
        } else if (value < (1L << 30)) {
            buf.putInt((int) (0x8000_0000L | value));
        } else {
            buf.putLong(0xc000_0000_0000_0000L | value);
        }
    }

    @Override
    public String toString() {
        return "wt-session{" + wt.alias + ":" + sessionSeq
            + ", stream=" + streamId
            + ", rx=" + rxFrames
            + ", tx=" + txFrames
            + ", rxDrops=" + rxDrops
            + ", txDrops=" + txDrops
            + ", closed=" + closed + "}";
    }
}
