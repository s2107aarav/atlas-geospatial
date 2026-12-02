package com.military.intelligence.service.collector;

import java.net.InetAddress;
import java.net.URI;
import java.security.MessageDigest;

/** Shared guards: hashing, SSRF protection, size caps. */
public final class CollectorSupport {

    private CollectorSupport() {}

    public static String sha256(byte[] bytes) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** Lawful-fetch guard: http(s) only, no loopback/link-local/site-local/metadata targets. */
    public static URI publicHttpUri(String raw) {
        URI uri;
        try {
            uri = new URI(raw);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid URL: " + raw);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new IllegalArgumentException("Only http(s) URLs may be fetched");
        }
        if (uri.getUserInfo() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("URL credentials and fragments are not allowed");
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase();
        if (host.isEmpty() || host.equals("localhost") || host.endsWith(".localhost")
                || host.equals("metadata.google.internal")) {
            throw new IllegalArgumentException("URL target not allowed: " + host);
        }
        try {
            for (InetAddress addr : InetAddress.getAllByName(host)) {
                if (!isPublic(addr)) {
                    throw new IllegalArgumentException("URL resolves to a non-public address: " + host);
                }
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("URL host could not be resolved: " + host);
        }
        return uri;
    }

    /** Resolve a redirect Location against the current URI, re-applying the public guard. */
    public static URI resolveRedirect(URI current, String location) {
        URI next;
        try {
            next = current.resolve(location);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid redirect location");
        }
        return publicHttpUri(next.toString());
    }

    /** Reject all non-global addresses, including carrier NAT and benchmark ranges. */
    public static boolean isPublic(InetAddress addr) {
        if (addr.isLoopbackAddress() || addr.isLinkLocalAddress() || addr.isSiteLocalAddress()
                || addr.isMulticastAddress() || addr.isAnyLocalAddress()) return false;
        byte[] bytes = addr.getAddress();
        if (bytes.length == 4) {
            int a = bytes[0] & 255, b = bytes[1] & 255, c = bytes[2] & 255;
            return !(a == 0 || a >= 224 || (a == 100 && b >= 64 && b <= 127)
                    || (a == 198 && (b == 18 || b == 19))
                    || (a == 192 && b == 0) || (a == 192 && b == 168)
                    || (a == 198 && b == 51 && c == 100) || (a == 203 && b == 0 && c == 113));
        }
        // Only global-unicast IPv6; refuse mapped/translation/tunnel address spaces.
        return bytes.length == 16 && (bytes[0] & 0xe0) == 0x20
                && !((bytes[0] & 255) == 0x20 && (bytes[1] & 255) == 0x02)
                && !((bytes[0] & 255) == 0x20 && (bytes[1] & 255) == 0x01
                     && (bytes[2] & 255) < 0x20);
    }
}
