package io.vproxy.test.cases;

import io.vproxy.base.util.OS;
import io.vproxy.base.util.direct.DirectByteBuffer;
import io.vproxy.base.util.direct.DirectMemoryUtils;
import org.junit.Test;

import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeFalse;

public class TestDirectBufferCacheLifecycle {
    private static void borrow(List<DirectByteBuffer> live, int count, int size) {
        for (int i = 0; i < count; ++i) live.add(DirectMemoryUtils.allocateDirectBuffer(size));
    }

    private static void independent(List<DirectByteBuffer> live) {
        var handles = new IdentityHashMap<DirectByteBuffer, Boolean>();
        var buffers = new IdentityHashMap<ByteBuffer, Boolean>();
        for (int i = 0; i < live.size(); ++i) {
            var handle = live.get(i);
            assertNull("duplicate live handle", handles.put(handle, true));
            assertNotNull("live buffer has been cleaned", handle.realBuffer());
            assertNull("duplicate live backing buffer", buffers.put(handle.realBuffer(), true));
            handle.realBuffer().putLong(0, i + 1);
        }
        for (int i = 0; i < live.size(); ++i) {
            assertEquals("another borrower overwrote my data", i + 1, live.get(i).realBuffer().getLong(0));
        }
    }

    private static void release(List<DirectByteBuffer> live) {
        for (var buffer : live) buffer.clean(false);
    }

    @Test
    public void repeatedReturnDoesNotCreateMultipleOwners() {
        assumeFalse(OS.isIOS());
        var retired = DirectMemoryUtils.allocateDirectBuffer(16);
        var live = new ArrayList<DirectByteBuffer>();
        try {
            for (int i = 0; i < 16; ++i) retired.clean();
            borrow(live, 128, 16);
            independent(live);
        } finally {
            release(live);
            retired.clean(false);
        }
    }

    @Test
    public void oldOwnerCannotReturnAnActiveBorrower() {
        assumeFalse(OS.isIOS());
        var warm = new ArrayList<DirectByteBuffer>();
        var live = new ArrayList<DirectByteBuffer>();
        borrow(warm, 16, 32);
        var retired = warm.get(0);
        var backing = retired.realBuffer();
        try {
            for (var buffer : warm) buffer.clean();
            borrow(live, 128, 32);
            assertTrue("exercise actual cached backing reuse", live.stream().anyMatch(x -> x.realBuffer() == backing));
            for (int i = 0; i < 16; ++i) retired.clean();
            borrow(live, 128, 32);
            independent(live);
        } finally {
            release(live);
            release(warm);
        }
    }

    @Test
    public void cacheTransferRetiresHandleAndResetsBorrowedBuffer() {
        assumeFalse(OS.isIOS());
        var warm = new ArrayList<DirectByteBuffer>();
        var live = new ArrayList<DirectByteBuffer>();
        borrow(warm, 16, 64);
        var backing = warm.get(0).realBuffer();
        try {
            for (var buffer : warm) {
                buffer.limit(12).position(8);
                buffer.clean();
                assertNull("released handle stays retired", buffer.realBuffer());
            }
            borrow(live, 128, 64);
            assertTrue("exercise actual cache hit", live.stream().anyMatch(x -> x.realBuffer() == backing));
            for (var buffer : live) {
                assertEquals(0, buffer.position());
                assertEquals(64, buffer.limit());
                assertEquals(64, buffer.getMemorySegment().byteSize());
                buffer.getMemorySegment().set(ValueLayout.JAVA_BYTE, 63, (byte) 0x5a);
                assertEquals((byte) 0x5a, buffer.realBuffer().get(63));
                buffer.realBuffer().put(62, (byte) 0x37);
                assertEquals((byte) 0x37, buffer.getMemorySegment().get(ValueLayout.JAVA_BYTE, 62));
            }
            independent(live);
            for (var buffer : warm) buffer.clean(false);
            independent(live);
        } finally {
            release(live);
            release(warm);
        }
    }

    @Test
    public void releasedHandleRejectsAccessThroughEveryBufferOperation() {
        var retired = DirectMemoryUtils.allocateDirectBuffer(16);
        retired.clean();
        var active = DirectMemoryUtils.allocateDirectBuffer(16);
        try {
            active.putLong(123L);
            int position = active.position();
            var checks = List.<Runnable>of(retired::getMemorySegment, retired::capacity,
                retired::limit, () -> retired.limit(1), retired::position, () -> retired.position(1),
                retired::flip, () -> retired.get(new byte[1]), () -> retired.get(new byte[1], 0, 1),
                () -> retired.put(new byte[]{1}), () -> retired.putLong(0),
                () -> retired.put(active), () -> active.put(retired));
            for (Runnable operation : checks) {
                try {
                    operation.run();
                    fail("released buffer was accessible");
                } catch (IllegalStateException expected) {
                    assertEquals(position, active.position());
                    assertEquals(123L, active.realBuffer().getLong(0));
                }
            }
            assertNull(retired.realBuffer());
            retired.clean(false);
        } finally {
            active.clean(false);
        }
    }

    @Test
    public void rejectedCacheViewDoesNotOwnOrFinalizeTheBacking() throws Exception {
        var rejected = new java.util.concurrent.atomic.AtomicReference<DirectByteBuffer>();
        var fullPool = new io.vproxy.base.util.objectpool.ConcurrentObjectPool<DirectByteBuffer>(1) {
            @Override public boolean add(DirectByteBuffer view) {
                rejected.set(view);
                return false;
            }
        };
        var release = DirectMemoryUtils.class.getDeclaredMethod("releaseBufferCache",
            io.vproxy.base.util.objectpool.ConcurrentObjectPool.class, DirectByteBuffer.class);
        release.setAccessible(true);
        var owner = DirectMemoryUtils.allocateDirectBuffer(64);
        try {
            assertEquals(false, release.invoke(null, fullPool, owner));
            assertNull(rejected.get().realBuffer());
            rejected.get().clean(false);
            owner.realBuffer().putLong(0, 123);
            assertEquals(123, owner.realBuffer().getLong(0));
        } finally {
            owner.clean(false);
            owner.clean(false);
        }
    }

    @Test
    public void uncachedReleaseIsStillIdempotent() {
        for (int size : new int[]{15, 16, 64}) {
            var buffer = DirectMemoryUtils.allocateDirectBuffer(size);
            buffer.clean(false);
            assertNull(buffer.realBuffer());
            buffer.clean();
            buffer.clean(false);
            assertNull(buffer.realBuffer());
        }
    }
}
