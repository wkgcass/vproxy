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

public class QuicheSendInfo extends AbstractNativeObject implements NativeObject {
    public static final MemoryLayout LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_BYTE.withName("fromFamily"),
        MemoryLayout.sequenceLayout(16L, ValueLayout.JAVA_BYTE).withName("fromAddress"),
        MemoryLayout.sequenceLayout(1L, ValueLayout.JAVA_BYTE) /* padding */,
        ValueLayout.JAVA_SHORT.withName("fromPort"),
        ValueLayout.JAVA_INT.withName("fromScope"),
        ValueLayout.JAVA_BYTE.withName("toFamily"),
        MemoryLayout.sequenceLayout(16L, ValueLayout.JAVA_BYTE).withName("toAddress"),
        MemoryLayout.sequenceLayout(1L, ValueLayout.JAVA_BYTE) /* padding */,
        ValueLayout.JAVA_SHORT.withName("toPort"),
        ValueLayout.JAVA_INT.withName("toScope"),
        ValueLayout.JAVA_LONG.withName("pacingDelayNanos")
    ).withByteAlignment(8);
    public final MemorySegment MEMORY;

    @Override
    public MemorySegment MEMORY() {
        return MEMORY;
    }

    private static final VarHandleW fromFamilyVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("fromFamily")
        )
    );

    public byte getFromFamily() {
        return fromFamilyVH.getByte(MEMORY);
    }

    public void setFromFamily(byte fromFamily) {
        fromFamilyVH.set(MEMORY, fromFamily);
    }

    private final MemorySegment fromAddress;

    public MemorySegment getFromAddress() {
        return this.fromAddress;
    }

    private static final VarHandleW fromPortVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("fromPort")
        )
    );

    public short getFromPort() {
        return fromPortVH.getShort(MEMORY);
    }

    public void setFromPort(short fromPort) {
        fromPortVH.set(MEMORY, fromPort);
    }

    private static final VarHandleW fromScopeVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("fromScope")
        )
    );

    public int getFromScope() {
        return fromScopeVH.getInt(MEMORY);
    }

    public void setFromScope(int fromScope) {
        fromScopeVH.set(MEMORY, fromScope);
    }

    private static final VarHandleW toFamilyVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("toFamily")
        )
    );

    public byte getToFamily() {
        return toFamilyVH.getByte(MEMORY);
    }

    public void setToFamily(byte toFamily) {
        toFamilyVH.set(MEMORY, toFamily);
    }

    private final MemorySegment toAddress;

    public MemorySegment getToAddress() {
        return this.toAddress;
    }

    private static final VarHandleW toPortVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("toPort")
        )
    );

    public short getToPort() {
        return toPortVH.getShort(MEMORY);
    }

    public void setToPort(short toPort) {
        toPortVH.set(MEMORY, toPort);
    }

    private static final VarHandleW toScopeVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("toScope")
        )
    );

    public int getToScope() {
        return toScopeVH.getInt(MEMORY);
    }

    public void setToScope(int toScope) {
        toScopeVH.set(MEMORY, toScope);
    }

    private static final VarHandleW pacingDelayNanosVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("pacingDelayNanos")
        )
    );

    public long getPacingDelayNanos() {
        return pacingDelayNanosVH.getLong(MEMORY);
    }

    public void setPacingDelayNanos(long pacingDelayNanos) {
        pacingDelayNanosVH.set(MEMORY, pacingDelayNanos);
    }

    public QuicheSendInfo(MemorySegment MEMORY) {
        MEMORY = MEMORY.reinterpret(LAYOUT.byteSize());
        this.MEMORY = MEMORY;
        long OFFSET = 0;
        OFFSET += ValueLayout.JAVA_BYTE.byteSize();
        this.fromAddress = MEMORY.asSlice(OFFSET, 16);
        OFFSET += 16;
        OFFSET += 1; /* padding */
        OFFSET += ValueLayout.JAVA_SHORT_UNALIGNED.byteSize();
        OFFSET += ValueLayout.JAVA_INT_UNALIGNED.byteSize();
        OFFSET += ValueLayout.JAVA_BYTE.byteSize();
        this.toAddress = MEMORY.asSlice(OFFSET, 16);
        OFFSET += 16;
        OFFSET += 1; /* padding */
        OFFSET += ValueLayout.JAVA_SHORT_UNALIGNED.byteSize();
        OFFSET += ValueLayout.JAVA_INT_UNALIGNED.byteSize();
        OFFSET += ValueLayout.JAVA_LONG_UNALIGNED.byteSize();
    }

    public QuicheSendInfo(Allocator ALLOCATOR) {
        this(ALLOCATOR.allocate(LAYOUT));
    }

    @Override
    public void toString(StringBuilder SB, int INDENT, java.util.Set<NativeObjectTuple> VISITED, boolean CORRUPTED_MEMORY) {
        if (!VISITED.add(new NativeObjectTuple(this))) {
            SB.append("<...>@").append(Long.toString(MEMORY.address(), 16));
            return;
        }
        SB.append("QuicheSendInfo{\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("fromFamily => ");
            SB.append(getFromFamily());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("fromAddress => ");
            SB.append(PanamaUtils.memorySegmentToString(getFromAddress()));
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("fromPort => ");
            SB.append(getFromPort());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("fromScope => ");
            SB.append(getFromScope());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("toFamily => ");
            SB.append(getToFamily());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("toAddress => ");
            SB.append(PanamaUtils.memorySegmentToString(getToAddress()));
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("toPort => ");
            SB.append(getToPort());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("toScope => ");
            SB.append(getToScope());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("pacingDelayNanos => ");
            SB.append(getPacingDelayNanos());
        }
        SB.append("\n");
        SB.append(" ".repeat(INDENT)).append("}@").append(Long.toString(MEMORY.address(), 16));
    }

    public static class Array extends RefArray<QuicheSendInfo> {
        public Array(MemorySegment buf) {
            super(buf, QuicheSendInfo.LAYOUT);
        }

        public Array(Allocator allocator, long len) {
            super(allocator, QuicheSendInfo.LAYOUT, len);
        }

        public Array(PNIBuf buf) {
            super(buf, QuicheSendInfo.LAYOUT);
        }

        @Override
        protected void elementToString(io.vproxy.quiche.QuicheSendInfo ELEM, StringBuilder SB, int INDENT, java.util.Set<NativeObjectTuple> VISITED, boolean CORRUPTED_MEMORY) {
            ELEM.toString(SB, INDENT, VISITED, CORRUPTED_MEMORY);
        }

        @Override
        protected String toStringTypeName() {
            return "QuicheSendInfo.Array";
        }

        @Override
        protected QuicheSendInfo construct(MemorySegment seg) {
            return new QuicheSendInfo(seg);
        }

        @Override
        protected MemorySegment getSegment(QuicheSendInfo value) {
            return value.MEMORY;
        }
    }

    public static class Func extends PNIFunc<QuicheSendInfo> {
        private Func(io.vproxy.pni.CallSite<QuicheSendInfo> func) {
            super(func);
        }

        private Func(io.vproxy.pni.CallSite<QuicheSendInfo> func, Options opts) {
            super(func, opts);
        }

        private Func(MemorySegment MEMORY) {
            super(MEMORY);
        }

        public static Func of(io.vproxy.pni.CallSite<QuicheSendInfo> func) {
            return new Func(func);
        }

        public static Func of(io.vproxy.pni.CallSite<QuicheSendInfo> func, Options opts) {
            return new Func(func, opts);
        }

        public static Func of(MemorySegment MEMORY) {
            return new Func(MEMORY);
        }

        @Override
        protected String toStringTypeName() {
            return "QuicheSendInfo.Func";
        }

        @Override
        protected QuicheSendInfo construct(MemorySegment seg) {
            return new QuicheSendInfo(seg);
        }
    }
}
// metadata.generator-version: pni 22.0.0.20
// sha256:b5d0920701216d65e6f1fd2c846ffb72ed79ae5fc7d3bb76e4006b5796229002
