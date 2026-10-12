package io.vproxy.test.cases;

import io.vproxy.base.connection.Connection;
import io.vproxy.base.connection.ConnectionOpts;
import io.vproxy.base.util.ByteBufferEx;
import io.vproxy.base.util.RingBuffer;
import io.vproxy.base.util.RingBufferETHandler;
import io.vproxy.base.util.ringbuffer.*;
import io.vproxy.vfd.ReadableByteStream;
import io.vproxy.vfd.WritableByteStream;
import io.vproxy.vswitch.stack.fd.*;
import org.junit.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Set;

import static org.junit.Assert.*;

public class TestRingBufferHandlerLifecycle {
    static class Handler implements RingBufferETHandler {
        public void readableET() { }
        public void writableET() { }
    }

    private static void failingNotification(RingBuffer ring, boolean readable) throws Exception {
        var failure = new IllegalStateException("callback fixture");
        var replacement = new Handler();
        var throwing = new Handler() {
            private void failCallback() {
                ring.removeHandler(this);
                ring.addHandler(replacement);
                throw failure;
            }
            public void readableET() { if (readable) failCallback(); }
            public void writableET() { if (!readable) failCallback(); }
        };
        ring.addHandler(throwing);
        try {
            ring.storeBytesFrom(ByteBuffer.wrap(new byte[]{7}));
            fail("callback exception must propagate unchanged");
        } catch (IllegalStateException expected) { assertSame(failure, expected); }
        assertEquals(Set.of(replacement), ring.getHandlers());
        var field = (ring instanceof SimpleRingBuffer ? SimpleRingBuffer.class : AbstractRingBuffer.class).getDeclaredField("operating");
        field.setAccessible(true);
        assertFalse("failed callback must end its transaction", field.getBoolean(ring));
    }

    @Test
    public void simpleCallbackFailureStillCompletesDeferredMutations() throws Exception {
        var ring = RingBuffer.allocate(8);
        try { failingNotification(ring, true); } finally { ring.clean(); }
    }

    @Test
    public void wrapCallbackFailureStillCompletesDeferredMutations() throws Exception {
        var ring = new AbstractWrapByteBufferRingBuffer(RingBuffer.allocate(8)) {
            { transferring = true; }
            protected void handlePlainBuffer(ByteBufferEx input, boolean[] errored, IOException[] ex) {
                if (input.position() == input.limit()) return;
                var output = ByteBuffer.allocate(input.limit() - input.position());
                output.put(input.realBuffer()).flip();
                recordIntermediateBuffer(output);
            }
        };
        try { failingNotification(ring, true); } finally { ring.clean(); }
    }

    @Test
    public void unwrapCallbackFailureStillCompletesDeferredMutations() throws Exception {
        var ring = new AbstractUnwrapByteBufferRingBuffer(RingBuffer.allocate(8)) {
            protected void handleEncryptedBuffer(ByteBufferEx input, boolean[] underflow, boolean[] errored, IOException[] ex) {
                var output = ByteBuffer.allocate(input.limit() - input.position());
                output.put(input.realBuffer()).flip();
                recordIntermediateBuffer(output);
            }
        };
        try { failingNotification(ring, false); } finally { ring.clean(); }
    }
}
