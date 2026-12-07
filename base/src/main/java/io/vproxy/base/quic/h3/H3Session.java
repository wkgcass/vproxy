package io.vproxy.base.quic.h3;

import io.vproxy.base.quic.QuicConnection;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class H3Session implements AutoCloseable {
    public static final long H3_DATAGRAM_ERROR = 0x33;
    private static final int H3_DONE = -1;
    private static final int H3_STREAM_BLOCKED = -13;
    private static final int H3_TRANSPORT_DONE = -1001;
    private static final int H3_TRANSPORT_RESET = -1016;
    private static final int POLL_BUDGET = 64;
    private static final int BODY_CHUNK_SIZE = 16 * 1024;
    private static final int MAX_QUEUED_BODY_BYTES = 4 * 1024 * 1024;
    private static final int MAX_REQUEST_BODY_BYTES = 1024 * 1024;

    private final QuicConnection connection;
    private final QuicConnection.H3Support support;
    private final Listener listener;
    private final Map<Long, Request> requests = new HashMap<>();
    private final ArrayDeque<Write> pendingRequests = new ArrayDeque<>();
    private final ArrayDeque<Request> writableRequests = new ArrayDeque<>();
    private final ByteBuffer bodyBuffer = ByteBuffer.allocateDirect(BODY_CHUNK_SIZE);
    private final ByteBuffer datagramBuffer = ByteBuffer.allocateDirect(65_535);
    private boolean closed;
    private boolean paused;
    private boolean progressing;
    private boolean progressRequested;
    private Long pendingBody;
    private Long peerGoAwayId;
    private IOException failure;
    private long failureErrorCode;
    private int queuedBodyBytes;
    private long receivedDatagrams;
    private long droppedDatagrams;
    private long partialBodyWrites;

    public H3Session(QuicConnection connection, QuicConnection.H3Support support, Listener listener) {
        this.connection = connection;
        this.support = support;
        this.listener = listener;
    }

    @FunctionalInterface
    public interface Listener {
        boolean onEvent(H3Session session, H3Event event);
    }

    public record Header(String name, String value) {
        public Header {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(value, "value");
        }
    }

    public enum EventType {
        HEADERS,
        DATA,
        FINISHED,
        RESET,
        DATAGRAM,
        GOAWAY,
        PRIORITY_UPDATE,
    }

    public record H3Event(EventType type, long streamId, List<Header> headers,
                          byte[] body, long errorCode, byte[] priority) {
        public H3Event {
            headers = List.copyOf(headers);
        }
    }

    public static final class Request {
        private long id = -1;
        private boolean datagramEnabled;
        private boolean localHeadersSent;
        private boolean localFinished;
        private boolean localFinishQueued;
        private boolean remoteFinished;
        private boolean responseQueued;
        private int queuedBodyBytes;
        private final ArrayDeque<Write> writes = new ArrayDeque<>();
        private boolean writeQueued;

        private Request(boolean datagram) {
            this(-1, datagram);
        }

        private Request(long id, boolean datagram) {
            this.id = id;
            this.datagramEnabled = datagram;
        }

        public long streamId() {
            return id;
        }

        public boolean isDatagramEnabled() {
            return datagramEnabled;
        }

        public boolean isLocalFinished() {
            return localFinished;
        }

        public boolean isRemoteFinished() {
            return remoteFinished;
        }
    }

    private static final class Write {
        final Request request;
        final byte[] headers;
        final int headerCount;
        final ByteBuffer body;
        final boolean fin;
        final boolean response;

        Write(Request request, byte[] headers, int headerCount, boolean fin, boolean response) {
            this.request = request;
            this.headers = headers;
            this.headerCount = headerCount;
            this.fin = fin;
            this.response = response;
            this.body = null;
        }

        Write(Request request, ByteBuffer body, boolean fin) {
            this.request = request;
            this.body = body;
            this.fin = fin;
            this.headers = null;
            this.headerCount = 0;
            this.response = false;
        }
    }

    private void checkOwner() {
        if (!connection.isOwnerThread()) {
            throw new IllegalStateException("HTTP/3 session called from a non-owner thread");
        }
    }

    private void checkOpen() throws IOException {
        checkOwner();
        if (closed) {
            throw new IOException("HTTP/3 session is closed");
        }
        if (failure != null) {
            throw failure;
        }
    }

    public Request sendRequest(List<Header> headers, boolean fin, boolean datagram) throws IOException {
        checkOpen();
        if (peerGoAwayId != null) {
            throw new IOException("cannot send a request after GOAWAY " + peerGoAwayId);
        }
        var request = new Request(datagram);
        pendingRequests.add(new Write(request, packHeaders(headers), headers.size(), fin, false));
        request.localFinishQueued = fin;
        support.requestProgress();
        progress();
        return request;
    }

    public Request sendRequest(List<Header> headers, boolean fin) throws IOException {
        return sendRequest(headers, fin, false);
    }

    public void sendResponse(long streamId, List<Header> headers, boolean fin) throws IOException {
        var request = writableRequest(streamId);
        if (request.responseQueued) {
            throw new IllegalStateException("response headers are already queued for stream " + streamId);
        }
        request.responseQueued = true;
        request.localFinishQueued = fin;
        request.writes.add(new Write(request, packHeaders(headers), headers.size(), fin, true));
        enqueueWritable(request);
        support.requestProgress();
        progress();
    }

    public boolean sendBody(long streamId, ByteBuffer body, boolean fin) throws IOException {
        var request = writableRequest(streamId);
        Objects.requireNonNull(body, "body");
        if (!request.localHeadersSent && !(request.responseQueued && request.id >= 0)) {
            return false;
        }
        int length = body.remaining();
        if (length > MAX_REQUEST_BODY_BYTES - request.queuedBodyBytes ||
            length > MAX_QUEUED_BODY_BYTES - queuedBodyBytes) {
            return false;
        }
        if (length > 0 || fin) {
            var copy = ByteBuffer.allocate(length);
            copy.put(body).flip();
            body.position(body.limit());
            request.writes.add(new Write(request, copy, fin));
            enqueueWritable(request);
            request.queuedBodyBytes += length;
            queuedBodyBytes += length;
            request.localFinishQueued = fin;
        }
        support.requestProgress();
        progress();
        return true;
    }

    private void enqueueWritable(Request request) {
        if (!request.writeQueued && !request.writes.isEmpty()) {
            request.writeQueued = true;
            writableRequests.add(request);
        }
    }

    private Request writableRequest(long streamId) throws IOException {
        checkOpen();
        var request = requests.get(streamId);
        if (request == null || request.localFinishQueued || request.localFinished) {
            throw new IOException("HTTP/3 request is not writable: " + streamId);
        }
        return request;
    }

    public void enableDatagram(long streamId, boolean enabled) throws IOException {
        checkOpen();
        var request = requests.get(streamId);
        if (request == null || request.remoteFinished) {
            throw new IOException("HTTP/3 request is not receiving DATAGRAMs: " + streamId);
        }
        request.datagramEnabled = enabled;
    }

    public boolean datagramEnabledByPeer() {
        checkOwner();
        return !closed && support.datagramEnabledByPeer();
    }

    public QuicConnection.DatagramSendResult trySendDatagram(long streamId, ByteBuffer payload) throws IOException {
        checkOpen();
        Objects.requireNonNull(payload, "payload");
        var request = requests.get(streamId);
        if (request == null || request.localFinished || !request.datagramEnabled) {
            return QuicConnection.DatagramSendResult.CLOSED;
        }
        if (!support.datagramEnabledByPeer()) {
            return QuicConnection.DatagramSendResult.NOT_NEGOTIATED;
        }
        long quarterStreamId = streamId / 4;
        int prefixLength = varintLength(quarterStreamId);
        var packet = ByteBuffer.allocateDirect(prefixLength + payload.remaining());
        putVarint(packet, quarterStreamId);
        packet.put(payload.duplicate()).flip();
        var result = support.sendDatagram(packet);
        if (result == QuicConnection.DatagramSendResult.QUEUED) {
            payload.position(payload.limit());
        }
        return result;
    }

    /**
     * Returns the maximum DATAGRAM payload (after the Quarter Stream ID prefix)
     * that can currently be sent on the given stream, or -1 when DATAGRAM is not
     * available on the underlying QUIC connection.
     */
    public int maxDatagramPayloadLength(long streamId) {
        checkOwner();
        if (closed || streamId < 0) {
            return -1;
        }
        long maximum = support.datagramMaxWritableLength();
        if (maximum <= 0) {
            return -1;
        }
        long payload = maximum - varintLength(streamId / 4);
        if (payload <= 0) {
            return -1;
        }
        return payload > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) payload;
    }

    public int queuedBodyBytes(long streamId) {
        checkOwner();
        var request = requests.get(streamId);
        return request == null ? 0 : request.queuedBodyBytes;
    }

    public void reset(long streamId, long errorCode) throws IOException {
        checkOpen();
        var request = requests.get(streamId);
        int result = support.reset(streamId, errorCode);
        if (result != 0 && result != H3_DONE) {
            throw new IOException("failed to reset HTTP/3 stream " + streamId + ": " + result);
        }
        if (request != null) {
            removeRequest(request);
        }
        dispatch(new H3Event(EventType.RESET, streamId, List.of(), null, errorCode, null));
    }

    public void sendGoAway(long id) throws IOException {
        checkOpen();
        int result = support.sendGoAway(id);
        if (result != 0) {
            throw new IOException("failed to send HTTP/3 GOAWAY: " + result);
        }
    }

    public void sendPriorityUpdate(long streamId, int urgency, boolean incremental) throws IOException {
        checkOpen();
        if (urgency < 0 || urgency > 7 || !requests.containsKey(streamId)) {
            throw new IllegalArgumentException("invalid HTTP/3 priority update");
        }
        int result = support.sendPriorityUpdate(streamId, urgency, incremental);
        if (result != 0) {
            throw new IOException("failed to send HTTP/3 PRIORITY_UPDATE: " + result);
        }
    }

    public void resume() {
        checkOwner();
        if (closed) {
            return;
        }
        paused = false;
        progress();
    }

    public void progress() {
        checkOwner();
        if (closed || failure != null) {
            return;
        }
        if (progressing) {
            progressRequested = true;
            return;
        }
        progressing = true;
        try {
            do {
                progressRequested = false;
                if (!paused) {
                    flushWrites();
                    drainEvents();
                }
            } while (progressRequested && !paused && !closed && failure == null);
        } catch (IOException e) {
            fail(e);
        } catch (RuntimeException e) {
            fail(new IOException("HTTP/3 event listener failed", e));
        } finally {
            progressing = false;
        }
    }

    private void flushWrites() throws IOException {
        while (!pendingRequests.isEmpty()) {
            var write = pendingRequests.peek();
            long result = support.sendRequest(write.headers, write.headerCount, write.fin);
            if (isBlocked(result)) {
                break;
            }
            if (result < 0 || result % 4 != 0) {
                throw new IOException("quiche_h3_send_request failed: " + result);
            }
            write.request.id = result;
            requests.put(result, write.request);
            write.request.localHeadersSent = true;
            if (write.fin) {
                write.request.localFinished = true;
            }
            pendingRequests.poll();
            reclaimRequest(write.request);
        }
        int rounds = writableRequests.size();
        for (int i = 0; i < rounds; ++i) {
            var request = writableRequests.poll();
            if (request == null) {
                break;
            }
            request.writeQueued = false;
            flushRequestWrites(request);
            if (!request.writes.isEmpty()) {
                enqueueWritable(request);
            }
        }
    }

    private void flushRequestWrites(Request request) throws IOException {
        while (!request.writes.isEmpty()) {
            var write = request.writes.peek();
            if (write.headers != null) {
                int result = support.sendResponse(request.id, write.headers, write.headerCount, write.fin);
                if (isBlocked(result)) {
                    return;
                }
                if (result != 0) {
                    throw new IOException("quiche_h3_send_response failed: " + result);
                }
                request.localHeadersSent = true;
                if (write.fin) {
                    request.localFinished = true;
                }
                request.writes.poll();
                reclaimRequest(request);
                continue;
            }
            long result = support.sendBody(request.id, write.body, write.fin);
            if (isBlocked(result)) {
                ++partialBodyWrites;
                return;
            }
            if (result < 0) {
                throw new IOException("quiche_h3_send_body failed on stream " + request.id + ": " + result +
                    ", position=" + write.body.position() + ", limit=" + write.body.limit() +
                    ", fin=" + write.fin + ", localFinished=" + request.localFinished +
                    ", localHeadersSent=" + request.localHeadersSent);
            }
            int length = Math.toIntExact(result);
            request.queuedBodyBytes -= length;
            queuedBodyBytes -= length;
            if (write.body.hasRemaining()) {
                ++partialBodyWrites;
                return;
            }
            if (write.fin) {
                request.localFinished = true;
            }
            request.writes.poll();
            reclaimRequest(request);
        }
    }

    private static boolean isBlocked(long result) {
        return result == H3_DONE || result == H3_STREAM_BLOCKED || result == H3_TRANSPORT_DONE;
    }

    private void drainEvents() throws IOException {
        if (pendingBody != null) {
            long streamId = pendingBody;
            if (!drainBody(streamId)) {
                return;
            }
            pendingBody = null;
        }
        for (int i = 0; i < POLL_BUDGET && !paused; ++i) {
            var polled = support.poll();
            if (polled.result() == H3_DONE) {
                drainDatagrams();
                return;
            }
            if (polled.result() < 0 || polled.event() == null) {
                throw new IOException("quiche_h3_conn_poll failed: " + polled.result());
            }
            var event = polled.event();
            switch (event.type()) {
                case 0 -> {
                    requests.computeIfAbsent(event.id(), id -> new Request(id, false));
                    dispatch(new H3Event(EventType.HEADERS, event.id(), event.headers(), null, 0, null));
                }
                case 1 -> {
                    if (!drainBody(event.id())) {
                        pendingBody = event.id();
                        drainDatagrams();
                        return;
                    }
                }
                case 2 -> {
                    var request = requests.get(event.id());
                    if (request != null) {
                        request.remoteFinished = true;
                    }
                    dispatch(new H3Event(EventType.FINISHED, event.id(), List.of(), null, 0, null));
                    if (request != null) {
                        reclaimRequest(request);
                    }
                }
                case 4 -> {
                    var request = requests.get(event.id());
                    if (request != null) {
                        removeRequest(request);
                    }
                    dispatch(new H3Event(EventType.RESET, event.id(), List.of(), null, event.resetError(), null));
                }
                case 3 -> {
                    if (peerGoAwayId == null || event.id() < peerGoAwayId) {
                        peerGoAwayId = event.id();
                    }
                    dispatch(new H3Event(EventType.GOAWAY, event.id(), List.of(), null, 0, null));
                }
                case 5 -> dispatch(new H3Event(EventType.PRIORITY_UPDATE, event.id(), List.of(), null, 0,
                    Objects.requireNonNull(event.priority())));
                default -> throw new IOException("unknown HTTP/3 event type: " + event.type());
            }
        }
        if (!paused) {
            support.requestProgress();
        }
    }

    private boolean drainBody(long streamId) throws IOException {
        while (!paused) {
            bodyBuffer.clear();
            long result = support.receiveBody(streamId, bodyBuffer);
            if (result == H3_DONE) {
                return true;
            }
            if (result == H3_TRANSPORT_RESET) {
                long errorCode = support.resetError(streamId);
                var request = requests.get(streamId);
                if (request != null) {
                    removeRequest(request);
                }
                dispatch(new H3Event(EventType.RESET, streamId, List.of(), null, errorCode, null));
                return true;
            }
            if (result <= 0) {
                throw new IOException("quiche_h3_recv_body failed on stream " + streamId + ": " + result);
            }
            var body = new byte[Math.toIntExact(result)];
            bodyBuffer.flip();
            bodyBuffer.get(body);
            dispatch(new H3Event(EventType.DATA, streamId, List.of(), body, 0, null));
        }
        return false;
    }

    private void dispatch(H3Event event) {
        if (!listener.onEvent(this, event)) {
            paused = true;
        }
    }

    private void drainDatagrams() throws IOException {
        while (true) {
            long front = support.datagramFrontLength();
            if (front < 0) {
                return;
            }
            if (front > datagramBuffer.capacity()) {
                throw new DatagramException("HTTP/3 DATAGRAM is too large: " + front);
            }
            datagramBuffer.clear();
            datagramBuffer.limit((int) front);
            long result = support.receiveDatagram(datagramBuffer);
            if (result < 0) {
                if (result == H3_DONE) {
                    return;
                }
                throw new DatagramException("failed to receive HTTP/3 DATAGRAM: " + result);
            }
            datagramBuffer.flip();
            long streamId;
            try {
                int length = varintLength(datagramBuffer);
                if (length > datagramBuffer.remaining()) {
                    throw new DatagramException("truncated HTTP/3 DATAGRAM Quarter Stream ID");
                }
                long quarter = getVarint(datagramBuffer, length);
                if (quarter > (1L << 60) - 1) {
                    throw new DatagramException("invalid HTTP/3 DATAGRAM Quarter Stream ID: " + quarter);
                }
                streamId = quarter * 4;
            } catch (IllegalArgumentException e) {
                throw new DatagramException(e.getMessage(), e);
            }
            var request = requests.get(streamId);
            if (request == null || request.remoteFinished) {
                ++droppedDatagrams;
                continue;
            }
            if (!request.datagramEnabled) {
                reset(streamId, H3_DATAGRAM_ERROR);
                continue;
            }
            var payload = new byte[datagramBuffer.remaining()];
            datagramBuffer.get(payload);
            ++receivedDatagrams;
            dispatch(new H3Event(EventType.DATAGRAM, streamId, List.of(), payload, 0, null));
            if (paused) {
                return;
            }
        }
    }

    private void fail(IOException e) {
        if (failure != null || closed) {
            return;
        }
        failure = e;
        long errorCode = e instanceof DatagramException ? H3_DATAGRAM_ERROR : 0x101;
        failureErrorCode = errorCode;
        try {
            int result = connection.initiateClose(errorCode, e.getMessage());
            if (result != 0) {
                e.addSuppressed(new IOException("quiche_conn_close failed: " + result));
            }
        } catch (RuntimeException closeFailure) {
            e.addSuppressed(closeFailure);
        }
    }

    private static final class DatagramException extends IOException {
        DatagramException(String message) {
            super(message);
        }

        DatagramException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private void reclaimRequest(Request request) {
        if (request.id >= 0 && request.localFinished && request.remoteFinished) {
            requests.remove(request.id, request);
        }
    }

    private void removeRequest(Request request) {
        if (request.id >= 0) {
            requests.remove(request.id, request);
        }
        request.localFinished = true;
        request.remoteFinished = true;
        discardWrites(request);
    }

    private void discardWrites(Request request) {
        pendingRequests.removeIf(write -> write.request == request);
        if (request.writeQueued) {
            writableRequests.remove(request);
            request.writeQueued = false;
        }
        while (!request.writes.isEmpty()) {
            var write = request.writes.poll();
            if (write.body != null) {
                int length = write.body.remaining();
                request.queuedBodyBytes -= length;
                queuedBodyBytes -= length;
            }
        }
    }

    private static byte[] packHeaders(List<Header> headers) {
        Objects.requireNonNull(headers, "headers");
        if (headers.isEmpty() || headers.size() > 1024) {
            throw new IllegalArgumentException("HTTP/3 requires 1 to 1024 headers");
        }
        var values = new ArrayList<byte[]>(headers.size() * 2);
        int length = 0;
        for (var header : headers) {
            var name = header.name.getBytes(StandardCharsets.ISO_8859_1);
            var value = header.value.getBytes(StandardCharsets.ISO_8859_1);
            if (name.length == 0) {
                throw new IllegalArgumentException("empty HTTP/3 header name");
            }
            length = Math.addExact(length, Math.addExact(8, Math.addExact(name.length, value.length)));
            values.add(name);
            values.add(value);
        }
        if (length > 256 * 1024) {
            throw new IllegalArgumentException("HTTP/3 headers exceed 256 KiB");
        }
        var result = ByteBuffer.allocate(length);
        for (int i = 0; i < values.size(); i += 2) {
            var name = values.get(i);
            var value = values.get(i + 1);
            result.putInt(name.length).putInt(value.length).put(name).put(value);
        }
        return result.array();
    }

    private static int varintLength(long value) {
        if (value < 0) {
            throw new IllegalArgumentException("negative QUIC variable-length integer");
        }
        if (value < (1L << 6)) {
            return 1;
        }
        if (value < (1L << 14)) {
            return 2;
        }
        if (value < (1L << 30)) {
            return 4;
        }
        if (value < (1L << 62)) {
            return 8;
        }
        throw new IllegalArgumentException("QUIC variable-length integer overflow");
    }

    private static int varintLength(ByteBuffer buffer) {
        if (!buffer.hasRemaining()) {
            throw new IllegalArgumentException("truncated HTTP/3 DATAGRAM Quarter Stream ID");
        }
        return 1 << ((Byte.toUnsignedInt(buffer.get(buffer.position())) >>> 6) & 3);
    }

    private static long getVarint(ByteBuffer buffer, int length) {
        long value = Byte.toUnsignedInt(buffer.get()) & 0x3f;
        for (int i = 1; i < length; ++i) {
            value = (value << 8) | Byte.toUnsignedInt(buffer.get());
        }
        if (value < 0) {
            throw new IllegalArgumentException("HTTP/3 DATAGRAM Quarter Stream ID overflows QUIC stream ID space");
        }
        return value;
    }

    private static void putVarint(ByteBuffer buffer, long value) {
        int length = varintLength(value);
        int shift = length * 8 - 8;
        buffer.put((byte) ((Integer.numberOfTrailingZeros(length) << 6) | (int) (value >>> shift)));
        for (int i = 1; i < length; ++i) {
            shift -= 8;
            buffer.put((byte) (value >>> shift));
        }
    }

    public Request request(long streamId) {
        checkOwner();
        return requests.get(streamId);
    }

    public int activeRequestCount() {
        checkOwner();
        return requests.size();
    }

    public Long peerGoAwayId() {
        return peerGoAwayId;
    }

    public IOException failure() {
        return failure;
    }

    public long failureErrorCode() {
        return failureErrorCode;
    }

    public long receivedDatagramCount() {
        return receivedDatagrams;
    }

    public long droppedDatagramCount() {
        return droppedDatagrams;
    }

    public int queuedBodyBytes() {
        return queuedBodyBytes;
    }

    public long partialBodyWriteCount() {
        return partialBodyWrites;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        checkOwner();
        closed = true;
        connection.detachHttp3Session(this);
        support.close();
        clearQueues();
    }

    public void connectionClosed() {
        if (closed) {
            return;
        }
        closed = true;
        support.close();
        clearQueues();
    }

    private void clearQueues() {
        for (var request : requests.values()) {
            request.writes.clear();
            request.writeQueued = false;
            request.queuedBodyBytes = 0;
        }
        requests.clear();
        pendingRequests.clear();
        writableRequests.clear();
        queuedBodyBytes = 0;
    }
}
