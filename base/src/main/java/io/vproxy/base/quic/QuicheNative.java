package io.vproxy.base.quic;

import io.vproxy.base.util.LogType;
import io.vproxy.base.util.Logger;
import io.vproxy.base.util.Utils;
import io.vproxy.quiche.QuicheFunc;

final class QuicheNative {
    static final String EXPECTED_VERSION = "0.30.1";
    private static final int EXPECTED_ABI_VERSION = 1;

    private static volatile String version;
    private static UnsatisfiedLinkError loadFailure;

    private QuicheNative() {
    }

    static String version() {
        if (version != null) {
            return version;
        }
        synchronized (QuicheNative.class) {
            if (version != null) {
                return version;
            }
            if (loadFailure != null) {
                throw loadFailure;
            }
            try {
                Utils.loadDynamicLibrary("vpquiche");
                int abi = QuicheFunc.get().abiVersion();
                if (abi != EXPECTED_ABI_VERSION) {
                    throw new UnsatisfiedLinkError(
                        "vpquiche ABI mismatch: expected " + EXPECTED_ABI_VERSION + ", got " + abi);
                }
                var nativeVersion = QuicheFunc.get().version();
                if (nativeVersion == null) {
                    throw new UnsatisfiedLinkError("vpquiche_version returned null");
                }
                String v = nativeVersion.toString();
                if (!EXPECTED_VERSION.equals(v)) {
                    throw new UnsatisfiedLinkError(
                        "quiche version mismatch: expected " + EXPECTED_VERSION + ", got " + v);
                }
                version = v;
                return v;
            } catch (LinkageError e) {
                var err = new UnsatisfiedLinkError("unable to initialize quiche support: " + e.getMessage());
                err.initCause(e);
                loadFailure = err;
                throw err;
            }
        }
    }

    static boolean isSupported() {
        try {
            version();
            return true;
        } catch (UnsatisfiedLinkError e) {
            Logger.error(LogType.SYS_ERROR, "unable to load quiche support", e);
            return false;
        }
    }
}
