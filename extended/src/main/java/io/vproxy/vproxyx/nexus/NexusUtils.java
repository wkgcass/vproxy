package io.vproxy.vproxyx.nexus;

import io.vproxy.base.selector.wrap.quic.QuicheSocketFD;
import io.vproxy.base.util.LogType;
import io.vproxy.base.util.Logger;

public class NexusUtils {
    private NexusUtils() {
    }

    public static boolean isNotValidNodeName(String name) {
        var chars = name.toCharArray();
        for (var c : chars) {
            if ('a' <= c && c <= 'z')
                continue;
            if ('A' <= c && c <= 'Z')
                continue;
            if ('0' <= c && c <= '9')
                continue;
            if (c == '_' || c == '-')
                continue;
            return true;
        }
        return false;
    }

    public static void setControlStreamPriority(QuicheSocketFD stream) {
        int err = stream.getConnection().prioritizeStream(stream.getStreamId(), 0, false);
        if (err != 0) {
            Logger.warn(LogType.SYS_ERROR, "setting control stream priority failed with errcode=" + err);
        }
    }
}
