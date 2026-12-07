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

public class QuicheH3Config extends AbstractNativeObject implements NativeObject {
    public static final MemoryLayout LAYOUT = MemoryLayout.structLayout(

    );
    public final MemorySegment MEMORY;

    @Override
    public MemorySegment MEMORY() {
        return MEMORY;
    }

    public QuicheH3Config(MemorySegment MEMORY) {
        MEMORY = MEMORY.reinterpret(LAYOUT.byteSize());
        this.MEMORY = MEMORY;
        long OFFSET = 0;
    }

    public QuicheH3Config(Allocator ALLOCATOR) {
        this(ALLOCATOR.allocate(LAYOUT));
    }

    private static final MethodHandle freeMH = PanamaUtils.lookupPNICriticalFunction(new PNILinkOptions(), void.class, "vpquiche_h3_config_free", MemorySegment.class /* self */);

    public void free() {
        try {
            freeMH.invokeExact(MEMORY);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
    }

    private static final MethodHandle enableExtendedConnectMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_h3_config_enable_extended_connect", MemorySegment.class /* self */, boolean.class /* enabled */);

    public void enableExtendedConnect(PNIEnv ENV, boolean enabled) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) enableExtendedConnectMH.invokeExact(ENV.MEMORY, MEMORY, enabled);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
    }

    private static final MethodHandle setAdditionalSettingsMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_h3_config_set_additional_settings", MemorySegment.class /* self */, MemorySegment.class /* ids */, MemorySegment.class /* values */, int.class /* len */);

    public int setAdditionalSettings(PNIEnv ENV, LongArray ids, LongArray values, int len) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) setAdditionalSettingsMH.invokeExact(ENV.MEMORY, MEMORY, (MemorySegment) (ids == null ? MemorySegment.NULL : ids.MEMORY), (MemorySegment) (values == null ? MemorySegment.NULL : values.MEMORY), len);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnInt();
    }

    private static final MethodHandle newWithTransportMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_h3_conn_new_with_transport", MemorySegment.class /* self */, io.vproxy.quiche.QuicheConn.LAYOUT.getClass() /* quic */);

    public io.vproxy.quiche.QuicheH3Conn newWithTransport(PNIEnv ENV, io.vproxy.quiche.QuicheConn quic) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) newWithTransportMH.invokeExact(ENV.MEMORY, MEMORY, (MemorySegment) (quic == null ? MemorySegment.NULL : quic.MEMORY));
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        var RESULT = ENV.returnPointer();
        return RESULT == null ? null : new io.vproxy.quiche.QuicheH3Conn(RESULT);
    }

    @Override
    public void toString(StringBuilder SB, int INDENT, java.util.Set<NativeObjectTuple> VISITED, boolean CORRUPTED_MEMORY) {
        if (!VISITED.add(new NativeObjectTuple(this))) {
            SB.append("<...>@").append(Long.toString(MEMORY.address(), 16));
            return;
        }
        SB.append("QuicheH3Config{\n");
        SB.append(" ".repeat(INDENT)).append("}@").append(Long.toString(MEMORY.address(), 16));
    }

    public static class Array extends RefArray<QuicheH3Config> {
        public Array(MemorySegment buf) {
            super(buf, QuicheH3Config.LAYOUT);
        }

        public Array(Allocator allocator, long len) {
            super(allocator, QuicheH3Config.LAYOUT, len);
        }

        public Array(PNIBuf buf) {
            super(buf, QuicheH3Config.LAYOUT);
        }

        @Override
        protected void elementToString(io.vproxy.quiche.QuicheH3Config ELEM, StringBuilder SB, int INDENT, java.util.Set<NativeObjectTuple> VISITED, boolean CORRUPTED_MEMORY) {
            ELEM.toString(SB, INDENT, VISITED, CORRUPTED_MEMORY);
        }

        @Override
        protected String toStringTypeName() {
            return "QuicheH3Config.Array";
        }

        @Override
        protected QuicheH3Config construct(MemorySegment seg) {
            return new QuicheH3Config(seg);
        }

        @Override
        protected MemorySegment getSegment(QuicheH3Config value) {
            return value.MEMORY;
        }
    }

    public static class Func extends PNIFunc<QuicheH3Config> {
        private Func(io.vproxy.pni.CallSite<QuicheH3Config> func) {
            super(func);
        }

        private Func(io.vproxy.pni.CallSite<QuicheH3Config> func, Options opts) {
            super(func, opts);
        }

        private Func(MemorySegment MEMORY) {
            super(MEMORY);
        }

        public static Func of(io.vproxy.pni.CallSite<QuicheH3Config> func) {
            return new Func(func);
        }

        public static Func of(io.vproxy.pni.CallSite<QuicheH3Config> func, Options opts) {
            return new Func(func, opts);
        }

        public static Func of(MemorySegment MEMORY) {
            return new Func(MEMORY);
        }

        @Override
        protected String toStringTypeName() {
            return "QuicheH3Config.Func";
        }

        @Override
        protected QuicheH3Config construct(MemorySegment seg) {
            return new QuicheH3Config(seg);
        }
    }
}
// metadata.generator-version: pni 22.0.0.20
// sha256:94273146e7c8951084124338fdcacc06628ab6b7a78aa8a980fd0933a4d18bad
