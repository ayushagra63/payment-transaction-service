package io.github.ayushagra63.payments.webhook;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * Which IP addresses a webhook may be delivered to: only public internet addresses.
 *
 * <p>Without this, a merchant could register {@code https://169.254.169.254/...} (the cloud metadata service)
 * or {@code https://10.0.0.5/admin} and make this service send requests into its own private network
 * (server-side request forgery, SSRF).
 */
final class PublicAddresses {

    private PublicAddresses() {
    }

    static boolean isPublic(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        byte[] b = address.getAddress();
        return address instanceof Inet4Address ? isPublicIpv4(b) : isPublicIpv6(b);
    }

    private static boolean isPublicIpv4(byte[] b) {
        int first = b[0] & 0xff;
        int second = b[1] & 0xff;
        int third = b[2] & 0xff;
        return !(first == 0                                            // 0.0.0.0/8 "this network"
                || (first == 100 && (second & 0xc0) == 64)             // 100.64.0.0/10 carrier-grade NAT
                || (first == 192 && second == 0 && third == 0)         // 192.0.0.0/24 protocol assignments
                || (first == 192 && second == 0 && third == 2)         // 192.0.2.0/24 documentation
                || (first == 198 && (second & 0xfe) == 18)             // 198.18.0.0/15 benchmarking
                || (first == 198 && second == 51 && third == 100)      // 198.51.100.0/24 documentation
                || (first == 203 && second == 0 && third == 113)       // 203.0.113.0/24 documentation
                || first >= 240);                                      // 240.0.0.0/4 reserved, incl. broadcast
    }

    private static boolean isPublicIpv6(byte[] b) {
        if ((b[0] & 0xfe) == 0xfc) {
            return false;                                              // fc00::/7 unique local (private)
        }
        if ((b[0] & 0xff) == 0x20 && (b[1] & 0xff) == 0x01 && (b[2] & 0xff) == 0x0d && (b[3] & 0xff) == 0xb8) {
            return false;                                              // 2001:db8::/32 documentation
        }
        if ((b[0] & 0xff) == 0x20 && (b[1] & 0xff) == 0x01 && b[2] == 0 && b[3] == 0) {
            return false;                                              // 2001::/32 Teredo tunnels
        }
        if ((b[0] & 0xff) == 0x20 && (b[1] & 0xff) == 0x02) {
            return isPublicV4Address(b[2], b[3], b[4], b[5]);          // 2002::/16 6to4 embeds an IPv4 address
        }
        if (allZero(b, 0, 10) && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff) {
            return isPublicV4Address(b[12], b[13], b[14], b[15]);      // ::ffff:0:0/96 IPv4-mapped
        }
        if (allZero(b, 0, 12)) {
            return isPublicV4Address(b[12], b[13], b[14], b[15]);      // ::/96 IPv4-compatible (deprecated)
        }
        if ((b[0] & 0xff) == 0x00 && (b[1] & 0xff) == 0x64 && (b[2] & 0xff) == 0xff && (b[3] & 0xff) == 0x9b
                && allZero(b, 4, 12)) {
            return isPublicV4Address(b[12], b[13], b[14], b[15]);      // 64:ff9b::/96 NAT64
        }
        return true;
    }

    private static boolean isPublicV4Address(byte a, byte b, byte c, byte d) {
        try {
            return isPublic(InetAddress.getByAddress(new byte[] {a, b, c, d}));
        } catch (UnknownHostException e) {
            return false;   // cannot happen for a 4-byte array
        }
    }

    private static boolean allZero(byte[] b, int from, int to) {
        for (int i = from; i < to; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return true;
    }
}
