package io.vproxy.vswitch.webtransport;

import io.vproxy.base.util.ByteArray;
import io.vproxy.vswitch.PacketBuffer;
import io.vproxy.vswitch.iface.ProgramIface;
import io.vproxy.vswitch.util.SwitchUtils;

/**
 * Dedicated {@link ProgramIface} subclass for a single
 * {@link WebTransportSession}. Avoids allocating {@code ProgramIface}'s
 * {@code RingQueue}, caches formatted metadata strings, reuses the parent
 * {@link WebTransport}'s RX scratch buffer (matching {@code TapIface}'s
 * synchronous zero-allocation receive pattern), and dispatches egress/destroy
 * directly to its owning session.
 */
final class WebTransportIface extends ProgramIface {
    private final WebTransportSession session;
    private final String name;
    private final String toStringExtra;

    WebTransportIface(String alias, int vrf, WebTransportSession session) {
        super(alias, vrf, false);
        this.session = session;
        this.name = "program:" + alias;
        this.toStringExtra = ",vrf:" + vrf;
    }

    /**
     * Injects a raw ethernet frame into the switch. Must be called on the
     * switch event loop thread.
     */
    void injectEtherFrameOnLoop(byte[] frame, int off, int len, byte[] rxBuf, ByteArray rxRaw) {
        if (isDestroyed() || callback == null) {
            return;
        }
        if (frame == null || off < 0 || len < 0 || off + len > frame.length) {
            statistics.incrRxErr();
            return;
        }
        int head = SwitchUtils.RCV_HEAD_PRESERVE_LEN;
        PacketBuffer pkb;
        if (head + len <= rxBuf.length) {
            System.arraycopy(frame, off, rxBuf, head, len);
            pkb = PacketBuffer.fromEtherBytes(this, vrf, rxRaw, head, rxBuf.length - head - len);
        } else {
            byte[] buf = new byte[head + len];
            System.arraycopy(frame, off, buf, head, len);
            pkb = PacketBuffer.fromEtherBytes(this, vrf, ByteArray.from(buf), head, 0);
        }
        String err = pkb.init();
        if (err != null) {
            statistics.incrRxErr();
            return;
        }
        statistics.incrRxPkts();
        statistics.incrRxBytes(len);
        received(pkb);
        callback.alertPacketsArrive(this);
    }

    /**
     * Triggers the device-down callback so that the switch removes this iface.
     * Must be called on the switch event loop thread.
     */
    void triggerDownOnLoop() {
        if (isDestroyed() || callback == null) {
            return;
        }
        callback.alertDeviceDown(this);
    }

    @Override
    public void sendPacket(PacketBuffer pkb) {
        statistics.incrTxPkts();
        session.sendToPeer(pkb);
    }

    @Override
    public void destroy() {
        if (isDestroyed()) {
            return;
        }
        super.destroy();
        session.onIfaceDestroyed();
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    protected String toStringExtra() {
        return toStringExtra;
    }
}
