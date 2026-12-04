package io.vproxy.quiche;

import io.vproxy.pni.*;
import io.vproxy.pni.hack.*;
import io.vproxy.pni.array.*;
import java.lang.foreign.*;
import java.lang.invoke.*;
import java.nio.ByteBuffer;
import io.vproxy.pni.graal.*;
import org.graalvm.nativeimage.*;
import org.graalvm.nativeimage.c.function.*;
import org.graalvm.nativeimage.c.type.VoidPointer;
import org.graalvm.word.WordFactory;

public class QuicheH3Conn extends AbstractNativeObject implements NativeObject {
    public static final MemoryLayout LAYOUT = MemoryLayout.structLayout(

    );
    public final MemorySegment MEMORY;

    @Override
    public MemorySegment MEMORY() {
        return MEMORY;
    }

    public QuicheH3Conn(MemorySegment MEMORY) {
        MEMORY = MEMORY.reinterpret(LAYOUT.byteSize());
        this.MEMORY = MEMORY;
        long OFFSET = 0;
    }

    public QuicheH3Conn(Allocator ALLOCATOR) {
        this(ALLOCATOR.allocate(LAYOUT));
    }

    private static final MethodHandle freeMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_h3_conn_free", MemorySegment.class /* self */);

    public void free(PNIEnv ENV) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) freeMH.invokeExact(ENV.MEMORY, MEMORY);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
    }

    private static final MethodHandle pollMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_h3_conn_poll", MemorySegment.class /* self */, io.vproxy.quiche.QuicheConn.LAYOUT.getClass() /* quic */, MemorySegment.class /* event */);

    public long poll(PNIEnv ENV, io.vproxy.quiche.QuicheConn quic, LongArray event) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) pollMH.invokeExact(ENV.MEMORY, MEMORY, (MemorySegment) (quic == null ? MemorySegment.NULL : quic.MEMORY), (MemorySegment) (event == null ? MemorySegment.NULL : event.MEMORY));
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle sendRequestMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_h3_send_request_packed", MemorySegment.class /* self */, io.vproxy.quiche.QuicheConn.LAYOUT.getClass() /* quic */, ByteBuffer.class /* headers */, int.class /* off */, int.class /* len */, int.class /* count */, boolean.class /* fin */);

    public long sendRequest(PNIEnv ENV, io.vproxy.quiche.QuicheConn quic, ByteBuffer headers, int off, int len, int count, boolean fin) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) sendRequestMH.invokeExact(ENV.MEMORY, MEMORY, (MemorySegment) (quic == null ? MemorySegment.NULL : quic.MEMORY), PanamaUtils.format(headers), off, len, count, fin);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle sendResponseMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_h3_send_response_packed", MemorySegment.class /* self */, io.vproxy.quiche.QuicheConn.LAYOUT.getClass() /* quic */, long.class /* streamId */, ByteBuffer.class /* headers */, int.class /* off */, int.class /* len */, int.class /* count */, boolean.class /* fin */);

    public int sendResponse(PNIEnv ENV, io.vproxy.quiche.QuicheConn quic, long streamId, ByteBuffer headers, int off, int len, int count, boolean fin) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) sendResponseMH.invokeExact(ENV.MEMORY, MEMORY, (MemorySegment) (quic == null ? MemorySegment.NULL : quic.MEMORY), streamId, PanamaUtils.format(headers), off, len, count, fin);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnInt();
    }

    private static final MethodHandle sendBodyMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_h3_send_body", MemorySegment.class /* self */, io.vproxy.quiche.QuicheConn.LAYOUT.getClass() /* quic */, long.class /* streamId */, ByteBuffer.class /* body */, int.class /* off */, int.class /* len */, boolean.class /* fin */);

    public long sendBody(PNIEnv ENV, io.vproxy.quiche.QuicheConn quic, long streamId, ByteBuffer body, int off, int len, boolean fin) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) sendBodyMH.invokeExact(ENV.MEMORY, MEMORY, (MemorySegment) (quic == null ? MemorySegment.NULL : quic.MEMORY), streamId, PanamaUtils.format(body), off, len, fin);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle receiveBodyMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_h3_recv_body", MemorySegment.class /* self */, io.vproxy.quiche.QuicheConn.LAYOUT.getClass() /* quic */, long.class /* streamId */, ByteBuffer.class /* out */, int.class /* off */, int.class /* cap */);

    public long receiveBody(PNIEnv ENV, io.vproxy.quiche.QuicheConn quic, long streamId, ByteBuffer out, int off, int cap) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) receiveBodyMH.invokeExact(ENV.MEMORY, MEMORY, (MemorySegment) (quic == null ? MemorySegment.NULL : quic.MEMORY), streamId, PanamaUtils.format(out), off, cap);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle sendGoAwayMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_h3_send_goaway", MemorySegment.class /* self */, io.vproxy.quiche.QuicheConn.LAYOUT.getClass() /* quic */, long.class /* id */);

    public int sendGoAway(PNIEnv ENV, io.vproxy.quiche.QuicheConn quic, long id) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) sendGoAwayMH.invokeExact(ENV.MEMORY, MEMORY, (MemorySegment) (quic == null ? MemorySegment.NULL : quic.MEMORY), id);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnInt();
    }

    private static final MethodHandle sendPriorityUpdateMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_h3_send_priority_update", MemorySegment.class /* self */, io.vproxy.quiche.QuicheConn.LAYOUT.getClass() /* quic */, long.class /* streamId */, byte.class /* urgency */, boolean.class /* incremental */);

    public int sendPriorityUpdate(PNIEnv ENV, io.vproxy.quiche.QuicheConn quic, long streamId, byte urgency, boolean incremental) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) sendPriorityUpdateMH.invokeExact(ENV.MEMORY, MEMORY, (MemorySegment) (quic == null ? MemorySegment.NULL : quic.MEMORY), streamId, urgency, incremental);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnInt();
    }

    private static final MethodHandle takeLastPriorityUpdateMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_h3_take_last_priority_update", MemorySegment.class /* self */, long.class /* streamId */, ByteBuffer.class /* out */, int.class /* off */, int.class /* cap */, MemorySegment.class /* used */);

    public int takeLastPriorityUpdate(PNIEnv ENV, long streamId, ByteBuffer out, int off, int cap, IntArray used) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) takeLastPriorityUpdateMH.invokeExact(ENV.MEMORY, MEMORY, streamId, PanamaUtils.format(out), off, cap, (MemorySegment) (used == null ? MemorySegment.NULL : used.MEMORY));
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnInt();
    }

    private static final MethodHandle datagramEnabledByPeerMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_h3_dgram_enabled_by_peer", MemorySegment.class /* self */, io.vproxy.quiche.QuicheConn.LAYOUT.getClass() /* quic */);

    public boolean datagramEnabledByPeer(PNIEnv ENV, io.vproxy.quiche.QuicheConn quic) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) datagramEnabledByPeerMH.invokeExact(ENV.MEMORY, MEMORY, (MemorySegment) (quic == null ? MemorySegment.NULL : quic.MEMORY));
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnBool();
    }

    @Override
    public void toString(StringBuilder SB, int INDENT, java.util.Set<NativeObjectTuple> VISITED, boolean CORRUPTED_MEMORY) {
        if (!VISITED.add(new NativeObjectTuple(this))) {
            SB.append("<...>@").append(Long.toString(MEMORY.address(), 16));
            return;
        }
        SB.append("QuicheH3Conn{\n");
        SB.append(" ".repeat(INDENT)).append("}@").append(Long.toString(MEMORY.address(), 16));
    }

    public static class Array extends RefArray<QuicheH3Conn> {
        public Array(MemorySegment buf) {
            super(buf, QuicheH3Conn.LAYOUT);
        }

        public Array(Allocator allocator, long len) {
            super(allocator, QuicheH3Conn.LAYOUT, len);
        }

        public Array(PNIBuf buf) {
            super(buf, QuicheH3Conn.LAYOUT);
        }

        @Override
        protected void elementToString(io.vproxy.quiche.QuicheH3Conn ELEM, StringBuilder SB, int INDENT, java.util.Set<NativeObjectTuple> VISITED, boolean CORRUPTED_MEMORY) {
            ELEM.toString(SB, INDENT, VISITED, CORRUPTED_MEMORY);
        }

        @Override
        protected String toStringTypeName() {
            return "QuicheH3Conn.Array";
        }

        @Override
        protected QuicheH3Conn construct(MemorySegment seg) {
            return new QuicheH3Conn(seg);
        }

        @Override
        protected MemorySegment getSegment(QuicheH3Conn value) {
            return value.MEMORY;
        }
    }

    public static class Func extends PNIFunc<QuicheH3Conn> {
        private Func(io.vproxy.pni.CallSite<QuicheH3Conn> func) {
            super(func);
        }

        private Func(io.vproxy.pni.CallSite<QuicheH3Conn> func, Options opts) {
            super(func, opts);
        }

        private Func(MemorySegment MEMORY) {
            super(MEMORY);
        }

        public static Func of(io.vproxy.pni.CallSite<QuicheH3Conn> func) {
            return new Func(func);
        }

        public static Func of(io.vproxy.pni.CallSite<QuicheH3Conn> func, Options opts) {
            return new Func(func, opts);
        }

        public static Func of(MemorySegment MEMORY) {
            return new Func(MEMORY);
        }

        @Override
        protected String toStringTypeName() {
            return "QuicheH3Conn.Func";
        }

        @Override
        protected QuicheH3Conn construct(MemorySegment seg) {
            return new QuicheH3Conn(seg);
        }
    }
}
// metadata.generator-version: pni 22.0.0.20
// sha256:6e68e2598f7aecf51fa0be2359614f102602b49cef7629e3c399f2fe60119565
