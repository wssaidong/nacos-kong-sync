package io.github.wssaidong.nacossync.sync;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * target 地址归一化:Kong 会把 IPv6 补零成小写 8 组 4 位十六进制,比较和写入都统一成这个形式。
 */
public final class TargetAddresses {

    private TargetAddresses() {}

    public static String of(String ip, int port) {
        String host = ip.trim();
        if (host.contains(":")) {
            return "[" + normalizeIpv6(host) + "]:" + port;
        }
        return host.toLowerCase(Locale.ROOT) + ":" + port;
    }

    public static String normalize(String target) {
        if (target == null) {
            return "";
        }
        String value = target.trim();
        String host;
        String port;
        if (value.startsWith("[")) {
            int end = value.lastIndexOf(']');
            if (end < 0 || end + 1 >= value.length() || value.charAt(end + 1) != ':') {
                return value.toLowerCase(Locale.ROOT);
            }
            host = value.substring(1, end);
            port = value.substring(end + 2);
            return "[" + normalizeIpv6(host) + "]:" + port;
        }
        int lastColon = value.lastIndexOf(':');
        if (lastColon < 0) {
            return value.toLowerCase(Locale.ROOT);
        }
        host = value.substring(0, lastColon);
        port = value.substring(lastColon + 1);
        if (host.contains(":")) {
            return "[" + normalizeIpv6(host) + "]:" + port;
        }
        return host.toLowerCase(Locale.ROOT) + ":" + port;
    }

    private static String normalizeIpv6(String ip) {
        try {
            byte[] bytes = InetAddress.getByName(ip).getAddress();
            if (bytes.length != 16) {
                return ip.toLowerCase(Locale.ROOT);
            }
            StringBuilder out = new StringBuilder(39);
            for (int i = 0; i < 8; i++) {
                if (i > 0) {
                    out.append(':');
                }
                int group = ((bytes[i * 2] & 0xff) << 8) | (bytes[i * 2 + 1] & 0xff);
                out.append(String.format(Locale.ROOT, "%04x", group));
            }
            return out.toString();
        } catch (UnknownHostException e) {
            return ip.toLowerCase(Locale.ROOT);
        }
    }
}
