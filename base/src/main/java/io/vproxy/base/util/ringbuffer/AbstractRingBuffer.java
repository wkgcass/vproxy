package io.vproxy.base.util.ringbuffer;

import io.vproxy.base.util.RingBuffer;
import io.vproxy.base.util.RingBufferETHandler;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

public abstract class AbstractRingBuffer implements RingBuffer {
    private boolean operating = false;
    private final Set<RingBufferETHandler> handler = new HashSet<>();
    private final Set<RingBufferETHandler> handlerToAdd = new HashSet<>();
    private final Set<RingBufferETHandler> handlerToRemove = new HashSet<>();

    protected boolean isOperating() {
        return operating;
    }

    protected void setOperating(boolean operating) {
        if (this.operating && !operating) {
            if (!handlerToRemove.isEmpty()) {
                handler.removeAll(handlerToRemove);
                handlerToRemove.clear();
            }
            if (!handlerToAdd.isEmpty()) {
                handler.addAll(handlerToAdd);
                handlerToAdd.clear();
            }
        }
        this.operating = operating;
    }

    protected void triggerReadable() {
        for (RingBufferETHandler aHandler : handler) {
            aHandler.readableET();
        }
    }

    protected void triggerDrained() {
        throwIfFailed(notifyHandlers(writeOutHandlers(), RingBufferETHandler::drainedET, null));
    }

    protected void triggerWritable() {
        throwIfFailed(notifyHandlers(writeOutHandlers(), RingBufferETHandler::writableET, null));
    }

    private Set<RingBufferETHandler> writeOutHandlers() {
        // Outside a ring operation, callbacks can immediately change the set.
        return !operating && handler.size() > 1 ? getHandlers() : handler;
    }

    static Throwable notifyHandlers(Set<RingBufferETHandler> handlers, Consumer<RingBufferETHandler> notify,
                                    Throwable failure) {
        for (var h : handlers) {
            try {
                notify.accept(h);
            } catch (RuntimeException | Error e) {
                failure = recordFailure(failure, e);
            }
        }
        return failure;
    }

    static Throwable recordFailure(Throwable first, Throwable next) {
        if (first == null) return next;
        if (first != next) first.addSuppressed(next);
        return first;
    }

    static void throwIfFailed(Throwable failure) {
        if (failure instanceof RuntimeException e) throw e;
        if (failure instanceof Error e) throw e;
    }

    @Override
    public void addHandler(RingBufferETHandler h) {
        if (operating) {
            handlerToRemove.remove(h);
            handlerToAdd.add(h);
        } else {
            handler.add(h);
        }
    }

    @Override
    public void removeHandler(RingBufferETHandler h) {
        if (operating) {
            handlerToAdd.remove(h);
            handlerToRemove.add(h);
        } else {
            handler.remove(h);
        }
    }

    @Override
    public Set<RingBufferETHandler> getHandlers() {
        return new HashSet<>(handler);
    }
}
