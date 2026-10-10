package io.vproxy.base.util.unsafe;

import io.vproxy.base.util.LogType;
import io.vproxy.base.util.Logger;

public interface JDKUnsafe {

    static byte[] allocateUninitializedByteArray(int len) {
        return JDKUnsafeHolder.getUnsafe().allocateUninitialized0(len);
    }

    static JDKUnsafe unsafe() {
        return JDKUnsafeHolder.getUnsafe();
    }

    byte[] allocateUninitialized0(int len);

    short getShortUnaligned(byte[] arr, int offset, boolean bigEndian);

    void putShortUnaligned(byte[] arr, int offset, short val, boolean bigEndian);

    int getIntUnaligned(byte[] arr, int offset, boolean bigEndian);

    void putIntUnaligned(byte[] arr, int offset, int val, boolean bigEndian);

    long getLongUnaligned(byte[] arr, int offset, boolean bigEndian);

    void putLongUnaligned(byte[] arr, int offset, long val, boolean bigEndian);
}

class JDKUnsafeHolder {
    private static final JDKUnsafe UNSAFE;

    static {
        JDKUnsafe unsafe;
        try {
            unsafe = (JDKUnsafe) Class.forName("io.vproxy.base.util.unsafe.JDKUnsafeImpl")
                    .getDeclaredConstructor()
                    .newInstance();
        } catch (Throwable e) {
            Logger.warn(LogType.ALERT, "Reflection failure: you may add JDK startup option '--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED' to enable JDKUnsafe.\nThe exception is " + e);
            unsafe = new JDKUnsafeFallback();
        }
        UNSAFE = unsafe;
    }

    public static JDKUnsafe getUnsafe() {
        return UNSAFE;
    }
}
