package io.github.ayushagra63.payments.webhook;

import io.github.ayushagra63.payments.webhook.PublicOnlyDnsResolver.NonPublicAddressException;
import org.apache.hc.client5.http.DnsResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PublicAddressesTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "127.0.0.1", "127.255.255.254", "0.0.0.0", "0.1.2.3",          // loopback, "this network"
            "10.0.0.5", "172.16.0.1", "172.31.255.255", "192.168.1.1",      // RFC 1918 private
            "169.254.169.254",                                              // cloud metadata (link-local)
            "100.64.0.1", "100.127.255.255",                                // carrier-grade NAT
            "192.0.0.8", "192.0.2.1", "198.51.100.7", "203.0.113.9",        // special / documentation
            "198.18.0.1", "198.19.255.255",                                 // benchmarking
            "224.0.0.1", "239.255.255.250", "240.0.0.1", "255.255.255.255", // multicast, reserved, broadcast
            "::", "::1", "fe80::1", "fc00::1", "fd12:3456::1", "fec0::1",   // IPv6 loopback, link/unique/site-local
            "ff02::1", "2001:db8::1", "2001:0:4136:e378::1",                 // multicast, documentation, Teredo
            "::ffff:127.0.0.1", "::ffff:10.0.0.1", "::127.0.0.1",           // IPv4-mapped / -compatible
            "64:ff9b::a00:1", "64:ff9b::7f00:1",                            // NAT64 of 10.0.0.1 / 127.0.0.1
            "2002:a00:1::1", "2002:a9fe:a9fe::1"})                          // 6to4 of 10.0.0.1 / 169.254.169.254
    void nonPublicAddressesAreRefused(String ip) throws Exception {
        assertThat(PublicAddresses.isPublic(InetAddress.getByName(ip))).as(ip).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"8.8.8.8", "1.1.1.1", "93.184.215.14", "172.32.0.1", "100.128.0.1", "198.20.0.1",
            "2606:4700:4700::1111", "2a00:1450:4001::200e", "::ffff:8.8.8.8", "64:ff9b::808:808", "2002:808:808::1"})
    void publicAddressesAreAllowed(String ip) throws Exception {
        assertThat(PublicAddresses.isPublic(InetAddress.getByName(ip))).as(ip).isTrue();
    }

    /**
     * Text parsing turns "::ffff:127.0.0.1" into an IPv4 address, but a raw 16-byte address stays IPv6 — and
     * Java then reports it as <em>not</em> loopback. The embedded IPv4 address must be checked explicitly.
     */
    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "10.0.0.1", "169.254.169.254", "192.168.0.1"})
    void ipv4HiddenInARawMappedIpv6AddressIsStillRefused(String ipv4) throws Exception {
        byte[] v4 = InetAddress.getByName(ipv4).getAddress();
        byte[] mapped = new byte[16];
        mapped[10] = (byte) 0xff;
        mapped[11] = (byte) 0xff;
        System.arraycopy(v4, 0, mapped, 12, 4);
        InetAddress address = Inet6Address.getByAddress(null, mapped, -1);
        assertThat(address).isInstanceOf(Inet6Address.class);
        assertThat(PublicAddresses.isPublic(address)).as(address.getHostAddress()).isFalse();
    }

    @Test
    void hostIsRefusedIfAnyOfItsAddressesIsPrivate() throws Exception {
        var resolver = new PublicOnlyDnsResolver(stub("8.8.8.8", "10.0.0.1"));   // round-robin trick
        assertThatThrownBy(() -> resolver.resolve("mixed.example")).isInstanceOf(NonPublicAddressException.class);
    }

    @Test
    void hostWithOnlyPublicAddressesIsResolvedUnchanged() throws Exception {
        var resolver = new PublicOnlyDnsResolver(stub("8.8.8.8", "2606:4700:4700::1111"));
        assertThat(resolver.resolve("public.example")).extracting(InetAddress::getHostAddress)
                .containsExactly("8.8.8.8", "2606:4700:4700:0:0:0:0:1111");
    }

    @Test
    void hostWithNoAddressesIsRefused() {
        var resolver = new PublicOnlyDnsResolver(stub());
        assertThatThrownBy(() -> resolver.resolve("empty.example")).isInstanceOf(NonPublicAddressException.class);
    }

    @Test
    void registrationRejectsPrivateAndUnresolvableHostsWithA400Message() {
        var resolver = new PublicOnlyDnsResolver(new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                if (host.equals("internal.example")) {
                    return new InetAddress[] {InetAddress.getByName("169.254.169.254")};
                }
                throw new UnknownHostException(host);
            }

            @Override
            public String resolveCanonicalHostname(String host) {
                return host;
            }
        });
        assertThatThrownBy(() -> WebhookEndpointController.requirePublicHost("internal.example", resolver))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("url must point to a public internet address");
        assertThatThrownBy(() -> WebhookEndpointController.requirePublicHost("nowhere.example", resolver))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("url host does not resolve");
    }

    private static DnsResolver stub(String... ips) {
        return new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                InetAddress[] out = new InetAddress[ips.length];
                for (int i = 0; i < ips.length; i++) {
                    out[i] = InetAddress.getByName(ips[i]);
                }
                return out;
            }

            @Override
            public String resolveCanonicalHostname(String host) {
                return host;
            }
        };
    }
}
