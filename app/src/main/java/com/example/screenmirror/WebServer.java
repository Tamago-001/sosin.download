package com.example.screenmirror;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class WebServer {
    interface Answerer {
        String answer(String offer) throws Exception;
    }

    private static final int MAX_BODY = 200_000;

    private final int port;
    private final String key;
    private final byte[] page;
    private final Answerer answerer;
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private ServerSocket socket;

    WebServer(int port, String key, byte[] page, Answerer answerer) {
        this.port = port;
        this.key = key;
        this.page = page;
        this.answerer = answerer;
    }

    void start() throws IOException {
        socket = new ServerSocket(port);
        ServerSocket server = socket;
        new Thread(() -> {
            while (!server.isClosed()) {
                try {
                    Socket client = server.accept();
                    pool.execute(() -> handle(client));
                } catch (IOException e) {
                    return;
                }
            }
        }, "web").start();
    }

    void stop() {
        try {
            if (socket != null) {
                socket.close();
            }
        } catch (IOException ignored) {
        }
        pool.shutdownNow();
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = in.read(buffer)) != -1) {
            out.write(buffer, 0, count);
        }
        return out.toByteArray();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1 && c != '\n') {
            if (c != '\r') {
                out.write(c);
            }
            if (out.size() > 8192) {
                throw new IOException("line too long");
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private void handle(Socket client) {
        try (Socket c = client) {
            c.setSoTimeout(5000);
            InputStream in = c.getInputStream();
            String[] request = readLine(in).split(" ");
            int length = 0;
            String line;
            while (!(line = readLine(in)).isEmpty()) {
                if (line.regionMatches(true, 0, "Content-Length:", 0, 15)) {
                    length = Integer.parseInt(line.substring(15).trim());
                }
            }
            if (request.length < 2) {
                return;
            }
            OutputStream out = c.getOutputStream();
            String method = request[0];
            String target = request[1];
            boolean allowed = target.endsWith("?k=" + key);
            if (!allowed) {
                send(out, "403 Forbidden", "text/plain; charset=utf-8", "アプリに表示されたURLを開いてください".getBytes(StandardCharsets.UTF_8));
            } else if (method.equals("GET") && target.startsWith("/?")) {
                send(out, "200 OK", "text/html; charset=utf-8", page);
            } else if (method.equals("POST") && target.startsWith("/offer?") && length > 0 && length <= MAX_BODY) {
                byte[] body = new byte[length];
                int read = 0;
                while (read < length) {
                    int n = in.read(body, read, length - read);
                    if (n < 0) {
                        return;
                    }
                    read += n;
                }
                try {
                    String answer = answerer.answer(new String(body, StandardCharsets.UTF_8));
                    send(out, "200 OK", "application/sdp", answer.getBytes(StandardCharsets.UTF_8));
                } catch (Exception e) {
                    send(out, "500 Internal Server Error", "text/plain", String.valueOf(e.getMessage()).getBytes(StandardCharsets.UTF_8));
                }
            } else {
                send(out, "404 Not Found", "text/plain", new byte[0]);
            }
        } catch (IOException | NumberFormatException ignored) {
        }
    }

    private static void send(OutputStream out, String status, String type, byte[] body) throws IOException {
        String head = "HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
    }
}
