package net.leaderos.auth.shared.update;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Fetches a release list over HTTPS with fixed limits.
 *
 * <ul>
 *   <li>Only {@code https} on the default port, only {@link #ALLOWED_HOSTS}, no user info in the URL.</li>
 *   <li>Redirects are not followed; anything but {@code 200 application/json} is refused.</li>
 *   <li>Certificates are checked against the JVM trust store with a TLS context of our own, and only the
 *       JDK's built-in host name check can accept the certificate. A trust-all socket factory or host name
 *       verifier that another plugin installed as the JVM default is therefore not used.</li>
 *   <li>The body is read up to {@link #MAX_BYTES} within {@link #DEADLINE_MILLIS}; compressed bodies are
 *       refused, so there is nothing to decompress.</li>
 *   <li>No cookies, no caches, no identifying headers: only a generic user agent.</li>
 * </ul>
 */
public final class HttpsFetcher implements UpdateChecker.Fetcher {

    public static final Set<String> ALLOWED_HOSTS =
            Collections.unmodifiableSet(new HashSet<>(Arrays.asList("gitlab.com", "api.github.com")));

    static final int MAX_BYTES = 1024 * 1024;
    static final int CONNECT_TIMEOUT_MILLIS = 5_000;
    static final int READ_TIMEOUT_MILLIS = 8_000;
    static final long DEADLINE_MILLIS = 20_000;

    private static final String USER_AGENT = "LeaderOS-Auth-Plus-UpdateChecker";

    private final SSLSocketFactory socketFactory;

    public HttpsFetcher() throws GeneralSecurityException {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, null, null);
        this.socketFactory = context.getSocketFactory();
    }

    /**
     * @throws IOException if the URL is not allowed
     */
    static URL checkUrl(String address) throws IOException {
        URL url;
        try {
            url = new URL(address);
        } catch (MalformedURLException e) {
            throw new IOException("refused URL");
        }
        String host = url.getHost() == null ? "" : url.getHost().toLowerCase(Locale.ROOT);
        if (!"https".equals(url.getProtocol()) || !ALLOWED_HOSTS.contains(host) || url.getPort() != -1
                || url.getUserInfo() != null || url.getRef() != null) {
            throw new IOException("refused URL");
        }
        return url;
    }

    @Override
    public String get(String address) throws IOException {
        URL url = checkUrl(address);
        URLConnection raw = url.openConnection();
        if (!(raw instanceof HttpsURLConnection)) {
            throw new IOException("not an HTTPS connection");
        }
        HttpsURLConnection connection = (HttpsURLConnection) raw;
        try {
            connection.setSSLSocketFactory(socketFactory);
            // Called only when the JDK's own RFC 2818 host name check has already failed: never accept then.
            connection.setHostnameVerifier((hostname, session) -> false);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setAllowUserInteraction(false);
            connection.setDoOutput(false);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
            connection.setReadTimeout(READ_TIMEOUT_MILLIS);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setRequestProperty("User-Agent", USER_AGENT);
            if ("api.github.com".equals(url.getHost())) {
                connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            }

            int status = connection.getResponseCode();
            if (status != HttpsURLConnection.HTTP_OK) {
                closeQuietly(connection.getErrorStream());
                throw new IOException("HTTP " + status);
            }
            String type = connection.getContentType();
            if (type == null || !type.toLowerCase(Locale.ROOT).startsWith("application/json")) {
                throw new IOException("unexpected content type");
            }
            String encoding = connection.getContentEncoding();
            if (encoding != null && !"identity".equalsIgnoreCase(encoding.trim())) {
                throw new IOException("unexpected content encoding");
            }
            if (connection.getContentLengthLong() > MAX_BYTES) {
                throw new IOException("response too large");
            }
            return readBounded(connection.getInputStream());
        } finally {
            connection.disconnect();
        }
    }

    static String readBounded(InputStream input) throws IOException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(DEADLINE_MILLIS);
        try (InputStream in = input) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(16 * 1024);
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > MAX_BYTES) {
                    throw new IOException("response too large");
                }
                if (System.nanoTime() - deadline > 0) {
                    throw new IOException("response too slow");
                }
                out.write(buffer, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void closeQuietly(InputStream in) {
        if (in == null) {
            return;
        }
        try {
            in.close();
        } catch (IOException ignored) {
            // Nothing to do: the connection is dropped right after.
        }
    }
}
