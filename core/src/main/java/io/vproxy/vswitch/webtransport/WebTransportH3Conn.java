package io.vproxy.vswitch.webtransport;

import io.vproxy.base.quic.QuicConnection;
import io.vproxy.base.quic.h3.H3Session;
import io.vproxy.base.selector.PeriodicEvent;
import io.vproxy.base.util.LogType;
import io.vproxy.base.util.Logger;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The HTTP/3 dispatcher of a single {@link QuicConnection} owned by a
 * {@link WebTransport}: handles WebTransport extended CONNECT handshakes,
 * dispatches DATAGRAMs and capsules, and drives connection-level keepalive.
 * <p>
 * All methods are called on the switch event loop thread.
 */
final class WebTransportH3Conn {
    private final WebTransport wt;
    private final QuicConnection connection;
    private final Map<Long, WebTransportSession> wtSessions = new HashMap<>();
    private H3Session h3;
    private PeriodicEvent keepAlive;
    private boolean closed;

    WebTransportH3Conn(WebTransport wt, QuicConnection connection) {
        this.wt = wt;
        this.connection = connection;
    }

    boolean matches(QuicConnection connection) {
        return this.connection == connection;
    }

    void start() throws IOException {
        var options = new QuicConnection.H3ConfigOptions(true, List.of(
            new long[]{WebTransport.SETTINGS_ENABLE_WEBTRANSPORT, 1},
            new long[]{WebTransport.SETTINGS_WEBTRANSPORT_MAX_SESSIONS, WebTransport.WEBTRANSPORT_MAX_SESSIONS_PER_CONN}
        ));
        h3 = connection.createHttp3Session(this::onEvent, options);
        int keepAliveMs = wt.options.keepAliveMs;
        if (keepAliveMs > 0) {
            keepAlive = wt.loop().period(keepAliveMs, this::onKeepAlive);
        }
    }

    private void onKeepAlive() {
        if (closed || wtSessions.isEmpty()) {
            return;
        }
        if (connection.isClosed() || connection.isDraining()) {
            return;
        }
        connection.sendAckEliciting();
    }

    private boolean onEvent(H3Session session, H3Session.H3Event event) {
        try {
            switch (event.type()) {
                case HEADERS -> onHeaders(event.streamId(), event.headers());
                case DATA -> onData(event.streamId(), event.body());
                case DATAGRAM -> onDatagram(event.streamId(), event.body());
                case FINISHED -> onFinished(event.streamId());
                case RESET -> onReset(event.streamId());
                default -> {
                }
            }
        } catch (Exception e) {
            Logger.error(LogType.CONN_ERROR, "web-transport " + wt.alias + " h3 event handling failed", e);
            try {
                session.reset(event.streamId(), 0x100);
            } catch (IOException ignore) {
            }
        }
        return true;
    }

    private void onHeaders(long streamId, List<H3Session.Header> headers) throws IOException {
        if (wtSessions.containsKey(streamId)) {
            return;
        }
        String method = header(headers, ":method");
        String protocol = header(headers, ":protocol");
        String path = header(headers, ":path");
        if ("CONNECT".equals(method) && "webtransport".equals(protocol)) {
            onWebTransportConnect(streamId, headers, path);
            return;
        }
        reject(streamId, 405);
    }

    private void onWebTransportConnect(long streamId, List<H3Session.Header> headers, String path) throws IOException {
        String wtPath = path == null ? "" : path;
        int q = wtPath.indexOf('?');
        if (q >= 0) {
            wtPath = wtPath.substring(0, q);
        }
        if (!wtPath.equals(wt.options.wtPath)) {
            reject(streamId, 404);
            return;
        }
        if (wtSessions.size() >= WebTransport.WEBTRANSPORT_MAX_SESSIONS_PER_CONN
            || wt.sessionCount() >= wt.options.maxSessions) {
            reject(streamId, 503);
            return;
        }
        if (h3.maxDatagramPayloadLength(streamId) <= 0) {
            reject(streamId, 400);
            return;
        }
        var responseHeaders = new ArrayList<H3Session.Header>();
        responseHeaders.add(new H3Session.Header(":status", "200"));
        if (header(headers, "sec-webtransport-http3-draft02") != null) {
            responseHeaders.add(new H3Session.Header("sec-webtransport-http3-draft", "draft02"));
        }
        h3.sendResponse(streamId, responseHeaders, false);
        h3.enableDatagram(streamId, true);
        var session = new WebTransportSession(wt, this, h3, streamId);
        wtSessions.put(streamId, session);
        wt.incrActiveSessions();
        try {
            session.attach();
        } catch (Exception e) {
            if (wtSessions.remove(streamId, session)) {
                wt.decrActiveSessions();
            }
            Logger.error(LogType.CONN_ERROR, "failed to attach web-transport session", e);
            h3.reset(streamId, 0);
        }
    }

    private void onData(long streamId, byte[] body) {
        var session = wtSessions.get(streamId);
        if (session != null) {
            session.onCapsuleData(body);
        }
    }

    private void onDatagram(long streamId, byte[] payload) {
        var session = wtSessions.get(streamId);
        if (session != null) {
            session.onDatagram(payload);
        }
    }

    private void onFinished(long streamId) {
        var session = wtSessions.get(streamId);
        if (session != null) {
            session.close("stream finished", false);
        }
    }

    private void onReset(long streamId) {
        var session = wtSessions.get(streamId);
        if (session != null) {
            session.close("stream reset", false);
        }
    }

    int sessionCount() {
        return wtSessions.size();
    }

    Collection<WebTransportSession> sessions() {
        return List.copyOf(wtSessions.values());
    }

    void removeSession(WebTransportSession session) {
        if (wtSessions.remove(session.streamId(), session)) {
            wt.decrActiveSessions();
        }
    }

    void closeAllSessions(String reason) {
        for (var session : new ArrayList<>(wtSessions.values())) {
            session.close(reason, false);
        }
    }

    void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (keepAlive != null) {
            keepAlive.cancel();
            keepAlive = null;
        }
        closeAllSessions("connection closed");
        if (h3 != null) {
            h3.close();
        }
    }

    private void reject(long streamId, int status) throws IOException {
        h3.sendResponse(streamId, List.of(new H3Session.Header(":status", Integer.toString(status))), true);
    }

    private static String header(List<H3Session.Header> headers, String name) {
        for (var h : headers) {
            if (h.name().equals(name)) {
                return h.value();
            }
        }
        return null;
    }
}
