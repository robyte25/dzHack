package com.robert.dzHack;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public class SpotifyResolver {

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
        public final String type; // "track", "album", "playlist"
        public final String id;
        public final String title;
        public final String coverUrl;
        public final List<ResolvedTrack> tracks = new ArrayList<>();

        public ResolvedBundle(String type, String id, String title, String coverUrl) {
            this.type = type;
            this.id = id;
            this.title = title;
            this.coverUrl = coverUrl;
        }
    }

    private static final Pattern SPOTIFY_URL_PATTERN = Pattern.compile(
        "(?:https?://)?(?:open\\.|play\\.)?spotify\\.com/(?:intl-[a-z]{2,5}/|embed(?:-podcast)?/)?(track|album|playlist)/([A-Za-z0-9]+)",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern SPOTIFY_URI_PATTERN = Pattern.compile(
        "spotify:(track|album|playlist):([A-Za-z0-9]+)",
        Pattern.CASE_INSENSITIVE
    );

    public static boolean isSpotifyLink(String input) {
        if (input == null) {
            return false;
        }
        String s = input.trim();
        return SPOTIFY_URL_PATTERN.matcher(s).find() || SPOTIFY_URI_PATTERN.matcher(s).find();
    }

    public static String[] parseTypeAndId(String input) {
        if (input == null) {
            return null;
        }
        String s = input.trim();
        Matcher m = SPOTIFY_URL_PATTERN.matcher(s);
        if (m.find()) {
            return new String[]{m.group(1).toLowerCase(Locale.ROOT), m.group(2)};
        }
        m = SPOTIFY_URI_PATTERN.matcher(s);
        if (m.find()) {
            return new String[]{m.group(1).toLowerCase(Locale.ROOT), m.group(2)};
        }
        return null;
    }

    public static ResolvedBundle resolve(String rawUrl, LogCallback log) throws Exception {
        String[] parsed = parseTypeAndId(rawUrl);
        if (parsed == null) {
            throw new IllegalArgumentException("Ungültiger Spotify-Link: " + rawUrl);
        }
        String type = parsed[0];
        String id = parsed[1];

        if (log != null) {
            log.onLog("[Spotify] Erkannt: type=" + type + " | id=" + id);
        }

        String oembedTitle = null;
        String oembedCover = null;
        try {
            String canonical = "https://open.spotify.com/" + type + "/" + id;
            String oembedJson = httpGet("https://open.spotify.com/oembed?url=" + canonical);
            JSONObject obj = new JSONObject(oembedJson);
            oembedTitle = obj.optString("title", "");
            oembedCover = obj.optString("thumbnail_url", "");
        } catch (Exception ignored) {
        }

        String embedUrl = "https://open.spotify.com/embed/" + type + "/" + id;
        String html = httpGet(embedUrl);

        ResolvedBundle bundle = new ResolvedBundle(
            type,
            id,
            (oembedTitle != null && !oembedTitle.isEmpty()) ? oembedTitle : ("Spotify_" + type + "_" + id),
            (oembedCover != null && !oembedCover.isEmpty()) ? oembedCover : null
        );

        JSONObject nextData = extractNextDataJson(html);
        if (nextData != null) {
            extractFromNextData(nextData, bundle);
        }

        if (bundle.tracks.isEmpty()) {
            extractFallbackTracks(html, bundle);
        }

        if ("track".equals(type) && bundle.tracks.isEmpty()) {
            String artist = "";
            String title = bundle.title;
            if (title != null && title.contains(" - ")) {
                String[] parts = title.split(" - ", 2);
                title = parts[0].trim();
                artist = parts[1].trim();
            }
            bundle.tracks.add(new ResolvedTrack(title, artist, "", bundle.coverUrl));
        }

        if (log != null) {
            log.onLog("[Spotify] Titel='" + bundle.title + "' | Tracks=" + bundle.tracks.size()
                + " | Cover=" + (bundle.coverUrl != null ? "ja" : "nein"));
        }
        return bundle;
    }

    public static DeezerSearchHelper.SearchResult matchTrackOnDeezer(ResolvedTrack t, LogCallback log) throws Exception {
        String query = ((t.artist != null ? t.artist : "") + " " + (t.title != null ? t.title : "")).trim();
        if (query.isEmpty()) {
            return null;
        }
        List<DeezerSearchHelper.SearchResult> results = DeezerSearchHelper.search(query, true, false, false);
        if (results == null || results.isEmpty()) {
            results = DeezerSearchHelper.search(t.title, true, false, false);
        }
        if (results == null || results.isEmpty()) {
            if (log != null) {
                log.onLog("[Spotify->Deezer] Kein Treffer für: " + query);
            }
            return null;
        }
        DeezerSearchHelper.SearchResult best = results.get(0);
        if (log != null) {
            log.onLog("[Spotify->Deezer] '" + query + "' -> " + best.title + " (" + best.url + ")");
        }
        return best;
    }

    public static String matchAlbumOnDeezer(ResolvedBundle bundle, LogCallback log) throws Exception {
        String query = bundle.title;
        if (!bundle.tracks.isEmpty() && bundle.tracks.get(0).artist != null && !bundle.tracks.get(0).artist.isEmpty()) {
            query = bundle.tracks.get(0).artist + " " + bundle.title;
        }
        List<DeezerSearchHelper.SearchResult> albums = DeezerSearchHelper.search(query, false, true, false);
        if (albums != null && !albums.isEmpty()) {
            if (log != null) {
                log.onLog("[Spotify->Deezer] Album gematcht: " + albums.get(0).title);
            }
            return albums.get(0).url;
        }
        return null;
    }

    private static JSONObject extractNextDataJson(String html) {
        try {
            Matcher m = Pattern.compile("<script id=\"__NEXT_DATA__\"[^>]*>(.*?)</script>", Pattern.DOTALL).matcher(html);
            if (m.find()) {
                return new JSONObject(m.group(1).trim());
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static void extractFromNextData(JSONObject root, ResolvedBundle bundle) {
        JSONArray trackList = findTrackArray(root);
        if (trackList == null) {
            return;
        }
        for (int i = 0; i < trackList.length(); i++) {
            JSONObject item = trackList.optJSONObject(i);
            if (item == null) {
                continue;
            }
            String title = item.optString("name", item.optString("title", ""));
            String artist = "";
            JSONArray artists = item.optJSONArray("artists");
            if (artists != null && artists.length() > 0) {
                List<String> names = new ArrayList<>();
                for (int a = 0; a < artists.length(); a++) {
                    JSONObject ao = artists.optJSONObject(a);
                    if (ao != null && !ao.optString("name", "").isEmpty()) {
                        names.add(ao.optString("name", ""));
                    }
                }
                artist = String.join(", ", names);
            } else {
                artist = item.optString("subtitle", "");
            }

            String album = bundle.title;
            JSONObject albumObj = item.optJSONObject("album");
            if (albumObj != null && !albumObj.optString("name", "").isEmpty()) {
                album = albumObj.optString("name", "");
            }

            String cover = bundle.coverUrl;
            if (albumObj != null) {
                JSONArray imgs = albumObj.optJSONArray("images");
                if (imgs != null && imgs.length() > 0) {
                    String u = imgs.optJSONObject(0).optString("url", "");
                    if (!u.isEmpty()) {
                        cover = u;
                    }
                }
            }

            if (!title.isEmpty()) {
                bundle.tracks.add(new ResolvedTrack(title, artist, album, cover));
            }
        }
    }

    private static JSONArray findTrackArray(Object node) {
        if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            for (String key : new String[]{"trackList", "tracks", "items"}) {
                Object val = obj.opt(key);
                if (val instanceof JSONArray && ((JSONArray) val).length() > 0) {
                    JSONObject first = ((JSONArray) val).optJSONObject(0);
                    if (first != null && (first.has("name") || first.has("title") || first.has("track"))) {
                        return (JSONArray) val;
                    }
                }
            }
            JSONArray names = obj.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    try {
                        String key = names.getString(i);
                        JSONArray found = findTrackArray(obj.opt(key));
                        if (found != null) {
                            return found;
                        }
                    } catch (JSONException ignored) {
                    }
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                JSONArray found = findTrackArray(arr.opt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static void extractFallbackTracks(String html, ResolvedBundle bundle) {
        Matcher m = Pattern.compile("\"title\"\\s*:\\s*\"([^\"]+)\"[^}]*\"subtitle\"\\s*:\\s*\"([^\"]+)\"").matcher(html);
        while (m.find()) {
            String title = unescapeJson(m.group(1));
            String artist = unescapeJson(m.group(2));
            if (!title.isEmpty()) {
                bundle.tracks.add(new ResolvedTrack(title, artist, bundle.title, bundle.coverUrl));
            }
        }
    }

    private static String unescapeJson(String s) {
        return s.replace("\\u0027", "'")
            .replace("\\u0026", "&")
            .replace("\\\"", "\"")
            .replace("\\\\", "\\");
    }

    private static String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android; Mobile)");
        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        } finally {
            conn.disconnect();
        }
    }
}
