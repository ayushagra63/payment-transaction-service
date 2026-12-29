package io.github.ayushagra63.payments.webhook;

import org.apache.hc.client5.http.DnsResolver;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;

/**
 * Resolves a host name and refuses it if <em>any</em> of its addresses is not public.
 *
 * <p>The HTTP client connects to exactly the addresses returned here, so there is no gap between "check" and
 * "connect". Checking the URL only at registration would not be enough: DNS can be changed afterwards to
 * point the same name at an internal address (DNS rebinding).
 */
public class PublicOnlyDnsResolver implements DnsResolver {

    private final DnsResolver delegate;

    public PublicOnlyDnsResolver(DnsResolver delegate) {
        this.delegate = delegate;
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        InetAddress[] addresses = delegate.resolve(host);
        if (addresses.length == 0 || !Arrays.stream(addresses).allMatch(PublicAddresses::isPublic)) {
            throw new NonPublicAddressException(host);
        }
        return addresses;
    }

    @Override
    public String resolveCanonicalHostname(String host) throws UnknownHostException {
        return delegate.resolveCanonicalHostname(host);
    }

    /** An {@link UnknownHostException}, so the HTTP client treats it like a host it cannot reach. */
    public static class NonPublicAddressException extends UnknownHostException {
        public NonPublicAddressException(String host) {
            super("Refusing " + host + ": it resolves to a private, loopback or otherwise non-public address");
        }
    }
}
