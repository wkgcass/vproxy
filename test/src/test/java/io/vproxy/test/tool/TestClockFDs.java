package io.vproxy.test.tool;

import io.vproxy.vfd.*;
import io.vproxy.vfd.jdk.ChannelFDs;

import java.io.IOException;

public class TestClockFDs implements FDs {
    public long nanos;

    public SocketFD openSocketFD() throws IOException { return ChannelFDs.get().openSocketFD(); }

    public ServerSocketFD openServerSocketFD() throws IOException { return ChannelFDs.get().openServerSocketFD(); }

    public DatagramFD openDatagramFD() throws IOException { return ChannelFDs.get().openDatagramFD(); }

    public FDSelector openSelector() throws IOException { return ChannelFDs.get().openSelector(); }

    public boolean isV4V6DualStack() { return true; }

    public long currentTimeMillis() { return nanos / 1_000_000; }

    public long nanoTime() { return nanos; }
}
