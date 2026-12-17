package com.robert.dzHack;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookieStore;
import java.net.HttpCookie;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

public class DeezerClient {

    public interface LogCallback {
        void onLog(String message);
    }

    public static class StreamSource {
        public final String url;
        public final boolean encrypted;
        public final String cipherName;
        public final String formatName;
        public final int formatCode;

        public StreamSource(String url, boolean encrypted, String cipherName, String formatName, int formatCode) {
            this.url = url;
            this.encrypted = encrypted;
            this.cipherName = cipherName;
            this.formatName = formatName;
            this.formatCode = formatCode;
        }
    }

    public static class CollectionBatch {
        public final String type; // "album" oder "playlist"
        public final String id;
        public final String title;
        public final List<String> trackIds;

        public CollectionBatch(String type, String id, String title, List<String> trackIds) {
            this.type = type;
            this.id = id;
            this.title = title;
            this.trackIds = trackIds;
        }
    }

    private static final String GW_URL = "https://www.deezer.com/ajax/gw-light.php";
    private static final String MEDIA_URL = "https://media.deezer.com/v1/get_url";
    private static final String USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/79.0.3945.130 Safari/537.36";

    private final CookieManager cookieManager;
    private String apiToken = "null";
    private String licenseToken = "";
    private boolean loggedIn = false;

    public DeezerClient() {
        this.cookieManager = new CookieManager();
        CookieHandler.setDefault(this.cookieManager);
    }

    public boolean isLoggedIn() {
        return loggedIn;
    }

    public String getApiToken() {
        return apiToken;
    }

    public String getLicenseToken() {
        return licenseToken;
    }

    public void setArlCookie(String arl, LogCallback logCb) throws Exception {
        if (arl == null || arl.trim().isEmpty()) {
            this.loggedIn = false;
            if (logCb != null) {
                logCb.onLog("[Cookie] Kein ARL gesetzt -> loggedIn=false");
            }
            return;
        }

        String trimmedArl = arl.trim();
        CookieStore store = cookieManager.getCookieStore();
        HttpCookie cookie = new HttpCookie("arl", trimmedArl);
        cookie.setDomain(".deezer.com");
        cookie.setPath("/");
        cookie.setVersion(0);
        URI targetUri = new URI("https://www.deezer.com/");
        store.add(targetUri, cookie);

        if (logCb != null) {
            int cookieCount = store.get(targetUri).size();
            String preview = trimmedArl.length() > 16
                ? trimmedArl.substring(0, 8) + "..." + trimmedArl.substring(trimmedArl.length() - 8)
                : trimmedArl;
            logCb.onLog("[Cookie] ARL gesetzt (" + preview + ", Länge=" + trimmedArl.length() + ", Store-Cookies=" + cookieCount + ")");
        }
    }

    public boolean initGwSession(String arl, LogCallback logCb) throws Exception {
        setArlCookie(arl, logCb);
        if (logCb != null) {
            logCb.onLog("[GW] Rufe deezer.getUserData auf...");
        }

        JSONObject userDataResp = callGwMethod("deezer.getUserData", null, logCb);
        JSONObject results = userDataResp.optJSONObject("results");
        if (results == null) {
            this.loggedIn = false;
            this.licenseToken = "";
            if (logCb != null) {
                logCb.onLog("[GW] getUserData ohne 'results' -> loggedIn=false");
            }
            return false;
        }

        String formToken = results.optString("checkForm", "");
        if (!formToken.isEmpty()) {
            this.apiToken = formToken;
        }

        JSONObject user = results.optJSONObject("USER");
        long userId = 0;
        String userName = "";
        if (user != null) {
            userId = user.optLong("USER_ID", 0L);
            userName = user.optString("BLOG_NAME", user.optString("FIRST_NAME", ""));
        }

        this.loggedIn = userId > 0L;

        if (user != null) {
            JSONObject options = user.optJSONObject("OPTIONS");
            this.licenseToken = options != null ? options.optString("license_token", "") : "";
        } else {
            this.licenseToken = "";
        }

        if (logCb != null) {
            logCb.onLog("[GW] USER_ID=" + userId + (!userName.isEmpty() ? (" (" + userName + ")") : ""));
            logCb.onLog("[GW] loggedIn=" + this.loggedIn);
            logCb.onLog("[GW] checkForm/apiToken=" + (!this.apiToken.equals("null") && !this.apiToken.isEmpty() ? "vorhanden (len=" + this.apiToken.length() + ")" : "leer/null"));
            logCb.onLog("[GW] license_token=" + (!this.licenseToken.isEmpty() ? "vorhanden (len=" + this.licenseToken.length() + ")" : "LEER"));
        }

        return this.loggedIn;
    }

    private String readStream(InputStream is) throws Exception {
        if (is == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
        }
        return sb.toString();
    }

    public byte[] downloadCoverBytes(String coverUrl, LogCallback logCb) {
        if (coverUrl == null || coverUrl.trim().isEmpty()) {
            return null;
        }

        HttpURLConnection conn = null;
        try {
            URL url = new URL(coverUrl);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(12000);

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                if (logCb != null) {
                    logCb.onLog("[Cover] Download fehlgeschlagen: HTTP " + code);
                }
                return null;
            }

            try (InputStream in = conn.getInputStream();
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                byte[] bytes = out.toByteArray();
                if (logCb != null) {
                    logCb.onLog("[Cover] Geladen (" + bytes.length + " Bytes) von " + coverUrl);
                }
                return bytes.length > 0 ? bytes : null;
            }
        } catch (Exception ex) {
            if (logCb != null) {
                logCb.onLog("[Cover] Fehler beim Laden: " + ex.getMessage());
            }
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    public String buildCoverUrlFromSong(JSONObject song) {
        if (song == null) {
            return "";
        }
        String picMd5 = song.optString("ALB_PICTURE", "");
        if (picMd5.isEmpty()) {
            picMd5 = song.optString("MD5_IMAGE", "");
        }
        if (picMd5.isEmpty()) {
            return "";
        }
        return "https://e-cdns-images.dzcdn.net/images/cover/" + picMd5 + "/500x500-000000-80-0-0.jpg";
    }

    public JSONObject callGwMethod(String method, JSONObject payload, LogCallback logCb) throws Exception {
        String endpoint = GW_URL
            + "?method=" + method
            + "&input=3"
            + "&api_version=1.0"
            + "&api_token=" + apiToken;

        String body = (payload != null) ? payload.toString() : "{}";
        if (logCb != null) {
            logCb.onLog("[GW-Req] method=" + method + " payload=" + body);
        }

        URL url = new URL(endpoint);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(15000);
        conn.setDoOutput(true);

        try (OutputStream os = conn.getOutputStream()) {
            os.write(body.getBytes(StandardCharsets.UTF_8));
        }

        int code = conn.getResponseCode();
        String respText;
        try {
            if (code >= 200 && code < 300) {
                respText = readStream(conn.getInputStream());
            } else {
                String errText = readStream(conn.getErrorStream());
                if (logCb != null) {
                    logCb.onLog("[GW-Err] HTTP " + code + " bei " + method + ": " + errText);
                }
                throw new IllegalStateException("GW-API HTTP-Fehler (" + method + "): " + code + " | " + errText);
            }
        } finally {
            conn.disconnect();
        }

        JSONObject json = new JSONObject(respText);
        if (logCb != null) {
            JSONArray errArr = json.optJSONArray("error");
            Object errObj = json.opt("error");
            if (errArr != null && errArr.length() > 0) {
                logCb.onLog("[GW-Resp] method=" + method + " HTTP=" + code + " errorArray=" + errArr.toString());
            } else if (errObj != null && !JSONObject.NULL.equals(errObj) && !errObj.toString().equals("{}") && !errObj.toString().equals("[]")) {
                logCb.onLog("[GW-Resp] method=" + method + " HTTP=" + code + " error=" + errObj.toString());
            } else {
                logCb.onLog("[GW-Resp] method=" + method + " HTTP=" + code + " bytes=" + respText.length());
            }
        }

        return json;
    }

    public static String mapFormatNumberToName(int mediaFormat) {
        switch (mediaFormat) {
            case 9:
                return "FLAC";
            case 1:
                return "MP3_128";
            case 3:
            default:
                return "MP3_320";
        }
    }

    private long getFilesizeForFormat(JSONObject song, int mediaFormat) {
        switch (mediaFormat) {
            case 9:
                return song.optLong("FILESIZE_FLAC", 0L);
            case 3:
                return song.optLong("FILESIZE_MP3_320", 0L);
            case 1:
                return song.optLong("FILESIZE_MP3_128", 0L);
            default:
                return 0L;
        }
    }

    private List<Integer> buildFormatOrder(int preferredFormat, JSONObject song, LogCallback logCb) {
        Set<Integer> ordered = new LinkedHashSet<>();

        long prefSize = getFilesizeForFormat(song, preferredFormat);
        if (prefSize > 0L) {
            ordered.add(preferredFormat);
        } else if (logCb != null) {
            logCb.onLog("[Format] " + mapFormatNumberToName(preferredFormat) + " hat FILESIZE=" + prefSize + " -> überspringe als Primärformat.");
        }

        int[] fallbackCandidates = {3, 1, 9};
        for (int cand : fallbackCandidates) {
            long sz = getFilesizeForFormat(song, cand);
            if (sz > 0L) {
                ordered.add(cand);
            }
        }

        if (ordered.isEmpty()) {
            if (logCb != null) {
                logCb.onLog("[Format] Keine FILESIZE > 0 gefunden -> nutze Standard-Fallback (MP3_128 -> MP3_320 -> FLAC).");
            }
            ordered.add(1);
            ordered.add(3);
            ordered.add(9);
        }

        return new ArrayList<>(ordered);
    }

    public StreamSource resolveMediaSourceSingleFormat(String trackToken, int mediaFormat, LogCallback logCb) throws Exception {
        if (trackToken == null || trackToken.trim().isEmpty()) {
            if (logCb != null) {
                logCb.onLog("[Media-Err] TRACK_TOKEN ist leer oder null.");
            }
            throw new IllegalStateException("TRACK_TOKEN fehlt in deezer.pageTrack.");
        }
        if (licenseToken == null || licenseToken.trim().isEmpty()) {
            if (logCb != null) {
                logCb.onLog("[Media-Err] license_token ist leer (Session nicht authentifiziert / ARL ungültig).");
            }
            throw new IllegalStateException("license_token fehlt – Session/ARL prüfen.");
        }

        String formatName = mapFormatNumberToName(mediaFormat);

        JSONObject formatObj = new JSONObject();
        formatObj.put("cipher", "BF_CBC_STRIPE");
        formatObj.put("format", formatName);

        JSONArray formatsArr = new JSONArray();
        formatsArr.put(formatObj);

        JSONObject mediaObj = new JSONObject();
        mediaObj.put("type", "FULL");
        mediaObj.put("formats", formatsArr);

        JSONArray mediaArr = new JSONArray();
        mediaArr.put(mediaObj);

        JSONArray tokensArr = new JSONArray();
        tokensArr.put(trackToken);

        JSONObject payload = new JSONObject();
        payload.put("license_token", licenseToken);
        payload.put("media", mediaArr);
        payload.put("track_tokens", tokensArr);

        if (logCb != null) {
            String tokenPreview = trackToken.length() > 20
                ? trackToken.substring(0, 10) + "..." + trackToken.substring(trackToken.length() - 10)
                : trackToken;
            logCb.onLog("[Media-Req] POST " + MEDIA_URL + " format=" + formatName + " cipher=BF_CBC_STRIPE token=" + tokenPreview);
        }

        URL url = new URL(MEDIA_URL);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(15000);
        conn.setDoOutput(true);

        try (OutputStream os = conn.getOutputStream()) {
            os.write(payload.toString().getBytes(StandardCharsets.UTF_8));
        }

        int code = conn.getResponseCode();
        String respText;
        try {
            if (code >= 200 && code < 300) {
                respText = readStream(conn.getInputStream());
            } else {
                String errText = readStream(conn.getErrorStream());
                if (logCb != null) {
                    logCb.onLog("[Media-Err] HTTP " + code + " (" + formatName + ") | Body: " + errText);
                    for (Map.Entry<String, List<String>> h : conn.getHeaderFields().entrySet()) {
                        if (h.getKey() != null && h.getValue() != null) {
                            logCb.onLog("[Media-Hdr] " + h.getKey() + ": " + String.join(", ", h.getValue()));
                        }
                    }
                }
                throw new IllegalStateException("Media-API HTTP-Fehler (" + formatName + "): " + code + (errText.isEmpty() ? "" : (" (" + errText + ")")));
            }
        } finally {
            conn.disconnect();
        }

        if (logCb != null) {
            logCb.onLog("[Media-Resp] HTTP " + code + " (" + formatName + ") bytes=" + respText.length());
        }

        JSONObject resp = new JSONObject(respText);
        JSONArray dataArr = resp.optJSONArray("data");
        if (dataArr == null || dataArr.length() == 0) {
            if (logCb != null) {
                logCb.onLog("[Media-Err] Kein 'data'-Array in Antwort: " + respText);
            }
            throw new IllegalStateException("Media-API lieferte keine data-Einträge für " + formatName + ".");
        }

        JSONObject firstItem = dataArr.optJSONObject(0);
        if (firstItem == null) {
            throw new IllegalStateException("Media-API data[0] ist leer.");
        }

        JSONArray errorsArr = firstItem.optJSONArray("errors");
        if (errorsArr != null && errorsArr.length() > 0 && logCb != null) {
            logCb.onLog("[Media-Warn] data[0].errors=" + errorsArr.toString());
        }

        JSONArray mediaList = firstItem.optJSONArray("media");
        if (mediaList == null || mediaList.length() == 0) {
            if (logCb != null) {
                logCb.onLog("[Media-Err] Kein 'media'-Array in data[0]: " + firstItem.toString());
            }
            throw new IllegalStateException("Media-API lieferte keine media-Einträge für " + formatName + ".");
        }

        JSONObject firstMedia = mediaList.optJSONObject(0);
        if (firstMedia == null) {
            throw new IllegalStateException("Media-API media[0] ist leer.");
        }

        JSONArray sources = firstMedia.optJSONArray("sources");
        if (sources == null || sources.length() == 0) {
            if (logCb != null) {
                logCb.onLog("[Media-Err] Keine 'sources' in media[0]: " + firstMedia.toString());
            }
            throw new IllegalStateException("Media-API lieferte keine Stream-Sources für " + formatName + ".");
        }

        JSONObject firstSource = sources.optJSONObject(0);
        if (firstSource == null) {
            throw new IllegalStateException("Media-API sources[0] ist leer.");
        }

        String streamUrl = firstSource.optString("url", "");
        if (streamUrl.isEmpty()) {
            throw new IllegalStateException("Media-API lieferte eine leere Stream-URL für " + formatName + ".");
        }

        JSONObject cipherObj = firstMedia.optJSONObject("cipher");
        String cipherName = cipherObj != null ? cipherObj.optString("name", "") : "";
        boolean isEncrypted = "BF_CBC_STRIPE".equalsIgnoreCase(cipherName)
            || streamUrl.contains("/mobile/")
            || streamUrl.contains("/media/");

        if (logCb != null) {
            logCb.onLog("[Media-OK] format=" + formatName + " cipher=" + (cipherName.isEmpty() ? "none" : cipherName) + " encrypted=" + isEncrypted);
            logCb.onLog("[Media-OK] streamUrl=" + streamUrl);
        }

        return new StreamSource(streamUrl, isEncrypted, cipherName, formatName, mediaFormat);
    }

    public StreamSource resolveMediaSourceWithFallback(String trackToken, int preferredFormat, JSONObject song, LogCallback logCb) throws Exception {
        List<Integer> formatQueue = buildFormatOrder(preferredFormat, song, logCb);
        if (logCb != null) {
            List<String> names = new ArrayList<>();
            for (int f : formatQueue) {
                names.add(mapFormatNumberToName(f) + "(" + f + ")");
            }
            logCb.onLog("[Format] Versuch-Reihenfolge: " + String.join(" -> ", names));
        }

        Exception lastError = null;
        for (int fmt : formatQueue) {
            try {
                return resolveMediaSourceSingleFormat(trackToken, fmt, logCb);
            } catch (Exception ex) {
                lastError = ex;
                if (logCb != null) {
                    logCb.onLog("[Fallback] Format " + mapFormatNumberToName(fmt) + " fehlgeschlagen: " + ex.getMessage());
                }
            }
        }

        throw new IllegalStateException(
            "Kein verfügbares Stream-Format über Media-API erhalten." +
            (lastError != null ? " Letzter Fehler: " + lastError.getMessage() : "")
        );
    }

    public CollectionBatch fetchAlbumBatch(String albumId, String arl, LogCallback logCb) throws Exception {
        if (logCb != null) {
            logCb.onLog("[Album] Lade Album-Daten für albumId=" + albumId);
        }

        if (arl != null && !arl.trim().isEmpty() && !loggedIn) {
            initGwSession(arl, logCb);
        }

        JSONObject payload = new JSONObject();
        payload.put("alb_id", Long.parseLong(albumId));
        payload.put("lang", "de");
        payload.put("nb", 1000);
        payload.put("start", 0);

        JSONObject resp = callGwMethod("deezer.pageAlbum", payload, logCb);
        JSONObject errObj = resp.optJSONObject("error");
        if (errObj != null && errObj.length() > 0) {
            throw new IllegalStateException("GW-Fehler bei deezer.pageAlbum: " + errObj.toString());
        }

        JSONObject results = resp.optJSONObject("results");
        if (results == null) {
            throw new IllegalStateException("Keine results in deezer.pageAlbum erhalten.");
        }

        JSONObject info = results.optJSONObject("DATA");
        String albumTitle = info != null
            ? info.optString("ALB_TITLE", "Album_" + albumId)
            : ("Album_" + albumId);

        List<String> trackIds = new ArrayList<>();
        JSONObject songsObj = results.optJSONObject("SONGS");
        JSONArray dataArr = songsObj != null ? songsObj.optJSONArray("data") : null;
        if (dataArr != null) {
            for (int i = 0; i < dataArr.length(); i++) {
                JSONObject s = dataArr.optJSONObject(i);
                if (s != null) {
                    String sngId = s.optString("SNG_ID", "");
                    if (!sngId.isEmpty()) {
                        trackIds.add(sngId);
                    }
                }
            }
        }

        if (logCb != null) {
            logCb.onLog("[Album] Titel='" + albumTitle + "' | Tracks gefunden: " + trackIds.size());
        }

        return new CollectionBatch("album", albumId, albumTitle, trackIds);
    }

    public CollectionBatch fetchPlaylistBatch(String playlistId, String arl, LogCallback logCb) throws Exception {
        if (logCb != null) {
            logCb.onLog("[Playlist] Lade Playlist-Daten für playlistId=" + playlistId);
        }

        if (arl != null && !arl.trim().isEmpty() && !loggedIn) {
            initGwSession(arl, logCb);
        }

        JSONObject payload = new JSONObject();
        payload.put("playlist_id", Long.parseLong(playlistId));
        payload.put("lang", "de");
        payload.put("nb", 1000);
        payload.put("start", 0);

        JSONObject resp = callGwMethod("deezer.pagePlaylist", payload, logCb);
        JSONObject errObj = resp.optJSONObject("error");
        if (errObj != null && errObj.length() > 0) {
            throw new IllegalStateException("GW-Fehler bei deezer.pagePlaylist: " + errObj.toString());
        }

        JSONObject results = resp.optJSONObject("results");
        if (results == null) {
            throw new IllegalStateException("Keine results in deezer.pagePlaylist erhalten.");
        }

        JSONObject info = results.optJSONObject("DATA");
        String playlistTitle = info != null
            ? info.optString("TITLE", "Playlist_" + playlistId)
            : ("Playlist_" + playlistId);

        List<String> trackIds = new ArrayList<>();
        JSONObject songsObj = results.optJSONObject("SONGS");
        JSONArray dataArr = songsObj != null ? songsObj.optJSONArray("data") : null;
        if (dataArr != null) {
            for (int i = 0; i < dataArr.length(); i++) {
                JSONObject s = dataArr.optJSONObject(i);
                if (s != null) {
                    String sngId = s.optString("SNG_ID", "");
                    if (!sngId.isEmpty()) {
                        trackIds.add(sngId);
                    }
                }
            }
        }

        if (logCb != null) {
            logCb.onLog("[Playlist] Titel='" + playlistTitle + "' | Tracks gefunden: " + trackIds.size());
        }

        return new CollectionBatch("playlist", playlistId, playlistTitle, trackIds);
    }

    public TrackItem fetchTrackViaGw(String trackId, String arl, int mediaFormat, LogCallback logCb) throws Exception {
        if (logCb != null) {
            logCb.onLog("[Track] Starte fetchTrackViaGw für trackId=" + trackId + " gewünschtesFormat=" + mediaFormat + " (" + mapFormatNumberToName(mediaFormat) + ")");
        }

        if (arl != null && !arl.trim().isEmpty()) {
            boolean sessionOk = initGwSession(arl, logCb);
            if (logCb != null) {
                logCb.onLog("[Track] GW-Session aktiv: " + sessionOk);
            }
        } else if (logCb != null) {
            logCb.onLog("[Track] Warnung: Kein ARL eingegeben.");
        }

        JSONObject body = new JSONObject();
        body.put("sng_id", Long.parseLong(trackId));

        JSONObject gwResp = callGwMethod("deezer.pageTrack", body, logCb);
        JSONObject errObj = gwResp.optJSONObject("error");
        if (errObj != null && errObj.length() > 0) {
            throw new IllegalStateException("GW-Fehler bei deezer.pageTrack: " + errObj.toString());
        }

        JSONObject results = gwResp.optJSONObject("results");
        if (results == null) {
            throw new IllegalStateException("Keine results in deezer.pageTrack erhalten.");
        }

        JSONObject song = results.optJSONObject("DATA");
        if (song == null) {
            throw new IllegalStateException("Keine SONG-DATA in deezer.pageTrack erhalten.");
        }

        String id = song.optString("SNG_ID", trackId);
        String title = song.optString("SNG_TITLE", "Unbekannter Titel");
        String artist = song.optString("ART_NAME", "Unbekannter Interpret");
        String album = song.optString("ALB_TITLE", "Unbekanntes Album");
        String md5Origin = song.optString("MD5_ORIGIN", "");
        String mediaVersion = song.optString("MEDIA_VERSION", "");
        String trackToken = song.optString("TRACK_TOKEN", "");
        String coverUrl = buildCoverUrlFromSong(song);
        long filesizeMp3_320 = song.optLong("FILESIZE_MP3_320", -1L);
        long filesizeMp3_128 = song.optLong("FILESIZE_MP3_128", -1L);
        long filesizeFlac = song.optLong("FILESIZE_FLAC", -1L);

        if (logCb != null) {
            logCb.onLog("[Track] ID=" + id + " | Artist=" + artist + " | Title=" + title + " | Album=" + album);
            logCb.onLog("[Track] MD5_ORIGIN=" + (!md5Origin.isEmpty() ? md5Origin : "leer") + " | MEDIA_VERSION=" + mediaVersion);
            logCb.onLog("[Track] Sizes -> MP3_128=" + filesizeMp3_128 + ", MP3_320=" + filesizeMp3_320 + ", FLAC=" + filesizeFlac);
            logCb.onLog("[Track] TRACK_TOKEN vorhanden: " + (!trackToken.isEmpty()) + (trackToken.isEmpty() ? "" : " (len=" + trackToken.length() + ")"));
            if (!coverUrl.isEmpty()) {
                logCb.onLog("[Track] Cover-URL=" + coverUrl);
            }
        }

        StreamSource mediaSource = resolveMediaSourceWithFallback(trackToken, mediaFormat, song, logCb);
        TrackItem item = new TrackItem(id, title, artist, album, mediaSource.url, mediaSource.encrypted);
        return item;
    }

    public String fetchCoverUrlForTrack(String trackId, LogCallback logCb) {
        try {
            JSONObject body = new JSONObject();
            body.put("sng_id", Long.parseLong(trackId));
            JSONObject gwResp = callGwMethod("deezer.pageTrack", body, null);
            JSONObject results = gwResp.optJSONObject("results");
            JSONObject song = results != null ? results.optJSONObject("DATA") : null;
            return buildCoverUrlFromSong(song);
        } catch (Exception ex) {
            if (logCb != null) {
                logCb.onLog("[Cover] Konnte Cover-URL für Track " + trackId + " nicht ermitteln: " + ex.getMessage());
            }
            return "";
        }
    }
}
