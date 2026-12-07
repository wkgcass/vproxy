package io.vproxy.test.cases;

import io.vproxy.app.app.cmd.handle.resource.WebTransportHandle;
import io.vproxy.base.util.exception.XException;
import io.vproxy.vswitch.webtransport.WebTransportDatagramCodec;
import org.junit.Test;

import static org.junit.Assert.*;

public class TestWebTransportUnit {

    @Test
    public void datagramCodecSingleAndTwoChunkRoundTrip() {
        var codec = new WebTransportDatagramCodec();

        // Small / MSS-clamped frame fits in a single 0x00 datagram
        byte[] small = new byte[1146];
        for (int i = 0; i < small.length; ++i) small[i] = (byte) (i * 7 + 1);
        byte[][] single = codec.encode(small, 1180);
        assertNotNull(single);
        assertEquals(1, single.length);
        assertEquals(WebTransportDatagramCodec.DGRAM_KIND_SINGLE, single[0][0] & 0xff);
        assertEquals(1 + small.length, single[0].length);
        var singleDecoded = codec.decode(single[0], 1000);
        assertEquals(WebTransportDatagramCodec.DecodeStatus.COMPLETE, singleDecoded.status());
        assertArrayEquals(small, singleDecoded.frame());

        // Full 1500-MTU Ethernet frame (1514B) splits into 2 balanced 0x01 datagrams
        byte[] full = new byte[1514];
        for (int i = 0; i < full.length; ++i) full[i] = (byte) (i * 13 + 5);
        byte[][] chunks = codec.encode(full, 1180);
        assertNotNull(chunks);
        assertEquals(2, chunks.length);
        assertEquals(WebTransportDatagramCodec.DGRAM_KIND_CHUNK, chunks[0][0] & 0xff);
        assertEquals(WebTransportDatagramCodec.DGRAM_KIND_CHUNK, chunks[1][0] & 0xff);
        assertEquals(chunks[0][1], chunks[1][1]);
        assertEquals(chunks[0][2], chunks[1][2]);
        assertEquals(0, chunks[0][3] & 0xff);
        assertEquals(1, chunks[1][3] & 0xff);
        assertEquals(2, chunks[0][4] & 0xff);
        assertEquals(2, chunks[1][4] & 0xff);
        assertEquals(5 + 757, chunks[0].length);
        assertEquals(5 + 757, chunks[1].length);

        // Out-of-order reassembly (chunk 1 then duplicate chunk 1 then chunk 0)
        assertEquals(WebTransportDatagramCodec.DecodeStatus.PENDING, codec.decode(chunks[1], 1000).status());
        assertEquals(WebTransportDatagramCodec.DecodeStatus.PENDING, codec.decode(chunks[1], 1001).status());
        assertEquals(1, codec.pendingReassemblyCount());
        var reassembled = codec.decode(chunks[0], 1005);
        assertEquals(WebTransportDatagramCodec.DecodeStatus.COMPLETE, reassembled.status());
        assertArrayEquals(full, reassembled.frame());
        assertEquals(0, codec.pendingReassemblyCount());

        // TTL expiry discards stale first chunk
        assertEquals(WebTransportDatagramCodec.DecodeStatus.PENDING, codec.decode(chunks[0], 2000).status());
        assertEquals(WebTransportDatagramCodec.DecodeStatus.PENDING, codec.decode(chunks[1], 2500).status());
        assertEquals(1, codec.pendingReassemblyCount());
        codec.clear();
        assertEquals(0, codec.pendingReassemblyCount());

        // Invalid headers and >2 chunk frames are rejected/dropped
        assertEquals(WebTransportDatagramCodec.DecodeStatus.DROPPED,
            codec.decode(new byte[]{0x01, 0, 1, 0, 3, 0x55}, 3000).status());
        assertEquals(WebTransportDatagramCodec.DecodeStatus.DROPPED,
            codec.decode(new byte[]{0x01, 0, 1, 2, 2, 0x55}, 3000).status());
        assertNull(codec.encode(new byte[2500], 1180));
    }

    @Test
    public void handleValidation() throws Exception {
        WebTransportHandle.checkBind("0.0.0.0:4433");
        WebTransportHandle.checkBind("[::]:4433");
        WebTransportHandle.checkTimeout("5000");
        WebTransportHandle.checkTimeout("60000");

        try {
            WebTransportHandle.checkBind("sock:/tmp/a.sock");
            fail("uds bind should fail");
        } catch (XException ignore) {
        }
        try {
            WebTransportHandle.checkBind("0.0.0.0:0");
            fail("port 0 bind should fail");
        } catch (XException ignore) {
        }
        try {
            WebTransportHandle.checkTimeout("1000");
            fail("timeout < 5000 should fail");
        } catch (XException ignore) {
        }
    }
}
