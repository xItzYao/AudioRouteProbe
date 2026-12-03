package com.audiorouteprobe.mixer;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** 跟背景程式（127.0.0.1:47123）的一條長連線：一行指令、一行回覆。只在背景執行緒呼叫。 */
final class Link {
    static final int PORT = 47123;

    private Socket sock;
    private BufferedReader in;
    private OutputStream out;

    /** 送出指令並回傳回覆；連不上或斷線回傳 null（下次再重連） */
    synchronized String send(String cmd) {
        try {
            if (sock == null) {
                Socket s = new Socket();
                s.connect(new InetSocketAddress("127.0.0.1", PORT), 500);
                s.setSoTimeout(6000);
                sock = s;
                in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                out = s.getOutputStream();
            }
            out.write((cmd + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            String r = in.readLine();
            if (r == null) throw new java.io.IOException("closed");
            return r;
        } catch (Exception e) {
            close();
            return null;
        }
    }

    synchronized void close() {
        try { if (sock != null) sock.close(); } catch (Exception ignored) { }
        sock = null;
        in = null;
        out = null;
    }

    /** "ok running=1 hfp=off …" → {running=1, hfp=off, …}；不是 ok 就回傳 null */
    static Map<String, String> parse(String reply) {
        if (reply == null || !reply.startsWith("ok")) return null;
        Map<String, String> m = new HashMap<>();
        for (String part : reply.substring(2).trim().split("\\s+")) {
            int eq = part.indexOf('=');
            if (eq > 0) m.put(part.substring(0, eq), part.substring(eq + 1));
        }
        return m;
    }
}
