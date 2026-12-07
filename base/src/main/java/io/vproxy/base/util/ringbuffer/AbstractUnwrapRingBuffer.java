package io.vproxy.base.util.ringbuffer;

import io.vproxy.base.util.*;
import io.vproxy.base.util.coll.RingQueue;
import io.vproxy.vfd.ReadableByteStream;
import io.vproxy.vfd.WritableByteStream;

import java.io.IOException;
import java.nio.ByteBuffer;

public abstract class AbstractUnwrapRingBuffer extends AbstractRingBuffer {
    protected class WritableHandler implements RingBufferETHandler {
        @Override
        public void readableET() {
            triggerReadable(); // proxy the event
        }

        @Override
        public void drainedET() {
            Throwable failure = null;
            try {
                triggerDrained();
            } catch (RuntimeException | Error e) {
                failure = e;
            }
            try {
                if (plainBufferForApp.used() == 0 && (!intermediateBuffers.isEmpty() || canDecode())) {
                    generalUnwrap();
                }
            } catch (RuntimeException | Error e) {
                failure = recordFailure(failure, e);
            }
            try {
                notifyTransportDrained();
            } catch (RuntimeException | Error e) {
                failure = recordFailure(failure, e);
            }
            throwIfFailed(failure);
        }

        @Override
        public void writableET() {
            if (plainBufferForApp.used() == 0
                || plainBufferForApp.free() >= plainBufferForApp.capacity() / 2
                || canDrainAllIntermediateBuffers()) {
                generalUnwrap();
            }
        }
    }

    private static final int MAX_INTERMEDIATE_BUFFER_CAPACITY = 1024 * 1024; // 1M

    /*might be replaced when switching*/ ByteBufferRingBuffer plainBufferForApp;
    protected final SimpleRingBuffer encryptedBufferForInput;
    protected final WritableHandler writableHandler = new WritableHandler();
    private final RingQueue<ByteBufferRingBuffer> intermediateBuffers = new RingQueue<>();
    private ByteBuffer temporaryBuffer = null;

    private boolean triggerWritable = false;

    private IOException exceptionToThrow = null;
    private boolean transportEnded = false;
    private boolean decoderClosed;
    private boolean awaitingDrain;
    private IOException transportException = null;
    private int underflowEncryptedUsed = -1;

    private boolean hasPendingPlaintext() {
        return plainBufferForApp.used() != 0 || !intermediateBuffers.isEmpty();
    }

    private boolean canDrainAllIntermediateBuffers() {
        if (intermediateBuffers.isEmpty()) {
            return false;
        }
        int free = plainBufferForApp.free();
        int needed = 0;
        for (ByteBufferRingBuffer buf : intermediateBuffers) {
            needed += buf.used();
            if (needed > free) {
                return false;
            }
        }
        return true;
    }

    private void notifyTransportDrained() {
        if (awaitingDrain && !hasPendingPlaintext()) {
            awaitingDrain = false;
            triggerWritable();
        }
    }

    private int transportEndResult() throws IOException {
        if (hasPendingPlaintext()) return 0;
        if (transportException != null) throw transportException;
        return -1;
    }

    protected final void closeDecoder(IOException cause) {
        // A transport EOF can leave ciphertext to decode. At close_notify only plaintext remains to deliver.
        decoderClosed = true;
        transportEnded = true;
        transportException = cause;
        awaitingDrain = hasPendingPlaintext();
    }

    public AbstractUnwrapRingBuffer(ByteBufferRingBuffer plainBufferForApp) {
        this.plainBufferForApp = plainBufferForApp;

        // we add a handler to the plain buffer
        plainBufferForApp.addHandler(writableHandler);

        this.encryptedBufferForInput = RingBuffer.allocateDirect(plainBufferForApp.capacity());
    }

    private void checkException() throws IOException {
        if (exceptionToThrow != null) {
            throw exceptionToThrow;
        }
    }

    @Override
    public int storeBytesFrom(ReadableByteStream channel) throws IOException {
        checkException();
        if (transportEnded) return transportEndResult();
        int len = 0;
        while (!transportEnded) {
            int read;
            int bufferedBeforeRead = encryptedBufferForInput.used();
            try {
                read = encryptedBufferForInput.storeBytesFrom(channel);
            } catch (IOException e) {
                // Decoded bytes may still be in the app buffer and staging.
                // Reporting the reset now makes Proxy release those buffers.
                transportEnded = true;
                transportException = e;
                // A wrapped ring can commit its first contiguous read before
                // the second read fails. Decode those committed bytes too.
                len += encryptedBufferForInput.used() - bufferedBeforeRead;
                generalUnwrap();
                awaitingDrain = hasPendingPlaintext();
                return len != 0 ? len : transportEndResult();
            }
            if (read == 0) {
                break; // maybe the buffer is full
            }
            if (read == -1) {
                transportEnded = true;
                awaitingDrain = hasPendingPlaintext();
                assert Logger.lowLevelDebug("reading from remote return -1");
                if (len == 0) {
                    return transportEndResult();
                } else {
                    break;
                }
            }
            len += read;
            // got new data, let's unwrap it
            generalUnwrap();
        }
        return len;
    }

    // -------------------
    // helper functions BEGIN
    // -------------------
    protected ByteBufferRingBuffer getPlainBufferForApp() {
        return plainBufferForApp;
    }

    protected void recordIntermediateBuffer(ByteBuffer b) {
        intermediateBuffers.add(SimpleRingBuffer.wrap(b));
    }

    protected int intermediateBufferCap() {
        int cap = 0;
        for (ByteBufferRingBuffer buf : intermediateBuffers) {
            cap += buf.capacity();
        }
        return cap;
    }

    protected int intermediateBufferCount() {
        return intermediateBuffers.size();
    }

    protected ByteBuffer getTemporaryBuffer(int cap) {
        if (temporaryBuffer != null && temporaryBuffer.capacity() >= cap) {
            temporaryBuffer.limit(temporaryBuffer.capacity()).position(0);
            return temporaryBuffer;
        }
        temporaryBuffer = Utils.allocateByteBuffer(cap);
        return temporaryBuffer;
    }

    protected void discardTemporaryBuffer() {
        temporaryBuffer = null;
    }
    // -------------------
    // helper functions END
    // -------------------

    protected void generalUnwrap() {
        if (isOperating()) {
            assert Logger.lowLevelDebug("generalUnwrap is operating");
            return; // should not call the method when it's operating
        }
        if (exceptionToThrow != null) {
            assert Logger.lowLevelDebug("exit unwrap because of exception " + exceptionToThrow);
            return;
        }
        setOperating(true);
        try {
            _generalUnwrap();
        } finally {
            try {
                if (triggerWritable) {
                    triggerWritable = false;
                    if (!transportEnded) triggerWritable();
                }
                notifyTransportDrained();
            } finally {
                assert Logger.lowLevelDebug("generalUnwrap is not operating now");
                setOperating(false);
            }
        }
    }

    private boolean canDecode() {
        int encryptedUsed = encryptedBufferForInput.used();
        return !decoderClosed && encryptedUsed != 0
            && encryptedUsed != underflowEncryptedUsed
            && intermediateBufferCap() <= MAX_INTERMEDIATE_BUFFER_CAPACITY;
    }

    private void _generalUnwrap() {
        do {
            if ((intermediateBuffers.isEmpty() || plainBufferForApp.free() == 0)
                // cannot write
                && // and
                // cannot read
                !canDecode()) {
                return;
            }

            // check the intermediate buffers
            while (!intermediateBuffers.isEmpty()) {
                ByteBufferRingBuffer buf = intermediateBuffers.peek();
                int wrote = 0;
                if (buf.used() != 0) {
                    wrote = buf.writeTo(plainBufferForApp, Integer.MAX_VALUE);
                }
                assert Logger.lowLevelDebug("wrote " + wrote + " bytes to plain buffer");
                // remove the buffer if all data wrote
                if (buf.used() == 0) {
                    intermediateBuffers.poll();
                    triggerWritable = true;
                }
                // break the process if no space for app buffer
                if (plainBufferForApp.free() == 0) {
                    break;
                }
            }

            // then check the input encrypted buffer
            //noinspection ConstantConditions
            do {
                try {
                    if (!canDecode()) break;
                    underflowEncryptedUsed = -1;
                    boolean canDefragment = encryptedBufferForInput.canDefragment();
                    boolean[] underflow = {false};
                    boolean[] errored = {false};
                    IOException[] ex = {null};
                    encryptedBufferForInput.operateOnByteBufferWriteOut(Integer.MAX_VALUE,
                        encryptedBuffer -> handleEncryptedBuffer(encryptedBuffer, underflow, errored, ex));
                    if (underflow[0]) {
                        if (canDefragment) {
                            encryptedBufferForInput.defragment();
                        } else {
                            assert Logger.lowLevelDebug("got underflow, but the encrypted buffer cannot defragment, maybe buffer limit to small, or data not enough yet");
                            underflowEncryptedUsed = encryptedBufferForInput.used();
                            errored[0] = true;
                        }
                    }
                    if (ex[0] != null) {
                        assert Logger.lowLevelDebug("got exception from buffer" + ex[0]);
                        exceptionToThrow = ex[0];
                    }
                    if (errored[0]) {
                        return; // exit if error occurred
                    }
                } catch (IOException e) {
                    // it's memory operation, should not happen
                    Logger.shouldNotHappen("got exception when unwrapping", e);
                }
            } while (false); // use do-while to implement goto
        } while (true);
        // run a loop to make sure everything is done
    }

    abstract protected void handleEncryptedBuffer(ByteBufferEx buf, boolean[] underflow, boolean[] errored, IOException[] exception);

    @Override
    public int writeTo(WritableByteStream channel, int maxBytesToWrite) throws IOException {
        checkException();
        if (decoderClosed && !hasPendingPlaintext()) throw transportException;
        // proxy the operation from plain buffer
        int bytes = 0;
        while (bytes < maxBytesToWrite) {
            int wrote = plainBufferForApp.writeTo(channel, maxBytesToWrite - bytes);
            if (plainBufferForApp.used() == 0) {
                generalUnwrap();
            }
            if (wrote == 0) {
                break;
            }
            bytes += wrote;
        }
        if (canDrainAllIntermediateBuffers()) {
            generalUnwrap();
        }
        return bytes;
    }

    @Override
    public int free() {
        if (transportEnded) {
            return hasPendingPlaintext() ? 0 : 1;
        }
        // whether have space to store data is determined by network input buffer
        return encryptedBufferForInput.free();
    }

    @Override
    public int used() {
        // user may use this to check whether the buffer still had data left
        return plainBufferForApp.used();
    }

    @Override
    public int capacity() {
        // capacity of the plain buffer and encrypted buffer are the same
        return plainBufferForApp.capacity();
    }

    @Override
    public void clean() {
        underflowEncryptedUsed = -1;
        plainBufferForApp.clean();
        encryptedBufferForInput.clean();
    }

    @Override
    public void clear() {
        plainBufferForApp.clear();
    }

    @Override
    public RingBuffer switchBuffer(RingBuffer buf) throws RejectSwitchException {
        if (plainBufferForApp.used() != 0)
            throw new RejectSwitchException("the plain buffer is not empty");
        if (!(buf instanceof ByteBufferRingBuffer))
            throw new RejectSwitchException("the input is not a ByteBufferRingBuffer");
        if (buf.capacity() != plainBufferForApp.capacity())
            throw new RejectSwitchException("capacity of new buffer is not the same as the old one");

        // switch buffers and handlers
        plainBufferForApp.removeHandler(writableHandler);
        plainBufferForApp = (ByteBufferRingBuffer) buf;
        plainBufferForApp.addHandler(writableHandler);

        // try to unwrap any data if presents
        generalUnwrap();

        return this;
    }

    @Override
    public boolean isParentOf(RingBuffer buf) {
        return buf == this || buf == plainBufferForApp;
    }
}
