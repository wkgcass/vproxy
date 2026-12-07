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

public class QuicheConn extends AbstractNativeObject implements NativeObject {
    public static final MemoryLayout LAYOUT = MemoryLayout.structLayout(

    );
    public final MemorySegment MEMORY;

    @Override
    public MemorySegment MEMORY() {
        return MEMORY;
    }

    public QuicheConn(MemorySegment MEMORY) {
        MEMORY = MEMORY.reinterpret(LAYOUT.byteSize());
        this.MEMORY = MEMORY;
        long OFFSET = 0;
    }

    public QuicheConn(Allocator ALLOCATOR) {
        this(ALLOCATOR.allocate(LAYOUT));
    }

    private static final MethodHandle freeMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_free", MemorySegment.class /* self */);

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

    private static final MethodHandle receiveMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_recv", MemorySegment.class /* self */, ByteBuffer.class /* packet */, int.class /* off */, int.class /* len */, int.class /* fromFamily */, ByteBuffer.class /* fromAddress */, int.class /* fromAddressLen */, int.class /* fromPort */, int.class /* fromScope */, int.class /* toFamily */, ByteBuffer.class /* toAddress */, int.class /* toAddressLen */, int.class /* toPort */, int.class /* toScope */);

    public long receive(PNIEnv ENV, ByteBuffer packet, int off, int len, int fromFamily, ByteBuffer fromAddress, int fromAddressLen, int fromPort, int fromScope, int toFamily, ByteBuffer toAddress, int toAddressLen, int toPort, int toScope) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) receiveMH.invokeExact(ENV.MEMORY, MEMORY, PanamaUtils.format(packet), off, len, fromFamily, PanamaUtils.format(fromAddress), fromAddressLen, fromPort, fromScope, toFamily, PanamaUtils.format(toAddress), toAddressLen, toPort, toScope);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle sendMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_send", MemorySegment.class /* self */, ByteBuffer.class /* out */, int.class /* off */, int.class /* cap */, io.vproxy.quiche.QuicheSendInfo.LAYOUT.getClass() /* info */);

    public long send(PNIEnv ENV, ByteBuffer out, int off, int cap, io.vproxy.quiche.QuicheSendInfo info) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) sendMH.invokeExact(ENV.MEMORY, MEMORY, PanamaUtils.format(out), off, cap, (MemorySegment) (info == null ? MemorySegment.NULL : info.MEMORY));
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle timeoutAsNanosMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_timeout_as_nanos", MemorySegment.class /* self */);

    public long timeoutAsNanos(PNIEnv ENV) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) timeoutAsNanosMH.invokeExact(ENV.MEMORY, MEMORY);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle sourceIdsMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_source_ids", MemorySegment.class /* self */, boolean.class /* retired */);

    public io.vproxy.quiche.QuicheConnectionIdIter sourceIds(PNIEnv ENV, boolean retired) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) sourceIdsMH.invokeExact(ENV.MEMORY, MEMORY, retired);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        var RESULT = ENV.returnPointer();
        return RESULT == null ? null : new io.vproxy.quiche.QuicheConnectionIdIter(RESULT);
    }

    private static final MethodHandle newSourceIdMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_new_scid", MemorySegment.class /* self */, ByteBuffer.class /* scid */, int.class /* scidLen */, ByteBuffer.class /* resetToken */, int.class /* resetTokenLen */, boolean.class /* retireIfNeeded */, MemorySegment.class /* sequence */);

    public int newSourceId(PNIEnv ENV, ByteBuffer scid, int scidLen, ByteBuffer resetToken, int resetTokenLen, boolean retireIfNeeded, LongArray sequence) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) newSourceIdMH.invokeExact(ENV.MEMORY, MEMORY, PanamaUtils.format(scid), scidLen, PanamaUtils.format(resetToken), resetTokenLen, retireIfNeeded, (MemorySegment) (sequence == null ? MemorySegment.NULL : sequence.MEMORY));
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnInt();
    }

    private static final MethodHandle sourceIdsLeftMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_scids_left", MemorySegment.class /* self */);

    public long sourceIdsLeft(PNIEnv ENV) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) sourceIdsLeftMH.invokeExact(ENV.MEMORY, MEMORY);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle onTimeoutMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_on_timeout", MemorySegment.class /* self */);

    public void onTimeout(PNIEnv ENV) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) onTimeoutMH.invokeExact(ENV.MEMORY, MEMORY);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
    }

    private static final MethodHandle isEstablishedMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_is_established", MemorySegment.class /* self */);

    public boolean isEstablished(PNIEnv ENV) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) isEstablishedMH.invokeExact(ENV.MEMORY, MEMORY);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnBool();
    }

    private static final MethodHandle isClosedMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_is_closed", MemorySegment.class /* self */);

    public boolean isClosed(PNIEnv ENV) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) isClosedMH.invokeExact(ENV.MEMORY, MEMORY);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnBool();
    }

    private static final MethodHandle isDrainingMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_is_draining", MemorySegment.class /* self */);

    public boolean isDraining(PNIEnv ENV) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) isDrainingMH.invokeExact(ENV.MEMORY, MEMORY);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnBool();
    }

    private static final MethodHandle closeMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_close", MemorySegment.class /* self */, boolean.class /* application */, long.class /* errorCode */, ByteBuffer.class /* reason */, int.class /* reasonOff */, int.class /* reasonLen */);

    public int close(PNIEnv ENV, boolean application, long errorCode, ByteBuffer reason, int reasonOff, int reasonLen) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) closeMH.invokeExact(ENV.MEMORY, MEMORY, application, errorCode, PanamaUtils.format(reason), reasonOff, reasonLen);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnInt();
    }

    private static final MethodHandle streamSendMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_stream_send", MemorySegment.class /* self */, long.class /* streamId */, ByteBuffer.class /* data */, int.class /* off */, int.class /* len */, boolean.class /* fin */, MemorySegment.class /* errorCode */);

    public long streamSend(PNIEnv ENV, long streamId, ByteBuffer data, int off, int len, boolean fin, LongArray errorCode) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) streamSendMH.invokeExact(ENV.MEMORY, MEMORY, streamId, PanamaUtils.format(data), off, len, fin, (MemorySegment) (errorCode == null ? MemorySegment.NULL : errorCode.MEMORY));
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle streamReceiveMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_stream_recv", MemorySegment.class /* self */, long.class /* streamId */, ByteBuffer.class /* out */, int.class /* off */, int.class /* cap */, MemorySegment.class /* fin */, MemorySegment.class /* errorCode */);

    public long streamReceive(PNIEnv ENV, long streamId, ByteBuffer out, int off, int cap, IntArray fin, LongArray errorCode) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) streamReceiveMH.invokeExact(ENV.MEMORY, MEMORY, streamId, PanamaUtils.format(out), off, cap, (MemorySegment) (fin == null ? MemorySegment.NULL : fin.MEMORY), (MemorySegment) (errorCode == null ? MemorySegment.NULL : errorCode.MEMORY));
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle isStreamReadableMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_stream_readable", MemorySegment.class /* self */, long.class /* streamId */);

    public boolean isStreamReadable(PNIEnv ENV, long streamId) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) isStreamReadableMH.invokeExact(ENV.MEMORY, MEMORY, streamId);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnBool();
    }

    private static final MethodHandle readableStreamMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_stream_readable_next", MemorySegment.class /* self */);

    public long readableStream(PNIEnv ENV) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) readableStreamMH.invokeExact(ENV.MEMORY, MEMORY);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle writableStreamMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_stream_writable_next", MemorySegment.class /* self */);

    public long writableStream(PNIEnv ENV) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) writableStreamMH.invokeExact(ENV.MEMORY, MEMORY);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle streamCapacityMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_stream_capacity", MemorySegment.class /* self */, long.class /* streamId */);

    public long streamCapacity(PNIEnv ENV, long streamId) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) streamCapacityMH.invokeExact(ENV.MEMORY, MEMORY, streamId);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle streamShutdownMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_stream_shutdown", MemorySegment.class /* self */, long.class /* streamId */, int.class /* direction */, long.class /* errorCode */);

    public int streamShutdown(PNIEnv ENV, long streamId, int direction, long errorCode) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) streamShutdownMH.invokeExact(ENV.MEMORY, MEMORY, streamId, direction, errorCode);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnInt();
    }

    private static final MethodHandle streamPriorityMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_stream_priority", MemorySegment.class /* self */, long.class /* streamId */, byte.class /* urgency */, boolean.class /* incremental */);

    public int streamPriority(PNIEnv ENV, long streamId, byte urgency, boolean incremental) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) streamPriorityMH.invokeExact(ENV.MEMORY, MEMORY, streamId, urgency, incremental);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnInt();
    }

    private static final MethodHandle peerBidirectionalStreamsLeftMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_peer_streams_left_bidi", MemorySegment.class /* self */);

    public long peerBidirectionalStreamsLeft(PNIEnv ENV) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) peerBidirectionalStreamsLeftMH.invokeExact(ENV.MEMORY, MEMORY);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle datagramMaxWritableLengthMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_dgram_max_writable_len", MemorySegment.class /* self */);

    public long datagramMaxWritableLength(PNIEnv ENV) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) datagramMaxWritableLengthMH.invokeExact(ENV.MEMORY, MEMORY);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle datagramReceiveFrontLengthMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_dgram_recv_front_len", MemorySegment.class /* self */);

    public long datagramReceiveFrontLength(PNIEnv ENV) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) datagramReceiveFrontLengthMH.invokeExact(ENV.MEMORY, MEMORY);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle datagramReceiveMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_dgram_recv", MemorySegment.class /* self */, ByteBuffer.class /* out */, int.class /* off */, int.class /* cap */);

    public long datagramReceive(PNIEnv ENV, ByteBuffer out, int off, int cap) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) datagramReceiveMH.invokeExact(ENV.MEMORY, MEMORY, PanamaUtils.format(out), off, cap);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle datagramSendMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_dgram_send", MemorySegment.class /* self */, ByteBuffer.class /* data */, int.class /* off */, int.class /* len */);

    public long datagramSend(PNIEnv ENV, ByteBuffer data, int off, int len) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) datagramSendMH.invokeExact(ENV.MEMORY, MEMORY, PanamaUtils.format(data), off, len);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle applicationProtocolMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_application_proto_copy", MemorySegment.class /* self */, ByteBuffer.class /* out */, int.class /* off */, int.class /* cap */);

    public long applicationProtocol(PNIEnv ENV, ByteBuffer out, int off, int cap) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) applicationProtocolMH.invokeExact(ENV.MEMORY, MEMORY, PanamaUtils.format(out), off, cap);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle peerCertificateLengthMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_peer_cert_len", MemorySegment.class /* self */);

    public long peerCertificateLength(PNIEnv ENV) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) peerCertificateLengthMH.invokeExact(ENV.MEMORY, MEMORY);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle peerCertificateMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_peer_cert_copy", MemorySegment.class /* self */, ByteBuffer.class /* out */, int.class /* off */, int.class /* cap */);

    public long peerCertificate(PNIEnv ENV, ByteBuffer out, int off, int cap) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) peerCertificateMH.invokeExact(ENV.MEMORY, MEMORY, PanamaUtils.format(out), off, cap);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle sendAckElicitingMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_conn_send_ack_eliciting", MemorySegment.class /* self */);

    public long sendAckEliciting(PNIEnv ENV) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) sendAckElicitingMH.invokeExact(ENV.MEMORY, MEMORY);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    @Override
    public void toString(StringBuilder SB, int INDENT, java.util.Set<NativeObjectTuple> VISITED, boolean CORRUPTED_MEMORY) {
        if (!VISITED.add(new NativeObjectTuple(this))) {
            SB.append("<...>@").append(Long.toString(MEMORY.address(), 16));
            return;
        }
        SB.append("QuicheConn{\n");
        SB.append(" ".repeat(INDENT)).append("}@").append(Long.toString(MEMORY.address(), 16));
    }

    public static class Array extends RefArray<QuicheConn> {
        public Array(MemorySegment buf) {
            super(buf, QuicheConn.LAYOUT);
        }

        public Array(Allocator allocator, long len) {
            super(allocator, QuicheConn.LAYOUT, len);
        }

        public Array(PNIBuf buf) {
            super(buf, QuicheConn.LAYOUT);
        }

        @Override
        protected void elementToString(io.vproxy.quiche.QuicheConn ELEM, StringBuilder SB, int INDENT, java.util.Set<NativeObjectTuple> VISITED, boolean CORRUPTED_MEMORY) {
            ELEM.toString(SB, INDENT, VISITED, CORRUPTED_MEMORY);
        }

        @Override
        protected String toStringTypeName() {
            return "QuicheConn.Array";
        }

        @Override
        protected QuicheConn construct(MemorySegment seg) {
            return new QuicheConn(seg);
        }

        @Override
        protected MemorySegment getSegment(QuicheConn value) {
            return value.MEMORY;
        }
    }

    public static class Func extends PNIFunc<QuicheConn> {
        private Func(io.vproxy.pni.CallSite<QuicheConn> func) {
            super(func);
        }

        private Func(io.vproxy.pni.CallSite<QuicheConn> func, Options opts) {
            super(func, opts);
        }

        private Func(MemorySegment MEMORY) {
            super(MEMORY);
        }

        public static Func of(io.vproxy.pni.CallSite<QuicheConn> func) {
            return new Func(func);
        }

        public static Func of(io.vproxy.pni.CallSite<QuicheConn> func, Options opts) {
            return new Func(func, opts);
        }

        public static Func of(MemorySegment MEMORY) {
            return new Func(MEMORY);
        }

        @Override
        protected String toStringTypeName() {
            return "QuicheConn.Func";
        }

        @Override
        protected QuicheConn construct(MemorySegment seg) {
            return new QuicheConn(seg);
        }
    }
}
// metadata.generator-version: pni 22.0.0.20
// sha256:3ab8443ec97b9c1a1ba45681877a68e4f4686f1549fd595cab068e01afffc7dd
