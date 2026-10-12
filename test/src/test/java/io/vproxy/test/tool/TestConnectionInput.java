package io.vproxy.test.tool;

import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.base.selector.wrap.VirtualFD;
import io.vproxy.vfd.FD;
import io.vproxy.vfd.IPPort;
import io.vproxy.vfd.SocketFD;

import java.io.IOException;
import java.net.SocketOption;
import java.nio.ByteBuffer;

/**
 * A virtual socket whose readable data is produced on demand, so connection
 * lifecycle tests can drive readiness without opening a real socket.
 */
public class TestConnectionInput implements SocketFD, VirtualFD {
    public final SelectorEventLoop loop;
    public final TestClockFDs clock;
    public final int total;
    public final byte[] payload;
    public int sent, reads, pauseAt = -1, errorAt = -1;
    public boolean open = true, posted;
    public int taskAt = -1;
    public final IOException error = new IOException("read reset fixture");

    public TestConnectionInput(SelectorEventLoop loop, TestClockFDs clock, int total) {
        this.loop = loop;
        this.clock = clock;
        this.total = total;
        payload = new byte[total];
        new java.util.Random(0x626f756e646564L).nextBytes(payload);
    }

    public int read(ByteBuffer dst) throws IOException {
        ++reads;
        if (sent == errorAt) throw error;
        if (sent == pauseAt) {
            pauseAt = -1;
            loop.selector.removeVirtualReadable(this);
            return 0;
        }
        if (sent == total) return -1;
        int n = Math.min(dst.remaining(), total - sent);
        if (pauseAt > sent) n = Math.min(n, pauseAt - sent);
        if (errorAt > sent) n = Math.min(n, errorAt - sent);
        for (int i = 0; i < n; ++i) dst.put(payload[sent++]);
        clock.nanos += (long) n * 8_000;
        if (!posted) {
            posted = true;
            loop.nextTick(() -> taskAt = sent);
        }
        return n;
    }

    public int write(ByteBuffer src) {
        int n = src.remaining();
        src.position(src.limit());
        return n;
    }

    public boolean isConnected() { return true; }

    public boolean finishConnect() { return true; }

    public void connect(IPPort addr) { }

    public void shutdownOutput() { }

    public IPPort getLocalAddress() { return new IPPort("192.0.2.1", 12345); }

    public IPPort getRemoteAddress() { return new IPPort("192.0.2.2", 7777); }

    public boolean isOpen() { return open; }

    public void close() { open = false; }

    public void configureBlocking(boolean b) { }

    public <T> void setOption(SocketOption<T> key, T value) { }

    public FD real() { return this; }

    public boolean contains(FD fd) { return fd == this; }

    public void onRegister() { loop.selector.registerVirtualReadable(this); }

    public void onRemove() { loop.selector.removeVirtualReadable(this); }
}
