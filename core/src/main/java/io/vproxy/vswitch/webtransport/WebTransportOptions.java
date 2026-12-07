package io.vproxy.vswitch.webtransport;

/**
 * Optional tunables of a {@link WebTransport} object.
 */
public class WebTransportOptions {
    public static final String DEFAULT_WT_PATH = "/net";
    public static final int DEFAULT_IDLE_TIMEOUT_MS = 60_000;
    public static final int DEFAULT_KEEP_ALIVE_MS = 15_000;
    public static final int DEFAULT_MAX_DATAGRAM_PAYLOAD = 1180;
    public static final int DEFAULT_MAX_SESSIONS = 256;
    public static final int DEFAULT_MTU = 1500;
    /**
     * Header headroom deducted from {@code maxDatagramPayload} when deriving
     * the default TCP SYN/SYN-ACK {@code maxMss} on each session
     * {@link io.vproxy.vswitch.iface.ProgramIface}: 1B datagram marker + 14B
     * Ethernet + 40B IPv6 + 40B TCP/options + 5B safety margin = 100B, so both
     * IPv4 and IPv6 TCP segments fit in a single QUIC DATAGRAM without
     * 2-chunk splitting.
     */
    public static final int DEFAULT_MSS_HEADROOM = 100;

    /**
     * The WebTransport extended CONNECT path, default {@value #DEFAULT_WT_PATH}.
     */
    public String wtPath = DEFAULT_WT_PATH;
    /**
     * QUIC idle timeout in milliseconds, default {@value #DEFAULT_IDLE_TIMEOUT_MS}.
     */
    public int idleTimeoutMs = DEFAULT_IDLE_TIMEOUT_MS;
    /**
     * Interval of QUIC keepalive pings while WebTransport sessions are active,
     * default {@value #DEFAULT_KEEP_ALIVE_MS}.
     */
    public int keepAliveMs = DEFAULT_KEEP_ALIVE_MS;
    /**
     * Maximum payload of a single outgoing QUIC DATAGRAM (after the H3 quarter
     * stream id prefix), default {@value #DEFAULT_MAX_DATAGRAM_PAYLOAD}.
     */
    public int maxDatagramPayload = DEFAULT_MAX_DATAGRAM_PAYLOAD;
    /**
     * Maximum concurrent WebTransport sessions of one web-transport object,
     * default {@value #DEFAULT_MAX_SESSIONS}.
     */
    public int maxSessions = DEFAULT_MAX_SESSIONS;
    /**
     * Base MTU applied to every session {@code ProgramIface}, default
     * {@value #DEFAULT_MTU}. Large non-TCP frames that exceed a single QUIC
     * DATAGRAM are automatically split into 2 opaque chunks, while TCP traffic
     * is clamped via {@link #maxMss} so it stays within a single DATAGRAM.
     */
    public int mtu = DEFAULT_MTU;
    /**
     * Bidirectional TCP SYN/SYN-ACK MSS clamp ceiling applied to every session
     * {@link io.vproxy.vswitch.iface.ProgramIface}. When {@code <= 0}
     * (default), automatically derived from the session's single-DATAGRAM
     * budget minus {@value #DEFAULT_MSS_HEADROOM}.
     */
    public int maxMss = 0;

    public WebTransportOptions copy() {
        var ret = new WebTransportOptions();
        ret.wtPath = wtPath;
        ret.idleTimeoutMs = idleTimeoutMs;
        ret.keepAliveMs = keepAliveMs;
        ret.maxDatagramPayload = maxDatagramPayload;
        ret.maxSessions = maxSessions;
        ret.mtu = mtu;
        ret.maxMss = maxMss;
        return ret;
    }
}
