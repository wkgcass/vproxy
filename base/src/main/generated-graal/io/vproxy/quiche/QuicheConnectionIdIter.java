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

public class QuicheConnectionIdIter extends AbstractNativeObject implements NativeObject {
    public static final MemoryLayout LAYOUT = MemoryLayout.structLayout(

    );
    public final MemorySegment MEMORY;

    @Override
    public MemorySegment MEMORY() {
        return MEMORY;
    }

    public QuicheConnectionIdIter(MemorySegment MEMORY) {
        MEMORY = MEMORY.reinterpret(LAYOUT.byteSize());
        this.MEMORY = MEMORY;
        long OFFSET = 0;
    }

    public QuicheConnectionIdIter(Allocator ALLOCATOR) {
        this(ALLOCATOR.allocate(LAYOUT));
    }

    private static final MethodHandle nextMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_connection_id_iter_next", MemorySegment.class /* self */, ByteBuffer.class /* out */, int.class /* off */, int.class /* cap */);

    public int next(PNIEnv ENV, ByteBuffer out, int off, int cap) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) nextMH.invokeExact(ENV.MEMORY, MEMORY, PanamaUtils.format(out), off, cap);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnInt();
    }

    private static final MethodHandle freeMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_connection_id_iter_free", MemorySegment.class /* self */);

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

    @Override
    public void toString(StringBuilder SB, int INDENT, java.util.Set<NativeObjectTuple> VISITED, boolean CORRUPTED_MEMORY) {
        if (!VISITED.add(new NativeObjectTuple(this))) {
            SB.append("<...>@").append(Long.toString(MEMORY.address(), 16));
            return;
        }
        SB.append("QuicheConnectionIdIter{\n");
        SB.append(" ".repeat(INDENT)).append("}@").append(Long.toString(MEMORY.address(), 16));
    }

    public static class Array extends RefArray<QuicheConnectionIdIter> {
        public Array(MemorySegment buf) {
            super(buf, QuicheConnectionIdIter.LAYOUT);
        }

        public Array(Allocator allocator, long len) {
            super(allocator, QuicheConnectionIdIter.LAYOUT, len);
        }

        public Array(PNIBuf buf) {
            super(buf, QuicheConnectionIdIter.LAYOUT);
        }

        @Override
        protected void elementToString(io.vproxy.quiche.QuicheConnectionIdIter ELEM, StringBuilder SB, int INDENT, java.util.Set<NativeObjectTuple> VISITED, boolean CORRUPTED_MEMORY) {
            ELEM.toString(SB, INDENT, VISITED, CORRUPTED_MEMORY);
        }

        @Override
        protected String toStringTypeName() {
            return "QuicheConnectionIdIter.Array";
        }

        @Override
        protected QuicheConnectionIdIter construct(MemorySegment seg) {
            return new QuicheConnectionIdIter(seg);
        }

        @Override
        protected MemorySegment getSegment(QuicheConnectionIdIter value) {
            return value.MEMORY;
        }
    }

    public static class Func extends PNIFunc<QuicheConnectionIdIter> {
        private Func(io.vproxy.pni.CallSite<QuicheConnectionIdIter> func) {
            super(func);
        }

        private Func(io.vproxy.pni.CallSite<QuicheConnectionIdIter> func, Options opts) {
            super(func, opts);
        }

        private Func(MemorySegment MEMORY) {
            super(MEMORY);
        }

        public static Func of(io.vproxy.pni.CallSite<QuicheConnectionIdIter> func) {
            return new Func(func);
        }

        public static Func of(io.vproxy.pni.CallSite<QuicheConnectionIdIter> func, Options opts) {
            return new Func(func, opts);
        }

        public static Func of(MemorySegment MEMORY) {
            return new Func(MEMORY);
        }

        @Override
        protected String toStringTypeName() {
            return "QuicheConnectionIdIter.Func";
        }

        @Override
        protected QuicheConnectionIdIter construct(MemorySegment seg) {
            return new QuicheConnectionIdIter(seg);
        }
    }
}
// metadata.generator-version: pni 22.0.0.20
// sha256:eca9d286c2fdda78f1d6ad7e27f4774a2636346740ccf97104ada4a3155b6970
