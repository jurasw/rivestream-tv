package app.rivestream.tv;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.Locale;

/** LAN form for typing the Wyzie key on a phone; runs only while Settings is open. */
final class PhoneKeyServer {
    interface Listener { void key(String value); }
    private static final int PORT = 8765, MAX_BODY = 2048, MAX_FAILURES = 5;
    private final Listener listener;
    private final String code = String.format(Locale.ROOT, "%04d", new SecureRandom().nextInt(10000));
    private ServerSocket server;
    private boolean started;
    private int failures;
    private String url;

    PhoneKeyServer(Listener listener) { this.listener = listener; }

    String code() { return code; }
    synchronized String url() { return url; }

    synchronized void start(Runnable ready) {
        if (started) return;
        started = true;
        Thread thread = new Thread(() -> {
            String address = lanAddress();
            ServerSocket socket;
            try {
                if (address == null) throw new IOException("No LAN address");
                try { socket = new ServerSocket(PORT); } catch (IOException busy) { socket = new ServerSocket(0); }
            } catch (IOException failure) { return; }
            synchronized (this) {
                if (!started) { try { socket.close(); } catch (IOException ignored) { } return; }
                server = socket;
                url = "http://" + address + ":" + socket.getLocalPort();
            }
            ready.run();
            while (!socket.isClosed()) {
                try (Socket client = socket.accept()) { client.setSoTimeout(5000); handle(client); }
                catch (IOException ignored) { }
            }
        }, "rive-phone-key");
        thread.setDaemon(true);
        thread.start();
    }

    synchronized void stop() {
        started = false;
        if (server != null) { try { server.close(); } catch (IOException ignored) { } }
        server = null;
        url = null;
    }

    private void handle(Socket client) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
        String request = reader.readLine();
        if (request == null) return;
        int length = 0;
        for (String header; (header = reader.readLine()) != null && !header.isEmpty(); ) {
            if (header.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
                try { length = Integer.parseInt(header.substring(15).trim()); } catch (NumberFormatException ignored) { length = -1; }
            }
        }
        String message = null;
        if (request.startsWith("POST / ")) {
            if (length < 0 || length > MAX_BODY) message = "The form is too large.";
            else {
                char[] body = new char[length];
                int read = 0;
                while (read < length) { int n = reader.read(body, read, length - read); if (n < 0) break; read += n; }
                message = submit(new String(body, 0, read));
            }
        } else if (!request.startsWith("GET / ") && !request.startsWith("GET /?")) {
            respond(client, "404 Not Found", page("Not found."));
            return;
        }
        respond(client, "200 OK", page(message));
    }

    private synchronized String submit(String body) {
        if (failures >= MAX_FAILURES) return "Too many wrong codes. Close and reopen Settings on the TV.";
        String key = field(body, "key"), pin = field(body, "code");
        if (!code.equals(pin)) { failures++; return "Wrong code. Check the code shown on the TV."; }
        if (key == null || !key.trim().matches("[\\w-]{1,100}")) return "The key can contain only letters, digits, - and _.";
        listener.key(key.trim());
        return "Saved. The TV now uses this key.";
    }

    private static String field(String body, String name) {
        for (String pair : body.split("&")) {
            int at = pair.indexOf('=');
            if (at > 0 && pair.substring(0, at).equals(name)) {
                try { return URLDecoder.decode(pair.substring(at + 1), "UTF-8"); } catch (Exception e) { return null; }
            }
        }
        return null;
    }

    private static String page(String message) {
        String note = message == null ? "" : "<p class=n>" + message.replace("&", "&amp;").replace("<", "&lt;") + "</p>";
        return "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><title>Rivestream TV</title>"
            + "<style>body{margin:0;padding:24px;font:16px system-ui,sans-serif;background:#141414;color:#fff}h1{font-size:22px}label{display:block;margin:18px 0 6px;color:#bbb}"
            + "input{width:100%;box-sizing:border-box;padding:12px;font-size:18px;border-radius:6px;border:1px solid #555;background:#000;color:#fff}"
            + "button{margin-top:22px;width:100%;padding:14px;font-size:18px;font-weight:600;border:0;border-radius:6px;background:#fff;color:#000}.n{padding:12px;border-radius:6px;background:#262626}</style>"
            + "<h1>Rivestream TV · Wyzie subtitles key</h1>" + note
            + "<form method=post action=/><label for=k>Key</label><input id=k name=key autocomplete=off autocapitalize=off spellcheck=false required>"
            + "<label for=c>Code from the TV</label><input id=c name=code inputmode=numeric maxlength=4 required><button>Save on TV</button></form>";
    }

    private static void respond(Socket client, String status, String html) throws IOException {
        byte[] body = html.getBytes(StandardCharsets.UTF_8);
        OutputStream output = client.getOutputStream();
        output.write(("HTTP/1.1 " + status + "\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + body.length
            + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        output.write(body);
        output.flush();
    }

    private static String lanAddress() {
        try {
            for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!network.isUp() || network.isLoopback()) continue;
                for (InetAddress address : Collections.list(network.getInetAddresses())) {
                    if (address instanceof Inet4Address && address.isSiteLocalAddress()) return address.getHostAddress();
                }
            }
        } catch (Exception ignored) { }
        return null;
    }
}
