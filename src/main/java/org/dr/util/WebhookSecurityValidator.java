package org.dr.util;

import javax.net.ssl.*;
import java.io.IOException;
import java.net.*;
import java.util.List;
import java.util.Locale;

public class WebhookSecurityValidator {

    public static void validateWebhookUrl(String url, boolean allowInsecureWebhooks) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("webhookUrl is required");
        }
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid webhookUrl format");
        }

        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        boolean validScheme = "https".equals(scheme) || (allowInsecureWebhooks && "http".equals(scheme));
        if (!validScheme) {
            throw new IllegalArgumentException("webhookUrl must use https://");
        }

        String host = uri.getHost() != null ? uri.getHost().toLowerCase(Locale.ROOT) : "";
        if (host.isBlank()) {
            throw new IllegalArgumentException("webhookUrl must include a valid host");
        }

        if (allowInsecureWebhooks) {
            return;
        }

        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("Could not resolve webhook host: " + host);
        }

        if (addresses == null || addresses.length == 0) {
            throw new IllegalArgumentException("Could not resolve webhook host: " + host);
        }

        for (InetAddress addr : addresses) {
            if (isRestrictedIp(addr)) {
                throw new IllegalArgumentException("webhookUrl target IP (" + addr.getHostAddress() + ") is blocked (loopback, private, or local network address)");
            }
        }
    }

    public static boolean isRestrictedIp(InetAddress addr) {
        if (addr == null) return true;

        if (addr.isAnyLocalAddress()
                || addr.isLoopbackAddress()
                || addr.isSiteLocalAddress()
                || addr.isLinkLocalAddress()
                || addr.isMulticastAddress()) {
            return true;
        }

        byte[] octets = addr.getAddress();
        if (octets.length == 4) { // IPv4
            int b0 = octets[0] & 0xFF;
            int b1 = octets[1] & 0xFF;

            if (b0 == 0) return true; // 0.0.0.0/8
            if (b0 == 100 && (b1 >= 64 && b1 <= 127)) return true; // CGNAT 100.64.0.0/10
            if (b0 == 192 && b1 == 0 && (octets[2] & 0xFF) == 2) return true; // 192.0.2.0/24 TEST-NET-1
            if (b0 == 198 && b1 == 51 && (octets[2] & 0xFF) == 100) return true; // 198.51.100.0/24 TEST-NET-2
            if (b0 == 203 && b1 == 0 && (octets[2] & 0xFF) == 113) return true; // 203.0.113.0/24 TEST-NET-3
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return true; // 198.18.0.0/15
        } else if (octets.length == 16) { // IPv6
            int b0 = octets[0] & 0xFF;
            if ((b0 & 0xFE) == 0xFC) return true; // IPv6 Unique-Local fc00::/7

            if (isIPv4MappedIPv6(octets)) {
                byte[] v4Octets = new byte[]{octets[12], octets[13], octets[14], octets[15]};
                try {
                    return isRestrictedIp(InetAddress.getByAddress(v4Octets));
                } catch (UnknownHostException ignored) {
                    return true;
                }
            }
        }

        return false;
    }

    private static boolean isIPv4MappedIPv6(byte[] octets) {
        if (octets.length != 16) return false;
        for (int i = 0; i < 10; i++) {
            if (octets[i] != 0) return false;
        }
        return (octets[10] & 0xFF) == 0xFF && (octets[11] & 0xFF) == 0xFF;
    }

    public static HttpURLConnection createPinnedHttpsConnection(String originalUrl, boolean allowInsecureWebhooks) throws Exception {
        URI uri = URI.create(originalUrl.trim());
        String host = uri.getHost();
        int port = uri.getPort() != -1 ? uri.getPort() : ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80);

        if (!allowInsecureWebhooks) {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses == null || addresses.length == 0) {
                throw new UnknownHostException("Could not resolve host: " + host);
            }
            InetAddress pinnedAddr = null;
            for (InetAddress addr : addresses) {
                if (isRestrictedIp(addr)) {
                    throw new IllegalArgumentException("Blocked restricted IP for webhook: " + addr.getHostAddress());
                }
                if (pinnedAddr == null) {
                    pinnedAddr = addr;
                }
            }

            String ipHost = pinnedAddr.getHostAddress();
            if (pinnedAddr instanceof Inet6Address) {
                ipHost = "[" + ipHost + "]";
            }
            URI pinnedUri = new URI(uri.getScheme(), uri.getUserInfo(), ipHost, port, uri.getPath(), uri.getQuery(), uri.getFragment());

            URL url = pinnedUri.toURL();
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Host", host);

            if (conn instanceof HttpsURLConnection httpsConn) {
                SSLContext sslContext = SSLContext.getDefault();
                SSLSocketFactory baseFactory = sslContext.getSocketFactory();
                httpsConn.setSSLSocketFactory(new SniSSLSocketFactory(baseFactory, host));
                httpsConn.setHostnameVerifier((hostname, session) ->
                        HttpsURLConnection.getDefaultHostnameVerifier().verify(host, session));
            }
            return conn;
        } else {
            URL url = uri.toURL();
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            return conn;
        }
    }

    private static class SniSSLSocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory delegate;
        private final String targetHost;

        public SniSSLSocketFactory(SSLSocketFactory delegate, String targetHost) {
            this.delegate = delegate;
            this.targetHost = targetHost;
        }

        private Socket configureSni(Socket socket) {
            if (socket instanceof SSLSocket sslSocket) {
                SSLParameters params = sslSocket.getSSLParameters();
                params.setServerNames(List.of(new SNIHostName(targetHost)));
                sslSocket.setSSLParameters(params);
            }
            return socket;
        }

        @Override public String[] getDefaultCipherSuites() { return delegate.getDefaultCipherSuites(); }
        @Override public String[] getSupportedCipherSuites() { return delegate.getSupportedCipherSuites(); }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            return configureSni(delegate.createSocket(s, host, port, autoClose));
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return configureSni(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            return configureSni(delegate.createSocket(host, port, localHost, localPort));
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return configureSni(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
            return configureSni(delegate.createSocket(address, port, localAddress, localPort));
        }
    }
}
