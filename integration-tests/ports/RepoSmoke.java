import io.undertow.Undertow;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import link.kotlin.repo.ApplicationFactory;

/** Exercise the real packaged handler on a temporary loopback listener without following redirects. */
public class RepoSmoke {
    static void probe(int port, String method, String path, int expected, String fragment) throws Exception {
        var uri = URI.create("http://127.0.0.1:" + port + path);
        var connection = (HttpURLConnection) uri.toURL().openConnection(Proxy.NO_PROXY);
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod(method);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            int status = connection.getResponseCode();
            if (status != expected) throw new AssertionError(method + " " + path + " returned " + status);
            String content = "";
            if (status == 302) content = connection.getHeaderField("Location");
            else if (status == 200) {
                try (var body = connection.getInputStream()) {
                    content = new String(body.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
            if (content == null || !content.contains(fragment)) throw new AssertionError("Unexpected response at " + path);
            // Metric values are timings and legitimately differ between processes.
            if (path.equals("/metrics")) content = fragment;
            var digest = MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8));
            System.out.printf("PROBE %s %s %d %s%n", method, path, status, HexFormat.of().formatHex(digest));
        } finally {
            connection.disconnect();
        }
    }

    public static void main(String[] args) throws Exception {
        var handler = new ApplicationFactory().getRootHandler();
        var server = Undertow.builder().addHttpListener(0, "127.0.0.1", handler).setIoThreads(1).build();
        server.start();
        try {
            int port = ((InetSocketAddress) server.getListenerInfo().get(0).getAddress()).getPort();
            probe(port, "GET", "/", 200, "Hosted packages");
            probe(port, "GET", "/healthcheck", 200, "{\"status\":\"ok\"}");
            probe(port, "POST", "/healthcheck", 405, "");
            probe(port, "GET", "/space/kscience/demo.jar", 302,
                  "https://maven.sciprog.center/kscience/space/kscience/demo.jar");
            probe(port, "GET", "/unknown/example", 404, "");
            probe(port, "GET", "/metrics", 200, "http_seconds_count");
        } finally {
            server.stop();
        }
    }
}
