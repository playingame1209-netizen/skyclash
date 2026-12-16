package com.skyclash.game;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tiny WebSocket relay for playing over a phone hotspot or Wi-Fi with no internet.
 * Every player sends {"t":"p","s":{...}} with their own state; the server keeps the latest
 * state of each player and forwards it to everyone else as {"t":"u","id":n,"s":{...}}.
 * When a player leaves, everyone gets {"t":"bye","id":n}.
 */
public class LanServer extends Thread {
    public static final int PORT = 8765;
    private final ServerSocket server;
    private volatile boolean running = true;
    private final Map<Integer, Client> clients = new ConcurrentHashMap<>();
    private final Map<Integer, String> states = new ConcurrentHashMap<>();
    private final AtomicInteger nextId = new AtomicInteger(1);

    public LanServer() throws IOException {
        server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(PORT));
        setDaemon(true);
        setName("skyclash-lan");
    }

    @Override public void run() {
        while (running) {
            try {
                Socket s = server.accept();
                s.setTcpNoDelay(true);
                new Client(s, nextId.getAndIncrement()).start();
            } catch (IOException e) {
                if (!running) break;
            }
        }
    }

    public void shutdown() {
        running = false;
        try { server.close(); } catch (IOException ignored) { }
        for (Client c : clients.values()) c.close();
    }

    public int playerCount() { return clients.size(); }

    private void broadcast(int from, String msg) {
        for (Client c : clients.values()) if (c.id != from) c.send(msg);
    }

    private class Client extends Thread {
        final Socket socket; final int id; InputStream in; OutputStream out;
        Client(Socket s, int id) { this.socket = s; this.id = id; setDaemon(true); }

        @Override public void run() {
            try {
                in = socket.getInputStream(); out = socket.getOutputStream();
                if (!handshake()) { close(); return; }
                clients.put(id, this);
                for (Map.Entry<Integer, String> e : states.entrySet())
                    send("{\"t\":\"u\",\"id\":" + e.getKey() + ",\"s\":" + e.getValue() + "}");
                while (running) {
                    String m = readMessage();
                    if (m == null) break;
                    if (m.isEmpty()) continue;
                    int i = m.indexOf("\"s\":");
                    if (m.startsWith("{\"t\":\"p\"") && i > 0 && m.endsWith("}")) {
                        String st = m.substring(i + 4, m.length() - 1);
                        states.put(id, st);
                        broadcast(id, "{\"t\":\"u\",\"id\":" + id + ",\"s\":" + st + "}");
                    }
                }
            } catch (Exception ignored) {
            } finally { close(); }
        }

        void close() {
            boolean was = clients.remove(id) != null;
            if (states.remove(id) != null || was) broadcast(id, "{\"t\":\"bye\",\"id\":" + id + "}");
            try { socket.close(); } catch (IOException ignored) { }
        }

        boolean handshake() throws Exception {
            StringBuilder sb = new StringBuilder();
            int b;
            while ((b = in.read()) != -1) {
                sb.append((char) b);
                int n = sb.length();
                if (n >= 4 && sb.charAt(n - 4) == '\r' && sb.charAt(n - 3) == '\n' && sb.charAt(n - 2) == '\r' && sb.charAt(n - 1) == '\n') break;
                if (n > 16384) return false;
            }
            String key = null;
            for (String line : sb.toString().split("\r\n")) {
                int c = line.indexOf(':');
                if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase("Sec-WebSocket-Key")) key = line.substring(c + 1).trim();
            }
            if (key == null) return false;
            byte[] sha = MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.UTF_8));
            String accept = Base64.getEncoder().encodeToString(sha);
            out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + accept + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            return true;
        }

        /** Reads one whole message (joining continuation frames). Returns null when the connection closes. */
        String readMessage() throws IOException {
            ByteArrayOutputStream msg = new ByteArrayOutputStream();
            while (true) {
                int b0 = in.read(); if (b0 < 0) return null;
                int b1 = in.read(); if (b1 < 0) return null;
                boolean fin = (b0 & 0x80) != 0; int op = b0 & 0x0F; boolean masked = (b1 & 0x80) != 0;
                long len = b1 & 0x7F;
                if (len == 126) len = ((in.read() & 0xFF) << 8) | (in.read() & 0xFF);
                else if (len == 127) { len = 0; for (int i = 0; i < 8; i++) len = (len << 8) | (in.read() & 0xFF); }
                if (len > (1 << 20)) return null;
                byte[] mask = new byte[4]; if (masked) readFully(mask);
                byte[] data = new byte[(int) len]; readFully(data);
                if (masked) for (int i = 0; i < data.length; i++) data[i] ^= mask[i & 3];
                if (op == 8) return null;
                if (op == 9) { sendFrame(0xA, data); continue; }
                if (op == 0xA) continue;
                msg.write(data);
                if (fin) return new String(msg.toByteArray(), StandardCharsets.UTF_8);
            }
        }

        void readFully(byte[] a) throws IOException {
            int o = 0;
            while (o < a.length) { int r = in.read(a, o, a.length - o); if (r < 0) throw new EOFException(); o += r; }
        }

        synchronized void sendFrame(int op, byte[] d) {
            try {
                ByteArrayOutputStream f = new ByteArrayOutputStream();
                f.write(0x80 | op);
                if (d.length < 126) f.write(d.length);
                else if (d.length < 65536) { f.write(126); f.write(d.length >> 8); f.write(d.length & 0xFF); }
                else { f.write(127); for (int i = 7; i >= 0; i--) f.write((int) (((long) d.length >> (8 * i)) & 0xFF)); }
                f.write(d);
                out.write(f.toByteArray()); out.flush();
            } catch (Exception e) { try { socket.close(); } catch (IOException ignored) { } }
        }

        void send(String m) { if (out != null) sendFrame(1, m.getBytes(StandardCharsets.UTF_8)); }
    }

    /** Lets the server run on a computer for testing: java LanServer */
    public static void main(String[] a) throws Exception { LanServer s = new LanServer(); s.start(); System.out.println("listening " + PORT); s.join(); }
}
