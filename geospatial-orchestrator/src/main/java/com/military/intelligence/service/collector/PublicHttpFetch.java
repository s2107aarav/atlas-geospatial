package com.military.intelligence.service.collector;

import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.util.Timeout;
import java.net.*;
import java.io.*;

/** Every connection uses the addresses actually validated, with normal TLS hostname checks. */
public final class PublicHttpFetch {
    private PublicHttpFetch() {}
    @FunctionalInterface
    public interface Handler<T> { T read(URI finalUri, ClassicHttpResponse response) throws Exception; }

    public static <T> T get(URI original, String method, String range, Handler<T> handler) throws Exception {
        URI current = original;
        for (int hop = 0; hop <= 3; hop++) {
            current = CollectorSupport.publicHttpUri(current.toString());
            String expectedHost = current.getHost();
            InetAddress[] pinned = InetAddress.getAllByName(expectedHost);
            if (pinned.length == 0) throw new IllegalArgumentException("URL host has no addresses");
            for (InetAddress address : pinned) {
                if (!CollectorSupport.isPublic(address)) throw new IllegalArgumentException("URL target is not public");
            }
            DnsResolver resolver = new DnsResolver() {
                public InetAddress[] resolve(String host) throws UnknownHostException {
                    if (!expectedHost.equalsIgnoreCase(host)) throw new UnknownHostException("Unexpected host");
                    return pinned.clone();
                }
                public String resolveCanonicalHostname(String host) { return expectedHost; }
            };
            var connections = PoolingHttpClientConnectionManagerBuilder.create().setDnsResolver(resolver)
                    .setDefaultConnectionConfig(ConnectionConfig.custom()
                            .setConnectTimeout(Timeout.ofSeconds(5)).setSocketTimeout(Timeout.ofSeconds(10)).build()).build();
            try (var client = HttpClients.custom().setConnectionManager(connections)
                    .disableRedirectHandling().disableAutomaticRetries().disableContentCompression()
                    .setDefaultRequestConfig(RequestConfig.custom().setResponseTimeout(Timeout.ofSeconds(10)).build()).build()) {
                var request = new HttpUriRequestBase(method, current);
                request.setHeader("User-Agent", "Atlas/1.0 (public-source research)");
                if (range != null) request.setHeader("Range", range);
                try (var response = client.execute(request)) {
                    if (response.getCode() >= 300 && response.getCode() < 400) {
                        if (hop == 3 || response.getFirstHeader("Location") == null) {
                            throw new IllegalArgumentException("Invalid or excessive redirects");
                        }
                        current = CollectorSupport.resolveRedirect(current, response.getFirstHeader("Location").getValue());
                        continue;
                    }
                    return handler.read(current, response);
                }
            }
        }
        throw new IllegalArgumentException("Too many redirects");
    }

    public static byte[] readBounded(InputStream source, int maximum) throws IOException {
        try (source; var output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0, count;
            while ((count = source.read(buffer, 0, Math.min(buffer.length, maximum - total + 1))) != -1) {
                total += count;
                if (total > maximum) throw new IOException("Response exceeds fetch size cap");
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }
}
