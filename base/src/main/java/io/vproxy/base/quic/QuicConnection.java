package io.vproxy.base.quic;

import io.vproxy.base.util.ByteArray;
import io.vproxy.pni.Allocator;
import io.vproxy.pni.PNIEnv;
import io.vproxy.pni.PNIString;
import io.vproxy.pni.array.IntArray;
import io.vproxy.pni.array.LongArray;
import io.vproxy.quiche.QuicheConn;
import io.vproxy.quiche.QuicheConnectionIdIter;
import io.vproxy.base.quic.h3.H3Session;
import io.vproxy.quiche.QuicheFunc;
import io.vproxy.quiche.QuicheH3Config;
import io.vproxy.quiche.QuicheH3Conn;
import io.vproxy.quiche.QuicheH3Event;
import io.vproxy.quiche.QuicheSendInfo;
import io.vproxy.vfd.IP;
import io.vproxy.vfd.IPPort;

import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.ref.Reference;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

public final class QuicConnection implements AutoCloseable {
    private static final int BUFFER_SIZE = 65_535;
    private static final int QUICHE_ERR_DONE = -1;
    private static final int QUICHE_ERR_BUFFER_TOO_SHORT = -2;
    private static final int QUICHE_ERR_INVALID_STATE = -6;

    private final Thread owner;
    private final QuicConfig config;
    private final Allocator allocator;
    private final PNIEnv env;
    private final QuicheSendInfo sendInfo;
    private final IntArray streamFin;
    private final LongArray streamError;
    private final ByteBuffer readScratch = ByteBuffer.allocateDirect(BUFFER_SIZE);
    private final ByteBuffer writeScratch = ByteBuffer.allocateDirect(BUFFER_SIZE);
    private final ByteBuffer recvFromAddress = ByteBuffer.allocateDirect(16);
    private final ByteBuffer recvToAddress = ByteBuffer.allocateDirect(16);
    private final NativeAddress localAddress;
    private final NativeAddress peerAddress;
    private QuicheConn handle;
    private H3Session h3Session;
    private Runnable progressHandler;
    private long cachedReadableStream = -1;
    private long cachedWritableStream = -1;

    public record StreamReadResult(long result, boolean fin, long errorCode) {
        public boolean isEof() {
            return result == 0 && fin;
        }
    }

    public record StreamWriteResult(long result, long errorCode) {
    }

    public enum DatagramSendResult {
        QUEUED,
        WOULD_BLOCK,
        TOO_LONG,
        NOT_NEGOTIATED,
        CLOSED,
    }

    public enum Shutdown {
        READ(0),
        WRITE(1);

        final int value;

        Shutdown(int value) {
            this.value = value;
        }
    }

    record SentPacket(int length, IPPort from, IPPort to,
                      int fromScope, int toScope, long pacingDelayNanos) {
    }

    private record NativeAddress(int family, ByteBuffer bytes, int length, int port, int scope) {
        static NativeAddress of(IPPort address, int scope) {
            Objects.requireNonNull(address, "address");
            if (scope < 0) {
                throw new IllegalArgumentException("negative IPv6 scope");
            }
            var raw = address.getAddress().getAddress();
            var buffer = ByteBuffer.allocateDirect(raw.length);
            buffer.put(raw).flip();
            return new NativeAddress(raw.length == 4 ? 4 : 6, buffer, raw.length, address.getPort(), scope);
        }
    }

    private QuicConnection(QuicConfig config, String serverName, byte[] sourceConnectionId,
                           byte[] originalDestinationConnectionId,
                           IPPort localAddress, IPPort peerAddress,
                           int localScope, int peerScope, boolean server) throws IOException {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(sourceConnectionId, "sourceConnectionId");
        if (sourceConnectionId.length == 0 || sourceConnectionId.length > 20) {
            throw new IllegalArgumentException("source connection ID must contain 1 to 20 bytes");
        }
        if (originalDestinationConnectionId != null && originalDestinationConnectionId.length > 20) {
            throw new IllegalArgumentException("original destination connection ID is too long");
        }
        this.owner = Thread.currentThread();
        this.config = config;
        this.localAddress = NativeAddress.of(localAddress, localScope);
        this.peerAddress = NativeAddress.of(peerAddress, peerScope);
        allocator = Allocator.ofConfined();
        env = new PNIEnv(allocator);
        sendInfo = new QuicheSendInfo(allocator);
        streamFin = new IntArray(allocator, 1);
        streamError = new LongArray(allocator, 1);
        var scid = directBytes(sourceConnectionId);
        var odcid = directBytes(originalDestinationConnectionId == null ? new byte[0] : originalDestinationConnectionId);
        if (server) {
            handle = QuicheFunc.get().accept(env, scid, scid.capacity(), odcid, odcid.capacity(),
                this.localAddress.family, this.localAddress.bytes, this.localAddress.length,
                this.localAddress.port, this.localAddress.scope,
                this.peerAddress.family, this.peerAddress.bytes, this.peerAddress.length,
                this.peerAddress.port, this.peerAddress.scope, config.handle());
        } else {
            handle = QuicheFunc.get().connect(env, serverName == null ? null : new PNIString(allocator, serverName),
                scid, scid.capacity(),
                this.localAddress.family, this.localAddress.bytes, this.localAddress.length,
                this.localAddress.port, this.localAddress.scope,
                this.peerAddress.family, this.peerAddress.bytes, this.peerAddress.length,
                this.peerAddress.port, this.peerAddress.scope, config.handle());
        }
        Reference.reachabilityFence(scid);
        Reference.reachabilityFence(odcid);
        if (handle == null) {
            allocator.close();
            throw new IOException(server ? "quiche_accept failed" : "quiche_connect failed");
        }
    }

    static QuicConnection connect(QuicConfig config, String serverName, IPPort localAddress, IPPort peerAddress,
                                  byte[] sourceConnectionId) throws IOException {
        return new QuicConnection(config, serverName, sourceConnectionId, null,
            localAddress, peerAddress, 0, 0, false);
    }

    static QuicConnection accept(QuicConfig config, IPPort localAddress, IPPort peerAddress,
                                 byte[] sourceConnectionId, byte[] originalDestinationConnectionId) throws IOException {
        return new QuicConnection(config, null, sourceConnectionId, originalDestinationConnectionId,
            localAddress, peerAddress, 0, 0, true);
    }

    private static ByteBuffer directBytes(byte[] bytes) {
        var buffer = ByteBuffer.allocateDirect(bytes.length);
        buffer.put(bytes).flip();
        return buffer;
    }

    void setProgressHandler(Runnable progressHandler) {
        this.progressHandler = progressHandler;
    }

    private void progress() {
        var handler = progressHandler;
        if (handler != null) {
            handler.run();
        }
    }

    public H3Session createHttp3Session(H3Session.Listener listener) throws IOException {
        return createHttp3Session(listener, false);
    }

    public H3Session createHttp3Session(H3Session.Listener listener, boolean extendedConnect) throws IOException {
        return createHttp3Session(listener, new H3ConfigOptions(extendedConnect, List.of()));
    }

    public H3Session createHttp3Session(H3Session.Listener listener, H3ConfigOptions options) throws IOException {
        handle();
        Objects.requireNonNull(listener, "listener");
        Objects.requireNonNull(options, "options");
        if (h3Session != null) {
            throw new IllegalStateException("an HTTP/3 session is already attached");
        }
        if (!Arrays.equals(applicationProtocol(), "h3".getBytes(StandardCharsets.US_ASCII))) {
            throw new IOException("HTTP/3 requires the negotiated h3 ALPN");
        }
        var session = new H3Session(this, new H3Support(this, options), listener);
        h3Session = session;
        try {
            session.progress();
        } catch (RuntimeException | Error t) {
            session.close();
            h3Session = null;
            throw t;
        }
        progress();
        return session;
    }

    public record H3ConfigOptions(boolean extendedConnect, List<long[]> additionalSettings) {
        public H3ConfigOptions {
            additionalSettings = additionalSettings == null ? List.of() : List.copyOf(additionalSettings);
            for (var pair : additionalSettings) {
                if (pair == null || pair.length != 2 || pair[0] < 0 || pair[1] < 0) {
                    throw new IllegalArgumentException("invalid additional HTTP/3 setting");
                }
            }
        }
    }

    void progressProtocol() {
        var session = h3Session;
        if (session != null) {
            session.progress();
        }
    }

    public void detachHttp3Session(H3Session session) {
        if (h3Session == session) {
            h3Session = null;
        }
    }

    private void checkRawAccess() {
        if (h3Session != null) {
            throw new IllegalStateException("raw QUIC streams and DATAGRAMs are owned by HTTP/3");
        }
    }

    private QuicheConn handle() {
        if (Thread.currentThread() != owner) {
            throw new IllegalStateException("QUIC connection called from a non-owner thread");
        }
        var h = handle;
        if (h == null) {
            throw new IllegalStateException("QUIC connection is freed");
        }
        return h;
    }

    public boolean isOwnerThread() {
        return Thread.currentThread() == owner;
    }

    public IPPort getLocalAddress() {
        return nativeAddress(localAddress);
    }

    public IPPort getPeerAddress() {
        return nativeAddress(peerAddress);
    }

    private static IPPort nativeAddress(NativeAddress address) {
        var raw = new byte[address.length];
        address.bytes.duplicate().get(raw);
        return new IPPort(IP.from(raw), address.port);
    }

    long receive(ByteBuffer packet, IPPort from, IPPort to) {
        handle();
        Objects.requireNonNull(packet, "packet");
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        var fromRaw = from.getAddress().getAddress();
        var toRaw = to.getAddress().getAddress();
        recvFromAddress.clear();
        recvFromAddress.put(fromRaw).flip();
        recvToAddress.clear();
        recvToAddress.put(toRaw).flip();
        int fromFamily = fromRaw.length == 4 ? 4 : 6;
        int toFamily = toRaw.length == 4 ? 4 : 6;
        ByteBuffer input = packet;
        int off = packet.position();
        int len = packet.remaining();
        if (!packet.isDirect()) {
            if (len > readScratch.capacity()) {
                throw new IllegalArgumentException("UDP packet is too large: " + len);
            }
            readScratch.clear();
            readScratch.put(packet.duplicate()).flip();
            input = readScratch;
            off = 0;
        }
        try {
            return handle().receive(env, input, off, len,
                fromFamily, recvFromAddress, fromRaw.length, from.getPort(), 0,
                toFamily, recvToAddress, toRaw.length, to.getPort(), 0);
        } finally {
            Reference.reachabilityFence(input);
            Reference.reachabilityFence(recvFromAddress);
            Reference.reachabilityFence(recvToAddress);
        }
    }

    SentPacket send(ByteBuffer packet) throws IOException {
        handle();
        if (!packet.isDirect()) {
            throw new IllegalArgumentException("QUIC output buffer must be direct");
        }
        int off = packet.position();
        int cap = packet.remaining();
        long sent;
        try {
            sent = handle().send(env, packet, off, cap, sendInfo);
        } finally {
            Reference.reachabilityFence(packet);
        }
        if (sent == QUICHE_ERR_DONE) {
            return null;
        }
        if (sent < 0) {
            throw new IOException("quiche_conn_send failed: " + sent);
        }
        int len = Math.toIntExact(sent);
        packet.limit(off + len);
        var from = sentAddress(sendInfo.getFromFamily(), sendInfo.getFromAddress(), sendInfo.getFromPort());
        var to = sentAddress(sendInfo.getToFamily(), sendInfo.getToAddress(), sendInfo.getToPort());
        return new SentPacket(len, from, to, sendInfo.getFromScope(), sendInfo.getToScope(),
            sendInfo.getPacingDelayNanos());
    }

    private static IPPort sentAddress(byte family, MemorySegment memory, short port) throws IOException {
        var raw = memory.toArray(ValueLayout.JAVA_BYTE);
        if (family == 4) {
            raw = Arrays.copyOf(raw, 4);
        } else if (family != 6) {
            throw new IOException("quiche returned an unsupported address family: " + family);
        }
        return new IPPort(IP.from(raw), Short.toUnsignedInt(port));
    }

    public boolean isEstablished() {
        if (Thread.currentThread() != owner) {
            throw new IllegalStateException("QUIC connection called from a non-owner thread");
        }
        var h = handle;
        return h != null && h.isEstablished(env);
    }

    public boolean isClosed() {
        var h = handle;
        return h == null || handle().isClosed(env);
    }

    public boolean isDraining() {
        var h = handle;
        return h == null || handle().isDraining(env);
    }

    List<byte[]> sourceIds() throws IOException {
        return copySourceIds(handle().sourceIds(env, false));
    }

    List<byte[]> retiredSourceIds() throws IOException {
        return copySourceIds(handle().sourceIds(env, true));
    }

    private List<byte[]> copySourceIds(QuicheConnectionIdIter iterator) throws IOException {
        if (iterator == null) {
            return List.of();
        }
        var result = new ArrayList<byte[]>();
        var buffer = ByteBuffer.allocateDirect(20);
        try {
            while (true) {
                int length = iterator.next(env, buffer, 0, buffer.capacity());
                if (length == QUICHE_ERR_DONE) {
                    break;
                }
                if (length <= 0 || length > buffer.capacity()) {
                    throw new IOException("quiche returned an invalid source connection ID length: " + length);
                }
                var id = new byte[length];
                buffer.duplicate().get(id);
                result.add(id);
            }
        } finally {
            Reference.reachabilityFence(buffer);
            iterator.free(env);
        }
        return result;
    }

    long sourceIdsLeft() {
        return handle().sourceIdsLeft(env);
    }

    long addSourceId(byte[] cid, byte[] resetToken) throws IOException {
        handle();
        Objects.requireNonNull(cid, "cid");
        Objects.requireNonNull(resetToken, "resetToken");
        var id = directBytes(cid);
        var token = directBytes(resetToken);
        streamError.set(0, 0);
        int result;
        try {
            result = handle().newSourceId(env, id, id.capacity(), token, token.capacity(), true, streamError);
        } finally {
            Reference.reachabilityFence(id);
            Reference.reachabilityFence(token);
        }
        if (result != 0) {
            throw new IOException("quiche_conn_new_scid failed: " + result);
        }
        progress();
        return streamError.get(0);
    }

    public long timeoutAsNanos() {
        return handle().timeoutAsNanos(env);
    }

    public void onTimeout() {
        handle().onTimeout(env);
        progress();
    }

    public int initiateClose(long errorCode, String reason) {
        handle();
        var bytes = reason == null ? new byte[0] : reason.getBytes(StandardCharsets.UTF_8);
        var buffer = directBytes(bytes);
        int result;
        try {
            result = handle().close(env, true, errorCode, buffer, 0, bytes.length);
        } finally {
            Reference.reachabilityFence(buffer);
        }
        progress();
        return result;
    }

    public StreamWriteResult sendStream(long streamId, ByteBuffer data, boolean fin) {
        checkRawAccess();
        handle();
        if (cachedWritableStream == streamId) {
            cachedWritableStream = -1;
        }
        Objects.requireNonNull(data, "data");
        ByteBuffer input = data;
        int off = data.position();
        int len = data.remaining();
        if (!data.isDirect()) {
            len = Math.min(len, writeScratch.capacity());
            boolean all = len == data.remaining();
            writeScratch.clear();
            writeScratch.limit(len);
            var copy = data.duplicate();
            copy.limit(copy.position() + len);
            writeScratch.put(copy).flip();
            input = writeScratch;
            off = 0;
            fin = fin && all;
        }
        streamError.set(0, 0);
        long sent;
        try {
            sent = handle().streamSend(env, streamId, input, off, len, fin, streamError);
        } finally {
            Reference.reachabilityFence(input);
        }
        if (sent > 0) {
            data.position(data.position() + Math.toIntExact(sent));
        }
        var result = new StreamWriteResult(sent, streamError.get(0));
        if (sent > 0 || sent == 0 && fin) {
            progress();
        }
        return result;
    }

    public StreamReadResult receiveStream(long streamId, ByteBuffer destination) {
        checkRawAccess();
        handle();
        if (cachedReadableStream == streamId) {
            cachedReadableStream = -1;
        }
        Objects.requireNonNull(destination, "destination");
        if (destination.isReadOnly()) {
            throw new IllegalArgumentException("destination is read-only");
        }
        ByteBuffer output = destination;
        int off = destination.position();
        int cap = destination.remaining();
        if (!destination.isDirect()) {
            cap = Math.min(cap, readScratch.capacity());
            readScratch.clear();
            readScratch.limit(cap);
            output = readScratch;
            off = 0;
        }
        streamError.set(0, 0);
        streamFin.set(0, 0);
        long received;
        try {
            received = handle().streamReceive(env, streamId, output, off, cap, streamFin, streamError);
        } finally {
            Reference.reachabilityFence(output);
        }
        if (received > 0) {
            int len = Math.toIntExact(received);
            if (destination.isDirect()) {
                destination.position(destination.position() + len);
            } else {
                readScratch.position(0).limit(len);
                destination.put(readScratch);
            }
        }
        var result = new StreamReadResult(received, streamFin.get(0) != 0, streamError.get(0));
        progress();
        return result;
    }

    public long sendAckEliciting() {
        handle();
        long result = handle().sendAckEliciting(env);
        if (result < 0) {
            return result;
        }
        progress();
        return result;
    }

    public boolean isStreamReadable(long streamId) {
        checkRawAccess();
        return handle().isStreamReadable(env, streamId);
    }

    public long readableStream() {
        checkRawAccess();
        if (cachedReadableStream < 0) {
            cachedReadableStream = handle().readableStream(env);
        }
        return cachedReadableStream;
    }

    public long pollReadableStream() {
        long result = readableStream();
        cachedReadableStream = -1;
        return result;
    }

    public long writableStream() {
        checkRawAccess();
        if (cachedWritableStream < 0) {
            cachedWritableStream = handle().writableStream(env);
        }
        return cachedWritableStream;
    }

    public long pollWritableStream() {
        long result = writableStream();
        cachedWritableStream = -1;
        return result;
    }

    public long streamCapacity(long streamId) {
        checkRawAccess();
        return handle().streamCapacity(env, streamId);
    }

    public int shutdownStream(long streamId, Shutdown direction, long errorCode) {
        checkRawAccess();
        Objects.requireNonNull(direction, "direction");
        if (cachedReadableStream == streamId) {
            cachedReadableStream = -1;
        }
        if (cachedWritableStream == streamId) {
            cachedWritableStream = -1;
        }
        int result = handle().streamShutdown(env, streamId, direction.value, errorCode);
        progress();
        return result;
    }

    public int prioritizeStream(long streamId, int urgency, boolean incremental) {
        checkRawAccess();
        if (urgency < 0 || urgency > 255) {
            throw new IllegalArgumentException("stream urgency must be between 0 and 255");
        }
        int result = handle().streamPriority(env, streamId, (byte) urgency, incremental);
        progress();
        return result;
    }

    public long peerBidirectionalStreamsLeft() {
        return handle().peerBidirectionalStreamsLeft(env);
    }

    public long datagramMaxWritableLength() {
        checkRawAccess();
        return datagramMaxWritableLengthInternal();
    }

    private long datagramMaxWritableLengthInternal() {
        return handle().datagramMaxWritableLength(env);
    }

    public long datagramReceiveFrontLength() {
        checkRawAccess();
        return datagramReceiveFrontLengthInternal();
    }

    private long datagramReceiveFrontLengthInternal() {
        return handle().datagramReceiveFrontLength(env);
    }

    public DatagramSendResult trySendDatagram(ByteBuffer payload) throws IOException {
        checkRawAccess();
        return trySendDatagramInternal(payload);
    }

    DatagramSendResult trySendDatagramInternal(ByteBuffer payload) throws IOException {
        handle();
        Objects.requireNonNull(payload, "payload");
        boolean queued = false;
        try {
            long maximum = datagramMaxWritableLengthInternal();
            if (maximum < 0) {
                return isClosed() ? DatagramSendResult.CLOSED : DatagramSendResult.NOT_NEGOTIATED;
            }
            int len = payload.remaining();
            if (len > maximum) {
                return DatagramSendResult.TOO_LONG;
            }
            ByteBuffer input = payload;
            int off = payload.position();
            if (!payload.isDirect()) {
                writeScratch.clear();
                writeScratch.put(payload.duplicate()).flip();
                input = writeScratch;
                off = 0;
            }
            long sent;
            try {
                sent = handle().datagramSend(env, input, off, len);
            } finally {
                Reference.reachabilityFence(input);
            }
            if (sent == len) {
                payload.position(payload.position() + len);
                queued = true;
                return DatagramSendResult.QUEUED;
            }
            if (sent == QUICHE_ERR_DONE) {
                return DatagramSendResult.WOULD_BLOCK;
            }
            if (sent == QUICHE_ERR_BUFFER_TOO_SHORT) {
                return DatagramSendResult.TOO_LONG;
            }
            if (sent == QUICHE_ERR_INVALID_STATE) {
                return isClosed() ? DatagramSendResult.CLOSED : DatagramSendResult.NOT_NEGOTIATED;
            }
            if (isClosed()) {
                return DatagramSendResult.CLOSED;
            }
            throw new IOException("quiche_conn_dgram_send failed: " + sent);
        } finally {
            if (queued) {
                progress();
            }
        }
    }

    public long receiveDatagram(ByteBuffer destination) {
        checkRawAccess();
        return receiveDatagramInternal(destination);
    }

    private long receiveDatagramInternal(ByteBuffer destination) {
        handle();
        Objects.requireNonNull(destination, "destination");
        if (destination.isReadOnly()) {
            throw new IllegalArgumentException("destination is read-only");
        }
        long front = datagramReceiveFrontLengthInternal();
        if (front < 0 || front > destination.remaining()) {
            return front > destination.remaining() ? QUICHE_ERR_BUFFER_TOO_SHORT : front;
        }
        ByteBuffer output = destination;
        int off = destination.position();
        int cap = destination.remaining();
        if (!destination.isDirect()) {
            cap = Math.min(cap, readScratch.capacity());
            if (front > cap) {
                return QUICHE_ERR_BUFFER_TOO_SHORT;
            }
            readScratch.clear();
            readScratch.limit(cap);
            output = readScratch;
            off = 0;
        }
        long received;
        try {
            received = handle().datagramReceive(env, output, off, cap);
        } finally {
            Reference.reachabilityFence(output);
        }
        if (received > 0) {
            int len = Math.toIntExact(received);
            if (destination.isDirect()) {
                destination.position(destination.position() + len);
            } else {
                readScratch.position(0).limit(len);
                destination.put(readScratch);
            }
        }
        progress();
        return received;
    }

    public byte[] applicationProtocol() throws IOException {
        var output = ByteBuffer.allocateDirect(255);
        long len;
        try {
            len = handle().applicationProtocol(env, output, 0, output.capacity());
            if (len < 0) {
                throw new IOException("failed to read negotiated ALPN: " + len);
            }
            var result = new byte[Math.toIntExact(len)];
            output.get(result);
            return result;
        } finally {
            Reference.reachabilityFence(output);
        }
    }

    public byte[] peerCertificate() throws IOException {
        long len = handle().peerCertificateLength(env);
        if (len < 0) {
            throw new IOException("failed to read peer certificate length: " + len);
        }
        if (len == 0) {
            return null;
        }
        var output = ByteBuffer.allocateDirect(Math.toIntExact(len));
        try {
            long copied = handle().peerCertificate(env, output, 0, output.capacity());
            if (copied != len) {
                throw new IOException("failed to copy peer certificate: " + copied);
            }
            return ByteArray.from(output).toJavaArray();
        } finally {
            Reference.reachabilityFence(output);
        }
    }

    public static final class H3Support implements AutoCloseable {
        private static final int MAX_HEADER_BYTES = 256 * 1024;
        private final QuicConnection connection;
        private final Allocator allocator = Allocator.ofConfined();
        private final PNIEnv env = new PNIEnv(allocator);
        private final LongArray eventPointer = new LongArray(allocator, 1);
        private final IntArray used = new IntArray(allocator, 1);
        private final ByteBuffer scratch = ByteBuffer.allocateDirect(BUFFER_SIZE);
        private final QuicheH3Config config;
        private QuicheH3Conn handle;

        private H3Support(QuicConnection connection, H3ConfigOptions options) throws IOException {
            this.connection = connection;
            config = QuicheFunc.get().h3ConfigNew();
            if (config == null) {
                allocator.close();
                throw new IOException("quiche_h3_config_new returned null");
            }
            try {
                if (options.extendedConnect()) {
                    config.enableExtendedConnect(env, true);
                }
                var additional = options.additionalSettings();
                if (!additional.isEmpty()) {
                    int len = additional.size();
                    try (var settingAllocator = Allocator.ofConfined()) {
                        var ids = new LongArray(settingAllocator, len);
                        var values = new LongArray(settingAllocator, len);
                        for (int i = 0; i < len; ++i) {
                            var pair = additional.get(i);
                            ids.set(i, pair[0]);
                            values.set(i, pair[1]);
                        }
                        int ret = config.setAdditionalSettings(env, ids, values, len);
                        if (ret != 0) {
                            throw new IOException("quiche_h3_config_set_additional_settings failed: " + ret);
                        }
                    }
                }
                handle = config.newWithTransport(env, connection.handle());
                if (handle == null) {
                    throw new IOException("quiche_h3_conn_new_with_transport failed");
                }
            } catch (Throwable t) {
                config.free();
                allocator.close();
                throw t;
            }
        }

        private QuicheH3Conn handle() {
            var h = handle;
            if (h == null) {
                throw new IllegalStateException("HTTP/3 session is closed");
            }
            return h;
        }

        public long sendRequest(byte[] headers, int count, boolean fin) {
            var input = directBytes(headers);
            long result;
            try {
                result = handle().sendRequest(env, connection.handle(), input, 0, headers.length, count, fin);
            } finally {
                Reference.reachabilityFence(input);
            }
            if (result >= 0) {
                connection.progress();
            }
            return result;
        }

        public int sendResponse(long streamId, byte[] headers, int count, boolean fin) {
            var input = directBytes(headers);
            int result;
            try {
                result = handle().sendResponse(env, connection.handle(), streamId,
                    input, 0, headers.length, count, fin);
            } finally {
                Reference.reachabilityFence(input);
            }
            if (result >= 0) {
                connection.progress();
            }
            return result;
        }

        public long sendBody(long streamId, ByteBuffer body, boolean fin) {
            var input = body;
            int off = body.position();
            int len = body.remaining();
            if (!body.isDirect()) {
                len = Math.min(len, scratch.capacity());
                boolean all = len == body.remaining();
                scratch.clear();
                scratch.limit(len);
                var copy = body.duplicate();
                copy.limit(copy.position() + len);
                scratch.put(copy).flip();
                input = scratch;
                off = 0;
                fin = fin && all;
            }
            long result;
            try {
                result = handle().sendBody(env, connection.handle(), streamId, input, off, len, fin);
            } finally {
                Reference.reachabilityFence(input);
            }
            if (result > 0) {
                body.position(body.position() + Math.toIntExact(result));
            }
            if (result > 0 || result == 0 && fin) {
                connection.progress();
            }
            return result;
        }

        public long receiveBody(long streamId, ByteBuffer destination) {
            var output = destination;
            int off = destination.position();
            int cap = destination.remaining();
            if (!destination.isDirect()) {
                cap = Math.min(cap, scratch.capacity());
                scratch.clear();
                scratch.limit(cap);
                output = scratch;
                off = 0;
            }
            long result;
            try {
                result = handle().receiveBody(env, connection.handle(), streamId, output, off, cap);
            } finally {
                Reference.reachabilityFence(output);
            }
            if (result > 0) {
                int length = Math.toIntExact(result);
                if (destination.isDirect()) {
                    destination.position(destination.position() + length);
                } else {
                    scratch.position(0).limit(length);
                    destination.put(scratch);
                }
            }
            connection.progress();
            return result;
        }

        public PolledEvent poll() throws IOException {
            eventPointer.set(0, 0);
            long id = handle().poll(env, connection.handle(), eventPointer);
            long pointer = eventPointer.get(0);
            if (id < 0 || pointer == 0) {
                if (pointer != 0) {
                    new QuicheH3Event(MemorySegment.ofAddress(pointer)).free();
                }
                return new PolledEvent(id, null);
            }
            var nativeEvent = new QuicheH3Event(MemorySegment.ofAddress(pointer));
            try {
                int type = nativeEvent.type(env);
                List<H3Session.Header> headers = type == 0 ? copyHeaders(nativeEvent) : List.of();
                boolean more = type == 0 && nativeEvent.hasMoreFrames(env);
                byte[] priority = type == 5 ? takePriority(id) : null;
                long reset = type == 4 ? nativeEvent.resetError(env) : 0;
                return new PolledEvent(id, new Event(id, type, more, headers, priority, reset));
            } finally {
                nativeEvent.free();
            }
        }

        private List<H3Session.Header> copyHeaders(QuicheH3Event event) throws IOException {
            int capacity = 4096;
            while (true) {
                var output = ByteBuffer.allocateDirect(capacity);
                try {
                    used.set(0, 0);
                    int count = event.copyHeaders(env, output, 0, capacity, used);
                    if (count == QUICHE_ERR_BUFFER_TOO_SHORT) {
                        if (capacity >= MAX_HEADER_BYTES) {
                            throw new IOException("HTTP/3 headers exceed " + MAX_HEADER_BYTES + " bytes");
                        }
                        capacity = Math.min(capacity * 2, MAX_HEADER_BYTES);
                        continue;
                    }
                    if (count < 0 || count > 1024) {
                        throw new IOException("failed to copy HTTP/3 headers: " + count);
                    }
                    int length = used.get(0);
                    if (length < 0 || length > capacity) {
                        throw new IOException("invalid copied HTTP/3 header length: " + length);
                    }
                    output.limit(length);
                    var headers = new ArrayList<H3Session.Header>(count);
                    for (int i = 0; i < count; ++i) {
                        if (output.remaining() < 8) {
                            throw new IOException("truncated HTTP/3 header block");
                        }
                        int nameLength = output.getInt();
                        int valueLength = output.getInt();
                        if (nameLength < 0 || valueLength < 0 || output.remaining() < nameLength ||
                            output.remaining() - nameLength < valueLength) {
                            throw new IOException("invalid HTTP/3 header lengths");
                        }
                        var name = new byte[nameLength];
                        var value = new byte[valueLength];
                        output.get(name).get(value);
                        headers.add(new H3Session.Header(new String(name, StandardCharsets.ISO_8859_1),
                            new String(value, StandardCharsets.ISO_8859_1)));
                    }
                    if (output.hasRemaining()) {
                        throw new IOException("unexpected trailing HTTP/3 header data");
                    }
                    return List.copyOf(headers);
                } finally {
                    Reference.reachabilityFence(output);
                }
            }
        }

        private byte[] takePriority(long streamId) throws IOException {
            var output = ByteBuffer.allocateDirect(65_535);
            try {
                used.set(0, 0);
                int result = handle().takeLastPriorityUpdate(env, streamId, output, 0, output.capacity(), used);
                if (result != 0) {
                    throw new IOException("failed to copy HTTP/3 PRIORITY_UPDATE: " + result);
                }
                int length = used.get(0);
                if (length < 0 || length > output.capacity()) {
                    throw new IOException("invalid HTTP/3 priority length: " + length);
                }
                var priority = new byte[length];
                output.get(priority);
                return priority;
            } finally {
                Reference.reachabilityFence(output);
            }
        }

        public long resetError(long streamId) throws IOException {
            connection.streamError.set(0, 0);
            connection.streamFin.set(0, 0);
            scratch.clear().limit(0);
            long result = connection.handle().streamReceive(env, streamId, scratch, 0, 0,
                connection.streamFin, connection.streamError);
            if (result != -16) {
                throw new IOException("HTTP/3 reset did not expose its transport error on stream " +
                    streamId + ": " + result);
            }
            return connection.streamError.get(0);
        }

        public int reset(long streamId, long errorCode) {
            int result = connection.handle().streamShutdown(env, streamId, Shutdown.READ.value, errorCode);
            int writeResult = connection.handle().streamShutdown(env, streamId, Shutdown.WRITE.value, errorCode);
            connection.progress();
            return result != 0 ? result : writeResult;
        }

        public int sendGoAway(long id) {
            int result = handle().sendGoAway(env, connection.handle(), id);
            connection.progress();
            return result;
        }

        public int sendPriorityUpdate(long streamId, int urgency, boolean incremental) {
            int result = handle().sendPriorityUpdate(env, connection.handle(), streamId, (byte) urgency, incremental);
            connection.progress();
            return result;
        }

        public boolean datagramEnabledByPeer() {
            return handle().datagramEnabledByPeer(env, connection.handle());
        }

        public long datagramMaxWritableLength() {
            return connection.datagramMaxWritableLengthInternal();
        }

        public long datagramFrontLength() {
            return connection.datagramReceiveFrontLengthInternal();
        }

        public long receiveDatagram(ByteBuffer destination) {
            return connection.receiveDatagramInternal(destination);
        }

        public DatagramSendResult sendDatagram(ByteBuffer payload) throws IOException {
            return connection.trySendDatagramInternal(payload);
        }

        public void requestProgress() {
            connection.progress();
        }

        @Override
        public void close() {
            var h = handle;
            if (h == null) {
                return;
            }
            handle = null;
            try {
                h.free(env);
            } finally {
                try {
                    config.free();
                } finally {
                    allocator.close();
                }
            }
        }

        public record Event(long id, int type, boolean hasMoreFrames, List<H3Session.Header> headers,
                            byte[] priority, long resetError) {
        }

        public record PolledEvent(long result, Event event) {
        }
    }

    @Override
    public void close() {
        var h = handle;
        if (h == null) {
            return;
        }
        if (Thread.currentThread() != owner) {
            throw new IllegalStateException("QUIC connection closed from a non-owner thread");
        }
        handle = null;
        progressHandler = null;
        var session = h3Session;
        h3Session = null;
        if (session != null) {
            session.connectionClosed();
        }
        try {
            h.free(env);
        } finally {
            allocator.close();
        }
    }

    @Override
    public String toString() {
        return "QuicConnection{" + getLocalAddress() + " -> " + getPeerAddress() + "}";
    }
}
