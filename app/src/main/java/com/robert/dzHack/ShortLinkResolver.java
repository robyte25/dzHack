package com.robert.dzHack;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ShortLinkResolver {

    public interface LogCallback {
        void onLog(String message);
    }

    private static final String USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    private static final Pattern DEEZER_ENTITY_URL = Pattern.compile(
        "https?://(?:www\\.)?deezer\\.com/(?:[a-z]{2}/)?(?:track|album|playlist|artist)/[0-9]+",
        Pattern.CASE_INSENSITIVE
    );

    public static boolean isShortLink(String rawUrl) {
        if (rawUrl == null) {
            return false;
        }
        String lower = rawUrl.trim().toLowerCase();
        return lower.startsWith("https://link.deezer.com/")
            || lower.startsWith("http://link.deezer.com/")
            || lower.contains("://link.deezer.com/");
    }

    public static String resolve(String rawUrl, LogCallback logCb) throws Exception {
        String currentUrl = rawUrl.trim();
        if (!isShortLink(currentUrl)) {
            return currentUrl;
        }

        if (logCb != null) {
            logCb.onLog("[ShortLink] Löse Kurzlink auf: " + currentUrl);
        }

        // Bis zu 8 Redirect-Schritte manuell verfolgen, um jeden Zwischenschritt zu loggen
        for (int hop = 1; hop <= 8; hop++) {
            URL url = new URL(currentUrl);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(15000);

            int code;
            try {
                code = conn.getResponseCode();
            } catch (Exception ex) {
                conn.disconnect();
                throw ex;
            }

            String location = conn.getHeaderField("Location");
            if (logCb != null) {
                logCb.onLog("[ShortLink] Hop " + hop + ": HTTP " + code
                    + (location != null ? (" -> Location: " + location) : ""));
            }

            if (code >= 300 && code < 400 && location != null && !location.isEmpty()) {
                URL base = new URL(currentUrl);
                URL resolved = new URL(base, location);
                currentUrl = resolved.toString();
                conn.disconnect();

                if (DEEZER_ENTITY_URL.matcher(currentUrl).find()) {
                    Matcher m = DEEZER_ENTITY_URL.matcher(currentUrl);
                    if (m.find()) {
                        String found = m.group();
                        if (logCb != null) {
                            logCb.onLog("[ShortLink] Ziel-URL erkannt: " + found);
                        }
                        return found;
                    }
                    return currentUrl;
                }
                continue;
            }

            // Falls kein weiterer Redirect kommt, ggf. HTML-Body nach deezer.com/(track|album|playlist|artist)/ID durchsuchen
            String body = "";
            try {
                InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
                body = readLimitedStream(is, 65536);
            } finally {
                conn.disconnect();
            }

            Matcher matcher = DEEZER_ENTITY_URL.matcher(body);
            if (matcher.find()) {
                String extracted = matcher.group();
                if (logCb != null) {
                    logCb.onLog("[ShortLink] Ziel-URL aus Antwort extrahiert: " + extracted);
                }
                return extracted;
            }

            break;
        }

        if (logCb != null) {
            logCb.onLog("[ShortLink] Finale URL nach Auflösung: " + currentUrl);
        }
        return currentUrl;
    }

    private static String readLimitedStream(InputStream is, int maxChars) throws Exception {
        if (is == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            char[] buf = new char[2048];
            int n;
            while ((n = reader.read(buf)) != -1 && sb.length() < maxChars) {
                sb.append(buf, 0, Math.min(n, maxChars - sb.length()));
            }
        }
        return sb.toString();
    }
}
