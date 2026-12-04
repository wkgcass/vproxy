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

public class QuicheTransportConfig extends AbstractNativeObject implements NativeObject {
    public static final MemoryLayout LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_LONG.withName("idleTimeoutMillis"),
        ValueLayout.JAVA_LONG.withName("maxData"),
        ValueLayout.JAVA_LONG.withName("maxStreamDataBidiLocal"),
        ValueLayout.JAVA_LONG.withName("maxStreamDataBidiRemote"),
        ValueLayout.JAVA_LONG.withName("maxStreamDataUni"),
        ValueLayout.JAVA_LONG.withName("maxStreamsBidi"),
        ValueLayout.JAVA_LONG.withName("maxStreamsUni"),
        ValueLayout.JAVA_LONG.withName("maxReceiveUdpPayloadSize"),
        ValueLayout.JAVA_LONG.withName("maxSendUdpPayloadSize"),
        ValueLayout.JAVA_LONG.withName("maxConnectionWindow"),
        ValueLayout.JAVA_LONG.withName("maxStreamWindow"),
        ValueLayout.JAVA_LONG.withName("activeConnectionIdLimit")
    ).withByteAlignment(8);
    public final MemorySegment MEMORY;

    @Override
    public MemorySegment MEMORY() {
        return MEMORY;
    }

    private static final VarHandleW idleTimeoutMillisVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("idleTimeoutMillis")
        )
    );

    public long getIdleTimeoutMillis() {
        return idleTimeoutMillisVH.getLong(MEMORY);
    }

    public void setIdleTimeoutMillis(long idleTimeoutMillis) {
        idleTimeoutMillisVH.set(MEMORY, idleTimeoutMillis);
    }

    private static final VarHandleW maxDataVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("maxData")
        )
    );

    public long getMaxData() {
        return maxDataVH.getLong(MEMORY);
    }

    public void setMaxData(long maxData) {
        maxDataVH.set(MEMORY, maxData);
    }

    private static final VarHandleW maxStreamDataBidiLocalVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("maxStreamDataBidiLocal")
        )
    );

    public long getMaxStreamDataBidiLocal() {
        return maxStreamDataBidiLocalVH.getLong(MEMORY);
    }

    public void setMaxStreamDataBidiLocal(long maxStreamDataBidiLocal) {
        maxStreamDataBidiLocalVH.set(MEMORY, maxStreamDataBidiLocal);
    }

    private static final VarHandleW maxStreamDataBidiRemoteVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("maxStreamDataBidiRemote")
        )
    );

    public long getMaxStreamDataBidiRemote() {
        return maxStreamDataBidiRemoteVH.getLong(MEMORY);
    }

    public void setMaxStreamDataBidiRemote(long maxStreamDataBidiRemote) {
        maxStreamDataBidiRemoteVH.set(MEMORY, maxStreamDataBidiRemote);
    }

    private static final VarHandleW maxStreamDataUniVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("maxStreamDataUni")
        )
    );

    public long getMaxStreamDataUni() {
        return maxStreamDataUniVH.getLong(MEMORY);
    }

    public void setMaxStreamDataUni(long maxStreamDataUni) {
        maxStreamDataUniVH.set(MEMORY, maxStreamDataUni);
    }

    private static final VarHandleW maxStreamsBidiVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("maxStreamsBidi")
        )
    );

    public long getMaxStreamsBidi() {
        return maxStreamsBidiVH.getLong(MEMORY);
    }

    public void setMaxStreamsBidi(long maxStreamsBidi) {
        maxStreamsBidiVH.set(MEMORY, maxStreamsBidi);
    }

    private static final VarHandleW maxStreamsUniVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("maxStreamsUni")
        )
    );

    public long getMaxStreamsUni() {
        return maxStreamsUniVH.getLong(MEMORY);
    }

    public void setMaxStreamsUni(long maxStreamsUni) {
        maxStreamsUniVH.set(MEMORY, maxStreamsUni);
    }

    private static final VarHandleW maxReceiveUdpPayloadSizeVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("maxReceiveUdpPayloadSize")
        )
    );

    public long getMaxReceiveUdpPayloadSize() {
        return maxReceiveUdpPayloadSizeVH.getLong(MEMORY);
    }

    public void setMaxReceiveUdpPayloadSize(long maxReceiveUdpPayloadSize) {
        maxReceiveUdpPayloadSizeVH.set(MEMORY, maxReceiveUdpPayloadSize);
    }

    private static final VarHandleW maxSendUdpPayloadSizeVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("maxSendUdpPayloadSize")
        )
    );

    public long getMaxSendUdpPayloadSize() {
        return maxSendUdpPayloadSizeVH.getLong(MEMORY);
    }

    public void setMaxSendUdpPayloadSize(long maxSendUdpPayloadSize) {
        maxSendUdpPayloadSizeVH.set(MEMORY, maxSendUdpPayloadSize);
    }

    private static final VarHandleW maxConnectionWindowVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("maxConnectionWindow")
        )
    );

    public long getMaxConnectionWindow() {
        return maxConnectionWindowVH.getLong(MEMORY);
    }

    public void setMaxConnectionWindow(long maxConnectionWindow) {
        maxConnectionWindowVH.set(MEMORY, maxConnectionWindow);
    }

    private static final VarHandleW maxStreamWindowVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("maxStreamWindow")
        )
    );

    public long getMaxStreamWindow() {
        return maxStreamWindowVH.getLong(MEMORY);
    }

    public void setMaxStreamWindow(long maxStreamWindow) {
        maxStreamWindowVH.set(MEMORY, maxStreamWindow);
    }

    private static final VarHandleW activeConnectionIdLimitVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("activeConnectionIdLimit")
        )
    );

    public long getActiveConnectionIdLimit() {
        return activeConnectionIdLimitVH.getLong(MEMORY);
    }

    public void setActiveConnectionIdLimit(long activeConnectionIdLimit) {
        activeConnectionIdLimitVH.set(MEMORY, activeConnectionIdLimit);
    }

    public QuicheTransportConfig(MemorySegment MEMORY) {
        MEMORY = MEMORY.reinterpret(LAYOUT.byteSize());
        this.MEMORY = MEMORY;
        long OFFSET = 0;
        OFFSET += ValueLayout.JAVA_LONG_UNALIGNED.byteSize();
        OFFSET += ValueLayout.JAVA_LONG_UNALIGNED.byteSize();
        OFFSET += ValueLayout.JAVA_LONG_UNALIGNED.byteSize();
        OFFSET += ValueLayout.JAVA_LONG_UNALIGNED.byteSize();
        OFFSET += ValueLayout.JAVA_LONG_UNALIGNED.byteSize();
        OFFSET += ValueLayout.JAVA_LONG_UNALIGNED.byteSize();
        OFFSET += ValueLayout.JAVA_LONG_UNALIGNED.byteSize();
        OFFSET += ValueLayout.JAVA_LONG_UNALIGNED.byteSize();
        OFFSET += ValueLayout.JAVA_LONG_UNALIGNED.byteSize();
        OFFSET += ValueLayout.JAVA_LONG_UNALIGNED.byteSize();
        OFFSET += ValueLayout.JAVA_LONG_UNALIGNED.byteSize();
        OFFSET += ValueLayout.JAVA_LONG_UNALIGNED.byteSize();
    }

    public QuicheTransportConfig(Allocator ALLOCATOR) {
        this(ALLOCATOR.allocate(LAYOUT));
    }

    @Override
    public void toString(StringBuilder SB, int INDENT, java.util.Set<NativeObjectTuple> VISITED, boolean CORRUPTED_MEMORY) {
        if (!VISITED.add(new NativeObjectTuple(this))) {
            SB.append("<...>@").append(Long.toString(MEMORY.address(), 16));
            return;
        }
        SB.append("QuicheTransportConfig{\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("idleTimeoutMillis => ");
            SB.append(getIdleTimeoutMillis());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("maxData => ");
            SB.append(getMaxData());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("maxStreamDataBidiLocal => ");
            SB.append(getMaxStreamDataBidiLocal());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("maxStreamDataBidiRemote => ");
            SB.append(getMaxStreamDataBidiRemote());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("maxStreamDataUni => ");
            SB.append(getMaxStreamDataUni());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("maxStreamsBidi => ");
            SB.append(getMaxStreamsBidi());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("maxStreamsUni => ");
            SB.append(getMaxStreamsUni());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("maxReceiveUdpPayloadSize => ");
            SB.append(getMaxReceiveUdpPayloadSize());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("maxSendUdpPayloadSize => ");
            SB.append(getMaxSendUdpPayloadSize());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("maxConnectionWindow => ");
            SB.append(getMaxConnectionWindow());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("maxStreamWindow => ");
            SB.append(getMaxStreamWindow());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("activeConnectionIdLimit => ");
            SB.append(getActiveConnectionIdLimit());
        }
        SB.append("\n");
        SB.append(" ".repeat(INDENT)).append("}@").append(Long.toString(MEMORY.address(), 16));
    }

    public static class Array extends RefArray<QuicheTransportConfig> {
        public Array(MemorySegment buf) {
            super(buf, QuicheTransportConfig.LAYOUT);
        }

        public Array(Allocator allocator, long len) {
            super(allocator, QuicheTransportConfig.LAYOUT, len);
        }

        public Array(PNIBuf buf) {
            super(buf, QuicheTransportConfig.LAYOUT);
        }

        @Override
        protected void elementToString(io.vproxy.quiche.QuicheTransportConfig ELEM, StringBuilder SB, int INDENT, java.util.Set<NativeObjectTuple> VISITED, boolean CORRUPTED_MEMORY) {
            ELEM.toString(SB, INDENT, VISITED, CORRUPTED_MEMORY);
        }

        @Override
        protected String toStringTypeName() {
            return "QuicheTransportConfig.Array";
        }

        @Override
        protected QuicheTransportConfig construct(MemorySegment seg) {
            return new QuicheTransportConfig(seg);
        }

        @Override
        protected MemorySegment getSegment(QuicheTransportConfig value) {
            return value.MEMORY;
        }
    }

    public static class Func extends PNIFunc<QuicheTransportConfig> {
        private Func(io.vproxy.pni.CallSite<QuicheTransportConfig> func) {
            super(func);
        }

        private Func(io.vproxy.pni.CallSite<QuicheTransportConfig> func, Options opts) {
            super(func, opts);
        }

        private Func(MemorySegment MEMORY) {
            super(MEMORY);
        }

        public static Func of(io.vproxy.pni.CallSite<QuicheTransportConfig> func) {
            return new Func(func);
        }

        public static Func of(io.vproxy.pni.CallSite<QuicheTransportConfig> func, Options opts) {
            return new Func(func, opts);
        }

        public static Func of(MemorySegment MEMORY) {
            return new Func(MEMORY);
        }

        @Override
        protected String toStringTypeName() {
            return "QuicheTransportConfig.Func";
        }

        @Override
        protected QuicheTransportConfig construct(MemorySegment seg) {
            return new QuicheTransportConfig(seg);
        }
    }
}
// metadata.generator-version: pni 22.0.0.20
// sha256:bffeb687391adc36449a698bb137ed9e19b360a790495f02e7ce6683558c0eba
