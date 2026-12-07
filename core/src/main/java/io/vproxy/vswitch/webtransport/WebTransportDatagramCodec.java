package io.vproxy.vswitch.webtransport;

import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Opaque L2 Ethernet frame codec over unreliable QUIC DATAGRAMs.
 * <p>
 * Wire format (never inspects or modifies L2/L3/L4 headers, so real IP
 * fragments pass through untouched):
 * <ul>
 *   <li>Single datagram ({@code frame.length + 1 <= maxDatagramPayload}):
 *       {@code [0x00][raw L2 frame...]}</li>
 *   <li>2-chunk datagram (large frames up to 1500 MTU + L2/VLAN headers):
 *       {@code [0x01][frameId u16 BE][chunkIdx u8 (0|1)][totalChunks u8 (2)][slice...]}</li>
 * </ul>
 * Not thread-safe; intended for single-threaded event-loop ownership.
 */
public final class WebTransportDatagramCodec {
    public static final int DGRAM_KIND_SINGLE = 0x00;
    public static final int DGRAM_KIND_CHUNK = 0x01;
    public static final int SINGLE_HDR_LEN = 1;
    public static final int CHUNK_HDR_LEN = 5;
    public static final int MAX_CHUNKS = 2;
    public static final int MAX_REASM_FRAME_SIZE = 2048;
    public static final int MAX_REASM_ENTRIES = 64;
    public static final long REASM_TTL_MS = 250L;

    public enum DecodeStatus {
        COMPLETE,
        PENDING,
        DROPPED
    }

    public record DecodeResult(DecodeStatus status, byte[] frame) {
        public static final DecodeResult PENDING = new DecodeResult(DecodeStatus.PENDING, null);
        public static final DecodeResult DROPPED = new DecodeResult(DecodeStatus.DROPPED, null);

        public static DecodeResult complete(byte[] frame) {
            return new DecodeResult(DecodeStatus.COMPLETE, frame);
        }
    }

    private static final class ReasmEntry {
        final byte[][] chunks = new byte[MAX_CHUNKS][];
        int received;
        int totalSize;
        final long createdMs;

        ReasmEntry(long createdMs) {
            this.createdMs = createdMs;
        }
    }

    private final LinkedHashMap<Integer, ReasmEntry> reasm = new LinkedHashMap<>();
    private int nextFrameId;

    /**
     * Encodes an Ethernet frame into 1 datagram ({@code 0x00}) when it fits, or
     * automatically splits it into 2 balanced datagrams ({@code 0x01}).
     *
     * @return encoded datagrams (length 1 or 2), or {@code null} if the frame
     *         cannot fit within 2 datagrams of {@code maxDatagramPayload} bytes
     */
    public byte[][] encode(byte[] frame, int maxDatagramPayload) {
        if (frame == null || frame.length == 0 || maxDatagramPayload <= CHUNK_HDR_LEN) {
            return null;
        }
        if (frame.length + SINGLE_HDR_LEN <= maxDatagramPayload) {
            byte[] dg = new byte[SINGLE_HDR_LEN + frame.length];
            dg[0] = (byte) DGRAM_KIND_SINGLE;
            System.arraycopy(frame, 0, dg, SINGLE_HDR_LEN, frame.length);
            return new byte[][]{dg};
        }
        int maxChunkPayload = maxDatagramPayload - CHUNK_HDR_LEN;
        if (frame.length > maxChunkPayload * MAX_CHUNKS) {
            return null;
        }
        // Balanced 2-chunk split keeps both datagrams well under the path budget
        int mid = (frame.length + 1) / 2;
        int id = nextFrameId();
        byte[] c0 = new byte[CHUNK_HDR_LEN + mid];
        c0[0] = (byte) DGRAM_KIND_CHUNK;
        c0[1] = (byte) (id >>> 8);
        c0[2] = (byte) id;
        c0[3] = 0;
        c0[4] = (byte) MAX_CHUNKS;
        System.arraycopy(frame, 0, c0, CHUNK_HDR_LEN, mid);

        int tail = frame.length - mid;
        byte[] c1 = new byte[CHUNK_HDR_LEN + tail];
        c1[0] = (byte) DGRAM_KIND_CHUNK;
        c1[1] = (byte) (id >>> 8);
        c1[2] = (byte) id;
        c1[3] = 1;
        c1[4] = (byte) MAX_CHUNKS;
        System.arraycopy(frame, mid, c1, CHUNK_HDR_LEN, tail);
        return new byte[][]{c0, c1};
    }

    /**
     * Ingests a single incoming QUIC DATAGRAM payload.
     */
    public DecodeResult decode(byte[] dgram, long nowMs) {
        if (dgram == null || dgram.length < 2) {
            return DecodeResult.DROPPED;
        }
        int kind = dgram[0] & 0xff;
        if (kind == DGRAM_KIND_SINGLE) {
            return DecodeResult.complete(Arrays.copyOfRange(dgram, SINGLE_HDR_LEN, dgram.length));
        }
        if (kind != DGRAM_KIND_CHUNK || dgram.length <= CHUNK_HDR_LEN) {
            return DecodeResult.DROPPED;
        }
        int frameId = ((dgram[1] & 0xff) << 8) | (dgram[2] & 0xff);
        int idx = dgram[3] & 0xff;
        int total = dgram[4] & 0xff;
        if (total != MAX_CHUNKS || idx >= MAX_CHUNKS) {
            return DecodeResult.DROPPED;
        }
        int sliceLen = dgram.length - CHUNK_HDR_LEN;
        if (sliceLen > MAX_REASM_FRAME_SIZE) {
            return DecodeResult.DROPPED;
        }

        ReasmEntry entry = reasm.get(frameId);
        if (entry != null && isExpired(entry, nowMs)) {
            reasm.remove(frameId);
            entry = null;
        }
        if (entry == null) {
            if (reasm.size() >= MAX_REASM_ENTRIES) {
                pruneExpired(nowMs);
                if (reasm.size() >= MAX_REASM_ENTRIES) {
                    Iterator<Integer> it = reasm.keySet().iterator();
                    if (it.hasNext()) {
                        it.next();
                        it.remove();
                    }
                }
            }
            entry = new ReasmEntry(nowMs);
            reasm.put(frameId, entry);
        }
        if (entry.chunks[idx] == null) {
            if (entry.totalSize + sliceLen > MAX_REASM_FRAME_SIZE) {
                reasm.remove(frameId);
                return DecodeResult.DROPPED;
            }
            entry.chunks[idx] = Arrays.copyOfRange(dgram, CHUNK_HDR_LEN, dgram.length);
            entry.received++;
            entry.totalSize += sliceLen;
        }
        if (entry.received < MAX_CHUNKS) {
            return DecodeResult.PENDING;
        }
        reasm.remove(frameId);
        byte[] out = new byte[entry.totalSize];
        int off = 0;
        for (byte[] chunk : entry.chunks) {
            System.arraycopy(chunk, 0, out, off, chunk.length);
            off += chunk.length;
        }
        return DecodeResult.complete(out);
    }

    int nextFrameId() {
        return (++nextFrameId) & 0xffff;
    }

    public int pendingReassemblyCount() {
        return reasm.size();
    }

    public void clear() {
        reasm.clear();
    }

    private static boolean isExpired(ReasmEntry entry, long nowMs) {
        return nowMs - entry.createdMs > REASM_TTL_MS;
    }

    private void pruneExpired(long nowMs) {
        Iterator<Map.Entry<Integer, ReasmEntry>> it = reasm.entrySet().iterator();
        while (it.hasNext()) {
            if (isExpired(it.next().getValue(), nowMs)) {
                it.remove();
            }
        }
    }
}
