package com.robert.dzHack;

import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

public final class AmazonDomExtractor {

    private static final Set<String> GENERIC_TITLES = new HashSet<>(Arrays.asList(
        "amazon music",
        "amazon.de",
        "amazon.com",
        "amazon",
        "prime music",
        "sign in",
        "top songs",
        "alben",
        "albums",
        "playlists"
    ));

    private static final Pattern BY_PATTERN = Pattern.compile(
        "^(.+?)\\s+(?:by|von)\\s+(.+)$",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern DESC_BY_PATTERN = Pattern.compile(
        "(?:by|von)\\s+([^.,\\n]+)",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern AMAZON_MUSIC_ORIGINAL_SUFFIX = Pattern.compile(
        "\\s*[(\\[\\-–—]?\\s*amazon music original[s]?\\s*[)\\]]?\\s*$",
        Pattern.CASE_INSENSITIVE
    );

    public static final class TrackEntry {
        public final String title;
        public final String artist;
        public final String album;
        public final String coverUrl;

        public TrackEntry(String title, String artist, String album, String coverUrl) {
            this.title = title != null ? stripAmazonMusicOriginal(title.trim()) : "";
            this.artist = artist != null ? artist.trim() : "";
            this.album = album != null ? album.trim() : "";
            this.coverUrl = (coverUrl != null && !coverUrl.trim().isEmpty()) ? coverUrl.trim() : null;
        }
    }

    public static final class ExtractionResult {
        public final String type;        // "track", "album", "playlist"
        public final String bundleTitle; // Album-/Playlist-/Track-Titel
        public final String title;
        public final String artist;
        public final String album;
        public final String coverUrl;
        public final String source;
        public final List<TrackEntry> tracks = new ArrayList<>();

        public ExtractionResult(String title, String artist, String album, String coverUrl) {
            this("track", title, title, artist, album, coverUrl, "webview-dom");
        }

        public ExtractionResult(String title, String artist, String album, String coverUrl, String source) {
            this("track", title, title, artist, album, coverUrl, source);
        }

        public ExtractionResult(
            String type,
            String bundleTitle,
            String title,
            String artist,
            String album,
            String coverUrl,
            String source
        ) {
            this.type = (type != null && !type.isEmpty()) ? type : "track";
            this.bundleTitle = bundleTitle != null ? bundleTitle.trim() : "";
            this.title = title != null ? title.trim() : "";
            this.artist = artist != null ? artist.trim() : "";
            this.album = album != null ? album.trim() : "";
            this.coverUrl = (coverUrl != null && !coverUrl.trim().isEmpty()) ? coverUrl.trim() : null;
            this.source = source;
        }

        public boolean isUsable() {
            String checkTitle = !bundleTitle.isEmpty() ? bundleTitle : title;
            if (!isGeneric(checkTitle) && !checkTitle.toLowerCase(Locale.ROOT).startsWith("amazon_")) {
                return true;
            }
            return !tracks.isEmpty();
        }
    }

    private static final long TIMEOUT_MS = 22000L;
    private static final long POLL_DELAY_MS = 600L;
    private static final int MAX_POLLS = 24;
    private static final int EARLY_COLLECTION_POLLS = 6;
    private static final int MAX_SCROLL_STEPS = 12;
    private static final int SHOT_WIDTH = 1080;
    private static final int SHOT_HEIGHT = 1920;

    private AmazonDomExtractor() {
    }

    private static boolean isGeneric(@Nullable String value) {
        if (value == null) {
            return true;
        }
        String norm = value.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
        if (norm.isEmpty()) {
            return true;
        }
        if (GENERIC_TITLES.contains(norm)) {
            return true;
        }
        return norm.contains("ähnliche künstler")
            || norm.contains("similar artists")
            || norm.contains("fans also bought");
    }

    private static String decodeHtmlEntities(@Nullable String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        return s
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">");
    }

    public static String stripAmazonMusicOriginal(@Nullable String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        return AMAZON_MUSIC_ORIGINAL_SUFFIX.matcher(s.trim()).replaceAll("").trim();
    }

    private static String stripAlbumSuffix(String s) {
        return s.replaceAll("\\s+(?:aus dem Album|from the album)\\s+.*$", "").trim();
    }

    private static String cleanArtist(String value) {
        return decodeHtmlEntities(value)
            .replaceAll("^(?:zusammengestellt von|curated by|von|by)\\s*:\\s*", "")
            .replaceAll("\\s+(?:aus dem Album|from the album|auf Amazon Music|on Amazon Music|bei Amazon Music)\\b.*$", "")
            .replaceAll("\\s*[-|–—]\\s*Amazon Music.*$", "")
            .trim();
    }

    private static String cleanAmazonSuffix(String s) {
        String cleaned = decodeHtmlEntities(s)
            .replaceAll("\\s+(?:on|auf|bei)\\s+Amazon Music.*$", "")
            .replaceAll("\\s*[-|–—]\\s*Amazon Music.*$", "")
            .replaceAll("^(?:Playlist|Wiedergabeliste|Album|EP|Compilation|Soundtrack|Song)\\s+", "")
            .trim();
        return stripAmazonMusicOriginal(cleaned);
    }

    private static String inferTypeFromUrl(@Nullable String url, String fallbackType) {
        if (url != null) {
            String lower = url.toLowerCase(Locale.ROOT);
            if (lower.contains("/playlists/") || lower.contains("/user-playlists/")) {
                return "playlist";
            }
            if (lower.contains("/albums/")) {
                return lower.contains("trackasin=") ? "track" : "album";
            }
            if (lower.contains("/tracks/")) {
                return "track";
            }
        }
        return (fallbackType != null && !fallbackType.isEmpty()) ? fallbackType : "track";
    }

    private static String extractTitleFromRawJson(@Nullable String json) {
        if (json == null || json.isEmpty()) return "";
        try {
            JSONObject obj = new JSONObject(json);
            String doc = cleanAmazonSuffix(obj.optString("docTitle", ""));
            return isGeneric(doc) ? "" : doc;
        } catch (Exception ignored) {
            return "";
        }
    }

    private static void applyOffscreenLayout(@NonNull WebView webView) {
        int wSpec = View.MeasureSpec.makeMeasureSpec(SHOT_WIDTH, View.MeasureSpec.EXACTLY);
        int hSpec = View.MeasureSpec.makeMeasureSpec(SHOT_HEIGHT, View.MeasureSpec.EXACTLY);
        webView.measure(wSpec, hSpec);
        webView.layout(0, 0, SHOT_WIDTH, SHOT_HEIGHT);
    }

    private static String formatScrollDiagnostics(@Nullable String json) {
        if (json == null || json.isEmpty()) {
            return "step=0 | keine Daten";
        }
        try {
            JSONObject obj = new JSONObject(json);
            JSONObject diag = obj.optJSONObject("scrollDiag");
            JSONArray tracks = obj.optJSONArray("tracks");
            int trackCount = tracks != null ? tracks.length() : 0;
            int step = obj.optInt("scrollStep", 0);

            if (diag == null) {
                return "step=" + step + " | tracks=" + trackCount + " | diag=null";
            }

            String picked = diag.optString("picked", "none");
            boolean moved = diag.optBoolean("moved", false);
            JSONArray candidates = diag.optJSONArray("candidates");
            List<String> parts = new ArrayList<>();
            if (candidates != null) {
                int limit = Math.min(candidates.length(), 6);
                for (int i = 0; i < limit; i++) {
                    JSONObject c = candidates.optJSONObject(i);
                    if (c == null) continue;
                    String label = c.optString("label", "?");
                    String ov = c.optString("overflowY", "?");
                    int shBefore = c.optInt("scrollHeight", 0);
                    int shAfter = c.optInt("scrollHeightAfter", shBefore);
                    int delta = c.optInt("delta", shBefore - c.optInt("clientHeight", 0));
                    int stBefore = c.optInt("scrollTopBefore", 0);
                    int stAfter = c.optInt("scrollTopAfter", stBefore);
                    parts.add(label + "[ov=" + ov + ",d=" + delta + ",sh=" + shBefore + "->" + shAfter
                        + ",st=" + stBefore + "->" + stAfter + "]");
                }
            }
            return "step=" + step
                + " | tracks=" + trackCount
                + " | picked=" + picked
                + " | moved=" + moved
                + (parts.isEmpty() ? "" : " | top=" + String.join(", ", parts));
        } catch (Exception e) {
            return "diagErr=" + e.getMessage();
        }
    }

    private static void emitTreeDiagnostics(@Nullable ExternalMusicResolver.LogCallback log, @Nullable String json) {
        if (log == null || json == null || json.isEmpty()) {
            return;
        }
        try {
            JSONObject obj = new JSONObject(json);
            JSONArray groups = obj.optJSONArray("listTree");
            if (groups == null || groups.length() == 0) {
                return;
            }
            int total = groups.length();
            for (int i = 0; i < total; i++) {
                JSONObject g = groups.optJSONObject(i);
                if (g == null) continue;
                int count = g.optInt("rowCount", 0);
                String path = g.optString("path", "");
                log.onLog("[AmazonDOM-TREE " + (i + 1) + "/" + total + "] rows=" + count + " | " + path);
            }
        } catch (Exception ignored) {
        }
    }

    private static void appendJsonLdTracks(
        @Nullable Object node,
        @NonNull Set<String> seenKeys,
        @NonNull List<TrackEntry> outTracks,
        @NonNull String fallbackArtist,
        @NonNull String fallbackAlbum,
        @Nullable String fallbackCover
    ) {
        if (node == null) return;
        if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                appendJsonLdTracks(arr.opt(i), seenKeys, outTracks, fallbackArtist, fallbackAlbum, fallbackCover);
            }
            return;
        }
        if (!(node instanceof JSONObject)) return;

        JSONObject obj = (JSONObject) node;
        if (obj.has("@graph")) {
            appendJsonLdTracks(obj.opt("@graph"), seenKeys, outTracks, fallbackArtist, fallbackAlbum, fallbackCover);
        }

        Object trackNode = obj.opt("track");
        if (trackNode instanceof JSONObject) {
            appendJsonLdTracks(
                ((JSONObject) trackNode).opt("itemListElement"),
                seenKeys,
                outTracks,
                fallbackArtist,
                fallbackAlbum,
                fallbackCover
            );
        } else if (trackNode instanceof JSONArray) {
            appendJsonLdTracks(trackNode, seenKeys, outTracks, fallbackArtist, fallbackAlbum, fallbackCover);
        }

        JSONArray list = obj.optJSONArray("itemListElement");
        if (list != null) {
            for (int i = 0; i < list.length(); i++) {
                Object entry = list.opt(i);
                JSONObject itemObj = null;
                if (entry instanceof JSONObject) {
                    JSONObject eo = (JSONObject) entry;
                    Object nested = eo.opt("item");
                    itemObj = (nested instanceof JSONObject) ? (JSONObject) nested : eo;
                }
                if (itemObj == null) continue;

                String title = cleanAmazonSuffix(itemObj.optString("name", "").trim());
                if (isGeneric(title)) continue;

                String artist = "";
                Object byArtist = itemObj.opt("byArtist");
                if (byArtist instanceof JSONObject) {
                    artist = ((JSONObject) byArtist).optString("name", "");
                } else if (byArtist instanceof JSONArray) {
                    JSONArray ba = (JSONArray) byArtist;
                    List<String> names = new ArrayList<>();
                    for (int k = 0; k < ba.length(); k++) {
                        Object b = ba.opt(k);
                        if (b instanceof JSONObject) {
                            String n = ((JSONObject) b).optString("name", "").trim();
                            if (!n.isEmpty()) names.add(n);
                        } else if (b instanceof String && !((String) b).trim().isEmpty()) {
                            names.add(((String) b).trim());
                        }
                    }
                    artist = String.join(", ", names);
                } else if (byArtist instanceof String) {
                    artist = (String) byArtist;
                }

                artist = cleanArtist(artist);
                if (artist.isEmpty()) artist = fallbackArtist;

                String album = fallbackAlbum;
                Object inAlbum = itemObj.opt("inAlbum");
                if (inAlbum instanceof JSONObject) {
                    String albName = decodeHtmlEntities(((JSONObject) inAlbum).optString("name", "").trim());
                    if (!albName.isEmpty()) album = albName;
                }

                String cover = fallbackCover;
                Object img = itemObj.opt("image");
                if (img instanceof String && !((String) img).trim().isEmpty()) {
                    cover = ((String) img).trim();
                }

                String key = (title + "|" + artist).toLowerCase(Locale.ROOT);
                if (seenKeys.add(key)) {
                    outTracks.add(new TrackEntry(title, artist, album, cover));
                }
            }
        }
    }

    private static ExtractionResult parseSnapshot(@Nullable String json, @Nullable String expectedType) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        try {
            JSONObject obj = new JSONObject(json);
            String finalUrl = obj.optString("finalUrl", "").trim();
            String type = inferTypeFromUrl(finalUrl, expectedType);

            String docTitle = obj.optString("docTitle", "").trim();
            String ogTitle = obj.optString("ogTitle", "").trim();
            String ogDesc = obj.optString("ogDesc", "").trim();
            String ogImage = obj.optString("ogImage", "").trim();
            String heading = obj.optString("heading", "").trim();
            String subheading = obj.optString("subheading", "").trim();
            String mediaTitle = obj.optString("mediaTitle", "").trim();
            String mediaArtist = obj.optString("mediaArtist", "").trim();
            String mediaAlbum = obj.optString("mediaAlbum", "").trim();
            String mediaArt = obj.optString("mediaArt", "").trim();

            String combinedRaw;
            if (!heading.isEmpty() && !subheading.isEmpty() && !isGeneric(heading)) {
                combinedRaw = heading + " von " + subheading;
            } else if (!ogTitle.isEmpty() && !isGeneric(ogTitle)) {
                combinedRaw = ogTitle;
            } else if (!docTitle.isEmpty() && !isGeneric(docTitle)) {
                combinedRaw = docTitle;
            } else if (!heading.isEmpty() && !isGeneric(heading)) {
                combinedRaw = heading;
            } else if (!mediaTitle.isEmpty() && !isGeneric(mediaTitle)) {
                combinedRaw = !mediaArtist.isEmpty() ? (mediaTitle + " von " + mediaArtist) : mediaTitle;
            } else {
                combinedRaw = "";
            }

            String text = cleanAmazonSuffix(combinedRaw);
            String title = null;
            String artist = null;

            Matcher byMatcher = BY_PATTERN.matcher(text);
            if (byMatcher.find()) {
                title = cleanAmazonSuffix(byMatcher.group(1).replaceAll("\\s+Song$", ""));
                artist = cleanArtist(stripAlbumSuffix(byMatcher.group(2)));
            } else {
                String[] seps = new String[]{" - ", " – ", " — ", " | "};
                for (String sep : seps) {
                    if (text.contains(sep)) {
                        String[] parts = text.split(Pattern.quote(sep), 2);
                        title = cleanAmazonSuffix(parts[0].replaceAll("\\s+Song$", ""));
                        artist = cleanArtist(stripAlbumSuffix(parts[1]));
                        break;
                    }
                }
            }

            if (title == null) {
                Matcher descMatcher = DESC_BY_PATTERN.matcher(ogDesc);
                if (descMatcher.find() && !text.isEmpty() && !isGeneric(text)) {
                    title = cleanAmazonSuffix(text.replaceAll("\\s+Song$", ""));
                    artist = cleanArtist(stripAlbumSuffix(descMatcher.group(1)));
                }
            }

            if (title == null || isGeneric(title)) {
                title = !isGeneric(heading)
                    ? cleanAmazonSuffix(heading)
                    : (!isGeneric(mediaTitle) ? cleanAmazonSuffix(mediaTitle) : null);
            }
            if ((title == null || isGeneric(title)) && !docTitle.isEmpty()) {
                String docClean = cleanAmazonSuffix(docTitle);
                if (!isGeneric(docClean)) {
                    title = docClean;
                }
            }
            if (artist == null || artist.isEmpty()) {
                artist = cleanArtist(!subheading.isEmpty() ? subheading : mediaArtist);
            }

            String cover = !mediaArt.isEmpty() ? mediaArt : (!ogImage.isEmpty() ? ogImage : null);
            String bundleTitle = (title != null && !isGeneric(title)) ? title : "";
            String albumName = "album".equals(type) ? bundleTitle : mediaAlbum;

            ExtractionResult res = new ExtractionResult(
                type,
                bundleTitle,
                bundleTitle,
                artist,
                albumName,
                cover,
                "webview-dom"
            );

            Set<String> seenKeys = new LinkedHashSet<>();

            JSONArray ldBlocks = obj.optJSONArray("ldJson");
            if (ldBlocks != null) {
                for (int i = 0; i < ldBlocks.length(); i++) {
                    String rawBlock = ldBlocks.optString(i, "").trim();
                    if (rawBlock.isEmpty()) continue;
                    try {
                        if (rawBlock.startsWith("[")) {
                            appendJsonLdTracks(new JSONArray(rawBlock), seenKeys, res.tracks, res.artist, albumName, cover);
                        } else {
                            appendJsonLdTracks(new JSONObject(rawBlock), seenKeys, res.tracks, res.artist, albumName, cover);
                        }
                    } catch (Exception ignored) {
                    }
                }
            }

            JSONArray rawTracks = obj.optJSONArray("tracks");
            if (rawTracks != null) {
                for (int i = 0; i < rawTracks.length(); i++) {
                    JSONObject item = rawTracks.optJSONObject(i);
                    if (item == null) continue;
                    String tTitle = cleanAmazonSuffix(item.optString("title", "").trim());
                    String tArtist = cleanArtist(item.optString("artist", "").trim());
                    String tAlbum = decodeHtmlEntities(item.optString("album", "").trim());
                    if (tArtist.isEmpty()) tArtist = res.artist;
                    if (tAlbum.isEmpty()) tAlbum = albumName;
                    if (isGeneric(tTitle)) continue;

                    String key = (tTitle + "|" + tArtist).toLowerCase(Locale.ROOT);
                    if (seenKeys.add(key)) {
                        res.tracks.add(new TrackEntry(tTitle, tArtist, tAlbum, cover));
                    }
                }
            }

            if ("track".equals(type) && res.tracks.isEmpty() && !bundleTitle.isEmpty()) {
                res.tracks.add(new TrackEntry(bundleTitle, res.artist, albumName, cover));
            }

            return res.isUsable() ? res : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    @Nullable
    public static ExtractionResult extractBlocking(
        @NonNull Context context,
        @NonNull String url,
        @Nullable ExternalMusicResolver.LogCallback log
    ) {
        return extractBlocking(context, url, "track", log);
    }

    @Nullable
    public static ExtractionResult extractBlocking(
        @NonNull Context context,
        @NonNull String url,
        @NonNull String expectedType,
        @Nullable ExternalMusicResolver.LogCallback log
    ) {
        final Context appContext = context.getApplicationContext();
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean finished = new AtomicBoolean(false);
        final AtomicBoolean treeLogged = new AtomicBoolean(false);
        final AtomicReference<ExtractionResult> resultRef = new AtomicReference<>(null);
        final AtomicReference<String> lastScrollDiagRef = new AtomicReference<>("");
        final AtomicReference<String> lastSnapshotJsonRef = new AtomicReference<>("");
        final Handler mainHandler = new Handler(Looper.getMainLooper());
        final WebView[] viewHolder = new WebView[1];
        final String normalizedType = inferTypeFromUrl(url, expectedType);
        final boolean expectCollection = "album".equals(normalizedType) || "playlist".equals(normalizedType);

        final Runnable cleanup = () -> {
            WebView wv = viewHolder[0];
            viewHolder[0] = null;
            if (wv != null) {
                try {
                    wv.stopLoading();
                } catch (Exception ignored) {
                }
                try {
                    wv.removeJavascriptInterface("DzExtractor");
                } catch (Exception ignored) {
                }
                try {
                    wv.loadUrl("about:blank");
                } catch (Exception ignored) {
                }
                try {
                    wv.destroy();
                } catch (Exception ignored) {
                }
            }
        };

        final Runnable finishOnce = () -> {
            if (finished.compareAndSet(false, true)) {
                mainHandler.removeCallbacksAndMessages(null);
                mainHandler.post(cleanup);
                latch.countDown();
            }
        };

        mainHandler.post(() -> {
            if (finished.get()) {
                return;
            }
            try {
                WebView webView = new WebView(appContext);
                viewHolder[0] = webView;
                applyOffscreenLayout(webView);

                CookieManager cookies = CookieManager.getInstance();
                cookies.setAcceptCookie(true);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    cookies.setAcceptThirdPartyCookies(webView, true);
                }
                cookies.flush();

                WebSettings settings = webView.getSettings();
                settings.setJavaScriptEnabled(true);
                settings.setDomStorageEnabled(true);
                settings.setDatabaseEnabled(true);
                settings.setLoadsImagesAutomatically(false);
                settings.setBlockNetworkImage(true);
                settings.setCacheMode(WebSettings.LOAD_DEFAULT);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
                }
                settings.setUserAgentString(
                    "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 "
                        + "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
                );

                webView.addJavascriptInterface(new Object() {
                    @JavascriptInterface
                    public void onDomSnapshot(String jsonPayload) {
                        if (finished.get() || jsonPayload == null || jsonPayload.isEmpty()) {
                            return;
                        }
                        lastSnapshotJsonRef.set(jsonPayload);
                        ExtractionResult parsed = parseSnapshot(jsonPayload, normalizedType);
                        if (parsed != null && parsed.isUsable()) {
                            resultRef.set(parsed);
                            if (!expectCollection) {
                                finishOnce.run();
                            }
                        }
                    }
                }, "DzExtractor");

                final int[] pollCount = new int[]{0};
                final int[] scrollStep = new int[]{0};
                final int[] lastTrackCount = new int[]{0};
                final int[] unchangedScrolls = new int[]{0};

                final Runnable[] pollHolder = new Runnable[1];
                pollHolder[0] = new Runnable() {
                    @Override
                    public void run() {
                        if (finished.get() || viewHolder[0] == null) {
                            return;
                        }
                        pollCount[0]++;
                        boolean doScroll = expectCollection && pollCount[0] >= EARLY_COLLECTION_POLLS;
                        if (doScroll) {
                            scrollStep[0]++;
                        }
                        boolean includeTree = expectCollection && doScroll && treeLogged.compareAndSet(false, true);
                        String js = buildExtractionJs(doScroll, scrollStep[0], includeTree);
                        viewHolder[0].evaluateJavascript(js, value -> {
                            if (finished.get()) {
                                return;
                            }
                            String unwrapped = unwrapJsString(value);
                            if (unwrapped != null && !unwrapped.isEmpty() && !"null".equals(unwrapped)) {
                                lastSnapshotJsonRef.set(unwrapped);
                                if (log != null && includeTree) {
                                    emitTreeDiagnostics(log, unwrapped);
                                }
                                if (log != null && doScroll) {
                                    String diagLine = formatScrollDiagnostics(unwrapped);
                                    if (!diagLine.equals(lastScrollDiagRef.getAndSet(diagLine))) {
                                        log.onLog("[AmazonDOM-SCROLL] " + diagLine);
                                    }
                                }
                            }
                            ExtractionResult direct = parseSnapshot(unwrapped, normalizedType);
                            if (direct != null && direct.isUsable()) {
                                resultRef.set(direct);
                                if (!expectCollection) {
                                    finishOnce.run();
                                    return;
                                }
                                int curTracks = direct.tracks.size();
                                if (curTracks > lastTrackCount[0]) {
                                    lastTrackCount[0] = curTracks;
                                    unchangedScrolls[0] = 0;
                                } else if (doScroll) {
                                    unchangedScrolls[0]++;
                                }
                                if (scrollStep[0] >= MAX_SCROLL_STEPS
                                    || (unchangedScrolls[0] >= 3 && curTracks > 0)
                                    || pollCount[0] >= MAX_POLLS) {
                                    finishOnce.run();
                                    return;
                                }
                            } else if (expectCollection && pollCount[0] >= 8) {
                                String fallbackTitle = extractTitleFromRawJson(lastSnapshotJsonRef.get());
                                if (!fallbackTitle.isEmpty()) {
                                    resultRef.set(new ExtractionResult(
                                        normalizedType, fallbackTitle, fallbackTitle, "", "", null, "webview-doctitle"
                                    ));
                                    finishOnce.run();
                                    return;
                                }
                            }
                            if (pollCount[0] < MAX_POLLS) {
                                mainHandler.postDelayed(pollHolder[0], POLL_DELAY_MS);
                            } else {
                                finishOnce.run();
                            }
                        });
                    }
                };

                webView.setWebViewClient(new WebViewClient() {
                    @Override
                    public void onPageFinished(WebView view, String loadedUrl) {
                        super.onPageFinished(view, loadedUrl);
                        if (finished.get()) {
                            return;
                        }
                        applyOffscreenLayout(view);
                        mainHandler.removeCallbacks(pollHolder[0]);
                        mainHandler.postDelayed(pollHolder[0], 600L);
                    }

                    @Override
                    public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                        if (shouldBlockRequest(request)) {
                            return new WebResourceResponse(
                                "text/plain",
                                "utf-8",
                                new ByteArrayInputStream(new byte[0])
                            );
                        }
                        return super.shouldInterceptRequest(view, request);
                    }

                    @Override
                    public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                        if (request != null && request.isForMainFrame() && log != null && error != null) {
                            log.onLog("[AmazonDOM] MainFrame-Fehler: " + error.getDescription());
                        }
                    }

                    @Override
                    public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                        if (log != null) {
                            log.onLog("[AmazonDOM] WebView-Renderer beendet, breche ab.");
                        }
                        finishOnce.run();
                        return true;
                    }
                });

                mainHandler.postDelayed(() -> {
                    if (!finished.get()) {
                        if (log != null) {
                            log.onLog("[AmazonDOM] Timeout nach " + (TIMEOUT_MS / 1000L) + "s.");
                        }
                        finishOnce.run();
                    }
                }, TIMEOUT_MS);

                webView.loadUrl(url);
            } catch (Exception ex) {
                if (log != null) {
                    log.onLog("[AmazonDOM] Init-Fehler: " + ex.getMessage());
                }
                finishOnce.run();
            }
        });

        try {
            latch.await(TIMEOUT_MS + 3500L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            finishOnce.run();
        }

        ExtractionResult finalResult = resultRef.get();
        if (finalResult == null) {
            finalResult = parseSnapshot(lastSnapshotJsonRef.get(), normalizedType);
        }

        if (log != null) {
            if (finalResult != null && finalResult.isUsable()) {
                log.onLog("[AmazonDOM] Treffer (" + finalResult.source + ", type=" + finalResult.type
                    + ", tracks=" + finalResult.tracks.size() + "): '"
                    + finalResult.artist + "' - '" + finalResult.bundleTitle + "'");
            } else {
                log.onLog("[AmazonDOM] Keine verwertbaren DOM-Metadaten gefunden.");
            }
        }
        return finalResult;
    }

    private static boolean shouldBlockRequest(@Nullable WebResourceRequest request) {
        if (request == null || request.getUrl() == null) {
            return false;
        }
        String u = request.getUrl().toString().toLowerCase(Locale.ROOT);
        return u.contains("branch.io")
            || u.contains("metrics")
            || u.contains("telemetry")
            || u.contains("doubleclick");
    }

    private static String buildExtractionJs(boolean doScroll, int scrollStep, boolean includeTree) {
        return "(function(){"
            + "var btns=document.querySelectorAll('button,[role=\"button\"]');"
            + "for(var b=0;b<btns.length;b++){"
            + "  var bt=(btns[b].innerText||btns[b].textContent||'').trim().toLowerCase();"
            + "  if(bt==='akzeptieren'||bt==='accept'||bt==='accept all'||bt==='alle akzeptieren'||bt==='ablehnen'){"
            + "    try{btns[b].click();}catch(e){}"
            + "    break;"
            + "  }"
            + "}"
            + "function queryAllShadow(root,sel){"
            + "  var out=[]; var seen=new Set();"
            + "  function walk(node){"
            + "    if(!node||node.nodeType!==1)return;"
            + "    try{if(node.matches&&node.matches(sel)&&!seen.has(node)){seen.add(node);out.push(node);}}catch(e){}"
            + "    var ch=node.children||[];"
            + "    for(var i=0;i<ch.length;i++)walk(ch[i]);"
            + "    if(node.shadowRoot){"
            + "      var sc=node.shadowRoot.children||[];"
            + "      for(var j=0;j<sc.length;j++)walk(sc[j]);"
            + "    }"
            + "  }"
            + "  walk(root.body||root); return out;"
            + "}"
            + "function collectTexts(root){"
            + "  var out=[];"
            + "  function walk(n){"
            + "    if(!n)return;"
            + "    if(n.nodeType===3){var t=(n.textContent||'').replace(/\\s+/g,' ').trim();if(t)out.push(t);return;}"
            + "    if(n.nodeType===1){"
            + "      var tag=n.tagName.toLowerCase(); if(tag==='script'||tag==='style')return;"
            + "      for(var i=0;i<n.childNodes.length;i++)walk(n.childNodes[i]);"
            + "      if(n.shadowRoot){for(var j=0;j<n.shadowRoot.childNodes.length;j++)walk(n.shadowRoot.childNodes[j]);}"
            + "    }"
            + "  }"
            + "  walk(root); return out;"
            + "}"
            + "function labelEl(el,depth){"
            + "  if(!el)return 'unknown';"
            + "  if(el===document.scrollingElement||el===document.documentElement)return 'docScroll';"
            + "  var tag=el.tagName?el.tagName.toLowerCase():'node';"
            + "  var tid=(el.getAttribute&&el.getAttribute('data-testid'))||'';"
            + "  var id=el.id||'';"
            + "  var cls=(typeof el.className==='string'&&el.className.trim())?el.className.trim().split(/\\s+/)[0]:'';"
            + "  return tag+(id?'#'+id:(tid?'[tid='+tid+']':(cls?'.'+cls:'')))+(depth>0?'@s'+depth:'');"
            + "}"
            + "function findScrollCandidates(firstRow){"
            + "  var list=[]; var seen=new Set();"
            + "  var ancSet=new Set();"
            + "  var cur=firstRow?firstRow.parentElement:null; var hop=0;"
            + "  while(cur&&hop<10){ancSet.add(cur);cur=cur.parentElement;hop++;}"
            + "  function addEl(el,depth){"
            + "    if(!el||seen.has(el))return;"
            + "    seen.add(el);"
            + "    var sh=el.scrollHeight||0; var ch=el.clientHeight||0; var delta=sh-ch;"
            + "    var ov='visible';"
            + "    try{ov=(window.getComputedStyle(el).overflowY||'visible').toLowerCase();}catch(e){}"
            + "    var isDoc=(el===document.scrollingElement||el===document.documentElement);"
            + "    var canScroll=(delta>16)&&(ov==='auto'||ov==='scroll'||ov==='overlay'||isDoc);"
            + "    if(canScroll){"
            + "      list.push({el:el,depth:depth,isAnc:ancSet.has(el)?1:0,label:labelEl(el,depth),overflowY:ov,scrollHeight:sh,clientHeight:ch,delta:delta,scrollTopBefore:el.scrollTop||0});"
            + "    }"
            + "  }"
            + "  function walk(node,depth){"
            + "    if(!node||node.nodeType!==1)return;"
            + "    addEl(node,depth);"
            + "    var ch=node.children||[];"
            + "    for(var i=0;i<ch.length;i++)walk(ch[i],depth);"
            + "    if(node.shadowRoot){"
            + "      var sc=node.shadowRoot.children||[];"
            + "      for(var j=0;j<sc.length;j++)walk(sc[j],depth+1);"
            + "    }"
            + "  }"
            + "  if(document.body)walk(document.body,0);"
            + "  if(document.scrollingElement)addEl(document.scrollingElement,0);"
            + "  list.sort(function(a,b){"
            + "    if(b.delta!==a.delta)return b.delta-a.delta;"
            + "    return b.isAnc-a.isAnc;"
            + "  });"
            + "  return list.slice(0,8);"
            + "}"
            + "function buildListTree(rows){"
            + "  var map={}; var order=[];"
            + "  for(var i=0;i<rows.length;i++){"
            + "    var el=rows[i]; var chain=[]; var hop=0;"
            + "    while(el&&hop<10){"
            + "      var sh=el.scrollHeight||0; var ch=el.clientHeight||0; var d=sh-ch;"
            + "      var ov='visible';"
            + "      try{ov=(window.getComputedStyle(el).overflowY||'visible').toLowerCase();}catch(e){}"
            + "      var tag=labelEl(el,0);"
            + "      if(d>16||ov==='auto'||ov==='scroll'||ov==='overlay'||hop<3){"
            + "        chain.unshift(tag+(d>16?'('+ov+',d='+d+')':''));"
            + "      }"
            + "      el=el.parentElement||null; hop++;"
            + "    }"
            + "    var key=chain.join(' > ');"
            + "    if(!map[key]){map[key]={path:key,rowCount:0};order.push(key);}"
            + "    map[key].rowCount++;"
            + "  }"
            + "  return order.slice(0,8).map(function(k){return map[k];});"
            + "}"
            + "var ldJson=[];"
            + "var ldEls=document.querySelectorAll('script[type=\"application/ld+json\"]');"
            + "for(var l=0;l<ldEls.length;l++){"
            + "  var lt=(ldEls[l].textContent||'').trim();"
            + "  if(lt)ldJson.push(lt);"
            + "}"
            + "var docTitle=document.title||'';"
            + "var ogTitle=(document.querySelector('meta[property=\"og:title\"]')||{}).content||'';"
            + "var ogDesc=(document.querySelector('meta[property=\"og:description\"]')||{}).content||'';"
            + "var ogImage=(document.querySelector('meta[property=\"og:image\"]')||{}).content||'';"
            + "var headerEl=queryAllShadow(document,'music-detail-header')[0]||document.querySelector('[data-testid=\"PageHeaderMetadata_Headline\"],h1');"
            + "var heading=(headerEl&&(headerEl.getAttribute('aria-label')||headerEl.getAttribute('headline')||headerEl.getAttribute('label')))||(headerEl?(headerEl.textContent||'').trim():'');"
            + "var artistLink=queryAllShadow(document,'music-link[kind=\"artist\"],a[href*=\"/artists/\"]')[0];"
            + "var subheading=(headerEl&&(headerEl.getAttribute('primary-text')||headerEl.getAttribute('subhead')))||(artistLink?(artistLink.getAttribute('aria-label')||artistLink.textContent||'').trim():'')||'';"
            + "var ms=(navigator.mediaSession&&navigator.mediaSession.metadata)?navigator.mediaSession.metadata:null;"
            + "var mediaTitle=ms?(ms.title||''):'';"
            + "var mediaArtist=ms?(ms.artist||''):'';"
            + "var mediaAlbum=ms?(ms.album||''):'';"
            + "var mediaArt=(ms&&ms.artwork&&ms.artwork.length)?(ms.artwork[0].src||''):'';"
            + "var rows=queryAllShadow(document,'.WpZvFa_selectionRow,[data-testid=\"ListItem\"],music-horizontal-item,music-image-row,[data-testid*=\"track-row\"],[role=\"row\"]');"
            + "var listTree=" + (includeTree ? "buildListTree(rows)" : "[]") + ";"
            + "var tracks=[]; var seen={};"
            + "for(var r=0;r<rows.length;r++){"
            + "  var row=rows[r];"
            + "  var btn=row.matches&&row.matches('[data-testid=\"ListItem\"]')?row:(row.querySelector?row.querySelector('[data-testid=\"ListItem\"]'):null);"
            + "  var tDiv=row.querySelector?row.querySelector('div[dir=\"auto\"][aria-label]'):null;"
            + "  var aLink=row.querySelector?row.querySelector('a[href*=\"/artists/\"]'):null;"
            + "  var ctxBtn=row.querySelector?row.querySelector('button[data-testid=\"IconButton,PlaylistTrack_ContextMenu\"]'):null;"
            + "  var tEl=queryAllShadow(row,'music-link[kind=\"title\"],[data-testid*=\"title\"],a[href*=\"/tracks/\"]')[0];"
            + "  var aEls=queryAllShadow(row,'music-link[kind=\"artist\"],a[href*=\"/artists/\"],[data-testid*=\"artist\"]');"
            + "  var alEl=queryAllShadow(row,'music-link[kind=\"album\"],a[href*=\"/albums/\"]')[0];"
            + "  var title=((tDiv&&(tDiv.getAttribute('aria-label')||tDiv.textContent))||row.getAttribute('primary-text')||row.getAttribute('label')||(tEl?(tEl.textContent||''):'')||'').replace(/\\s+/g,' ').trim();"
            + "  var artist=((aLink&&(aLink.getAttribute('aria-label')||aLink.textContent))||row.getAttribute('secondary-text')||row.getAttribute('artist-name')||aEls.map(function(e){return (e.getAttribute('aria-label')||e.textContent||'').trim();}).filter(Boolean).join(', ')||'').replace(/\\s+/g,' ').trim();"
            + "  var album=(row.getAttribute('tertiary-text')||(alEl?(alEl.textContent||''):'')||'').replace(/\\s+/g,' ').trim();"
            + "  var asin=ctxBtn&&ctxBtn.id?ctxBtn.id:'';"
            + "  if((!title||!artist)&&btn){"
            + "    var bAria=btn.getAttribute('aria-label')||'';"
            + "    var mBtn=bAria.match(/^(.+?)\\s+(?:von|by)\\s+(.+)$/i);"
            + "    if(mBtn){if(!title)title=mBtn[1].trim();if(!artist)artist=mBtn[2].trim();}"
            + "  }"
            + "  if(!artist){"
            + "    var aria=row.getAttribute('aria-label')||'';"
            + "    var mAria=aria.match(/^(.+?)\\s+(?:von|by)\\s+(.+)$/i);"
            + "    if(mAria){if(!title)title=mAria[1].trim();artist=mAria[2].trim();}"
            + "  }"
            + "  if(!artist){"
            + "    var toks=collectTexts(row).filter(function(t){return t!==title&&!/^\\d{1,3}$/.test(t)&&!/^\\d{1,2}:\\d{2}(:\\d{2})?$/.test(t);});"
            + "    if(toks.length>=1)artist=toks[0];"
            + "  }"
            + "  if(title&&title.length<=140){"
            + "    var k=(title+'|'+artist).toLowerCase();"
            + "    if(!seen[k]){seen[k]=1;tracks.push({title:title,artist:artist,album:album,asin:asin});}"
            + "  }"
            + "}"
            + "if(tracks.length===0){"
            + "  var tLinks=queryAllShadow(document,'a[href*=\"/tracks/\"]');"
            + "  for(var tl=0;tl<tLinks.length;tl++){"
            + "    var aEl=tLinks[tl];"
            + "    var tTitle=(aEl.getAttribute('aria-label')||aEl.textContent||'').replace(/\\s+/g,' ').trim();"
            + "    var tArtist='';"
            + "    var m=tTitle.match(/^(.+?)\\s+(?:von|by)\\s+(.+)$/i);"
            + "    if(m){tTitle=m[1].trim();tArtist=m[2].trim();}"
            + "    if(tTitle&&tTitle.length<=140){"
            + "      var k2=(tTitle+'|'+tArtist).toLowerCase();"
            + "      if(!seen[k2]){seen[k2]=1;tracks.push({title:tTitle,artist:tArtist,album:''});}"
            + "    }"
            + "  }"
            + "}"
            + "var scrollDiag={picked:'none',moved:false,candidates:[]};"
            + (doScroll
                ? "try{"
                    + "  var cands=findScrollCandidates(rows[0]||null);"
                    + "  var stepPx=Math.max(800,window.innerHeight*1.2);"
                    + "  var pickedLabel='none'; var movedAny=false;"
                    + "  for(var ci=0;ci<cands.length;ci++){"
                    + "    var c=cands[ci]; var el=c.el; var before=el.scrollTop||0;"
                    + "    try{el.scrollTop=before+stepPx;}catch(e){}"
                    + "    var after=el.scrollTop||0;"
                    + "    var shAfter=el.scrollHeight||0;"
                    + "    if(!movedAny&&after>before+4){movedAny=true;pickedLabel=c.label;}"
                    + "    scrollDiag.candidates.push({"
                    + "      label:c.label,overflowY:c.overflowY,scrollHeight:c.scrollHeight,scrollHeightAfter:shAfter,"
                    + "      clientHeight:c.clientHeight,delta:c.delta,scrollTopBefore:before,scrollTopAfter:after"
                    + "    });"
                    + "  }"
                    + "  if(!movedAny){"
                    + "    var anchor=rows[rows.length-1]||null;"
                    + "    if(anchor&&anchor.scrollIntoView){anchor.scrollIntoView({block:'end'});}"
                    + "    var wBefore=window.scrollY||0;"
                    + "    window.scrollBy(0,stepPx);"
                    + "    if((window.scrollY||0)>wBefore+4){movedAny=true;pickedLabel='window';}"
                    + "  }"
                    + "  scrollDiag.picked=pickedLabel; scrollDiag.moved=movedAny;"
                    + "}catch(e){scrollDiag.error=String(e);}"
                : "")
            + "var res=JSON.stringify({"
            + "  finalUrl:location.href,"
            + "  docTitle:docTitle,"
            + "  ogTitle:ogTitle,"
            + "  ogDesc:ogDesc,"
            + "  ogImage:ogImage,"
            + "  heading:heading,"
            + "  subheading:subheading,"
            + "  mediaTitle:mediaTitle,"
            + "  mediaArtist:mediaArtist,"
            + "  mediaAlbum:mediaAlbum,"
            + "  mediaArt:mediaArt,"
            + "  scrollStep:" + scrollStep + ","
            + "  scrollDiag:scrollDiag,"
            + "  listTree:listTree,"
            + "  ldJson:ldJson,"
            + "  tracks:tracks"
            + "});"
            + "if(window.DzExtractor&&window.DzExtractor.onDomSnapshot){window.DzExtractor.onDomSnapshot(res);}"
            + "return res;"
            + "})()";
    }

    @Nullable
    private static String unwrapJsString(@Nullable String raw) {
        if (raw == null || raw.isEmpty() || "null".equals(raw)) {
            return null;
        }
        try {
            if (raw.startsWith("\"") && raw.endsWith("\"") && raw.length() >= 2) {
                return new JSONObject("{\"v\":" + raw + "}").optString("v", "");
            }
            return raw;
        } catch (Exception ignored) {
            return raw;
        }
    }
}
