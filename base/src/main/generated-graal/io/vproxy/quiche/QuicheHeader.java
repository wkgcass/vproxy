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

public class QuicheHeader extends AbstractNativeObject implements NativeObject {
    public static final MemoryLayout LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_INT.withName("version"),
        ValueLayout.JAVA_BYTE.withName("type"),
        ValueLayout.JAVA_BYTE.withName("sourceConnectionIdLength"),
        ValueLayout.JAVA_BYTE.withName("destinationConnectionIdLength"),
        MemoryLayout.sequenceLayout(20L, ValueLayout.JAVA_BYTE).withName("sourceConnectionId"),
        MemoryLayout.sequenceLayout(20L, ValueLayout.JAVA_BYTE).withName("destinationConnectionId"),
        MemoryLayout.sequenceLayout(1L, ValueLayout.JAVA_BYTE) /* padding */,
        ValueLayout.JAVA_INT.withName("tokenLength")
    ).withByteAlignment(4);
    public final MemorySegment MEMORY;

    @Override
    public MemorySegment MEMORY() {
        return MEMORY;
    }

    private static final VarHandleW versionVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("version")
        )
    );

    public int getVersion() {
        return versionVH.getInt(MEMORY);
    }

    public void setVersion(int version) {
        versionVH.set(MEMORY, version);
    }

    private static final VarHandleW typeVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("type")
        )
    );

    public byte getType() {
        return typeVH.getByte(MEMORY);
    }

    public void setType(byte type) {
        typeVH.set(MEMORY, type);
    }

    private static final VarHandleW sourceConnectionIdLengthVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("sourceConnectionIdLength")
        )
    );

    public byte getSourceConnectionIdLength() {
        return sourceConnectionIdLengthVH.getByte(MEMORY);
    }

    public void setSourceConnectionIdLength(byte sourceConnectionIdLength) {
        sourceConnectionIdLengthVH.set(MEMORY, sourceConnectionIdLength);
    }

    private static final VarHandleW destinationConnectionIdLengthVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("destinationConnectionIdLength")
        )
    );

    public byte getDestinationConnectionIdLength() {
        return destinationConnectionIdLengthVH.getByte(MEMORY);
    }

    public void setDestinationConnectionIdLength(byte destinationConnectionIdLength) {
        destinationConnectionIdLengthVH.set(MEMORY, destinationConnectionIdLength);
    }

    private final MemorySegment sourceConnectionId;

    public MemorySegment getSourceConnectionId() {
        return this.sourceConnectionId;
    }

    private final MemorySegment destinationConnectionId;

    public MemorySegment getDestinationConnectionId() {
        return this.destinationConnectionId;
    }

    private static final VarHandleW tokenLengthVH = VarHandleW.of(
        LAYOUT.varHandle(
            MemoryLayout.PathElement.groupElement("tokenLength")
        )
    );

    public int getTokenLength() {
        return tokenLengthVH.getInt(MEMORY);
    }

    public void setTokenLength(int tokenLength) {
        tokenLengthVH.set(MEMORY, tokenLength);
    }

    public QuicheHeader(MemorySegment MEMORY) {
        MEMORY = MEMORY.reinterpret(LAYOUT.byteSize());
        this.MEMORY = MEMORY;
        long OFFSET = 0;
        OFFSET += ValueLayout.JAVA_INT_UNALIGNED.byteSize();
        OFFSET += ValueLayout.JAVA_BYTE.byteSize();
        OFFSET += ValueLayout.JAVA_BYTE.byteSize();
        OFFSET += ValueLayout.JAVA_BYTE.byteSize();
        this.sourceConnectionId = MEMORY.asSlice(OFFSET, 20);
        OFFSET += 20;
        this.destinationConnectionId = MEMORY.asSlice(OFFSET, 20);
        OFFSET += 20;
        OFFSET += 1; /* padding */
        OFFSET += ValueLayout.JAVA_INT_UNALIGNED.byteSize();
    }

    public QuicheHeader(Allocator ALLOCATOR) {
        this(ALLOCATOR.allocate(LAYOUT));
    }

    @Override
    public void toString(StringBuilder SB, int INDENT, java.util.Set<NativeObjectTuple> VISITED, boolean CORRUPTED_MEMORY) {
        if (!VISITED.add(new NativeObjectTuple(this))) {
            SB.append("<...>@").append(Long.toString(MEMORY.address(), 16));
            return;
        }
        SB.append("QuicheHeader{\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("version => ");
            SB.append(getVersion());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("type => ");
            SB.append(getType());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("sourceConnectionIdLength => ");
            SB.append(getSourceConnectionIdLength());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("destinationConnectionIdLength => ");
            SB.append(getDestinationConnectionIdLength());
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("sourceConnectionId => ");
            SB.append(PanamaUtils.memorySegmentToString(getSourceConnectionId()));
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("destinationConnectionId => ");
            SB.append(PanamaUtils.memorySegmentToString(getDestinationConnectionId()));
        }
        SB.append(",\n");
        {
            SB.append(" ".repeat(INDENT + 4)).append("tokenLength => ");
            SB.append(getTokenLength());
        }
        SB.append("\n");
        SB.append(" ".repeat(INDENT)).append("}@").append(Long.toString(MEMORY.address(), 16));
    }

    public static class Array extends RefArray<QuicheHeader> {
        public Array(MemorySegment buf) {
            super(buf, QuicheHeader.LAYOUT);
        }

        public Array(Allocator allocator, long len) {
            super(allocator, QuicheHeader.LAYOUT, len);
        }

        public Array(PNIBuf buf) {
            super(buf, QuicheHeader.LAYOUT);
        }

        @Override
        protected void elementToString(io.vproxy.quiche.QuicheHeader ELEM, StringBuilder SB, int INDENT, java.util.Set<NativeObjectTuple> VISITED, boolean CORRUPTED_MEMORY) {
            ELEM.toString(SB, INDENT, VISITED, CORRUPTED_MEMORY);
        }

        @Override
        protected String toStringTypeName() {
            return "QuicheHeader.Array";
        }

        @Override
        protected QuicheHeader construct(MemorySegment seg) {
            return new QuicheHeader(seg);
        }

        @Override
        protected MemorySegment getSegment(QuicheHeader value) {
            return value.MEMORY;
        }
    }

    public static class Func extends PNIFunc<QuicheHeader> {
        private Func(io.vproxy.pni.CallSite<QuicheHeader> func) {
            super(func);
        }

        private Func(io.vproxy.pni.CallSite<QuicheHeader> func, Options opts) {
            super(func, opts);
        }

        private Func(MemorySegment MEMORY) {
            super(MEMORY);
        }

        public static Func of(io.vproxy.pni.CallSite<QuicheHeader> func) {
            return new Func(func);
        }

        public static Func of(io.vproxy.pni.CallSite<QuicheHeader> func, Options opts) {
            return new Func(func, opts);
        }

        public static Func of(MemorySegment MEMORY) {
            return new Func(MEMORY);
        }

        @Override
        protected String toStringTypeName() {
            return "QuicheHeader.Func";
        }

        @Override
        protected QuicheHeader construct(MemorySegment seg) {
            return new QuicheHeader(seg);
        }
    }
}
// metadata.generator-version: pni 22.0.0.20
// sha256:7cd98c47a61d95cbbb27de0dd2fe0c4302fd6883f1377a77822bc3bcbf208d89
