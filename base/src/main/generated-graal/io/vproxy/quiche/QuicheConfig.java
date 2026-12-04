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

public class QuicheConfig extends AbstractNativeObject implements NativeObject {
    public static final MemoryLayout LAYOUT = MemoryLayout.structLayout(

    );
    public final MemorySegment MEMORY;

    @Override
    public MemorySegment MEMORY() {
        return MEMORY;
    }

    public QuicheConfig(MemorySegment MEMORY) {
        MEMORY = MEMORY.reinterpret(LAYOUT.byteSize());
        this.MEMORY = MEMORY;
        long OFFSET = 0;
    }

    public QuicheConfig(Allocator ALLOCATOR) {
        this(ALLOCATOR.allocate(LAYOUT));
    }

    private static final MethodHandle freeMH = PanamaUtils.lookupPNICriticalFunction(new PNILinkOptions(), void.class, "vpquiche_config_free", MemorySegment.class /* self */);

    public void free() {
        try {
            freeMH.invokeExact(MEMORY);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
    }

    private static final MethodHandle setApplicationProtocolsMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_config_set_application_protos", MemorySegment.class /* self */, ByteBuffer.class /* protocols */, int.class /* off */, int.class /* len */);

    public int setApplicationProtocols(PNIEnv ENV, ByteBuffer protocols, int off, int len) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) setApplicationProtocolsMH.invokeExact(ENV.MEMORY, MEMORY, PanamaUtils.format(protocols), off, len);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnInt();
    }

    private static final MethodHandle loadCertChainMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_config_load_cert_chain_from_pem_file", MemorySegment.class /* self */, String.class /* path */);

    public int loadCertChain(PNIEnv ENV, PNIString path) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) loadCertChainMH.invokeExact(ENV.MEMORY, MEMORY, (MemorySegment) (path == null ? MemorySegment.NULL : path.MEMORY));
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnInt();
    }

    private static final MethodHandle loadPrivateKeyMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_config_load_priv_key_from_pem_file", MemorySegment.class /* self */, String.class /* path */);

    public int loadPrivateKey(PNIEnv ENV, PNIString path) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) loadPrivateKeyMH.invokeExact(ENV.MEMORY, MEMORY, (MemorySegment) (path == null ? MemorySegment.NULL : path.MEMORY));
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnInt();
    }

    private static final MethodHandle loadVerifyLocationsMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_config_load_verify_locations_from_file", MemorySegment.class /* self */, String.class /* path */);

    public int loadVerifyLocations(PNIEnv ENV, PNIString path) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) loadVerifyLocationsMH.invokeExact(ENV.MEMORY, MEMORY, (MemorySegment) (path == null ? MemorySegment.NULL : path.MEMORY));
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnInt();
    }

    private static final MethodHandle verifyPeerMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_config_verify_peer", MemorySegment.class /* self */, boolean.class /* verify */);

    public void verifyPeer(PNIEnv ENV, boolean verify) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) verifyPeerMH.invokeExact(ENV.MEMORY, MEMORY, verify);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
    }

    private static final MethodHandle applyTransportMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_config_apply_transport", MemorySegment.class /* self */, io.vproxy.quiche.QuicheTransportConfig.LAYOUT.getClass() /* config */);

    public int applyTransport(PNIEnv ENV, io.vproxy.quiche.QuicheTransportConfig config) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) applyTransportMH.invokeExact(ENV.MEMORY, MEMORY, (MemorySegment) (config == null ? MemorySegment.NULL : config.MEMORY));
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnInt();
    }

    private static final MethodHandle enablePacingMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_config_enable_pacing", MemorySegment.class /* self */, boolean.class /* enabled */);

    public void enablePacing(PNIEnv ENV, boolean enabled) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) enablePacingMH.invokeExact(ENV.MEMORY, MEMORY, enabled);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
    }

    private static final MethodHandle enableDatagramMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_config_enable_dgram", MemorySegment.class /* self */, boolean.class /* enabled */, int.class /* receiveQueueLength */, int.class /* sendQueueLength */);

    public int enableDatagram(PNIEnv ENV, boolean enabled, int receiveQueueLength, int sendQueueLength) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) enableDatagramMH.invokeExact(ENV.MEMORY, MEMORY, enabled, receiveQueueLength, sendQueueLength);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnInt();
    }

    @Override
    public void toString(StringBuilder SB, int INDENT, java.util.Set<NativeObjectTuple> VISITED, boolean CORRUPTED_MEMORY) {
        if (!VISITED.add(new NativeObjectTuple(this))) {
            SB.append("<...>@").append(Long.toString(MEMORY.address(), 16));
            return;
        }
        SB.append("QuicheConfig{\n");
        SB.append(" ".repeat(INDENT)).append("}@").append(Long.toString(MEMORY.address(), 16));
    }

    public static class Array extends RefArray<QuicheConfig> {
        public Array(MemorySegment buf) {
            super(buf, QuicheConfig.LAYOUT);
        }

        public Array(Allocator allocator, long len) {
            super(allocator, QuicheConfig.LAYOUT, len);
        }

        public Array(PNIBuf buf) {
            super(buf, QuicheConfig.LAYOUT);
        }

        @Override
        protected void elementToString(io.vproxy.quiche.QuicheConfig ELEM, StringBuilder SB, int INDENT, java.util.Set<NativeObjectTuple> VISITED, boolean CORRUPTED_MEMORY) {
            ELEM.toString(SB, INDENT, VISITED, CORRUPTED_MEMORY);
        }

        @Override
        protected String toStringTypeName() {
            return "QuicheConfig.Array";
        }

        @Override
        protected QuicheConfig construct(MemorySegment seg) {
            return new QuicheConfig(seg);
        }

        @Override
        protected MemorySegment getSegment(QuicheConfig value) {
            return value.MEMORY;
        }
    }

    public static class Func extends PNIFunc<QuicheConfig> {
        private Func(io.vproxy.pni.CallSite<QuicheConfig> func) {
            super(func);
        }

        private Func(io.vproxy.pni.CallSite<QuicheConfig> func, Options opts) {
            super(func, opts);
        }

        private Func(MemorySegment MEMORY) {
            super(MEMORY);
        }

        public static Func of(io.vproxy.pni.CallSite<QuicheConfig> func) {
            return new Func(func);
        }

        public static Func of(io.vproxy.pni.CallSite<QuicheConfig> func, Options opts) {
            return new Func(func, opts);
        }

        public static Func of(MemorySegment MEMORY) {
            return new Func(MEMORY);
        }

        @Override
        protected String toStringTypeName() {
            return "QuicheConfig.Func";
        }

        @Override
        protected QuicheConfig construct(MemorySegment seg) {
            return new QuicheConfig(seg);
        }
    }
}
// metadata.generator-version: pni 22.0.0.20
// sha256:c5bd985b3dcbc0c0d172661aca76dbb967b8b26bc377f42e102d62f7d9b93891
