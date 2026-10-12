package io.vproxy.base.util;

public interface RingBufferETHandler {
    void readableET(); // have data, edge trigger

    /** Called when the last readable byte is consumed, including through a shared buffer. */
    default void drainedET() {
    }

    void writableET(); // have free space, edge trigger
}
