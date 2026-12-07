package io.vproxy.vswitch.iface;

import io.vproxy.base.selector.SelectorEventLoop;
import io.vproxy.base.util.Logger;
import io.vproxy.base.util.callback.BlockCallback;
import io.vproxy.base.util.coll.RingQueue;
import io.vproxy.vfd.FDProvider;
import io.vproxy.vpacket.EthernetPacket;
import io.vproxy.vswitch.PacketBuffer;

public class ProgramIface extends Iface {
    @FunctionalInterface
    public interface Factory {
        ProgramIface create(String alias, int vrf);
    }

    public final String alias;
    public final int vrf;
    private final RingQueue<ReceivedPacket> receivedPackets;
    protected SelectorEventLoop loop;

    public ProgramIface(String alias, int vrf) {
        this(alias, vrf, true);
    }

    /**
     * Constructor allowing subclasses that override {@link #sendPacket(PacketBuffer)}
     * to skip allocating {@link #receivedPackets}.
     */
    protected ProgramIface(String alias, int vrf, boolean initReceiveQueue) {
        this.alias = alias;
        this.vrf = vrf;
        this.receivedPackets = initReceiveQueue ? new RingQueue<>() : null;
    }

    @Override
    public void init(IfaceInitParams params) throws Exception {
        super.init(params);
        this.loop = params.loop;
    }

    public static class ReceivedPacket {
        public final long ts;
        public final EthernetPacket pkt;

        public ReceivedPacket(long ts, EthernetPacket pkt) {
            this.ts = ts;
            this.pkt = pkt;
        }
    }

    public ReceivedPacket poll() {
        if (receivedPackets == null) {
            throw new UnsupportedOperationException("poll() is not supported by " + getClass().getSimpleName());
        }
        var cb = new BlockCallback<ReceivedPacket, RuntimeException>();
        loop.runOnLoop(() -> {
            var rp = receivedPackets.poll();
            cb.succeeded(rp);
        });
        return cb.block();
    }

    public void injectPacket(EthernetPacket pkt) {
        var pkb = PacketBuffer.fromPacket(vrf, pkt);
        pkb.devin = this;
        loop.runOnLoop(() -> {
            received(pkb);
            callback.alertPacketsArrive(this);
        });
    }

    @Override
    public void sendPacket(PacketBuffer pkb) {
        if (receivedPackets == null) {
            throw new UnsupportedOperationException("sendPacket() must be overridden by " + getClass().getSimpleName());
        }
        Logger.alert("ProgramIface " + name() + " sendPacket: " + pkb);
        receivedPackets.add(new ReceivedPacket(FDProvider.get().currentTimeMillis(), pkb.pkt));
    }

    @Override
    public int getLocalSideVrf(int hint) {
        return vrf;
    }

    @Override
    public int getOverhead() {
        return 0;
    }

    @Override
    public String name() {
        return "program:" + alias;
    }
}
