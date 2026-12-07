package io.vproxy.app.app.cmd.handle.param;

import io.vproxy.app.app.cmd.Command;
import io.vproxy.app.app.cmd.Param;
import io.vproxy.base.util.exception.XException;

public class MaxMssHandle {
    private MaxMssHandle() {
    }

    public static int get(Command cmd) throws Exception {
        String maxMssStr = cmd.args.get(Param.maxmss);
        int maxMss;
        try {
            maxMss = Integer.parseInt(maxMssStr);
        } catch (NumberFormatException e) {
            throw new Exception("max-mss not a valid integer");
        }
        if (maxMss == 0) {
            return 0;
        }
        if (maxMss < 0) {
            throw new Exception("max-mss cannot be negative");
        }
        if (maxMss > 65535) {
            throw new Exception("max-mss too big, must <= 65535");
        }
        return maxMss;
    }

    public static void check(Command cmd) throws Exception {
        if (!cmd.args.containsKey(Param.maxmss))
            throw new Exception("missing argument " + Param.maxmss.fullname);

        try {
            get(cmd);
        } catch (Exception e) {
            throw new XException("invalid value for " + Param.maxmss.fullname + ": " + e.getMessage());
        }
    }
}
