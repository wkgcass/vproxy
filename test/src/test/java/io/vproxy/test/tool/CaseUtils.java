package io.vproxy.test.tool;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.SocketException;
import java.io.IOException;
import java.util.Enumeration;

public class CaseUtils {
    private CaseUtils() {
    }

    public static String ipv4OtherThan127() throws SocketException {
        String address = null;
        Enumeration<NetworkInterface> nics = NetworkInterface.getNetworkInterfaces();
        out:
        while (nics.hasMoreElements()) {
            NetworkInterface nic = nics.nextElement();
            var name = nic.getName();
            if (name.startsWith("tun") || name.startsWith("tap") || name.startsWith("utun")) {
                continue;
            }
            var ips = nic.getInetAddresses();
            while (ips.hasMoreElements()) {
                InetAddress addr = ips.nextElement();
                if (addr instanceof Inet4Address && !addr.getHostAddress().equals("127.0.0.1")) {
                    try (var socket = new ServerSocket()) {
                        socket.bind(new InetSocketAddress(addr, 0));
                        address = addr.getHostAddress();
                        break out;
                    } catch (IOException ignore) {
                    }
                }
            }
        }
        return address;
    }
}
