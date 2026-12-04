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

public class QuicheH3Event extends AbstractNativeObject implements NativeObject {
    public static final MemoryLayout LAYOUT = MemoryLayout.structLayout(

    );
    public final MemorySegment MEMORY;

    @Override
    public MemorySegment MEMORY() {
        return MEMORY;
    }

    public QuicheH3Event(MemorySegment MEMORY) {
        MEMORY = MEMORY.reinterpret(LAYOUT.byteSize());
        this.MEMORY = MEMORY;
        long OFFSET = 0;
    }

    public QuicheH3Event(Allocator ALLOCATOR) {
        this(ALLOCATOR.allocate(LAYOUT));
    }

    private static final MethodHandle typeMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_h3_event_type", MemorySegment.class /* self */);

    public int type(PNIEnv ENV) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) typeMH.invokeExact(ENV.MEMORY, MEMORY);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnInt();
    }

    private static final MethodHandle resetErrorMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_h3_event_reset_error", MemorySegment.class /* self */);

    public long resetError(PNIEnv ENV) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) resetErrorMH.invokeExact(ENV.MEMORY, MEMORY);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle hasMoreFramesMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_h3_event_headers_has_more_frames", MemorySegment.class /* self */);

    public boolean hasMoreFrames(PNIEnv ENV) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) hasMoreFramesMH.invokeExact(ENV.MEMORY, MEMORY);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnBool();
    }

    private static final MethodHandle copyHeadersMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_h3_event_copy_headers", MemorySegment.class /* self */, ByteBuffer.class /* out */, int.class /* off */, int.class /* cap */, MemorySegment.class /* used */);

    public int copyHeaders(PNIEnv ENV, ByteBuffer out, int off, int cap, IntArray used) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) copyHeadersMH.invokeExact(ENV.MEMORY, MEMORY, PanamaUtils.format(out), off, cap, (MemorySegment) (used == null ? MemorySegment.NULL : used.MEMORY));
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnInt();
    }

    private static final MethodHandle freeMH = PanamaUtils.lookupPNICriticalFunction(new PNILinkOptions(), void.class, "vpquiche_h3_event_free", MemorySegment.class /* self */);

    public void free() {
        try {
            freeMH.invokeExact(MEMORY);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
    }

    @Override
    public void toString(StringBuilder SB, int INDENT, java.util.Set<NativeObjectTuple> VISITED, boolean CORRUPTED_MEMORY) {
        if (!VISITED.add(new NativeObjectTuple(this))) {
            SB.append("<...>@").append(Long.toString(MEMORY.address(), 16));
            return;
        }
        SB.append("QuicheH3Event{\n");
        SB.append(" ".repeat(INDENT)).append("}@").append(Long.toString(MEMORY.address(), 16));
    }

    public static class Array extends RefArray<QuicheH3Event> {
        public Array(MemorySegment buf) {
            super(buf, QuicheH3Event.LAYOUT);
        }

        public Array(Allocator allocator, long len) {
            super(allocator, QuicheH3Event.LAYOUT, len);
        }

        public Array(PNIBuf buf) {
            super(buf, QuicheH3Event.LAYOUT);
        }

        @Override
        protected void elementToString(io.vproxy.quiche.QuicheH3Event ELEM, StringBuilder SB, int INDENT, java.util.Set<NativeObjectTuple> VISITED, boolean CORRUPTED_MEMORY) {
            ELEM.toString(SB, INDENT, VISITED, CORRUPTED_MEMORY);
        }

        @Override
        protected String toStringTypeName() {
            return "QuicheH3Event.Array";
        }

        @Override
        protected QuicheH3Event construct(MemorySegment seg) {
            return new QuicheH3Event(seg);
        }

        @Override
        protected MemorySegment getSegment(QuicheH3Event value) {
            return value.MEMORY;
        }
    }

    public static class Func extends PNIFunc<QuicheH3Event> {
        private Func(io.vproxy.pni.CallSite<QuicheH3Event> func) {
            super(func);
        }

        private Func(io.vproxy.pni.CallSite<QuicheH3Event> func, Options opts) {
            super(func, opts);
        }

        private Func(MemorySegment MEMORY) {
            super(MEMORY);
        }

        public static Func of(io.vproxy.pni.CallSite<QuicheH3Event> func) {
            return new Func(func);
        }

        public static Func of(io.vproxy.pni.CallSite<QuicheH3Event> func, Options opts) {
            return new Func(func, opts);
        }

        public static Func of(MemorySegment MEMORY) {
            return new Func(MEMORY);
        }

        @Override
        protected String toStringTypeName() {
            return "QuicheH3Event.Func";
        }

        @Override
        protected QuicheH3Event construct(MemorySegment seg) {
            return new QuicheH3Event(seg);
        }
    }
}
// metadata.generator-version: pni 22.0.0.20
// sha256:dca7741c67e8b46987bcc2dbba17ed8d6fe1b99ac16fc9cd1ecc5af479c313ac
