package io.vproxy.base.quic;

import io.vproxy.base.selector.wrap.VirtualFD;
import io.vproxy.base.selector.wrap.WrappedSelector;
import io.vproxy.vfd.DatagramFD;
import io.vproxy.vfd.FD;
import io.vproxy.vfd.IPPort;

import java.io.IOException;
import java.net.SocketOption;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class MemoryDatagramFD implements DatagramFD, VirtualFD {
    record Packet(IPPort source, byte[] bytes) {
    }

    private final Map<IPPort, MemoryDatagramFD> routes = new HashMap<>();
    private final ArrayDeque<Packet> inbound = new ArrayDeque<>();
    final List<byte[]> attempts = new ArrayList<>();
    final List<Packet> delivered = new ArrayList<>();
    IPPort localAddress;
    WrappedSelector selector;
    boolean duplicateNextSend;
    boolean dropNextSend;
    boolean dropIncoming;
    boolean shortWriteOnce;
    int droppedPackets;
    private IPPort connectedAddress;
    private boolean registered;
    private boolean open = true;
    private boolean blocked;

    MemoryDatagramFD(String ip, int port) {
        localAddress = new IPPort(ip, port);
    }

    void link(MemoryDatagramFD peer) {
        routes.put(peer.localAddress, peer);
        peer.routes.put(localAddress, this);
    }

    void setBlocked(boolean blocked) {
        this.blocked = blocked;
        if (!blocked && registered) {
            selector.registerVirtualWritable(this);
        }
    }

    @Override
    public int send(ByteBuffer buf, IPPort remote) throws IOException {
        ensureOpen();
        var data = new byte[buf.remaining()];
        buf.duplicate().get(data);
        attempts.add(data);
        var destination = routes.get(remote);
        if (destination == null) {
            throw new IOException("no route to " + remote);
        }
        if (dropNextSend) {
            dropNextSend = false;
            buf.position(buf.limit());
            return data.length;
        }
        if (blocked) {
            return 0;
        }
        if (shortWriteOnce) {
            shortWriteOnce = false;
            if (data.length == 0) {
                return 0;
            }
            buf.position(buf.position() + data.length - 1);
            return data.length - 1;
        }
        buf.get(data);
        var packet = new Packet(localAddress, data);
        destination.inbound.add(packet);
        delivered.add(packet);
        if (duplicateNextSend) {
            duplicateNextSend = false;
            destination.inbound.add(new Packet(localAddress, data.clone()));
        }
        if (destination.registered) {
            destination.selector.registerVirtualReadable(destination);
        }
        if (registered) {
            selector.removeVirtualWritable(this);
        }
        return data.length;
    }

    @Override
    public IPPort receive(ByteBuffer buf) throws IOException {
        ensureOpen();
        if (dropIncoming) {
            while (inbound.poll() != null) {
                ++droppedPackets;
            }
            if (registered) {
                selector.removeVirtualReadable(this);
            }
            return null;
        }
        var packet = inbound.poll();
        if (packet == null) {
            if (registered) {
                selector.removeVirtualReadable(this);
            }
            return null;
        }
        if (buf.remaining() < packet.bytes.length) {
            throw new IOException("memory UDP receive buffer is too small");
        }
        buf.put(packet.bytes);
        if (inbound.isEmpty() && registered) {
            selector.removeVirtualReadable(this);
        }
        return packet.source;
    }

    @Override
    public int read(ByteBuffer dst) throws IOException {
        var address = receive(dst);
        return address == null ? 0 : dst.position();
    }

    @Override
    public int write(ByteBuffer src) throws IOException {
        return send(src, getRemoteAddress());
    }

    @Override
    public void connect(IPPort address) {
        connectedAddress = address;
    }

    @Override
    public void bind(IPPort address) {
        localAddress = address;
    }

    @Override
    public IPPort getLocalAddress() {
        return localAddress;
    }

    @Override
    public IPPort getRemoteAddress() {
        if (connectedAddress != null) {
            return connectedAddress;
        }
        return routes.size() == 1 ? routes.keySet().iterator().next() : null;
    }

    @Override
    public boolean isOpen() {
        return open;
    }

    private void ensureOpen() throws IOException {
        if (!open) {
            throw new IOException("memory UDP FD is closed");
        }
    }

    @Override
    public void configureBlocking(boolean b) {
    }

    @Override
    public <T> void setOption(SocketOption<T> name, T value) {
    }

    @Override
    public void close() {
        open = false;
        inbound.clear();
    }

    @Override
    public FD real() {
        return this;
    }

    @Override
    public boolean contains(FD fd) {
        return fd == this;
    }

    @Override
    public void onRegister() {
        registered = true;
        if (!inbound.isEmpty()) {
            selector.registerVirtualReadable(this);
        }
    }

    @Override
    public void onRemove() {
        registered = false;
    }
}
