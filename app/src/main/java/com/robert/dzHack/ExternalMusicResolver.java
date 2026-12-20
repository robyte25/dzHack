package com.robert.dzHack;

import android.content.Context;
import androidx.annotation.Nullable;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ExternalMusicResolver {

    public interface LogCallback {
        void onLog(String message);
    }

    public static final class ResolvedTrack {
        public final String title;
        public final String artist;
        public final String album;
        public final String coverUrl;

        public ResolvedTrack(String title, String artist, String album, String coverUrl) {
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.coverUrl = coverUrl;
        }
    }

    public static final class ResolvedBundle {
        public final String platform; // "apple" oder "amazon"
        public final String type;     // "track", "album", "playlist"
        public final String id;
        public final String title;
        public final String coverUrl;
        public final List<ResolvedTrack> tracks = new ArrayList<>();

        public ResolvedBundle(String platform, String type, String id, String title, String coverUrl) {
            this.platform = platform;
            this.type = type;
            this.id = id;
            this.title = title;
            this.coverUrl = coverUrl;
        }
    }

    private static final Pattern URL_PATTERN = Pattern.compile(
        "https?://\\S+",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern APPLE_PATTERN = Pattern.compile(
        "(?:https?://)?music\\.apple\\.com/(?:[a-z]{2}/)?(song|album|playlist)/[^/]+/([^/?#]+)",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern AMAZON_PATTERN = Pattern.compile(
        "(?:https?://)?music\\.amazon\\.[a-z.]+/(albums|tracks|playlists|user-playlists)/([A-Za-z0-9\\-_]+)",
        Pattern.CASE_INSENSITIVE
    );

    public static String extractFirstUrl(@Nullable String input) {
        if (input == null) return "";
        String trimmed = input.trim();
        if (trimmed.isEmpty()) return "";
        Matcher m = URL_PATTERN.matcher(trimmed);
        if (m.find()) {
            return m.group().replaceAll("[)>\\],.;!?]+$", "").trim();
        }
        String[] lines = trimmed.split("\\R");
        for (String line : lines) {
            String l = line.trim();
            if (l.startsWith("http://") || l.startsWith("https://")) {
                return l;
            }
        }
        return trimmed;
    }

    public static boolean isAppleMusicLink(String input) {
        if (input == null) return false;
        String lower = extractFirstUrl(input).toLowerCase(Locale.ROOT);
        return lower.contains("music.apple.com/");
    }

    public static boolean isAmazonMusicLink(String input) {
        if (input == null) return false;
        String lower = extractFirstUrl(input).toLowerCase(Locale.ROOT);
        return lower.contains("music.amazon.");
    }

    public static boolean isSupportedExternalLink(String input) {
        return isAppleMusicLink(input) || isAmazonMusicLink(input);
    }

    public static ResolvedBundle resolve(String rawUrl, LogCallback log) throws Exception {
        return resolve(null, rawUrl, log);
    }

    public static ResolvedBundle resolve(@Nullable Context context, String rawUrl, LogCallback log) throws Exception {
        String cleanUrl = extractFirstUrl(rawUrl);
        if (isAppleMusicLink(cleanUrl)) {
            return resolveAppleMusic(cleanUrl, log);
        } else if (isAmazonMusicLink(cleanUrl)) {
            return resolveAmazonMusic(context, cleanUrl, log);
        }
        throw new IllegalArgumentException("Nicht unterstützter Link: " + rawUrl);
    }

    private static ResolvedBundle resolveAppleMusic(String url, LogCallback log) throws Exception {
        String type = "album";
        String id = "apple_" + Math.abs(url.hashCode());

        Matcher m = APPLE_PATTERN.matcher(url);
        if (m.find()) {
            String rawType = m.group(1).toLowerCase(Locale.ROOT);
            id = m.group(2);
            if ("song".equals(rawType)) {
                type = "track";
            } else if ("playlist".equals(rawType)) {
                type = "playlist";
            } else {
                type = url.contains("i=") ? "track" : "album";
            }
        }

        if (log != null) {
            log.onLog("[AppleMusic] Erkannt: type=" + type + " | id=" + id);
        }

        String html = httpGet(url, log);
        String ogTitle = extractMetaContent(html, "og:title");
        if (ogTitle.isEmpty()) ogTitle = extractHtmlTitle(html);
        String ogDesc = extractMetaContent(html, "og:description");
        String ogImage = extractMetaContent(html, "og:image");

        String cleanTitle = cleanAppleTitle(ogTitle);
        String artist = extractAppleArtist(ogTitle, ogDesc);

        ResolvedBundle bundle = new ResolvedBundle("apple", type, id,
            !cleanTitle.isEmpty() ? cleanTitle : ("Apple_" + id),
            !ogImage.isEmpty() ? ogImage : null);

        if ("track".equals(type)) {
            if (!cleanTitle.isEmpty() || !artist.isEmpty()) {
                bundle.tracks.add(new ResolvedTrack(cleanTitle, artist, "", bundle.coverUrl));
            }
        } else {
            Matcher songMeta = Pattern.compile(
                "<meta[^>]+property=\"music:song:title\"[^>]+content=\"([^\"]+)\"",
                Pattern.CASE_INSENSITIVE
            ).matcher(html);
            while (songMeta.find()) {
                String t = decodeHtml(songMeta.group(1));
                if (!t.isEmpty()) {
                    bundle.tracks.add(new ResolvedTrack(t, artist, bundle.title, bundle.coverUrl));
                }
            }
            if (bundle.tracks.isEmpty()) {
                Matcher ldTrack = Pattern.compile(
                    "\"@type\"\\s*:\\s*\"MusicRecording\"[^}]*\"name\"\\s*:\\s*\"([^\"]+)\"",
                    Pattern.CASE_INSENSITIVE
                ).matcher(html);
                while (ldTrack.find()) {
                    String t = decodeHtml(ldTrack.group(1));
                    if (!t.isEmpty()) {
                        bundle.tracks.add(new ResolvedTrack(t, artist, bundle.title, bundle.coverUrl));
                    }
                }
            }
        }

        if (log != null) {
            log.onLog("[AppleMusic] Titel='" + bundle.title + "' | Artist='" + artist
                + "' | Tracks=" + bundle.tracks.size()
                + " | Cover=" + (bundle.coverUrl != null ? "ja" : "nein"));
        }
        return bundle;
    }

    private static ResolvedBundle resolveAmazonMusic(@Nullable Context context, String url, LogCallback log) throws Exception {
        String type = "album";
        String id = "amazon_" + Math.abs(url.hashCode());

        Matcher m = AMAZON_PATTERN.matcher(url);
        if (m.find()) {
            String rawType = m.group(1).toLowerCase(Locale.ROOT);
            id = m.group(2);
            if ("tracks".equals(rawType)) {
                type = "track";
            } else if ("playlists".equals(rawType) || "user-playlists".equals(rawType)) {
                type = "playlist";
            } else {
                type = url.contains("trackAsin=") ? "track" : "album";
            }
        }

        if (log != null) {
            log.onLog("[AmazonMusic] Erkannt: type=" + type + " | id=" + id);
        }

        String html = httpGet(url, log);
        String ogTitle = extractMetaContent(html, "og:title");
        if (ogTitle.isEmpty()) ogTitle = extractHtmlTitle(html);
        String ogDesc = extractMetaContent(html, "og:description");
        String ogImage = extractMetaContent(html, "og:image");

        String cleanTitle = cleanAmazonTitle(ogTitle);
        String artist = extractAmazonArtist(ogTitle, ogDesc);

        if (cleanTitle.isEmpty()) {
            cleanTitle = extractJsonField(html, "title");
        }
        if (artist.isEmpty()) {
            artist = extractJsonField(html, "artistName");
        }
        if (ogImage.isEmpty()) {
            ogImage = extractJsonField(html, "image");
        }

        String fallbackTitle = "Amazon_" + id;
        ResolvedBundle bundle = new ResolvedBundle("amazon", type, id,
            !cleanTitle.isEmpty() ? cleanTitle : fallbackTitle,
            !ogImage.isEmpty() ? ogImage : null);

        if ("track".equals(type)) {
            if (!cleanTitle.isEmpty() || !artist.isEmpty()) {
                bundle.tracks.add(new ResolvedTrack(cleanTitle, artist, "", bundle.coverUrl));
            }
        } else {
            Matcher ldTrack = Pattern.compile(
                "\"@type\"\\s*:\\s*\"MusicRecording\"[^}]*\"name\"\\s*:\\s*\"([^\"]+)\"",
                Pattern.CASE_INSENSITIVE
            ).matcher(html);
            while (ldTrack.find()) {
                String t = decodeHtml(ldTrack.group(1));
                if (!t.isEmpty()) {
                    bundle.tracks.add(new ResolvedTrack(t, artist, bundle.title, bundle.coverUrl));
                }
            }
        }

        boolean needsDomFallback = bundle.tracks.isEmpty()
            || bundle.title.startsWith("Amazon_")
            || bundle.title.equalsIgnoreCase("Amazon Music");

        if (needsDomFallback && context != null) {
            if (log != null) {
                log.onLog("[AmazonMusic] Starte DOM-Fallback über WebView (type=" + type + ")...");
            }
            AmazonDomExtractor.ExtractionResult dom = AmazonDomExtractor.extractBlocking(context, url, type, log);
            if (dom != null && dom.isUsable()) {
                String resolvedType = !dom.type.isEmpty() ? dom.type : type;
                String resolvedTitle = !dom.bundleTitle.isEmpty() ? dom.bundleTitle : dom.title;
                String resolvedCover = dom.coverUrl != null ? dom.coverUrl : bundle.coverUrl;
                String resolvedAlbum = "album".equals(resolvedType) ? resolvedTitle : dom.album;

                ResolvedBundle domBundle = new ResolvedBundle("amazon", resolvedType, id, resolvedTitle, resolvedCover);
                if (!dom.tracks.isEmpty()) {
                    for (AmazonDomExtractor.TrackEntry entry : dom.tracks) {
                        String entryArtist = !entry.artist.isEmpty() ? entry.artist : dom.artist;
                        String entryAlbum = !entry.album.isEmpty() ? entry.album : resolvedAlbum;
                        String entryCover = entry.coverUrl != null ? entry.coverUrl : resolvedCover;
                        domBundle.tracks.add(new ResolvedTrack(entry.title, entryArtist, entryAlbum, entryCover));
                    }
                } else if (!dom.title.isEmpty()) {
                    domBundle.tracks.add(new ResolvedTrack(dom.title, dom.artist, resolvedAlbum, resolvedCover));
                }
                return domBundle;
            }
        }

        if (log != null) {
            log.onLog("[AmazonMusic] Titel='" + bundle.title + "' | Artist='" + artist
                + "' | Tracks=" + bundle.tracks.size()
                + " | Cover=" + (bundle.coverUrl != null ? "ja" : "nein"));
        }
        return bundle;
    }

    public static DeezerSearchHelper.SearchResult matchTrackOnDeezer(ResolvedTrack t, LogCallback log) throws Exception {
        String title = t.title != null ? t.title.trim() : "";
        String artist = t.artist != null ? t.artist.trim() : "";

        if (title.isEmpty() || title.startsWith("Amazon_") || title.startsWith("Apple_")) {
            if (log != null) {
                log.onLog("[Ext->Deezer] Keine verwertbaren Metadaten von Quelle erhalten (Titel='" + title + "').");
            }
            return null;
        }

        String query = (artist + " " + title).trim();
        List<DeezerSearchHelper.SearchResult> results = DeezerSearchHelper.search(query, true, false, false);
        if ((results == null || results.isEmpty()) && !artist.isEmpty()) {
            results = DeezerSearchHelper.search(title, true, false, false);
        }
        if (results == null || results.isEmpty()) {
            if (log != null) log.onLog("[Ext->Deezer] Kein Treffer für: " + query);
            return null;
        }
        DeezerSearchHelper.SearchResult best = results.get(0);
        if (log != null) log.onLog("[Ext->Deezer] '" + query + "' -> " + best.title);
        return best;
    }

    public static String matchAlbumOnDeezer(ResolvedBundle bundle, LogCallback log) throws Exception {
        String query = bundle.title;
        if (!bundle.tracks.isEmpty() && bundle.tracks.get(0).artist != null && !bundle.tracks.get(0).artist.isEmpty()) {
            query = bundle.tracks.get(0).artist + " " + bundle.title;
        }
        List<DeezerSearchHelper.SearchResult> albums = DeezerSearchHelper.search(query, false, true, false);
        if (albums != null && !albums.isEmpty()) {
            if (log != null) log.onLog("[Ext->Deezer] Album gematcht: " + albums.get(0).title);
            return albums.get(0).url;
        }
        return null;
    }

    private static String extractMetaContent(String html, String property) {
        if (html == null) return "";
        Pattern p1 = Pattern.compile("<meta[^>]+property=\"" + Pattern.quote(property) + "\"[^>]+content=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
        Matcher m1 = p1.matcher(html);
        if (m1.find()) return decodeHtml(m1.group(1)).trim();

        Pattern p2 = Pattern.compile("<meta[^>]+name=\"" + Pattern.quote(property) + "\"[^>]+content=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
        Matcher m2 = p2.matcher(html);
        if (m2.find()) return decodeHtml(m2.group(1)).trim();
        return "";
    }

    private static String extractHtmlTitle(String html) {
        if (html == null) return "";
        Matcher m = Pattern.compile("<title[^>]*>(.*?)</title>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(html);
        if (m.find()) {
            String t = decodeHtml(m.group(1)).trim();
            if (!t.toLowerCase(Locale.ROOT).contains("amazon music") && !t.toLowerCase(Locale.ROOT).contains("sign in")) {
                return t;
            }
        }
        return "";
    }

    private static String extractJsonField(String html, String field) {
        if (html == null) return "";
        Matcher m = Pattern.compile("\"" + Pattern.quote(field) + "\"\\s*:\\s*\"([^\"]{1,180})\"", Pattern.CASE_INSENSITIVE).matcher(html);
        if (m.find()) {
            return decodeHtml(m.group(1)).trim();
        }
        return "";
    }

    private static String cleanAppleTitle(String ogTitle) {
        if (ogTitle == null) return "";
        String t = ogTitle.replaceAll("\\s+on Apple Music$", "")
            .replaceAll("\\s+auf Apple Music$", "")
            .replaceAll("\\s+by\\s+.+$", "")
            .replaceAll("\\s+von\\s+.+$", "");
        return t.trim();
    }

    private static String extractAppleArtist(String ogTitle, String ogDesc) {
        if (ogTitle != null) {
            Matcher m = Pattern.compile("(?:by|von)\\s+([^·|\\-]+?)(?:\\s+on Apple Music|\\s+auf Apple Music|$)", Pattern.CASE_INSENSITIVE).matcher(ogTitle);
            if (m.find()) return m.group(1).trim();
        }
        if (ogDesc != null) {
            Matcher m = Pattern.compile("(?:by|von)\\s+([^·\\.]+)", Pattern.CASE_INSENSITIVE).matcher(ogDesc);
            if (m.find()) return m.group(1).trim();
        }
        return "";
    }

    private static String cleanAmazonTitle(String ogTitle) {
        if (ogTitle == null) return "";
        String t = ogTitle.replaceAll("\\s+on Amazon Music.*$", "")
            .replaceAll("\\s+bei Amazon Music.*$", "")
            .replaceAll("\\s+by\\s+.+$", "")
            .replaceAll("\\s+von\\s+.+$", "");
        return t.trim();
    }

    private static String extractAmazonArtist(String ogTitle, String ogDesc) {
        if (ogTitle != null) {
            Matcher m = Pattern.compile("(?:by|von)\\s+([^|\\-]+?)(?:\\s+on Amazon Music|\\s+bei Amazon Music|$)", Pattern.CASE_INSENSITIVE).matcher(ogTitle);
            if (m.find()) return m.group(1).trim();
        }
        if (ogDesc != null) {
            Matcher m = Pattern.compile("(?:by|von)\\s+([^\\.]+)", Pattern.CASE_INSENSITIVE).matcher(ogDesc);
            if (m.find()) return m.group(1).trim();
        }
        return "";
    }

    private static String decodeHtml(String s) {
        if (s == null) return "";
        return s.replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">");
    }

    private static String httpGet(String urlStr, LogCallback log) throws Exception {
        String cleanUrl = extractFirstUrl(urlStr);
        HttpURLConnection conn = (HttpURLConnection) new URL(cleanUrl).openConnection();
        conn.setRequestMethod("GET");
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
        conn.setRequestProperty("Accept-Language", "de-DE,de;q=0.9,en;q=0.8");
        try {
            int code = conn.getResponseCode();
            if (log != null) {
                log.onLog("[Ext-HTTP] " + code + " " + cleanUrl);
            }
            InputStream stream = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
            if (stream == null) return "";
            try (BufferedReader br = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                }
                return sb.toString();
            }
        } finally {
            conn.disconnect();
        }
    }
}
