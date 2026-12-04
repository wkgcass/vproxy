package io.vproxy.base.quic;

import io.vproxy.pni.Allocator;
import io.vproxy.pni.PNIEnv;
import io.vproxy.pni.PNIString;
import io.vproxy.quiche.QuicheConfig;
import io.vproxy.quiche.QuicheFunc;
import io.vproxy.quiche.QuicheTransportConfig;

import java.io.IOException;
import java.lang.ref.Reference;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

public final class QuicConfig implements AutoCloseable {
    private static final int QUICHE_PROTOCOL_VERSION = 1;

    public static final TransportLimits DEFAULT_TRANSPORT_LIMITS = new TransportLimits(
        90_000,
        10 * 1024 * 1024,
        1024 * 1024,
        1024 * 1024,
        1024 * 1024,
        128,
        3,
        65_535,
        1452,
        15 * 1024 * 1024,
        6 * 1024 * 1024,
        4
    );

    private QuicheConfig handle;
    private boolean retryEnabled = true;

    public record TransportLimits(
        long idleTimeoutMillis,
        long maxData,
        long maxStreamDataBidiLocal,
        long maxStreamDataBidiRemote,
        long maxStreamDataUni,
        long maxStreamsBidi,
        long maxStreamsUni,
        long maxReceiveUdpPayloadSize,
        long maxSendUdpPayloadSize,
        long maxConnectionWindow,
        long maxStreamWindow,
        long activeConnectionIdLimit
    ) {
        public TransportLimits {
            if (idleTimeoutMillis <= 0 || maxData <= 0 ||
                maxStreamDataBidiLocal <= 0 || maxStreamDataBidiRemote <= 0 || maxStreamDataUni <= 0 ||
                maxStreamsBidi < 0 || maxStreamsUni < 0 ||
                maxReceiveUdpPayloadSize < 1200 || maxReceiveUdpPayloadSize > 65_535 ||
                maxSendUdpPayloadSize < 1200 || maxSendUdpPayloadSize > 65_535 ||
                maxConnectionWindow <= 0 || maxStreamWindow <= 0 || activeConnectionIdLimit < 2) {
                throw new IllegalArgumentException("invalid QUIC transport limits");
            }
        }
    }

    public QuicConfig() {
        this(DEFAULT_TRANSPORT_LIMITS);
    }

    public QuicConfig(TransportLimits limits) {
        Objects.requireNonNull(limits, "limits");
        QuicheNative.version();
        handle = QuicheFunc.get().configNew(QUICHE_PROTOCOL_VERSION);
        if (handle == null) {
            throw new IllegalStateException("quiche_config_new returned null");
        }
        try {
            setTransportLimits(limits);
            setPacing(false);
        } catch (Throwable t) {
            close();
            throw t;
        }
    }

    public static boolean isNativeSupported() {
        return QuicheNative.isSupported();
    }

    public static String nativeVersion() {
        return QuicheNative.version();
    }

    public static boolean isVersionSupported(int version) {
        QuicheNative.version();
        try (var allocator = Allocator.ofConfined()) {
            return QuicheFunc.get().versionIsSupported(new PNIEnv(allocator), version);
        }
    }

    public QuicConfig setApplicationProtocols(List<String> protocols) {
        Objects.requireNonNull(protocols, "protocols");
        if (protocols.isEmpty()) {
            throw new IllegalArgumentException("at least one ALPN protocol is required");
        }
        int length = 0;
        for (var protocol : protocols) {
            Objects.requireNonNull(protocol, "protocol");
            int size = protocol.getBytes(StandardCharsets.US_ASCII).length;
            if (size == 0 || size > 255) {
                throw new IllegalArgumentException("invalid ALPN protocol length: " + size);
            }
            length = Math.addExact(length, size + 1);
        }
        var bytes = ByteBuffer.allocateDirect(length);
        for (var protocol : protocols) {
            var value = protocol.getBytes(StandardCharsets.US_ASCII);
            bytes.put((byte) value.length);
            bytes.put(value);
        }
        try (var allocator = Allocator.ofConfined()) {
            try {
                int ret = handle().setApplicationProtocols(new PNIEnv(allocator), bytes, 0, length);
                if (ret != 0) {
                    throw new IllegalArgumentException("quiche rejected ALPN protocols: " + ret);
                }
            } finally {
                Reference.reachabilityFence(bytes);
            }
        }
        return this;
    }

    public QuicConfig loadCertificateChain(String path) throws IOException {
        try (var allocator = Allocator.ofConfined()) {
            int ret = handle().loadCertChain(new PNIEnv(allocator), new PNIString(allocator, path));
            if (ret != 0) {
                throw new IOException("failed to load QUIC certificate chain " + path + ": " + ret);
            }
        }
        return this;
    }

    public QuicConfig loadPrivateKey(String path) throws IOException {
        try (var allocator = Allocator.ofConfined()) {
            int ret = handle().loadPrivateKey(new PNIEnv(allocator), new PNIString(allocator, path));
            if (ret != 0) {
                throw new IOException("failed to load QUIC private key " + path + ": " + ret);
            }
        }
        return this;
    }

    public QuicConfig loadVerifyLocations(String path) throws IOException {
        try (var allocator = Allocator.ofConfined()) {
            int ret = handle().loadVerifyLocations(new PNIEnv(allocator), new PNIString(allocator, path));
            if (ret != 0) {
                throw new IOException("failed to load QUIC trusted CAs " + path + ": " + ret);
            }
        }
        return this;
    }

    public QuicConfig setVerifyPeer(boolean verify) {
        try (var allocator = Allocator.ofConfined()) {
            handle().verifyPeer(new PNIEnv(allocator), verify);
        }
        return this;
    }

    public QuicConfig setTransportLimits(TransportLimits limits) {
        Objects.requireNonNull(limits, "limits");
        try (var allocator = Allocator.ofConfined()) {
            var config = new QuicheTransportConfig(allocator);
            config.setIdleTimeoutMillis(limits.idleTimeoutMillis);
            config.setMaxData(limits.maxData);
            config.setMaxStreamDataBidiLocal(limits.maxStreamDataBidiLocal);
            config.setMaxStreamDataBidiRemote(limits.maxStreamDataBidiRemote);
            config.setMaxStreamDataUni(limits.maxStreamDataUni);
            config.setMaxStreamsBidi(limits.maxStreamsBidi);
            config.setMaxStreamsUni(limits.maxStreamsUni);
            config.setMaxReceiveUdpPayloadSize(limits.maxReceiveUdpPayloadSize);
            config.setMaxSendUdpPayloadSize(limits.maxSendUdpPayloadSize);
            config.setMaxConnectionWindow(limits.maxConnectionWindow);
            config.setMaxStreamWindow(limits.maxStreamWindow);
            config.setActiveConnectionIdLimit(limits.activeConnectionIdLimit);
            int ret = handle().applyTransport(new PNIEnv(allocator), config);
            if (ret != 0) {
                throw new IllegalArgumentException("quiche rejected transport limits: " + ret);
            }
        }
        return this;
    }

    public QuicConfig setPacing(boolean enabled) {
        try (var allocator = Allocator.ofConfined()) {
            handle().enablePacing(new PNIEnv(allocator), enabled);
        }
        return this;
    }

    public QuicConfig setRetryEnabled(boolean enabled) {
        retryEnabled = enabled;
        return this;
    }

    boolean retryEnabled() {
        return retryEnabled;
    }

    public QuicConfig enableDatagram(int receiveQueueLength, int sendQueueLength) {
        if (receiveQueueLength < 0 || sendQueueLength < 0) {
            throw new IllegalArgumentException("DATAGRAM queue lengths cannot be negative");
        }
        try (var allocator = Allocator.ofConfined()) {
            int ret = handle().enableDatagram(new PNIEnv(allocator), true, receiveQueueLength, sendQueueLength);
            if (ret != 0) {
                throw new IllegalArgumentException("quiche rejected DATAGRAM queues: " + ret);
            }
        }
        return this;
    }

    QuicheConfig handle() {
        var h = handle;
        if (h == null) {
            throw new IllegalStateException("QUIC config is closed");
        }
        return h;
    }

    public boolean isClosed() {
        return handle == null;
    }

    @Override
    public void close() {
        var h = handle;
        if (h == null) {
            return;
        }
        handle = null;
        h.free();
    }
}
