package io.vproxy.base.quic;

import io.vproxy.base.selector.Handler;
import io.vproxy.base.selector.HandlerContext;
import io.vproxy.base.selector.PeriodicEvent;
import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.base.selector.TimerEvent;
import io.vproxy.base.util.LogType;
import io.vproxy.base.util.Logger;
import io.vproxy.pni.Allocator;
import io.vproxy.pni.PNIEnv;
import io.vproxy.quiche.QuicheFunc;
import io.vproxy.quiche.QuicheHeader;
import io.vproxy.vfd.DatagramFD;
import io.vproxy.vfd.EventSet;
import io.vproxy.vfd.FDProvider;
import io.vproxy.vfd.FDs;
import io.vproxy.vfd.IPPort;
import io.vproxy.vfd.IPv4;
import io.vproxy.vfd.IPv6;

import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.ref.Reference;
import java.net.Inet6Address;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public final class QuicEndpoint implements Handler<DatagramFD>, AutoCloseable {
    public interface ConnectionListener {
        void onProgress(QuicConnection connection);

        void onEstablished(QuicConnection connection);

        void onClosed(QuicConnection connection);
    }

    private static final int CID_LENGTH = 8;
    private static final int MAX_PACKET_SIZE = 65_535;
    private static final int READ_BUDGET = 64;
    private static final int SEND_BUDGET = 128;
    private static final int CONNECTION_SEND_BUDGET = 32;
    private static final int MAX_PENDING_PACKETS = 64;
    private static final int MAX_PENDING_BYTES = 1024 * 1024;
    private static final int MAX_STATELESS_PACKETS = 64;
    private static final int MAX_PENDING_RETRIES = 1024;
    private static final int MAX_LOCAL_ACTIVE_CONNECTION_IDS = 8;
    private static final int RETRY_TAG_LENGTH = 32;
    private static final long RETRY_TOKEN_LIFETIME_NANOS = 10_000_000_000L;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SelectorEventLoop loop;
    private final List<DatagramFD> datagrams;
    private final Map<DatagramFD, IPPort> boundAddresses = new IdentityHashMap<>();
    private final Set<DatagramFD> registeredDatagrams = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<DatagramFD> removingDatagrams = Collections.newSetFromMap(new IdentityHashMap<>());
    private final QuicConfig config;
    private final boolean server;
    private final boolean closeDatagram;
    private final Thread owner;
    private final IPPort localAddress;
    private final FDs wildcardFDs;
    private PeriodicEvent addressRefresh;
    private final Allocator allocator = Allocator.ofConfined();
    private final PNIEnv env = new PNIEnv(allocator);
    private final QuicheHeader header = new QuicheHeader(allocator);
    private final ByteBuffer token = ByteBuffer.allocateDirect(512);
    private final ByteBuffer receiveBuffer = ByteBuffer.allocateDirect(MAX_PACKET_SIZE);
    private final ByteBuffer sendScratch = ByteBuffer.allocateDirect(MAX_PACKET_SIZE);
    private final Map<ConnectionId, ConnectionEntry> connectionsByCid = new HashMap<>();
    private final LinkedHashSet<ConnectionEntry> connections = new LinkedHashSet<>();
    private final LinkedHashMap<RetryKey, PendingRetry> pendingRetries = new LinkedHashMap<>();
    private final Map<ConnectionId, RetryKey> pendingRetriesByCid = new HashMap<>();
    private final byte[] retryKey = new byte[32];
    private final ArrayDeque<PendingPacket> statelessPackets = new ArrayDeque<>();
    private final ArrayDeque<QuicConnection> establishedConnections = new ArrayDeque<>();
    private TimerEvent timer;
    private long timerGeneration;
    private boolean flushing;
    private boolean flushQueued;
    private final Set<DatagramFD> writeInterest = Collections.newSetFromMap(new IdentityHashMap<>());
    private boolean writeBlocked;
    private DatagramFD blockedDatagram;
    private boolean closing;
    private boolean closed;
    private int statelessPendingBytes;
    private long receivedPackets;
    private long sentPackets;
    private long flushCount;
    private long droppedPackets;
    private long blockedSends;
    private long retryPackets;
    private IOException failure;
    private ConnectionListener connectionListener;

    public void setConnectionListener(ConnectionListener connectionListener) {
        checkOwner();
        this.connectionListener = connectionListener;
    }

    public static QuicEndpoint bind(SelectorEventLoop loop, DatagramFD udp, IPPort bindAddress,
                                    QuicConfig config, boolean server, boolean closeDatagram) throws IOException {
        return bind(loop, FDProvider.get().getProvided(), udp, bindAddress, config, server, closeDatagram);
    }

    public static QuicEndpoint bind(SelectorEventLoop loop, FDs fds, IPPort bindAddress,
                                    QuicConfig config, boolean server) throws IOException {
        return bind(loop, fds, null, bindAddress, config, server, true);
    }

    private static QuicEndpoint bind(SelectorEventLoop loop, FDs fds, DatagramFD udp, IPPort bindAddress,
                                     QuicConfig config, boolean server, boolean closeDatagram) throws IOException {
        Objects.requireNonNull(fds, "fds");
        Objects.requireNonNull(bindAddress, "bindAddress");
        if (!bindAddress.getAddress().isAnyLocalAddress()) {
            if (udp == null) {
                udp = fds.openDatagramFD();
            }
            Objects.requireNonNull(udp, "udp");
            try {
                udp.bind(bindAddress);
                return new QuicEndpoint(loop, udp, config, server, closeDatagram);
            } catch (Throwable t) {
                if (closeDatagram) {
                    try {
                        udp.close();
                    } catch (IOException e) {
                        t.addSuppressed(e);
                    }
                }
                throw t;
            }
        }

        var addresses = wildcardAddresses(bindAddress);
        if (addresses.isEmpty()) {
            if (udp != null && closeDatagram) {
                udp.close();
            }
            throw new IOException("no usable local addresses for wildcard QUIC binding " + bindAddress);
        }
        var sockets = new ArrayList<DatagramFD>();
        var callerUdp = udp;
        int port = bindAddress.getPort();
        try {
            for (var address : addresses) {
                var socket = udp;
                udp = null;
                if (socket == null) {
                    socket = fds.openDatagramFD();
                }
                try {
                    socket.bind(new IPPort(address.getAddress(), port));
                    var bound = socket.getLocalAddress();
                    if (bound == null || bound.getAddress().isAnyLocalAddress() || port != 0 && bound.getPort() != port) {
                        throw new IOException("QUIC UDP socket returned invalid local address " + bound);
                    }
                    port = bound.getPort();
                    if (port == 0) {
                        throw new IOException("QUIC UDP socket did not allocate a port for " + address);
                    }
                    sockets.add(socket);
                } catch (Throwable t) {
                    if (!sockets.contains(socket) && (closeDatagram || socket != callerUdp)) {
                        try {
                            socket.close();
                        } catch (IOException e) {
                            t.addSuppressed(e);
                        }
                    }
                    throw t;
                }
            }
            return new QuicEndpoint(loop, sockets, config, server, closeDatagram,
                new IPPort(bindAddress.getAddress(), port), fds);
        } catch (Throwable t) {
            for (var socket : sockets) {
                if (closeDatagram || socket != callerUdp) {
                    try {
                        socket.close();
                    } catch (IOException e) {
                        t.addSuppressed(e);
                    }
                }
            }
            throw t;
        }
    }

    public QuicEndpoint(SelectorEventLoop loop, DatagramFD udp, QuicConfig config,
                        boolean server, boolean closeDatagram) throws IOException {
        this(loop, List.of(Objects.requireNonNull(udp, "udp")), config, server, closeDatagram, null, null);
    }

    private QuicEndpoint(SelectorEventLoop loop, List<DatagramFD> datagrams, QuicConfig config,
                         boolean server, boolean closeDatagram, IPPort wildcardAddress, FDs wildcardFDs) throws IOException {
        RANDOM.nextBytes(retryKey);
        this.loop = Objects.requireNonNull(loop, "loop");
        this.datagrams = new ArrayList<>(datagrams);
        this.config = Objects.requireNonNull(config, "config");
        this.server = server;
        this.closeDatagram = closeDatagram;
        this.wildcardFDs = wildcardFDs;
        owner = Thread.currentThread();
        for (var udp : this.datagrams) {
            var address = udp.getLocalAddress();
            if (address == null || address.getAddress().isAnyLocalAddress()) {
                allocator.close();
                throw new IOException("QUIC endpoint requires concrete bound local addresses");
            }
            boundAddresses.put(udp, address);
        }
        if (wildcardAddress == null) {
            localAddress = boundAddresses.get(this.datagrams.get(0));
        } else {
            localAddress = wildcardAddress;
        }
        try {
            for (var udp : this.datagrams) {
                registerDatagram(udp);
            }
            if (wildcardFDs != null) {
                addressRefresh = loop.period(1000, this::refreshWildcardBindings);
            }
        } catch (Throwable t) {
            closed = true;
            for (var udp : registeredDatagrams) {
                removingDatagrams.add(udp);
                loop.remove(udp);
            }
            allocator.close();
            throw t;
        }
    }

    private void registerDatagram(DatagramFD udp) throws IOException {
        loop.add(udp, EventSet.read(), null, this);
        registeredDatagrams.add(udp);
    }

    private static List<IPPort> wildcardAddresses(IPPort bindAddress) throws SocketException {
        var result = new ArrayList<IPPort>();
        var seen = new LinkedHashSet<IPPort>();
        var interfaces = NetworkInterface.getNetworkInterfaces();
        if (interfaces == null) {
            return result;
        }
        while (interfaces.hasMoreElements()) {
            var network = interfaces.nextElement();
            if (!network.isUp()) {
                continue;
            }
            var addresses = network.getInetAddresses();
            while (addresses.hasMoreElements()) {
                var address = addresses.nextElement();
                if (address.isAnyLocalAddress() || address.isMulticastAddress()) {
                    continue;
                }
                var ip = io.vproxy.vfd.IP.from(address);
                if (ip.getAddress().length != bindAddress.getAddress().getAddress().length) {
                    continue;
                }
                if (address instanceof Inet6Address inet6 && inet6.isLinkLocalAddress()) {
                    Logger.warn(LogType.SYS_ERROR, "skipping IPv6 link-local address " + address +
                        " on " + network.getName() + " for wildcard QUIC binding; use a concrete scoped binding");
                    continue;
                }
                var ipPort = new IPPort(ip, 0);
                if (!seen.add(ipPort)) {
                    continue;
                }
                if (address.isLoopbackAddress()) {
                    result.add(0, ipPort);
                } else {
                    result.add(ipPort);
                }
            }
        }
        return result;
    }

    private void refreshWildcardBindings() {
        checkOwner();
        if (closed || wildcardFDs == null) {
            return;
        }
        List<IPPort> addresses;
        try {
            addresses = wildcardAddresses(localAddress);
        } catch (SocketException e) {
            fail(new IOException("failed to enumerate addresses for wildcard QUIC listener", e));
            return;
        }
        for (var udp : new ArrayList<>(boundAddresses.keySet())) {
            var address = boundAddresses.get(udp);
            if (!addresses.contains(new IPPort(address.getAddress(), 0))) {
                for (var entry : new ArrayList<>(connections)) {
                    if (entry.connection.getLocalAddress().equals(address)) {
                        entry.connection.initiateClose(0, "local address removed");
                        releaseConnection(entry);
                    }
                }
                removeDatagram(udp);
            }
        }
        for (var address : addresses) {
            var candidate = new IPPort(address.getAddress(), localAddress.getPort());
            if (hasBoundAddress(candidate)) {
                continue;
            }
            DatagramFD udp = null;
            try {
                udp = wildcardFDs.openDatagramFD();
                udp.bind(candidate);
                var actual = udp.getLocalAddress();
                if (actual == null || !actual.equals(candidate)) {
                    throw new IOException("wildcard QUIC address refresh got " + actual + " instead of " + candidate);
                }
                datagrams.add(udp);
                boundAddresses.put(udp, actual);
                registerDatagram(udp);
                Logger.alert("QUIC wildcard listener added " + actual);
            } catch (IOException | RuntimeException e) {
                if (udp != null) {
                    boundAddresses.remove(udp);
                    datagrams.remove(udp);
                    if (registeredDatagrams.contains(udp)) {
                        removingDatagrams.add(udp);
                        loop.remove(udp);
                    }
                    try {
                        udp.close();
                    } catch (IOException closeError) {
                        e.addSuppressed(closeError);
                    }
                }
                Logger.error(LogType.SYS_ERROR, "failed to add " + candidate + " to wildcard QUIC listener", e);
            }
        }
        requestFlush();
    }

    private void removeDatagram(DatagramFD udp) {
        boundAddresses.remove(udp);
        datagrams.remove(udp);
        writeInterest.remove(udp);
        if (blockedDatagram == udp) {
            blockedDatagram = null;
            writeBlocked = false;
        }
        if (registeredDatagrams.remove(udp) && !loop.isClosed()) {
            removingDatagrams.add(udp);
            loop.remove(udp);
        }
        if (closeDatagram) {
            try {
                udp.close();
            } catch (IOException e) {
                Logger.error(LogType.SYS_ERROR, "failed to close QUIC UDP socket " + udp, e);
            }
        }
    }

    private void checkOwner() {
        if (Thread.currentThread() != owner) {
            throw new IllegalStateException("QUIC endpoint called from a non-owner thread");
        }
    }

    public QuicConnection connect(String serverName, IPPort remote) throws IOException {
        checkOwner();
        if (server) {
            throw new IllegalStateException("cannot initiate a connection from a server endpoint");
        }
        if (closing || closed) {
            throw new IOException("QUIC endpoint is closed");
        }
        if (wildcardFDs != null || localAddress.getAddress().isAnyLocalAddress()) {
            throw new IllegalStateException("QUIC client endpoint requires a concrete bound local address");
        }
        Objects.requireNonNull(remote, "remote");
        if (remote.getAddress().isAnyLocalAddress() || remote.getPort() == 0) {
            throw new IllegalArgumentException("invalid remote address " + remote);
        }
        var cid = newCid();
        var connection = QuicConnection.connect(config, serverName, localAddress, remote, cid.bytes);
        registerConnection(connection, cid, null);
        requestFlush();
        return connection;
    }

    public QuicConnection acceptConnection() {
        checkOwner();
        return establishedConnections.poll();
    }

    public void shutdown() {
        checkOwner();
        if (closed || closing) {
            return;
        }
        closing = true;
        establishedConnections.clear();
        pendingRetries.clear();
        pendingRetriesByCid.clear();
        statelessPackets.clear();
        statelessPendingBytes = 0;
        for (var entry : connections) {
            entry.connection.initiateClose(0, "endpoint shutdown");
        }
        requestFlush();
    }

    public IPPort getLocalAddress() {
        return localAddress;
    }

    public List<IPPort> getBoundLocalAddresses() {
        var result = new ArrayList<IPPort>(datagrams.size());
        for (var udp : datagrams) {
            result.add(boundAddresses.get(udp));
        }
        return List.copyOf(result);
    }

    public int connectionCount() {
        return connections.size();
    }

    public int connectionIdCount() {
        return connectionsByCid.size();
    }

    public int pendingPacketCount() {
        int count = statelessPackets.size();
        for (var entry : connections) {
            count += entry.pending.size();
        }
        return count;
    }

    public int pendingPacketBytes() {
        int bytes = statelessPendingBytes;
        for (var entry : connections) {
            bytes += entry.pendingBytes;
        }
        return bytes;
    }

    public long receivedPacketCount() {
        return receivedPackets;
    }

    public long sentPacketCount() {
        return sentPackets;
    }

    public long flushCount() {
        return flushCount;
    }

    public long droppedPacketCount() {
        return droppedPackets;
    }

    public long blockedSendCount() {
        return blockedSends;
    }

    public long retryPacketCount() {
        return retryPackets;
    }

    public IOException getFailure() {
        return failure;
    }

    public boolean isClosed() {
        return closed;
    }

    private ConnectionId newCid() {
        while (true) {
            var bytes = new byte[CID_LENGTH];
            RANDOM.nextBytes(bytes);
            var cid = new ConnectionId(bytes);
            if (!connectionsByCid.containsKey(cid) && !pendingRetriesByCid.containsKey(cid)) {
                return cid;
            }
        }
    }

    private void registerConnection(QuicConnection connection, ConnectionId initialCid, ConnectionId initialAlias) {
        var entry = new ConnectionEntry(connection, initialCid, initialAlias);
        connections.add(entry);
        connectionsByCid.put(initialCid, entry);
        if (initialAlias != null) {
            connectionsByCid.put(initialAlias, entry);
        }
        connection.setProgressHandler(this::requestFlush);
    }

    private void releaseConnection(ConnectionEntry entry) {
        if (entry.released) {
            return;
        }
        entry.released = true;
        for (var cid : entry.cids) {
            connectionsByCid.remove(cid, entry);
        }
        connections.remove(entry);
        establishedConnections.remove(entry.connection);
        entry.pending.clear();
        entry.pendingBytes = 0;
        entry.connection.setProgressHandler(null);
        if (connectionListener != null) {
            connectionListener.onClosed(entry.connection);
        }
        entry.connection.close();
    }

    private void requestFlush() {
        if (closed || flushQueued) {
            return;
        }
        flushQueued = true;
        loop.nextTick(() -> {
            flushQueued = false;
            flush();
        });
    }

    public void flushNow() {
        flush();
    }

    private void flush() {
        checkOwner();
        if (closed || flushing) {
            return;
        }
        ++flushCount;
        flushing = true;
        try {
            flushPackets();
        } catch (IOException | RuntimeException e) {
            fail(e instanceof IOException ? (IOException) e : new IOException("failed to flush QUIC packets on " + localAddress, e));
        } finally {
            flushing = false;
            updateWriteInterest();
            scheduleTimer();
        }
    }

    private void flushPackets() throws IOException {
        int budget = SEND_BUDGET;
        long now = loop.fds.nanoTime();
        budget -= flushPending(null, statelessPackets, budget, now, true);
        var current = new ArrayList<>(connections);
        int processed = 0;
        for (var entry : current) {
            if (entry.released) {
                continue;
            }
            if (budget <= 0 || writeBlocked) {
                requestFlush();
                break;
            }
            int connectionBudget = Math.min(budget, CONNECTION_SEND_BUDGET);
            int used = flushConnection(entry, connectionBudget, now);
            budget -= used;
            ++processed;
            connections.remove(entry);
            if (!entry.released) {
                connections.add(entry);
            }
            afterProgress(entry);
        }
        if (processed < current.size() && !writeBlocked) {
            requestFlush();
        }
    }

    private int flushConnection(ConnectionEntry entry, int budget, long now) throws IOException {
        int used = flushPending(entry, entry.pending, budget, now, false);
        int generated = 0;
        while (used < budget && generated < budget && !writeBlocked && !entry.released &&
               entry.pending.size() < MAX_PENDING_PACKETS && entry.pendingBytes < MAX_PENDING_BYTES) {
            sendScratch.clear();
            var sent = entry.connection.send(sendScratch);
            if (sent == null) {
                break;
            }
            if (wildcardFDs == null) {
                if (!sent.from().equals(localAddress)) {
                    throw new IOException("quiche selected an unbound local address " + sent.from() + " instead of " + localAddress);
                }
            } else if (!hasBoundAddress(sent.from())) {
                throw new IOException("quiche selected an unbound local address " + sent.from() +
                    "; bound addresses are " + getBoundLocalAddresses());
            }
            if (entry.pending.isEmpty() && sent.pacingDelayNanos() <= 0) {
                int length = sendScratch.remaining();
                var udp = socketForSource(sent.from());
                int written = udp.send(sendScratch, sent.to());
                if (written == length) {
                    ++sentPackets;
                    ++generated;
                    ++used;
                    continue;
                }
                if (written == 0) {
                    writeBlocked = true;
                    blockedDatagram = udp;
                    ++blockedSends;
                    var copy = copyDirect(sendScratch);
                    entry.pending.add(new PendingPacket(copy, sent.to(), sent.from(), sent.fromScope(), sent.toScope(),
                        deadline(now, sent.pacingDelayNanos())));
                    entry.pendingBytes += length;
                    ++generated;
                    ++used;
                    break;
                }
                throw new IOException("short UDP datagram write: " + written + " of " + length);
            }
            var copy = copyDirect(sendScratch);
            entry.pending.add(new PendingPacket(copy, sent.to(), sent.from(), sent.fromScope(), sent.toScope(),
                deadline(now, sent.pacingDelayNanos())));
            entry.pendingBytes += sent.length();
            ++generated;
            ++used;
            if (used >= budget) {
                break;
            }
            used += flushPending(entry, entry.pending, 1, now, false);
        }
        if (!writeBlocked && used < budget) {
            used += flushPending(entry, entry.pending, budget - used, now, false);
        }
        if (!writeBlocked && !entry.pending.isEmpty() && entry.pending.peek().deadline <= now) {
            requestFlush();
        } else if (!writeBlocked && used >= budget && entry.pending.isEmpty()) {
            requestFlush();
        }
        return used;
    }

    private static ByteBuffer copyDirect(ByteBuffer source) {
        var copy = ByteBuffer.allocateDirect(source.remaining());
        copy.put(source.duplicate()).flip();
        return copy;
    }

    private IPPort normalizePeerAddress(IPPort local, IPPort peer) {
        if (local.getAddress() instanceof IPv4 && peer.getAddress() instanceof IPv6 ipv6 &&
            ipv6.isV4MappedV6Address()) {
            return new IPPort(ipv6.to4(), peer.getPort());
        }
        return peer;
    }

    private IPPort normalizeLocalAddress(IPPort address) {
        if (localAddress.getAddress() instanceof IPv4 && address.getAddress() instanceof IPv6 ipv6 &&
            ipv6.isV4MappedV6Address()) {
            return new IPPort(ipv6.to4(), address.getPort());
        }
        return address;
    }

    private boolean hasBoundAddress(IPPort address) {
        address = normalizeLocalAddress(address);
        for (var bound : boundAddresses.values()) {
            if (bound.equals(address)) {
                return true;
            }
        }
        return false;
    }

    private DatagramFD socketForSource(IPPort from) throws IOException {
        from = normalizeLocalAddress(from);
        for (var entry : boundAddresses.entrySet()) {
            if (entry.getValue().equals(from)) {
                return entry.getKey();
            }
        }
        throw new IOException("no UDP socket bound for QUIC source address " + from +
            "; endpoint=" + localAddress + ", bound=" + getBoundLocalAddresses());
    }

    private int flushPending(ConnectionEntry ownerEntry, ArrayDeque<PendingPacket> queue,
                             int budget, long now, boolean stateless) throws IOException {
        int sentCount = 0;
        while (sentCount < budget && !writeBlocked) {
            var pending = queue.peek();
            if (pending == null) {
                break;
            }
            if (pending.deadline > now) {
                break;
            }
            int length = pending.packet.remaining();
            var udp = socketForSource(pending.from);
            int sent = udp.send(pending.packet, pending.to);
            if (sent == 0) {
                writeBlocked = true;
                blockedDatagram = udp;
                ++blockedSends;
                break;
            }
            if (sent != length) {
                throw new IOException("short UDP datagram write: " + sent + " of " + length);
            }
            queue.poll();
            if (stateless) {
                statelessPendingBytes -= length;
            } else if (ownerEntry != null) {
                ownerEntry.pendingBytes -= length;
            }
            ++sentPackets;
            ++sentCount;
        }
        return sentCount;
    }

    private void afterProgress(ConnectionEntry entry) throws IOException {
        if (entry.released) {
            return;
        }
        entry.connection.progressProtocol();
        if (connectionListener != null) {
            connectionListener.onProgress(entry.connection);
        }
        if (entry.connection.isClosed()) {
            releaseConnection(entry);
            return;
        }
        if (entry.connection.isDraining()) {
            establishedConnections.remove(entry.connection);
            return;
        }
        synchronizeConnectionIds(entry);
        if (!entry.notified && entry.connection.isEstablished()) {
            entry.notified = true;
            if (server) {
                establishedConnections.add(entry.connection);
            }
            if (connectionListener != null) {
                connectionListener.onEstablished(entry.connection);
            }
        }
    }

    private void synchronizeConnectionIds(ConnectionEntry entry) throws IOException {
        var active = entry.connection.sourceIds();
        var activeIds = new ArrayList<ConnectionId>(active.size());
        for (var bytes : active) {
            var cid = new ConnectionId(bytes);
            activeIds.add(cid);
            var existing = connectionsByCid.get(cid);
            if (existing != null && existing != entry) {
                throw new IOException("quiche reused a source connection ID owned by another connection");
            }
            if (existing == null) {
                connectionsByCid.put(cid, entry);
                entry.cids.add(cid);
            }
        }
        for (var bytes : entry.connection.retiredSourceIds()) {
            var cid = new ConnectionId(bytes);
            if (!activeIds.contains(cid)) {
                connectionsByCid.remove(cid, entry);
                entry.cids.remove(cid);
            }
        }
        int remaining = Math.max(0, MAX_LOCAL_ACTIVE_CONNECTION_IDS - active.size());
        long count = Math.max(0, Math.min(entry.connection.sourceIdsLeft(), remaining));
        for (long i = 0; i < count; ++i) {
            var cid = newCid();
            var resetToken = new byte[16];
            RANDOM.nextBytes(resetToken);
            entry.connection.addSourceId(cid.bytes, resetToken);
            connectionsByCid.put(cid, entry);
            entry.cids.add(cid);
        }
    }

    private void updateWriteInterest() {
        if (closed) {
            return;
        }
        for (var udp : datagrams) {
            if (!registeredDatagrams.contains(udp)) {
                continue;
            }
            boolean required = writeBlocked && blockedDatagram == udp;
            if (required && writeInterest.add(udp)) {
                loop.addOps(udp, EventSet.write());
            } else if (!required && writeInterest.remove(udp)) {
                loop.rmOps(udp, EventSet.write());
            }
        }
    }

    private void scheduleTimer() {
        if (closed) {
            return;
        }
        long now = loop.fds.nanoTime();
        long earliest = Long.MAX_VALUE;
        for (var it = pendingRetries.entrySet().iterator(); it.hasNext(); ) {
            var pending = it.next();
            if (pending.getValue().expires <= now) {
                pendingRetriesByCid.remove(pending.getValue().retryScid, pending.getKey());
                it.remove();
            } else {
                earliest = Math.min(earliest, pending.getValue().expires);
            }
        }
        for (var entry : connections) {
            long timeout = entry.connection.timeoutAsNanos();
            if (timeout >= 0) {
                earliest = Math.min(earliest, deadline(now, timeout));
            }
            for (var packet : entry.pending) {
                earliest = Math.min(earliest, packet.deadline);
            }
        }
        for (var packet : statelessPackets) {
            earliest = Math.min(earliest, packet.deadline);
        }
        long generation = ++timerGeneration;
        if (timer != null) {
            timer.cancel();
            timer = null;
        }
        if (earliest == Long.MAX_VALUE) {
            return;
        }
        if (earliest <= now) {
            loop.nextTick(() -> onTimer(generation));
            return;
        }
        long delay = earliest - now;
        int millis = (int) Math.min(Integer.MAX_VALUE, (delay + 999_999) / 1_000_000);
        timer = loop.delay(millis, () -> onTimer(generation));
    }

    private void onTimer(long generation) {
        if (closed || generation != timerGeneration) {
            return;
        }
        checkOwner();
        long now = loop.fds.nanoTime();
        for (var entry : connections) {
            long timeout = entry.connection.timeoutAsNanos();
            if (timeout >= 0 && deadline(now, timeout) <= now) {
                entry.connection.onTimeout();
            }
        }
        flush();
    }

    private static long deadline(long now, long delay) {
        if (delay <= 0) {
            return now;
        }
        long result = now + delay;
        return result < now ? Long.MAX_VALUE : result;
    }

    @Override
    public void readable(HandlerContext<DatagramFD> ctx) {
        checkOwner();
        if (closed) {
            return;
        }
        var udp = ctx.getChannel();
        var to = boundAddresses.get(udp);
        if (to == null) {
            return;
        }
        try {
            for (int i = 0; i < READ_BUDGET && !closed; ++i) {
                receiveBuffer.clear();
                var from = udp.receive(receiveBuffer);
                if (from == null) {
                    break;
                }
                receiveBuffer.flip();
                receive(from, to, receiveBuffer);
            }
            if (!closed) {
                flush();
            }
        } catch (IOException | RuntimeException e) {
            if (!closed) {
                fail(e instanceof IOException ? (IOException) e : new IOException("failed to receive QUIC packets on " + to, e));
            }
        }
    }

    void receive(IPPort from, ByteBuffer packet) throws IOException {
        receive(from, localAddress, packet);
    }

    void receive(IPPort from, IPPort to, ByteBuffer packet) throws IOException {
        checkOwner();
        if (closed) {
            return;
        }
        ++receivedPackets;
        from = normalizePeerAddress(to, from);
        int ret;
        try {
            ret = QuicheFunc.get().headerInfo(env, packet, packet.position(), packet.remaining(),
                CID_LENGTH, header, token, 0, token.capacity());
        } finally {
            Reference.reachabilityFence(packet);
        }
        if (ret < 0) {
            ++droppedPackets;
            return;
        }
        var dcid = new ConnectionId(copy(header.getDestinationConnectionId(),
            Byte.toUnsignedInt(header.getDestinationConnectionIdLength())));
        var entry = connectionsByCid.get(dcid);
        if (entry == null && server && !closing) {
            if (!QuicheFunc.get().versionIsSupported(env, header.getVersion())) {
                if (header.getType() == 1 && packet.remaining() >= 1200) {
                    negotiateVersion(from, to, packet);
                } else {
                    ++droppedPackets;
                }
                return;
            }
            if (header.getType() != 1 || packet.remaining() < 1200) {
                ++droppedPackets;
                return;
            }
            if (header.getTokenLength() == 0) {
                if (config.retryEnabled()) {
                    retry(from, to, dcid);
                    return;
                }
            } else if (!config.retryEnabled()) {
                ++droppedPackets;
                return;
            }
            var originalDcid = dcid;
            var scid = newCid();
            if (config.retryEnabled()) {
                var retry = validateRetry(from, copyToken(), dcid);
                if (retry == null) {
                    ++droppedPackets;
                    return;
                }
                originalDcid = retry.originalDcid;
                scid = new ConnectionId(dcid.bytes);
                var retryKey = pendingRetriesByCid.remove(scid);
                if (retryKey != null) {
                    pendingRetries.remove(retryKey);
                }
            }
            try {
                var connection = QuicConnection.accept(config, to, from, scid.bytes, originalDcid.bytes);
                entry = registerAccepted(connection, scid, config.retryEnabled() ? null : dcid);
            } catch (IOException e) {
                ++droppedPackets;
                Logger.error(LogType.CONN_ERROR, "failed to accept QUIC connection from " + from, e);
                return;
            }
        }
        if (entry == null || entry.released) {
            ++droppedPackets;
            return;
        }
        long result = entry.connection.receive(packet, from, to);
        if (result < 0) {
            ++droppedPackets;
        }
        afterProgress(entry);
        requestFlush();
    }

    private ConnectionEntry registerAccepted(QuicConnection connection, ConnectionId scid, ConnectionId alias) {
        var entry = new ConnectionEntry(connection, scid, alias);
        connections.add(entry);
        connectionsByCid.put(scid, entry);
        if (alias != null) {
            connectionsByCid.put(alias, entry);
        }
        connection.setProgressHandler(this::requestFlush);
        return entry;
    }

    private void retry(IPPort from, IPPort to, ConnectionId originalDcid) {
        long now = loop.fds.nanoTime();
        var key = new RetryKey(from, originalDcid);
        var pending = pendingRetries.get(key);
        if (pending != null && pending.expires <= now) {
            pendingRetries.remove(key);
            pendingRetriesByCid.remove(pending.retryScid, key);
            pending = null;
        }
        if (pending == null) {
            if (pendingRetries.size() >= MAX_PENDING_RETRIES) {
                ++droppedPackets;
                return;
            }
            var retryScid = newCid();
            byte[] token;
            try {
                token = retryToken(from, originalDcid, retryScid, now);
            } catch (IOException e) {
                ++droppedPackets;
                Logger.error(LogType.CONN_ERROR, "failed to create QUIC retry token for " + from, e);
                return;
            }
            var scid = directBytes(header.getSourceConnectionId(), Byte.toUnsignedInt(header.getSourceConnectionIdLength()));
            var dcid = directBytes(originalDcid.bytes);
            var newScid = directBytes(retryScid.bytes);
            var tokenBuffer = directBytes(token);
            var out = ByteBuffer.allocateDirect(MAX_PACKET_SIZE);
            long result;
            try {
                result = QuicheFunc.get().retry(env, scid, 0, scid.capacity(), dcid, 0, dcid.capacity(),
                    newScid, 0, newScid.capacity(), tokenBuffer, 0, tokenBuffer.capacity(), header.getVersion(),
                    out, 0, out.capacity());
            } finally {
                Reference.reachabilityFence(scid);
                Reference.reachabilityFence(dcid);
                Reference.reachabilityFence(newScid);
                Reference.reachabilityFence(tokenBuffer);
                Reference.reachabilityFence(out);
            }
            if (result <= 0 || result > MAX_PENDING_BYTES) {
                ++droppedPackets;
                return;
            }
            int length = Math.toIntExact(result);
            var bytes = new byte[length];
            out.get(bytes);
            pending = new PendingRetry(deadline(now, RETRY_TOKEN_LIFETIME_NANOS), retryScid, bytes);
            pendingRetries.put(key, pending);
            pendingRetriesByCid.put(retryScid, key);
        }
        if (queueStateless(from, to, pending.packet)) {
            ++retryPackets;
        }
    }

    private RetryToken validateRetry(IPPort from, byte[] token, ConnectionId dcid) {
        int signedLength = token.length - RETRY_TAG_LENGTH;
        if (signedLength < 1 + 1 + 4 + 2 + 8 + 1 + 1 + 1 + CID_LENGTH) {
            return null;
        }
        var signed = Arrays.copyOf(token, signedLength);
        if (!MessageDigest.isEqual(retrySignature(signed), Arrays.copyOfRange(token, signedLength, token.length))) {
            return null;
        }
        var buffer = ByteBuffer.wrap(signed);
        if (buffer.get() != 1) {
            return null;
        }
        int addressLength = Byte.toUnsignedInt(buffer.get());
        if (addressLength != 4 && addressLength != 16 || buffer.remaining() < addressLength + 2 + 8 + 1 + 1) {
            return null;
        }
        var address = new byte[addressLength];
        buffer.get(address);
        int port = Short.toUnsignedInt(buffer.getShort());
        long issued = buffer.getLong();
        long age = loop.fds.nanoTime() - issued;
        if (!Arrays.equals(from.getAddress().getAddress(), address) || from.getPort() != port ||
            age < 0 || age > RETRY_TOKEN_LIFETIME_NANOS) {
            return null;
        }
        var originalDcid = readTokenCid(buffer);
        var retryScid = readTokenCid(buffer);
        if (originalDcid == null || retryScid == null || buffer.hasRemaining() || !retryScid.equals(dcid)) {
            return null;
        }
        return new RetryToken(originalDcid);
    }

    private static ConnectionId readTokenCid(ByteBuffer buffer) {
        if (!buffer.hasRemaining()) {
            return null;
        }
        int length = Byte.toUnsignedInt(buffer.get());
        if (length == 0 || length > 20 || buffer.remaining() < length) {
            return null;
        }
        var bytes = new byte[length];
        buffer.get(bytes);
        return new ConnectionId(bytes);
    }

    private byte[] retryToken(IPPort from, ConnectionId originalDcid, ConnectionId retryScid, long now) throws IOException {
        var address = from.getAddress().getAddress();
        if (address.length != 4 && address.length != 16) {
            throw new IOException("invalid QUIC peer address " + from);
        }
        var body = ByteBuffer.allocate(1 + 1 + address.length + 2 + 8 + 1 + originalDcid.bytes.length + 1 + retryScid.bytes.length);
        body.put((byte) 1).put((byte) address.length).put(address).putShort((short) from.getPort()).putLong(now)
            .put((byte) originalDcid.bytes.length).put(originalDcid.bytes)
            .put((byte) retryScid.bytes.length).put(retryScid.bytes);
        var bodyBytes = body.array();
        var token = ByteBuffer.allocate(bodyBytes.length + RETRY_TAG_LENGTH);
        token.put(bodyBytes).put(retrySignature(bodyBytes));
        return token.array();
    }

    private byte[] retrySignature(byte[] body) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(retryKey, "HmacSHA256"));
            return mac.doFinal(body);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is unavailable", e);
        }
    }

    private byte[] copyToken() {
        int length = header.getTokenLength();
        if (length < 0 || length > token.capacity()) {
            return new byte[0];
        }
        var bytes = new byte[length];
        token.duplicate().get(bytes);
        return bytes;
    }

    private boolean queueStateless(IPPort from, IPPort to, byte[] bytes) {
        if (statelessPackets.size() >= MAX_STATELESS_PACKETS || statelessPendingBytes > MAX_PENDING_BYTES - bytes.length) {
            ++droppedPackets;
            return false;
        }
        var packet = ByteBuffer.allocateDirect(bytes.length);
        packet.put(bytes).flip();
        statelessPackets.add(new PendingPacket(packet, from, to, 0, 0, 0));
        statelessPendingBytes += bytes.length;
        requestFlush();
        return true;
    }

    private void negotiateVersion(IPPort from, IPPort to, ByteBuffer packet) {
        var scid = directBytes(header.getSourceConnectionId(), Byte.toUnsignedInt(header.getSourceConnectionIdLength()));
        var dcid = directBytes(header.getDestinationConnectionId(), Byte.toUnsignedInt(header.getDestinationConnectionIdLength()));
        var out = ByteBuffer.allocateDirect(Math.min(MAX_PACKET_SIZE, packet.remaining()));
        long result;
        try {
            result = QuicheFunc.get().negotiateVersion(env, scid, 0, scid.capacity(), dcid, 0, dcid.capacity(),
                out, 0, out.capacity());
        } finally {
            Reference.reachabilityFence(scid);
            Reference.reachabilityFence(dcid);
            Reference.reachabilityFence(out);
        }
        if (result <= 0) {
            ++droppedPackets;
            return;
        }
        int length = Math.toIntExact(result);
        var bytes = new byte[length];
        out.get(bytes);
        queueStateless(from, to, bytes);
    }

    private static byte[] copy(MemorySegment memory, int length) {
        return Arrays.copyOf(memory.toArray(ValueLayout.JAVA_BYTE), length);
    }

    private static ByteBuffer directBytes(byte[] bytes) {
        var buffer = ByteBuffer.allocateDirect(bytes.length);
        buffer.put(bytes).flip();
        return buffer;
    }

    private static ByteBuffer directBytes(MemorySegment memory, int length) {
        var buffer = ByteBuffer.allocateDirect(length);
        buffer.put(copy(memory, length)).flip();
        return buffer;
    }

    private void fail(IOException e) {
        if (failure == null) {
            failure = e;
        }
        Logger.error(LogType.CONN_ERROR, "QUIC endpoint failed on " + localAddress, e);
        close();
    }

    @Override
    public void writable(HandlerContext<DatagramFD> ctx) {
        checkOwner();
        if (closed) {
            return;
        }
        if (blockedDatagram == ctx.getChannel()) {
            writeBlocked = false;
            blockedDatagram = null;
        }
        flush();
    }

    @Override
    public void removed(HandlerContext<DatagramFD> ctx) {
        if (closed || removingDatagrams.remove(ctx.getChannel())) {
            return;
        }
        close();
    }

    @Override
    public void accept(HandlerContext<DatagramFD> ctx) {
    }

    @Override
    public void connected(HandlerContext<DatagramFD> ctx) {
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        checkOwner();
        closed = true;
        ++timerGeneration;
        if (timer != null) {
            timer.cancel();
            timer = null;
        }
        if (addressRefresh != null) {
            addressRefresh.cancel();
            addressRefresh = null;
        }
        for (var entry : new ArrayList<>(connections)) {
            releaseConnection(entry);
        }
        connections.clear();
        connectionsByCid.clear();
        establishedConnections.clear();
        pendingRetries.clear();
        pendingRetriesByCid.clear();
        Arrays.fill(retryKey, (byte) 0);
        statelessPackets.clear();
        statelessPendingBytes = 0;
        for (var udp : new ArrayList<>(datagrams)) {
            removeDatagram(udp);
        }
        writeInterest.clear();
        blockedDatagram = null;
        writeBlocked = false;
        config.close();
        allocator.close();
    }

    private static final class ConnectionId {
        final byte[] bytes;

        ConnectionId(byte[] bytes) {
            this.bytes = bytes.clone();
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof ConnectionId that && Arrays.equals(bytes, that.bytes);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(bytes);
        }
    }

    private static final class ConnectionEntry {
        final QuicConnection connection;
        final ArrayList<ConnectionId> cids = new ArrayList<>();
        final ArrayDeque<PendingPacket> pending = new ArrayDeque<>();
        int pendingBytes;
        boolean notified;
        boolean released;

        ConnectionEntry(QuicConnection connection, ConnectionId initialCid, ConnectionId initialAlias) {
            this.connection = connection;
            cids.add(initialCid);
            if (initialAlias != null) {
                cids.add(initialAlias);
            }
        }
    }

    private record PendingRetry(long expires, ConnectionId retryScid, byte[] packet) {
    }

    private record RetryKey(IPPort peer, ConnectionId originalDcid) {
    }

    private record RetryToken(ConnectionId originalDcid) {
    }

    private record PendingPacket(ByteBuffer packet, IPPort to, IPPort from,
                                 int fromScope, int toScope, long deadline) {
    }
}
