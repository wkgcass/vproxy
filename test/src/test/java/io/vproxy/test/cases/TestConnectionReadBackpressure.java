package io.vproxy.test.cases;

import io.vproxy.base.Config;
import io.vproxy.base.connection.*;
import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.base.util.ByteArray;
import io.vproxy.base.util.ByteBufferEx;
import io.vproxy.base.util.RingBuffer;
import io.vproxy.base.util.RingBufferETHandler;
import io.vproxy.base.util.nio.ByteArrayChannel;
import io.vproxy.base.util.ringbuffer.AbstractUnwrapByteBufferRingBuffer;
import io.vproxy.base.util.ringbuffer.AbstractWrapByteBufferRingBuffer;
import io.vproxy.base.util.ringbuffer.ByteBufferRingBuffer;
import io.vproxy.vfd.Event;
import io.vproxy.vfd.EventSet;
import io.vproxy.test.tool.TestClockFDs;
import io.vproxy.test.tool.TestConnectionInput;
import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import static org.junit.Assert.*;

public class TestConnectionReadBackpressure {
    static final byte[] PREFIX = {0, 1, 2, 3, 4, 5, 6, 7};
    static final byte[] OUTPUT = {-1, -2, -3};
    static class Decoder extends AbstractUnwrapByteBufferRingBuffer {
        Decoder(ByteBufferRingBuffer plain) { super(plain); }
        void bufferEncoded() throws IOException {
            encryptedBufferForInput.storeBytesFrom(ByteArrayChannel.fromFull(PREFIX));
        }
        void decodeBuffered() { generalUnwrap(); }
        protected void handleEncryptedBuffer(ByteBufferEx in, boolean[] underflow,
                                             boolean[] errored, IOException[] error) {
            var bytes = ByteBuffer.allocate(in.limit() - in.position());
            bytes.put(in.realBuffer()).flip();
            recordIntermediateBuffer(bytes);
        }
    }

    @Test
    public void drainingStillNotifiesWritableAndDeliversEofWhenCallbacksThrow() throws Exception {
        var plain = RingBuffer.allocate(PREFIX.length);
        var decoder = new Decoder(plain);
        var drainedFailure = new IllegalStateException("drained");
        var writableFailure = new AssertionError("writable");
        int[] plainWritable = {0};
        try {
            plain.storeBytesFrom(ByteArrayChannel.fromFull(PREFIX));
            assertEquals(0, decoder.storeBytesFrom(buf -> -1));
            decoder.addHandler(new RingBufferETHandler() {
                public void readableET() {}
                public void drainedET() { throw drainedFailure; }
                public void writableET() { throw writableFailure; }
            });
            plain.addHandler(new RingBufferETHandler() {
                public void readableET() {}
                public void writableET() { ++plainWritable[0]; }
            });

            var received = new byte[PREFIX.length];
            try {
                plain.writeTo(ByteArrayChannel.fromEmpty(received));
                fail("expected callback failure");
            } catch (IllegalStateException e) {
                assertSame(drainedFailure, e);
                assertArrayEquals(new Throwable[]{writableFailure}, e.getSuppressed());
            }
            assertArrayEquals(PREFIX, received);
            assertEquals(1, plainWritable[0]);
            assertEquals(-1, decoder.storeBytesFrom(buf -> -1));
        } finally {
            decoder.clean();
        }
    }

    static class Fixture implements AutoCloseable {
        final long timestamp = Config.currentTimestamp;
        final TestClockFDs clock = new TestClockFDs();
        final SelectorEventLoop loop = SelectorEventLoop.open(clock);
        final NetEventLoop net = new NetEventLoop(loop);
        final ByteArrayOutputStream received = new ByteArrayOutputStream();
        final ByteArrayOutputStream written = new ByteArrayOutputStream();
        final ByteBufferRingBuffer plain = RingBuffer.allocate(PREFIX.length);
        final Decoder decoder;
        final RingBuffer in;
        final TestConnectionInput input;
        final Connection conn;
        int readable, remoteClosed, exceptions, connected;
        IOException lastException;
        boolean completedConnect;
        boolean holdPlaintext;
        Fixture(boolean wrapped, boolean connecting, boolean pendingOutput) throws Exception {
            this(wrapped, connecting, pendingOutput, false);
        }
        Fixture(boolean wrapped, boolean connecting, boolean pendingOutput, boolean rejectReadBeforeConnect) throws Exception {
            // Registration on a stopped loop can run immediately. Use the
            // fixture clock before creating its idle timeout, not wall time.
            Config.currentTimestamp = clock.currentTimeMillis();
            loop.setBeforePoll(() -> 0);
            decoder = wrapped ? new Decoder(plain) : null;
            in = wrapped ? decoder : plain;
            input = new TestConnectionInput(loop, clock, 37) {
                public boolean isConnected() { return !connecting || completedConnect; }
                public boolean finishConnect() { completedConnect = true; return true; }
                public void onRegister() {
                    super.onRegister();
                    loop.selector.registerVirtualWritable(this);
                    if (rejectReadBeforeConnect) loop.selector.registerVirtualReadable(this);
                }
                public void onRemove() {
                    super.onRemove();
                    loop.selector.removeVirtualWritable(this);
                    if (rejectReadBeforeConnect) loop.selector.removeVirtualReadable(this);
                }
                public int read(ByteBuffer dst) throws IOException {
                    if (rejectReadBeforeConnect && !completedConnect) {
                        throw new IOException("not connected");
                    }
                    return super.read(dst);
                }
                public int write(ByteBuffer src) {
                    int n = src.remaining();
                    while (src.hasRemaining()) written.write(src.get());
                    return n;
                }
            };
            var out = RingBuffer.allocate(8);
            var handler = new ConnectableConnectionHandler() {
                public void connected(ConnectableConnectionHandlerContext ctx) {
                    ++connected;
                    try {
                        fillInput();
                        if (pendingOutput) ctx.connection.runNoQuickWrite(c ->
                            c.getOutBuffer().storeBytesFrom(ByteArrayChannel.fromFull(OUTPUT)));
                    } catch (IOException e) { throw new AssertionError(e); }
                }
                public void readable(ConnectionHandlerContext ctx) {
                    ++readable;
                    if (!holdPlaintext) drainInput();
                }
                public void writable(ConnectionHandlerContext ctx) { }
                public void remoteClosed(ConnectionHandlerContext ctx) { ++remoteClosed; }
                public void exception(ConnectionHandlerContext ctx, IOException e) { ++exceptions; lastException = e; }
                public void closed(ConnectionHandlerContext ctx) { }
                public void removed(ConnectionHandlerContext ctx) { }
            };
            if (connecting) {
                conn = ConnectableConnection.wrap(input, input.getRemoteAddress(),
                    new ConnectionOpts().setTimeout(60_000), in, out);
                net.addConnectableConnection((ConnectableConnection) conn, null, handler);
            } else {
                conn = Connection.wrap(input, new ConnectionOpts().setTimeout(60_000), in, out);
                if (pendingOutput) out.storeBytesFrom(ByteArrayChannel.fromFull(OUTPUT));
                net.addConnection(conn, null, handler);
            }
        }
        void fillInput() throws IOException {
            if (decoder == null) plain.storeBytesFrom(ByteArrayChannel.fromFull(PREFIX));
            else decoder.bufferEncoded();
            assertEquals(0, in.free());
        }
        void drainInput() {
            try {
                in.writeTo(src -> {
                    int n = src.remaining();
                    while (src.hasRemaining()) received.write(src.get());
                    return n;
                });
            } catch (IOException e) { throw new AssertionError(e); }
        }
        void releaseInput() {
            if (decoder != null) decoder.decodeBuffered();
            drainInput();
            assertTrue("free-space edge re-arms READ", loop.getOps(input).have(Event.READABLE));
        }
        void finish() throws Exception {
            for (int i = 0; i < 128 && remoteClosed == 0; ++i) loop.onePoll();
            assertEquals(1, remoteClosed); assertEquals(0, exceptions);
            assertArrayEquals(ByteArray.from(PREFIX).concat(ByteArray.from(input.payload)).toJavaArray(), received.toByteArray());
            int reads = input.reads;
            for (int i = 0; i < 3; ++i) loop.onePoll();
            assertEquals("EOF does not spin", reads, input.reads); assertEquals(1, remoteClosed);
        }
        public void close() throws Exception {
            conn.close(); loop.close(); Config.currentTimestamp = timestamp;
        }
    }
    @Test public void stagedPlaintextHonorsTheWriteLimitAfterEof() throws Exception {
        try (var f = new Fixture(true, false, false)) {
            f.holdPlaintext = true;
            f.loop.onePoll();
            while (f.received.size() < f.input.total) {
                assertEquals(1, f.decoder.writeTo(src -> {
                    int length = src.remaining();
                    while (src.hasRemaining()) f.received.write(src.get());
                    return length;
                }, 1));
            }
            assertArrayEquals(f.input.payload, f.received.toByteArray());
            f.loop.onePoll();
            assertEquals(1, f.remoteClosed);
        }
    }

    @Test public void terminalReadInterestFollowsSharedPlaintextDrain() throws Exception {
        for (boolean reset : new boolean[]{false, true}) {
            try (var f = new Fixture(true, false, false)) {
                f.holdPlaintext = true;
                if (reset) f.input.errorAt = f.input.total;
                f.loop.onePoll();
                for (int remaining = f.input.total; remaining > 1; --remaining) {
                    assertFalse(f.loop.getOps(f.input).have(Event.READABLE));
                    assertEquals(1, f.plain.discardBytes(1));
                }
                for (int i = 0; i < 8; i++) f.loop.onePoll();
                assertFalse(f.loop.getOps(f.input).have(Event.READABLE));
                assertEquals(0, f.remoteClosed + f.exceptions);
                assertEquals(1, f.plain.discardBytes(1));
                assertTrue(f.loop.getOps(f.input).have(Event.READABLE));
                f.loop.onePoll();
                if (reset) assertSame(f.input.error, f.lastException);
                else assertEquals(1, f.remoteClosed);
                assertEquals(1, f.remoteClosed + f.exceptions);
            }
        }
    }

    @Test public void aliasedFullInputSuspendsReadUntilConsumerMakesSpace() throws Exception {
        try (var f = new Fixture(false, false, false)) {
            // Public/shared input is filled after registration, with stale READ interest.
            f.fillInput(); f.loop.onePoll();
            assertFalse("full ring must not stay level-triggered", f.loop.getOps(f.input).have(Event.READABLE));
            assertEquals(0, f.input.reads); assertEquals(0, f.readable);
            for (int i = 0; i < 8; ++i) f.loop.onePoll();
            assertEquals(PREFIX.length, f.in.used()); assertEquals(0, f.remoteClosed);
            f.releaseInput(); f.finish();
        }
    }
    @Test public void decoderInputSuspendsAndResumesWithoutLosingStagedBytes() throws Exception {
        try (var f = new Fixture(true, false, false)) {
            f.fillInput(); f.loop.onePoll();
            assertFalse(f.loop.getOps(f.input).have(Event.READABLE)); assertEquals(0, f.input.reads);
            f.releaseInput(); f.finish();
        }
    }
    @Test public void removingReadInterestKeepsAlreadySelectedWriteProgress() throws Exception {
        try (var f = new Fixture(false, false, true)) {
            f.fillInput(); assertEquals(EventSet.readwrite(), f.loop.getOps(f.input)); f.loop.onePoll();
            assertFalse(f.loop.getOps(f.input).have(Event.READABLE));
            assertArrayEquals(OUTPUT, f.written.toByteArray()); assertEquals(0, f.conn.getOutBuffer().used());
            f.releaseInput(); f.finish();
        }
    }
    @Test public void connectingCallbackCannotEnableReadOnAnAlreadyFullRing() throws Exception {
        try (var f = new Fixture(false, true, true)) {
            f.loop.onePoll(); assertEquals(1, f.connected);
            assertFalse("connected callback filled input", f.loop.getOps(f.input).have(Event.READABLE));
            assertTrue("pending output still gets writable", f.loop.getOps(f.input).have(Event.WRITABLE));
            f.loop.onePoll(); assertArrayEquals(OUTPUT, f.written.toByteArray()); f.releaseInput(); f.finish();
        }
    }
    @Test public void blockedSelectedReadDoesNotPostponeIdleTimeout() throws Exception {
        try (var f = new Fixture(false, false, false)) {
            f.fillInput(); f.loop.onePoll();
            f.clock.nanos = 59_000_000_000L;
            f.loop.addOps(f.input, EventSet.read());
            f.loop.onePoll();
            assertEquals(0, f.input.reads);
            f.clock.nanos = 60_000_000_000L;
            f.loop.onePoll();
            assertEquals("no transport progress must not reset timeout", 1, f.exceptions);
            assertTrue(f.lastException instanceof java.net.SocketTimeoutException);
            assertEquals(0, f.remoteClosed);
        }
    }
    @Test public void initialConnectCompletesBeforeSimultaneousRead() throws Exception {
        try (var f = new Fixture(false, true, false, true)) {
            f.loop.onePoll();
            assertEquals(1, f.connected);
            assertEquals(0, f.exceptions);
            assertTrue(f.completedConnect);
            assertFalse(f.conn.isClosed());
        }
    }
    @Test public void removedChannelInConnectedSkipsSameRoundReadable() throws Exception {
        try (var f = new Fixture(false, true, false, false)) {
            var readCount = new int[]{0};
            var connectedCount = new int[]{0};
            io.vproxy.vfd.SocketFD fd = new TestConnectionInput(f.loop, f.clock, 16) {
                public boolean isConnected() { return false; }
                public boolean finishConnect() { return true; }
                public void onRegister() {
                    super.onRegister();
                    f.loop.selector.registerVirtualWritable(this);
                    f.loop.selector.registerVirtualReadable(this);
                }
                public void onRemove() {
                    super.onRemove();
                    f.loop.selector.removeVirtualWritable(this);
                    f.loop.selector.removeVirtualReadable(this);
                }
            };
            f.loop.add(fd, EventSet.readwrite(), null, new io.vproxy.base.selector.Handler<>() {
                public void accept(io.vproxy.base.selector.HandlerContext<io.vproxy.vfd.SocketFD> ctx) {}
                public void connected(io.vproxy.base.selector.HandlerContext<io.vproxy.vfd.SocketFD> ctx) {
                    ++connectedCount[0];
                    ctx.remove();
                }
                public void readable(io.vproxy.base.selector.HandlerContext<io.vproxy.vfd.SocketFD> ctx) {
                    ++readCount[0];
                }
                public void writable(io.vproxy.base.selector.HandlerContext<io.vproxy.vfd.SocketFD> ctx) {}
                public void removed(io.vproxy.base.selector.HandlerContext<io.vproxy.vfd.SocketFD> ctx) {}
            });
            f.loop.onePoll();
            assertEquals(1, connectedCount[0]);
            assertEquals("detached channel must not receive readable in the same round", 0, readCount[0]);
            fd.close();
        }
    }
    @Test public void successfulConnectUsesIdleDeadlineWhenConnectTimerRunsLate() throws Exception {
        try (var f = new Fixture(false, true, false)) {
            f.clock.nanos = 5_000_000_000L;
            f.loop.onePoll();
            assertEquals(1, f.connected);
            // The timer armed at registration still has its original 15s
            // connect deadline. Deliver it late, after connect has succeeded.
            f.clock.nanos = 20_001_000_000L;
            f.loop.onePoll();
            f.loop.onePoll();
            assertEquals("an established connection uses its 60s idle timeout", 0, f.exceptions);
            assertFalse(f.conn.isClosed());
            f.clock.nanos = 65_001_000_000L;
            f.loop.onePoll();
            assertEquals("the established idle deadline is still enforced", 1, f.exceptions);
            assertTrue(f.lastException instanceof java.net.SocketTimeoutException);
        }
    }

    @Test
    public void underflowEncryptedBufferIsNotReDecodedOnPerBytePlaintextDrain() throws Exception {
        int[] decodeCalls = {0};
        var plain = RingBuffer.allocate(8);
        var decoder = new AbstractUnwrapByteBufferRingBuffer(plain) {
            @Override
            protected void handleEncryptedBuffer(ByteBufferEx in, boolean[] underflow,
                                                 boolean[] errored, IOException[] error) {
                ++decodeCalls[0];
                int remaining = in.limit() - in.position();
                if (remaining < 4) {
                    underflow[0] = true;
                    return;
                }
                var out = ByteBuffer.allocate(20);
                for (int i = 0; i < 4; ++i) {
                    byte b = in.realBuffer().get();
                    for (int j = 0; j < 5; ++j) {
                        out.put(b);
                    }
                }
                out.flip();
                recordIntermediateBuffer(out);
            }
        };
        try {
            // 4 bytes produce 20 bytes plaintext (fills 8-byte plain + 12 bytes intermediate),
            // leaving 2 trailing encrypted bytes that underflow (once before defragment, once after).
            assertEquals(6, decoder.storeBytesFrom(ByteArrayChannel.fromFull(new byte[]{1, 2, 3, 4, 5, 6})));
            int callsAfterUnderflow = decodeCalls[0];
            assertEquals(3, callsAfterUnderflow);

            var out = new ByteArrayOutputStream();
            var single = new byte[1];
            var chnl = ByteArrayChannel.fromEmpty(single);
            for (int i = 0; i < 20; ++i) {
                chnl.reset();
                assertEquals(1, decoder.writeTo(chnl));
                out.write(single[0]);
            }
            assertEquals(20, out.size());
            assertEquals("must not re-invoke decoder while encrypted buffer has no new bytes", callsAfterUnderflow, decodeCalls[0]);

            // Arriving 2 more encrypted bytes completes the second 4-byte frame.
            assertEquals(2, decoder.storeBytesFrom(ByteArrayChannel.fromFull(new byte[]{7, 8})));
            assertEquals(callsAfterUnderflow + 1, decodeCalls[0]);
            assertEquals(8, decoder.used());
        } finally {
            decoder.clean();
        }
    }

    @Test
    public void unwrapFlushesIntermediateImmediatelyWhenItFitsPlainBufferBelowWatermark() throws Exception {
        var plain = RingBuffer.allocate(16);
        var decoder = new AbstractUnwrapByteBufferRingBuffer(plain) {
            @Override
            protected void handleEncryptedBuffer(ByteBufferEx in, boolean[] underflow,
                                                 boolean[] errored, IOException[] error) {
                int remaining = in.limit() - in.position();
                var out = ByteBuffer.allocate(remaining);
                out.put(in.realBuffer()).flip();
                recordIntermediateBuffer(out);
            }

            int stagedCount() {
                return intermediateBufferCount();
            }
        };
        try {
            // 16 bytes fill plainBuffer (cap=16), 2 more bytes stay in intermediateBuffers (< cap/2 = 8).
            assertEquals(16, decoder.storeBytesFrom(ByteArrayChannel.fromFull(new byte[16])));
            assertEquals(2, decoder.storeBytesFrom(ByteArrayChannel.fromFull(new byte[]{10, 20})));
            assertEquals(16, decoder.used());
            assertEquals(1, decoder.stagedCount());

            // Reading 1 byte leaves free=1 < 2: intermediateBuffers does not fit yet and free < cap/2, so stay staged.
            assertEquals(1, decoder.writeTo(ByteArrayChannel.fromEmpty(new byte[1])));
            assertEquals(15, decoder.used());
            assertEquals(1, decoder.stagedCount());

            // Reading 1 more byte makes free=2 == staged(2) (< cap/2 = 8): must flush completely regardless of watermark.
            assertEquals(1, decoder.writeTo(ByteArrayChannel.fromEmpty(new byte[1])));
            assertEquals(16, decoder.used());
            assertEquals(0, decoder.stagedCount());
        } finally {
            decoder.clean();
        }
    }

    @Test
    public void wrapAvoidsPerByteFlushAndFlushesImmediatelyWhenIntermediateFitsEncryptedBuffer() throws Exception {
        int[] wrapCalls = {0};
        var plain = RingBuffer.allocate(16);
        var encoder = new AbstractWrapByteBufferRingBuffer(plain) {
            {
                transferring = true;
            }

            @Override
            protected void handlePlainBuffer(ByteBufferEx in, boolean[] errored, IOException[] error) {
                ++wrapCalls[0];
                int remaining = in.limit() - in.position();
                if (remaining == 0) {
                    return;
                }
                var out = ByteBuffer.allocate(remaining);
                out.put(in.realBuffer()).flip();
                recordIntermediateBuffer(out);
            }

            int stagedCount() {
                return intermediateBufferCount();
            }
        };
        try {
            // Fill 16-byte encrypted output buffer, then stage 3 more bytes in intermediateBuffers (< cap/2 = 8).
            assertEquals(16, encoder.storeBytesFrom(ByteArrayChannel.fromFull(new byte[16])));
            assertEquals(3, encoder.storeBytesFrom(ByteArrayChannel.fromFull(new byte[]{1, 2, 3})));
            assertEquals(16, encoder.used());
            assertEquals(1, encoder.stagedCount());
            int callsAfterStage = wrapCalls[0];

            // Writing 1 byte (free=1 < 3 and < cap/2) must NOT trigger generalWrap().
            assertEquals(1, encoder.writeTo(ByteArrayChannel.fromEmpty(new byte[1]), 1));
            assertEquals(15, encoder.used());
            assertEquals(1, encoder.stagedCount());
            assertEquals(callsAfterStage, wrapCalls[0]);

            // Writing 1 more byte (free=2 < 3 and < cap/2) still must NOT trigger generalWrap().
            assertEquals(1, encoder.writeTo(ByteArrayChannel.fromEmpty(new byte[1]), 1));
            assertEquals(14, encoder.used());
            assertEquals(1, encoder.stagedCount());
            assertEquals(callsAfterStage, wrapCalls[0]);

            // Writing 1 more byte (free=3 == staged(3), still < cap/2 = 8) MUST flush intermediateBuffers completely.
            assertEquals(1, encoder.writeTo(ByteArrayChannel.fromEmpty(new byte[1]), 1));
            assertEquals(16, encoder.used());
            assertEquals(0, encoder.stagedCount());
            assertEquals(callsAfterStage + 1, wrapCalls[0]);
        } finally {
            encoder.clean();
        }
    }
}
