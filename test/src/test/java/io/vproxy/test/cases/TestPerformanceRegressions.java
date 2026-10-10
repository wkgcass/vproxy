package io.vproxy.test.cases;

import io.vproxy.base.Config;
import io.vproxy.base.component.elgroup.EventLoopGroup;
import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.base.util.ByteArray;
import io.vproxy.base.util.ByteBufferEx;
import io.vproxy.base.util.RingBuffer;
import io.vproxy.base.util.Utils;
import io.vproxy.base.util.ringbuffer.AbstractUnwrapByteBufferRingBuffer;
import io.vproxy.vfd.ReadableByteStream;
import io.vproxy.base.util.Consts;
import io.vproxy.base.util.Network;
import io.vproxy.base.util.bytearray.ByteArrayBuilder;
import io.vproxy.base.util.bytearray.SimpleByteArray;
import io.vproxy.dns.DNSServer;
import io.vproxy.vfd.IPPort;
import io.vproxy.vfd.jdk.ChannelFDs;
import io.vproxy.vpacket.conntrack.tcp.TcpEntry;
import io.vproxy.vpacket.conntrack.tcp.TcpState;
import io.vproxy.vpacket.conntrack.tcp.TcpUtils;
import io.vproxy.vswitch.PacketBuffer;
import io.vproxy.vswitch.SwitchDelegate;
import io.vproxy.vswitch.VirtualNetwork;
import io.vproxy.vswitch.stack.fd.VSwitchFDContext;
import io.vproxy.vswitch.stack.fd.VSwitchFDs;
import io.vproxy.vswitch.stack.fd.VSwitchSocketFD;
import io.vproxy.vswitch.node.*;
import io.vproxy.vproxyx.websocks.AgentDNSServer;
import io.vproxy.vproxyx.websocks.ConfigLoader;
import io.vproxy.vproxyx.websocks.ConfigProcessor;
import org.junit.Test;

import java.lang.reflect.Method;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

public class TestPerformanceRegressions {
    @Test
    public void memorySegmentChecksumMatchesIndependentWordsAcrossLanesAndFragments() throws Exception {
        var random = new java.util.Random(0x5041434b45444cL);
        try (var arena = java.lang.foreign.Arena.ofConfined()) {
            byte[] bytes = new byte[65544];
            random.nextBytes(bytes);
            var nativeBytes = arena.allocate(bytes.length, 1);
            nativeBytes.copyFrom(java.lang.foreign.MemorySegment.ofArray(bytes));
            for (var segment : new java.lang.foreign.MemorySegment[]{
                java.lang.foreign.MemorySegment.ofArray(bytes), nativeBytes, nativeBytes.asReadOnly()}) {
                for (int offset = 0; offset < 8; ++offset) {
                    for (int length : new int[]{0, 1, 2, 3, 7, 8, 9, 15, 16, 17, 20, 40, 64, 1500, 65535}) {
                        for (int seed : new int[]{0, 0xffff, 0x1ffff}) {
                            int expected = referenceChecksumWords(bytes, offset, length, seed);
                            var array = ByteArray.from(segment.asSlice(offset, length));
                            assertEquals(length == 0 ? seed : expected,
                                Utils.calculateChecksumIntermediate(seed, array, length));
                            long state = (long) seed << 9;
                            int position = 0;
                            while (position < length) {
                                int n = Math.min(length - position, random.nextInt(17) + 1);
                                state = array.updateChecksum(state, position, n);
                                // A zero-length fragment must preserve the
                                // odd-byte state before the next real fragment.
                                state = array.updateChecksum(state, position + n, 0);
                                position += n;
                            }
                            long sum = state >> 9;
                            if ((state & 256) != 0) sum += (state & 255) << 8;
                            while (sum > 65535) sum = (sum & 65535) + (sum >>> 16);
                            assertEquals(expected, sum);
                        }
                    }
                }
            }
        }
    }

    private static int referenceChecksumWords(byte[] bytes, int offset, int length, int seed) {
        long sum = seed;
        for (int i = 0; i < length; i += 2) {
            sum += (bytes[offset + i] & 255) << 8;
            if (i + 1 < length) sum += bytes[offset + i + 1] & 255;
            sum = (sum & 65535) + (sum >>> 16);
        }
        while (sum > 65535) sum = (sum & 65535) + (sum >>> 16);
        return (int) sum;
    }

    @Test
    public void memorySegmentChecksumKeepsScopeAndThreadChecks() throws Exception {
        var arena = java.lang.foreign.Arena.ofConfined();
        var array = ByteArray.from(arena.allocate(32));
        var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        Thread worker = new Thread(() -> {
            try {
                array.updateChecksum(0, 0, 32);
            } catch (Throwable e) {
                failure.set(e);
            }
        });
        worker.start();
        worker.join(1000);
        assertFalse(worker.isAlive());
        assertTrue(failure.get() instanceof java.lang.WrongThreadException);
        arena.close();
        try {
            array.updateChecksum(0, 0, 32);
            fail("closed native scope must remain inaccessible");
        } catch (IllegalStateException expected) {
            // Both paths still use the standard checked MemorySegment access.
        }
    }

    @Test
    public void rotationsPreserveCapturedMutableRanges() {
        for (boolean prepend : new boolean[]{false, true}) {
            for (int leaves = 2; leaves <= 32; ++leaves) {
                for (int position = 0; position < leaves; ++position) {
                    var builder = new ByteArrayBuilder().append(77);
                    ByteArray bytes = ByteArray.allocate(0);
                    for (int i = 0; i < leaves; ++i) {
                        ByteArray leaf = i == position ? builder : ByteArray.from(i);
                        bytes = prepend ? leaf.concat(bytes) : bytes.concat(leaf);
                    }
                    String expected = bytes.toHexString();
                    builder.append(99);
                    for (int i = 0; i < 16; ++i) {
                        bytes = prepend ? ByteArray.from(42).concat(bytes) : bytes.concat(ByteArray.from(42));
                        expected = prepend ? "2a" + expected : expected + "2a";
                        assertEquals("leaves=" + leaves + " position=" + position, expected, bytes.toHexString());
                    }
                    builder.set(0, (byte) 88);
                    int index = prepend ? 16 + leaves - position - 1 : position;
                    assertEquals("captured bytes must remain shared", 88, bytes.uint8(index));
                }
            }
        }
    }

    @Test
    public void concatenationDoesNotRescanAllLeavesForDepth() {
        class CountingLeaf extends SimpleByteArray {
            static long depthReads;
            CountingLeaf() { super(new byte[]{1}); }
            @Override public int treeDepth() { ++depthReads; return 1; }
        }
        ByteArray bytes = new CountingLeaf();
        int count = 4096;
        for (int i = 1; i < count; ++i) bytes = bytes.concat(new CountingLeaf());
        assertEquals(count, bytes.length());
        assertTrue("leaf depth reads=" + CountingLeaf.depthReads, CountingLeaf.depthReads < count * 64L);
        assertTrue(bytes.treeDepth() <= 16);
    }

    @Test
    public void checksumMustNotOverflowAcrossSmallLeaves() {
        byte[] payload = new byte[131073];
        java.util.Arrays.fill(payload, (byte) 0xff);
        for (boolean memory : new boolean[]{false, true}) {
            ByteArray segmented = ByteArray.allocate(0);
            for (int offset = 0; offset < payload.length; offset += 997) {
                byte[] leaf = java.util.Arrays.copyOfRange(payload, offset, Math.min(payload.length, offset + 997));
                ByteArray value = memory
                    ? ByteArray.from(java.lang.foreign.MemorySegment.ofArray(leaf)) : ByteArray.from(leaf);
                segmented = segmented.concat(value);
            }
            for (int length : new int[]{65535, 65536, payload.length}) {
                for (int seed : new int[]{0, 65535}) {
                    // Independently fold after every network-order word.
                    int sum = seed;
                    for (int i = 0; i < length; i += 2) {
                        sum += (payload[i] & 255) << 8;
                        if (i + 1 < length) sum += payload[i + 1] & 255;
                        sum = (sum & 65535) + (sum >>> 16);
                    }
                    sum = (sum & 65535) + (sum >>> 16);
                    assertEquals("memory=" + memory + " length=" + length + " seed=" + seed,
                        sum, io.vproxy.base.util.Utils.calculateChecksumIntermediate(seed, segmented, length));
                }
            }
        }
    }
}
