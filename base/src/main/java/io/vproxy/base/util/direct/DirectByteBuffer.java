package io.vproxy.base.util.direct;

import io.vproxy.base.GlobalInspection;
import io.vproxy.base.util.ByteBufferEx;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;

public class DirectByteBuffer extends ByteBufferEx {
    private boolean cleaned = false;
    protected final MemorySegment seg;

    DirectByteBuffer(ByteBuffer buffer) {
        super(buffer);
        this.seg = MemorySegment.ofBuffer(buffer);
    }

    // Reuses a segment that was created over the full allocation. ofBuffer sizes
    // its view from limit - position, so it must not be re-derived from a buffer
    // whose cursor may already have been moved by a previous borrower.
    DirectByteBuffer(ByteBuffer buffer, MemorySegment segment) {
        super(buffer);
        this.seg = segment;
    }

    @Override
    protected ByteBuffer checkedBuffer() {
        if (cleaned) throw new IllegalStateException("direct buffer has been released");
        return buffer;
    }

    /** The returned view may only be used until this handle is cleaned. */
    @Override
    public ByteBuffer realBuffer() {
        if (cleaned) {
            return null;
        }
        return buffer;
    }

    /** The returned segment has the same borrowing lifetime as realBuffer(). */
    public MemorySegment getMemorySegment() {
        checkedBuffer();
        return seg;
    }

    // A rejected cache view never acquired ownership of the allocation.
    void discardCacheView() {
        cleaned = true;
    }

    @Override
    public void clean() {
        clean(true);
    }

    public void clean(boolean tryCache) {
        if (cleaned) {
            return;
        }
        cleaned = DirectMemoryUtils.free(this, tryCache);
    }

    @SuppressWarnings({"removal"})
    @Override
    protected void finalize() throws Throwable {
        try {
            if (cleaned) {
                return;
            }
            GlobalInspection.getInstance().directBufferFinalize(cap);
        } finally {
            super.finalize();
        }
    }
}
