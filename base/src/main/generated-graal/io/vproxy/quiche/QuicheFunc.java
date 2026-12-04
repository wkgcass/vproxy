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

public class QuicheFunc {
    private QuicheFunc() {
    }

    private static final QuicheFunc INSTANCE = new QuicheFunc();

    public static QuicheFunc get() {
        return INSTANCE;
    }

    private static final MethodHandle abiVersionMH = PanamaUtils.lookupPNICriticalFunction(new PNILinkOptions(), int.class, "vpquiche_abi_version");

    public int abiVersion() {
        int RESULT;
        try {
            RESULT = (int) abiVersionMH.invokeExact();
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        return RESULT;
    }

    private static final MethodHandle versionMH = PanamaUtils.lookupPNICriticalFunction(new PNILinkOptions(), String.class, "vpquiche_version");

    public PNIString version() {
        MemorySegment RESULT;
        try {
            RESULT = (MemorySegment) versionMH.invokeExact();
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        return RESULT.address() == 0 ? null : new PNIString(RESULT);
    }

    private static final MethodHandle configNewMH = PanamaUtils.lookupPNICriticalFunction(new PNILinkOptions(), io.vproxy.quiche.QuicheConfig.LAYOUT.getClass(), "vpquiche_config_new", int.class /* version */);

    public io.vproxy.quiche.QuicheConfig configNew(int version) {
        MemorySegment RESULT;
        try {
            RESULT = (MemorySegment) configNewMH.invokeExact(version);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (RESULT.address() == 0) return null;
        return RESULT == null ? null : new io.vproxy.quiche.QuicheConfig(RESULT);
    }

    private static final MethodHandle connectMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_connect", String.class /* serverName */, ByteBuffer.class /* scid */, int.class /* scidLen */, int.class /* localFamily */, ByteBuffer.class /* localAddress */, int.class /* localAddressLen */, int.class /* localPort */, int.class /* localScope */, int.class /* peerFamily */, ByteBuffer.class /* peerAddress */, int.class /* peerAddressLen */, int.class /* peerPort */, int.class /* peerScope */, io.vproxy.quiche.QuicheConfig.LAYOUT.getClass() /* config */);

    public io.vproxy.quiche.QuicheConn connect(PNIEnv ENV, PNIString serverName, ByteBuffer scid, int scidLen, int localFamily, ByteBuffer localAddress, int localAddressLen, int localPort, int localScope, int peerFamily, ByteBuffer peerAddress, int peerAddressLen, int peerPort, int peerScope, io.vproxy.quiche.QuicheConfig config) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) connectMH.invokeExact(ENV.MEMORY, (MemorySegment) (serverName == null ? MemorySegment.NULL : serverName.MEMORY), PanamaUtils.format(scid), scidLen, localFamily, PanamaUtils.format(localAddress), localAddressLen, localPort, localScope, peerFamily, PanamaUtils.format(peerAddress), peerAddressLen, peerPort, peerScope, (MemorySegment) (config == null ? MemorySegment.NULL : config.MEMORY));
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        var RESULT = ENV.returnPointer();
        return RESULT == null ? null : new io.vproxy.quiche.QuicheConn(RESULT);
    }

    private static final MethodHandle acceptMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_accept", ByteBuffer.class /* scid */, int.class /* scidLen */, ByteBuffer.class /* originalDcid */, int.class /* originalDcidLen */, int.class /* localFamily */, ByteBuffer.class /* localAddress */, int.class /* localAddressLen */, int.class /* localPort */, int.class /* localScope */, int.class /* peerFamily */, ByteBuffer.class /* peerAddress */, int.class /* peerAddressLen */, int.class /* peerPort */, int.class /* peerScope */, io.vproxy.quiche.QuicheConfig.LAYOUT.getClass() /* config */);

    public io.vproxy.quiche.QuicheConn accept(PNIEnv ENV, ByteBuffer scid, int scidLen, ByteBuffer originalDcid, int originalDcidLen, int localFamily, ByteBuffer localAddress, int localAddressLen, int localPort, int localScope, int peerFamily, ByteBuffer peerAddress, int peerAddressLen, int peerPort, int peerScope, io.vproxy.quiche.QuicheConfig config) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) acceptMH.invokeExact(ENV.MEMORY, PanamaUtils.format(scid), scidLen, PanamaUtils.format(originalDcid), originalDcidLen, localFamily, PanamaUtils.format(localAddress), localAddressLen, localPort, localScope, peerFamily, PanamaUtils.format(peerAddress), peerAddressLen, peerPort, peerScope, (MemorySegment) (config == null ? MemorySegment.NULL : config.MEMORY));
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        var RESULT = ENV.returnPointer();
        return RESULT == null ? null : new io.vproxy.quiche.QuicheConn(RESULT);
    }

    private static final MethodHandle h3ConfigNewMH = PanamaUtils.lookupPNICriticalFunction(new PNILinkOptions(), io.vproxy.quiche.QuicheH3Config.LAYOUT.getClass(), "vpquiche_h3_config_new");

    public io.vproxy.quiche.QuicheH3Config h3ConfigNew() {
        MemorySegment RESULT;
        try {
            RESULT = (MemorySegment) h3ConfigNewMH.invokeExact();
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (RESULT.address() == 0) return null;
        return RESULT == null ? null : new io.vproxy.quiche.QuicheH3Config(RESULT);
    }

    private static final MethodHandle headerInfoMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_header_info", ByteBuffer.class /* packet */, int.class /* off */, int.class /* len */, int.class /* localCidLen */, io.vproxy.quiche.QuicheHeader.LAYOUT.getClass() /* header */, ByteBuffer.class /* token */, int.class /* tokenOff */, int.class /* tokenCap */);

    public int headerInfo(PNIEnv ENV, ByteBuffer packet, int off, int len, int localCidLen, io.vproxy.quiche.QuicheHeader header, ByteBuffer token, int tokenOff, int tokenCap) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) headerInfoMH.invokeExact(ENV.MEMORY, PanamaUtils.format(packet), off, len, localCidLen, (MemorySegment) (header == null ? MemorySegment.NULL : header.MEMORY), PanamaUtils.format(token), tokenOff, tokenCap);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnInt();
    }

    private static final MethodHandle versionIsSupportedMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_version_is_supported", int.class /* version */);

    public boolean versionIsSupported(PNIEnv ENV, int version) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) versionIsSupportedMH.invokeExact(ENV.MEMORY, version);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnBool();
    }

    private static final MethodHandle negotiateVersionMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_negotiate_version", ByteBuffer.class /* scid */, int.class /* scidOff */, int.class /* scidLen */, ByteBuffer.class /* dcid */, int.class /* dcidOff */, int.class /* dcidLen */, ByteBuffer.class /* out */, int.class /* outOff */, int.class /* outCap */);

    public long negotiateVersion(PNIEnv ENV, ByteBuffer scid, int scidOff, int scidLen, ByteBuffer dcid, int dcidOff, int dcidLen, ByteBuffer out, int outOff, int outCap) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) negotiateVersionMH.invokeExact(ENV.MEMORY, PanamaUtils.format(scid), scidOff, scidLen, PanamaUtils.format(dcid), dcidOff, dcidLen, PanamaUtils.format(out), outOff, outCap);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }

    private static final MethodHandle retryMH = PanamaUtils.lookupPNIFunction(new PNILinkOptions(), "vpquiche_pni_retry", ByteBuffer.class /* scid */, int.class /* scidOff */, int.class /* scidLen */, ByteBuffer.class /* dcid */, int.class /* dcidOff */, int.class /* dcidLen */, ByteBuffer.class /* newScid */, int.class /* newScidOff */, int.class /* newScidLen */, ByteBuffer.class /* token */, int.class /* tokenOff */, int.class /* tokenLen */, int.class /* version */, ByteBuffer.class /* out */, int.class /* outOff */, int.class /* outCap */);

    public long retry(PNIEnv ENV, ByteBuffer scid, int scidOff, int scidLen, ByteBuffer dcid, int dcidOff, int dcidLen, ByteBuffer newScid, int newScidOff, int newScidLen, ByteBuffer token, int tokenOff, int tokenLen, int version, ByteBuffer out, int outOff, int outCap) {
        ENV.reset();
        int ERR;
        try {
            ERR = (int) retryMH.invokeExact(ENV.MEMORY, PanamaUtils.format(scid), scidOff, scidLen, PanamaUtils.format(dcid), dcidOff, dcidLen, PanamaUtils.format(newScid), newScidOff, newScidLen, PanamaUtils.format(token), tokenOff, tokenLen, version, PanamaUtils.format(out), outOff, outCap);
        } catch (Throwable THROWABLE) {
            throw PanamaUtils.convertInvokeExactException(THROWABLE);
        }
        if (ERR != 0) {
            ENV.throwLast();
        }
        return ENV.returnLong();
    }
}
// metadata.generator-version: pni 22.0.0.20
// sha256:b48deb29aa1455778bdf6109c035cf2cf2d977f32d753fb221c6257d9c851716
