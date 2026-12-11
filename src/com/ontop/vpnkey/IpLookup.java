package com.ontop.vpnkey;

import android.os.Handler;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/** Fetches the public IPv4 address off the main thread, trying a few plain-text services in turn. */
final class IpLookup {
    interface Callback { void onResult(String ipOrNull); }

    private static final String[] SERVICES = {
            "https://api.ipify.org", "https://icanhazip.com", "https://ifconfig.me/ip"};
    private static final int TIMEOUT_MS = 3000;

    private IpLookup() {}

    static void fetch(Handler h, Callback cb) {
        Thread t = new Thread(() -> {
            String ip = null;
            for (String s : SERVICES) {
                ip = fetchOne(s);
                if (ip != null) break;
            }
            final String r = ip;
            h.post(() -> cb.onResult(r));
        }, "ip-lookup");
        t.setDaemon(true);
        t.start();
    }

    private static String fetchOne(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setRequestProperty("User-Agent", "curl/8.0");
            if (c.getResponseCode() != 200) return null;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream()))) {
                String line = r.readLine();
                if (line == null) return null;
                line = line.trim();
                return looksLikeIp(line) ? line : null;
            }
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static boolean looksLikeIp(String s) {
        if (s.length() < 7 || s.length() > 45) return false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (!(Character.isDigit(ch) || ch == '.' || ch == ':' || (ch >= 'a' && ch <= 'f'))) return false;
        }
        return true;
    }
}
