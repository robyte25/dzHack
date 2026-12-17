package com.robert.dzHack;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

public class DeezerSearchHelper {

    public static class SearchResult {
        public final String type; // "track", "album", "playlist"
        public final String id;
        public final String title;
        public final String subtitle;
        public final String url;

        public SearchResult(String type, String id, String title, String subtitle, String url) {
            this.type = type;
            this.id = id;
            this.title = title;
            this.subtitle = subtitle;
            this.url = url;
        }
    }

    private static final String USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    public static List<SearchResult> search(
        String query,
        boolean searchTrack,
        boolean searchAlbum,
        boolean searchPlaylist
    ) throws Exception {
        String encoded = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8.name());
        List<SearchResult> results = new ArrayList<>();

        int selectedCount = (searchTrack ? 1 : 0) + (searchAlbum ? 1 : 0) + (searchPlaylist ? 1 : 0);

        if (selectedCount == 1) {
            if (searchTrack) {
                fetchFromEndpoint(
                    "https://api.deezer.com/search/track?q=" + encoded + "&limit=5",
                    "track",
                    results,
                    5
                );
            } else if (searchAlbum) {
                fetchFromEndpoint(
                    "https://api.deezer.com/search/album?q=" + encoded + "&limit=5",
                    "album",
                    results,
                    5
                );
            } else if (searchPlaylist) {
                fetchFromEndpoint(
                    "https://api.deezer.com/search/playlist?q=" + encoded + "&limit=5",
                    "playlist",
                    results,
                    5
                );
            }
        } else {
            // Universelle Suche oder Kombination: zuerst top Treffer sammeln und auf 5 begrenzen
            boolean includeTrack = (selectedCount == 0) || searchTrack;
            boolean includeAlbum = (selectedCount == 0) || searchAlbum;
            boolean includePlaylist = (selectedCount == 0) || searchPlaylist;

            if (selectedCount == 0) {
                fetchFromEndpoint(
                    "https://api.deezer.com/search?q=" + encoded + "&limit=5",
                    "track",
                    results,
                    5
                );
                if (results.size() < 5) {
                    fetchFromEndpoint(
                        "https://api.deezer.com/search/album?q=" + encoded + "&limit=3",
                        "album",
                        results,
                        5
                    );
                }
                if (results.size() < 5) {
                    fetchFromEndpoint(
                        "https://api.deezer.com/search/playlist?q=" + encoded + "&limit=3",
                        "playlist",
                        results,
                        5
                    );
                }
            } else {
                if (includeTrack) {
                    fetchFromEndpoint(
                        "https://api.deezer.com/search/track?q=" + encoded + "&limit=3",
                        "track",
                        results,
                        5
                    );
                }
                if (includeAlbum && results.size() < 5) {
                    fetchFromEndpoint(
                        "https://api.deezer.com/search/album?q=" + encoded + "&limit=3",
                        "album",
                        results,
                        5
                    );
                }
                if (includePlaylist && results.size() < 5) {
                    fetchFromEndpoint(
                        "https://api.deezer.com/search/playlist?q=" + encoded + "&limit=3",
                        "playlist",
                        results,
                        5
                    );
                }
            }
        }

        return results.size() > 5 ? results.subList(0, 5) : results;
    }

    private static void fetchFromEndpoint(
        String apiUrl,
        String forcedType,
        List<SearchResult> out,
        int maxTotal
    ) throws Exception {
        if (out.size() >= maxTotal) {
            return;
        }

        URL url = new URL(apiUrl);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(12000);

        StringBuilder sb = new StringBuilder();
        try {
            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            if (is != null) {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        sb.append(line);
                    }
                }
            }
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("Deezer Search HTTP " + code);
            }
        } finally {
            conn.disconnect();
        }

        JSONObject root = new JSONObject(sb.toString());
        JSONArray arr = root.optJSONArray("data");
        if (arr == null) {
            return;
        }

        for (int i = 0; i < arr.length() && out.size() < maxTotal; i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) {
                continue;
            }

            String itemType = forcedType;
            String rawType = obj.optString("type", forcedType);
            if ("album".equalsIgnoreCase(rawType) || "playlist".equalsIgnoreCase(rawType) || "track".equalsIgnoreCase(rawType)) {
                itemType = rawType.toLowerCase();
            }

            String id = String.valueOf(obj.optLong("id", 0L));
            if ("0".equals(id)) {
                continue;
            }

            String title;
            String subtitle;
            String deezerUrl;

            if ("album".equals(itemType)) {
                title = obj.optString("title", "Album");
                JSONObject artistObj = obj.optJSONObject("artist");
                String artistName = artistObj != null ? artistObj.optString("name", "") : "";
                int nbTracks = obj.optInt("nb_tracks", 0);
                subtitle = artistName + (nbTracks > 0 ? (" • " + nbTracks + " Tracks") : "");
                deezerUrl = obj.optString("link", "https://www.deezer.com/album/" + id);
            } else if ("playlist".equals(itemType)) {
                title = obj.optString("title", "Playlist");
                JSONObject creatorObj = obj.optJSONObject("user");
                String creator = creatorObj != null ? creatorObj.optString("name", "") : "";
                int nbTracks = obj.optInt("nb_tracks", 0);
                subtitle = (creator.isEmpty() ? "Playlist" : creator) + (nbTracks > 0 ? (" • " + nbTracks + " Tracks") : "");
                deezerUrl = obj.optString("link", "https://www.deezer.com/playlist/" + id);
            } else {
                itemType = "track";
                title = obj.optString("title", "Track");
                JSONObject artistObj = obj.optJSONObject("artist");
                JSONObject albumObj = obj.optJSONObject("album");
                String artistName = artistObj != null ? artistObj.optString("name", "") : "";
                String albumTitle = albumObj != null ? albumObj.optString("title", "") : "";
                subtitle = artistName + (!albumTitle.isEmpty() ? (" • " + albumTitle) : "");
                deezerUrl = obj.optString("link", "https://www.deezer.com/track/" + id);
            }

            out.add(new SearchResult(itemType, id, title, subtitle, deezerUrl));
        }
    }
}
