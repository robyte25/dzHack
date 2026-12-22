package com.robert.dzHack;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.MediaStore;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.documentfile.provider.DocumentFile;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;

public class DownloadForegroundService extends Service {

    public static final String ACTION_ENQUEUE = "com.robert.dzHack.action.ENQUEUE";
    public static final String ACTION_CANCEL = "com.robert.dzHack.action.CANCEL";
    public static final String EXTRA_URL = "extra_url";
    public static final String EXTRA_ARL = "extra_arl";
    public static final String EXTRA_LANG = "extra_lang";
    public static final String EXTRA_TREE_URI = "extra_tree_uri";
    public static final String EXTRA_MAX_CONCURRENT = "extra_max_concurrent";
    public static final String EXTRA_SELECTED_TRACKS_JSON = "extra_selected_tracks_json";

    private static final String PREFS_NAME = "dzHack_prefs";
    private static final String DEFAULT_SUBDIR = "dzHack";
    private static final String NOTIF_CHANNEL_ID = "dzhack_downloads";
    private static final int NOTIF_ID_DOWNLOAD = 1001;
    private static final int MAX_RETRIES = 3;
    private static final int MAX_LOG_BUFFER = 80;

    public interface Listener {
        void onLog(String message);
        void onStatus(String title, int percent, String eta, boolean running);
        void onQueueChanged(int pendingCount);
    }

    public static final class QueueJob {
        public final String url;
        public final String arl;
        public final String lang;
        public final String treeUri;
        public final int maxConcurrent;
        @Nullable public final String selectedTracksJson;

        public QueueJob(String url, String arl, String lang, String treeUri) {
            this(url, arl, lang, treeUri, 2, null);
        }

        public QueueJob(
            String url,
            String arl,
            String lang,
            String treeUri,
            int maxConcurrent,
            @Nullable String selectedTracksJson
        ) {
            this.url = url;
            this.arl = arl;
            this.lang = lang;
            this.treeUri = treeUri;
            this.maxConcurrent = Math.max(1, Math.min(6, maxConcurrent));
            this.selectedTracksJson = selectedTracksJson;
        }
    }

    private static final class DownloadTrackSpec {
        final String id;
        final String title;
        final String artist;
        final String album;
        final String streamUrl;
        final boolean encrypted;

        DownloadTrackSpec(String id, String title, String artist, String album, String streamUrl, boolean encrypted) {
            this.id = id;
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.streamUrl = streamUrl;
            this.encrypted = encrypted;
        }

        static DownloadTrackSpec fromTrackItem(TrackItem item, @Nullable String overrideTitle, @Nullable String overrideArtist, @Nullable String overrideAlbum) {
            String t = (overrideTitle != null && !overrideTitle.isEmpty()) ? overrideTitle : item.title;
            String ar = (overrideArtist != null && !overrideArtist.isEmpty()) ? overrideArtist : item.artist;
            String al = (overrideAlbum != null && !overrideAlbum.isEmpty()) ? overrideAlbum : item.album;
            boolean enc = false;
            try {
                Field f = item.getClass().getField("encrypted");
                Object v = f.get(item);
                if (v instanceof Boolean) {
                    enc = (Boolean) v;
                }
            } catch (Exception ignored) {
            }
            if (!enc && item.streamUrl != null && item.streamUrl.contains("dzcdn.net")) {
                enc = true;
            }
            return new DownloadTrackSpec(String.valueOf(item.id), t, ar, al, item.streamUrl, enc);
        }
    }

    public final class LocalBinder extends Binder {
        public DownloadForegroundService getService() {
            return DownloadForegroundService.this;
        }
    }

    private final IBinder binder = new LocalBinder();
    private final ConcurrentLinkedQueue<QueueJob> queue = new ConcurrentLinkedQueue<>();
    private final ArrayDeque<String> logBuffer = new ArrayDeque<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final DeezerClient deezerClient = new DeezerClient();
    private final Set<HttpURLConnection> activeConnections = Collections.newSetFromMap(new ConcurrentHashMap<>());

    private volatile Listener listener;
    private volatile boolean processing = false;
    private volatile boolean cancelRequested = false;
    private volatile File activePartialFile = null;
    private volatile Uri activePartialUri = null;
    private volatile String currentLang = "de";
    private volatile String currentTreeUri = "";
    private volatile long lastNotifUpdateMs = 0L;
    private volatile double averageTrackDownloadSec = -1.0;

    private PowerManager.WakeLock wakeLock;

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        acquireWakeLock();
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        if (intent != null) {
            String action = intent.getAction();
            if (ACTION_CANCEL.equals(action)) {
                cancelAllAndStop();
                return START_NOT_STICKY;
            }
            if (ACTION_ENQUEUE.equals(action)) {
                String url = intent.getStringExtra(EXTRA_URL);
                if (url != null && !url.trim().isEmpty()) {
                    SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
                    String arl = intent.getStringExtra(EXTRA_ARL);
                    if (arl == null) {
                        arl = prefs.getString("arl_token", "");
                    }
                    String lang = intent.getStringExtra(EXTRA_LANG);
                    if (lang == null) {
                        lang = prefs.getString("app_lang", "de");
                    }
                    String treeUri = intent.getStringExtra(EXTRA_TREE_URI);
                    if (treeUri == null || treeUri.isEmpty()) {
                        treeUri = prefs.getString("download_tree_uri", "");
                    }
                    int maxConc = intent.getIntExtra(EXTRA_MAX_CONCURRENT, prefs.getInt("max_concurrent_downloads", 2));
                    String selectedJson = intent.getStringExtra(EXTRA_SELECTED_TRACKS_JSON);
                    currentLang = "en".equals(lang) ? "en" : "de";
                    promoteToForeground(tr(currentLang, "Warteschlange aktiv...", "Queue active..."), 0, false);
                    enqueueJob(new QueueJob(url.trim(), arl, currentLang, treeUri, maxConc, selectedJson));
                }
            }
        }
        return START_STICKY;
    }

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
        if (listener != null) {
            synchronized (logBuffer) {
                for (String line : logBuffer) {
                    listener.onLog(line);
                }
            }
        }
        notifyQueueChanged();
    }

    public boolean isRunning() {
        return processing || !queue.isEmpty();
    }

    public int getQueueSize() {
        return queue.size();
    }

    public void enqueueJob(QueueJob job) {
        cancelRequested = false;
        queue.offer(job);
        notifyQueueChanged();
        emitLog(tr(job.lang, "[Queue] Hinzugefügt (" + queue.size() + " wartend): " + job.url,
            "[Queue] Enqueued (" + queue.size() + " pending): " + job.url));
        promoteToForeground(tr(job.lang, "Warteschlange aktiv...", "Queue active..."), 0, false);
        drainQueueIfIdle();
    }

    public void cancelAllAndStop() {
        cancelRequested = true;
        queue.clear();
        notifyQueueChanged();
        emitLog(tr(currentLang, "[Abbruch] Warteschlange geleert & Download gestoppt.",
            "[Cancel] Queue cleared & download stopped."));

        for (HttpURLConnection conn : activeConnections) {
            try {
                conn.disconnect();
            } catch (Exception ignored) {
            }
        }
        activeConnections.clear();
        deletePartialQuietly(activePartialFile, activePartialUri);

        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.cancel(NOTIF_ID_DOWNLOAD);
        }
        stopForegroundCompat(true);
        stopSelf();
    }

    private void drainQueueIfIdle() {
        if (processing) {
            return;
        }
        processing = true;
        worker.execute(() -> {
            try {
                while (!cancelRequested) {
                    QueueJob job = queue.poll();
                    if (job == null) {
                        break;
                    }
                    currentLang = "en".equals(job.lang) ? "en" : "de";
                    String prefTree = getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getString("download_tree_uri", "");
                    currentTreeUri = (job.treeUri != null && !job.treeUri.isEmpty()) ? job.treeUri : (prefTree != null ? prefTree : "");
                    notifyQueueChanged();
                    processSingleJob(job);
                }
            } finally {
                processing = false;
                notifyQueueChanged();
                if (!cancelRequested) {
                    String doneTitle = tr(currentLang, "Downloads abgeschlossen", "Downloads complete");
                    Notification doneNotif = buildNotification(doneTitle, 100, true);
                    stopForegroundCompat(false);
                    NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                    if (nm != null) {
                        nm.notify(NOTIF_ID_DOWNLOAD, doneNotif);
                    }
                    emitStatus(tr(currentLang, "Fertig", "Done"), 100, "0s", false);
                    stopSelf();
                }
            }
        });
    }

    private Set<Integer> parseSelectedIndices(@Nullable String json) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        Set<Integer> set = new HashSet<>();
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj != null) {
                    set.add(obj.optInt("index", -1));
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        return set;
    }

    private void runParallelCollection(
        int total,
        int maxConcurrent,
        String subFolderName,
        DocumentFile safDir,
        ParallelTaskRunner runner
    ) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, Math.min(6, maxConcurrent)));
        AtomicInteger completedCount = new AtomicInteger(0);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < total && !cancelRequested; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> {
                    if (cancelRequested) return;
                    try {
                        runner.run(idx, safDir, subFolderName);
                    } catch (Exception ex) {
                        emitLog("[Parallel-Warnung] Track " + (idx + 1) + ": " + ex.getMessage());
                    } finally {
                        int done = completedCount.incrementAndGet();
                        int pct = (done * 100) / Math.max(1, total);
                        emitStatus("Track " + done + "/" + total, pct, "--", true);
                        promoteToForeground(subFolderName, pct, false);
                    }
                }));
            }
            for (Future<?> f : futures) {
                if (cancelRequested) {
                    f.cancel(true);
                    continue;
                }
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @FunctionalInterface
    private interface ParallelTaskRunner {
        void run(int index, DocumentFile safDir, String folderName) throws Exception;
    }

    private void processSingleJob(QueueJob job) {
        averageTrackDownloadSec = -1.0;
        lastNotifUpdateMs = 0L;
        emitLog("========================================");
        emitLog(tr(currentLang, "[Queue] Starte Job (parallel=" + job.maxConcurrent + "): " + job.url,
            "[Queue] Starting job (parallel=" + job.maxConcurrent + "): " + job.url));
        emitStatus(tr(currentLang, "Vorbereitung...", "Preparing..."), 0, "--", true);

        String arl = job.arl != null ? job.arl.replaceAll("[\\r\\n\\t\\s]+", "").trim() : "";

        try {
            if (SpotifyResolver.isSpotifyLink(job.url)) {
                processSpotifyJob(job, arl);
                return;
            }
            if (ExternalMusicResolver.isSupportedExternalLink(job.url)) {
                processExternalMusicJob(job, arl);
                return;
            }

            String resolvedUrl = ShortLinkResolver.resolve(job.url, this::emitLog);
            LinkParser.ParsedLink parsed = LinkParser.parse(resolvedUrl);
            emitLog("[Parser] type=" + parsed.type + " | id=" + parsed.id);

            if (parsed.type == null || parsed.id == null) {
                emitLog(tr(currentLang, "[Flow] Link nicht erkannt: " + resolvedUrl,
                    "[Flow] Link not recognized: " + resolvedUrl));
                return;
            }

            if (!arl.isEmpty()) {
                deezerClient.initGwSession(arl, this::emitLog);
            }

            List<String> trackIds;
            String subFolderName = null;
            DocumentFile safTargetDir;
            boolean isCollection = false;

            if ("track".equals(parsed.type)) {
                trackIds = Collections.singletonList(parsed.id);
                safTargetDir = resolveSafTargetFolder(null);
            } else if ("album".equals(parsed.type)) {
                isCollection = true;
                DeezerClient.CollectionBatch album = deezerClient.fetchAlbumBatch(parsed.id, arl, this::emitLog);
                trackIds = album.trackIds;
                subFolderName = sanitizeFolderName(album.title, "Album_" + album.id);
                safTargetDir = resolveSafTargetFolder(subFolderName);
            } else if ("playlist".equals(parsed.type)) {
                isCollection = true;
                DeezerClient.CollectionBatch playlist = deezerClient.fetchPlaylistBatch(parsed.id, arl, this::emitLog);
                trackIds = playlist.trackIds;
                subFolderName = sanitizeFolderName(playlist.title, "Playlist_" + playlist.id);
                safTargetDir = resolveSafTargetFolder(subFolderName);
            } else {
                emitLog(tr(currentLang, "[Flow] Typ nicht unterstützt: " + parsed.type,
                    "[Flow] Type not supported: " + parsed.type));
                return;
            }

            Set<Integer> selectedIndices = isCollection ? parseSelectedIndices(job.selectedTracksJson) : null;
            List<Integer> activeIndices = new ArrayList<>();
            for (int i = 0; i < trackIds.size(); i++) {
                if (selectedIndices == null || selectedIndices.contains(i + 1)) {
                    activeIndices.add(i);
                }
            }

            if (activeIndices.isEmpty()) {
                emitLog(tr(currentLang, "[Flow] Keine Tracks ausgewählt.", "[Flow] No tracks selected."));
                return;
            }

            int totalTracks = activeIndices.size();
            int mediaFormat = 3;
            Map<String, byte[]> coverCache = new ConcurrentHashMap<>();
            final String finalFolder = subFolderName;
            final boolean finalIsCollection = isCollection;

            runParallelCollection(activeIndices.size(), isCollection ? job.maxConcurrent : 1, subFolderName, safTargetDir,
                (pos, safDir, folderName) -> {
                    int i = activeIndices.get(pos);
                    String trackId = trackIds.get(i);
                    TrackItem item = fetchTrackWithRetry(trackId, arl, mediaFormat);
                    DownloadTrackSpec spec = DownloadTrackSpec.fromTrackItem(item, null, null, null);
                    String coverUrl = deezerClient.fetchCoverUrlForTrack(trackId, this::emitLog);
                    byte[] coverBytes = null;
                    if (coverUrl != null && !coverUrl.isEmpty()) {
                        coverBytes = coverCache.get(coverUrl);
                        if (coverBytes == null) {
                            coverBytes = deezerClient.downloadCoverBytes(coverUrl, this::emitLog);
                            if (coverBytes != null) {
                                coverCache.put(coverUrl, coverBytes);
                            }
                        }
                    }
                    File savedFile = downloadTrackWithRetry(spec, safDir, finalFolder, coverBytes, pos, totalTracks, finalIsCollection);
                    triggerMediaScan(savedFile);
                });
        } catch (InterruptedException ie) {
            deletePartialQuietly(activePartialFile, activePartialUri);
            emitLog(tr(currentLang, "[Abbruch] Job abgebrochen.", "[Cancel] Job cancelled."));
        } catch (Exception ex) {
            deletePartialQuietly(activePartialFile, activePartialUri);
            emitLog(tr(currentLang, "[Fehler] " + ex.getMessage(), "[Error] " + ex.getMessage()));
        }
    }

    private void processSpotifyJob(QueueJob job, String arl) throws Exception {
        SpotifyResolver.ResolvedBundle bundle = SpotifyResolver.resolve(job.url, this::emitLog);
        String folderName = sanitizeFolderName(bundle.title, "Spotify_" + bundle.id);

        if (!arl.isEmpty()) {
            deezerClient.initGwSession(arl, this::emitLog);
        }

        if ("playlist".equals(bundle.type)) {
            DocumentFile safDir = resolveSafTargetFolder(folderName);
            Set<Integer> selected = parseSelectedIndices(job.selectedTracksJson);
            List<SpotifyResolver.ResolvedTrack> chosen = new ArrayList<>();
            for (int i = 0; i < bundle.tracks.size(); i++) {
                if (selected == null || selected.contains(i + 1)) {
                    chosen.add(bundle.tracks.get(i));
                }
            }
            if (chosen.isEmpty()) return;
            Map<String, byte[]> coverCache = new ConcurrentHashMap<>();
            runParallelCollection(chosen.size(), job.maxConcurrent, folderName, safDir, (pos, dir, fn) -> {
                SpotifyResolver.ResolvedTrack st = chosen.get(pos);
                DeezerSearchHelper.SearchResult match = SpotifyResolver.matchTrackOnDeezer(st, this::emitLog);
                if (match == null) return;
                LinkParser.ParsedLink parsed = LinkParser.parse(match.url);
                if (parsed.id == null) return;
                TrackItem item = fetchTrackWithRetry(parsed.id, arl, 3);
                DownloadTrackSpec spec = DownloadTrackSpec.fromTrackItem(item, st.title, st.artist, bundle.title);
                String coverCandidate = (st.coverUrl != null && !st.coverUrl.isEmpty()) ? st.coverUrl : bundle.coverUrl;
                byte[] coverBytes = loadCoverWithSpotifyPriority(coverCandidate, parsed.id, coverCache);
                File savedFile = downloadTrackWithRetry(spec, dir, fn, coverBytes, pos, chosen.size(), true);
                triggerMediaScan(savedFile);
            });
            return;
        }

        if ("album".equals(bundle.type)) {
            String dzAlbumUrl = SpotifyResolver.matchAlbumOnDeezer(bundle, this::emitLog);
            if (dzAlbumUrl != null && !dzAlbumUrl.isEmpty()) {
                DeezerClient.CollectionBatch album = deezerClient.fetchAlbumBatch(
                    LinkParser.parse(dzAlbumUrl).id, arl, this::emitLog);
                String albumFolder = sanitizeFolderName(bundle.title, "Album_" + bundle.id);
                DocumentFile safDir = resolveSafTargetFolder(albumFolder);
                Set<Integer> selected = parseSelectedIndices(job.selectedTracksJson);
                List<String> chosenIds = new ArrayList<>();
                for (int i = 0; i < album.trackIds.size(); i++) {
                    if (selected == null || selected.contains(i + 1)) {
                        chosenIds.add(album.trackIds.get(i));
                    }
                }
                Map<String, byte[]> coverCache = new ConcurrentHashMap<>();
                runParallelCollection(chosenIds.size(), job.maxConcurrent, albumFolder, safDir, (pos, dir, fn) -> {
                    String trackId = chosenIds.get(pos);
                    TrackItem item = fetchTrackWithRetry(trackId, arl, 3);
                    DownloadTrackSpec spec = DownloadTrackSpec.fromTrackItem(item, null, null, bundle.title);
                    byte[] coverBytes = loadCoverWithSpotifyPriority(bundle.coverUrl, trackId, coverCache);
                    File savedFile = downloadTrackWithRetry(spec, dir, fn, coverBytes, pos, chosenIds.size(), true);
                    triggerMediaScan(savedFile);
                });
            }
            return;
        }

        SpotifyResolver.ResolvedTrack st = bundle.tracks.isEmpty()
            ? new SpotifyResolver.ResolvedTrack(bundle.title, "", "", bundle.coverUrl)
            : bundle.tracks.get(0);
        DeezerSearchHelper.SearchResult match = SpotifyResolver.matchTrackOnDeezer(st, this::emitLog);
        if (match != null) {
            LinkParser.ParsedLink parsed = LinkParser.parse(match.url);
            if (parsed.id != null) {
                TrackItem item = fetchTrackWithRetry(parsed.id, arl, 3);
                DownloadTrackSpec spec = DownloadTrackSpec.fromTrackItem(item, st.title, st.artist, st.album);
                DocumentFile safDir = resolveSafTargetFolder(null);
                Map<String, byte[]> coverCache = new HashMap<>();
                String coverCandidate = (st.coverUrl != null && !st.coverUrl.isEmpty()) ? st.coverUrl : bundle.coverUrl;
                byte[] coverBytes = loadCoverWithSpotifyPriority(coverCandidate, parsed.id, coverCache);
                File savedFile = downloadTrackWithRetry(spec, safDir, null, coverBytes, 0, 1, false);
                triggerMediaScan(savedFile);
            }
        }
    }

    private void processExternalMusicJob(QueueJob job, String arl) throws Exception {
        ExternalMusicResolver.ResolvedBundle bundle = ExternalMusicResolver.resolve(this, job.url, this::emitLog);
        String folderName = sanitizeFolderName(bundle.title, bundle.platform + "_" + bundle.id);

        if (!arl.isEmpty()) {
            deezerClient.initGwSession(arl, this::emitLog);
        }

        if ("playlist".equals(bundle.type)) {
            DocumentFile safDir = resolveSafTargetFolder(folderName);
            Set<Integer> selected = parseSelectedIndices(job.selectedTracksJson);
            List<ExternalMusicResolver.ResolvedTrack> chosen = new ArrayList<>();
            for (int i = 0; i < bundle.tracks.size(); i++) {
                if (selected == null || selected.contains(i + 1)) {
                    chosen.add(bundle.tracks.get(i));
                }
            }
            if (chosen.isEmpty()) return;
            Map<String, byte[]> coverCache = new ConcurrentHashMap<>();
            runParallelCollection(chosen.size(), job.maxConcurrent, folderName, safDir, (pos, dir, fn) -> {
                ExternalMusicResolver.ResolvedTrack st = chosen.get(pos);
                DeezerSearchHelper.SearchResult match = ExternalMusicResolver.matchTrackOnDeezer(st, this::emitLog);
                if (match == null) return;
                LinkParser.ParsedLink parsed = LinkParser.parse(match.url);
                if (parsed.id == null) return;
                TrackItem item = fetchTrackWithRetry(parsed.id, arl, 3);
                DownloadTrackSpec spec = DownloadTrackSpec.fromTrackItem(item, st.title, st.artist, bundle.title);
                String coverCandidate = (st.coverUrl != null && !st.coverUrl.isEmpty()) ? st.coverUrl : bundle.coverUrl;
                byte[] coverBytes = loadCoverWithSpotifyPriority(coverCandidate, parsed.id, coverCache);
                File savedFile = downloadTrackWithRetry(spec, dir, fn, coverBytes, pos, chosen.size(), true);
                triggerMediaScan(savedFile);
            });
            return;
        }

        if ("album".equals(bundle.type)) {
            String dzAlbumUrl = ExternalMusicResolver.matchAlbumOnDeezer(bundle, this::emitLog);
            if (dzAlbumUrl != null && !dzAlbumUrl.isEmpty()) {
                DeezerClient.CollectionBatch album = deezerClient.fetchAlbumBatch(
                    LinkParser.parse(dzAlbumUrl).id, arl, this::emitLog);
                DocumentFile safDir = resolveSafTargetFolder(folderName);
                Set<Integer> selected = parseSelectedIndices(job.selectedTracksJson);
                List<String> chosenIds = new ArrayList<>();
                for (int i = 0; i < album.trackIds.size(); i++) {
                    if (selected == null || selected.contains(i + 1)) {
                        chosenIds.add(album.trackIds.get(i));
                    }
                }
                Map<String, byte[]> coverCache = new ConcurrentHashMap<>();
                runParallelCollection(chosenIds.size(), job.maxConcurrent, folderName, safDir, (pos, dir, fn) -> {
                    String trackId = chosenIds.get(pos);
                    TrackItem item = fetchTrackWithRetry(trackId, arl, 3);
                    DownloadTrackSpec spec = DownloadTrackSpec.fromTrackItem(item, null, null, bundle.title);
                    byte[] coverBytes = loadCoverWithSpotifyPriority(bundle.coverUrl, trackId, coverCache);
                    File savedFile = downloadTrackWithRetry(spec, dir, fn, coverBytes, pos, chosenIds.size(), true);
                    triggerMediaScan(savedFile);
                });
            }
            return;
        }

        ExternalMusicResolver.ResolvedTrack st = bundle.tracks.isEmpty()
            ? new ExternalMusicResolver.ResolvedTrack(bundle.title, "", "", bundle.coverUrl)
            : bundle.tracks.get(0);
        DeezerSearchHelper.SearchResult match = ExternalMusicResolver.matchTrackOnDeezer(st, this::emitLog);
        if (match != null) {
            LinkParser.ParsedLink parsed = LinkParser.parse(match.url);
            if (parsed.id != null) {
                TrackItem item = fetchTrackWithRetry(parsed.id, arl, 3);
                DownloadTrackSpec spec = DownloadTrackSpec.fromTrackItem(item, st.title, st.artist, st.album);
                DocumentFile safDir = resolveSafTargetFolder(null);
                Map<String, byte[]> coverCache = new HashMap<>();
                byte[] coverBytes = loadCoverWithSpotifyPriority(bundle.coverUrl, parsed.id, coverCache);
                File savedFile = downloadTrackWithRetry(spec, safDir, null, coverBytes, 0, 1, false);
                triggerMediaScan(savedFile);
            }
        }
    }

    private byte[] loadCoverWithSpotifyPriority(@Nullable String spotifyCoverUrl, String dzTrackId, Map<String, byte[]> cache) {
        if (spotifyCoverUrl != null && !spotifyCoverUrl.isEmpty()) {
            byte[] cached = cache.get(spotifyCoverUrl);
            if (cached != null) {
                return cached;
            }
            try {
                byte[] bytes = deezerClient.downloadCoverBytes(spotifyCoverUrl, this::emitLog);
                if (bytes != null && bytes.length > 0) {
                    cache.put(spotifyCoverUrl, bytes);
                    return bytes;
                }
            } catch (Exception ignored) {
            }
        }
        try {
            String dzCover = deezerClient.fetchCoverUrlForTrack(dzTrackId, this::emitLog);
            if (dzCover != null && !dzCover.isEmpty()) {
                return deezerClient.downloadCoverBytes(dzCover, this::emitLog);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private TrackItem fetchTrackWithRetry(String trackId, String arl, int mediaFormat) throws Exception {
        Exception last = null;
        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            if (cancelRequested) {
                throw new InterruptedException("Cancelled");
            }
            try {
                return deezerClient.fetchTrackViaGw(trackId, arl, mediaFormat, this::emitLog);
            } catch (Exception ex) {
                last = ex;
                if (attempt < MAX_RETRIES) {
                    Thread.sleep(attempt * 1000L);
                }
            }
        }
        throw last != null ? last : new IllegalStateException("Track fetch failed");
    }

    private File downloadTrackWithRetry(
        DownloadTrackSpec spec,
        @Nullable DocumentFile safTargetDir,
        @Nullable String subFolderName,
        @Nullable byte[] coverBytes,
        int trackIndex,
        int totalTracks,
        boolean isCollection
    ) throws Exception {
        Exception last = null;
        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            if (cancelRequested) {
                throw new InterruptedException("Cancelled");
            }
            try {
                return downloadOnce(spec, safTargetDir, subFolderName, coverBytes, trackIndex, totalTracks, isCollection);
            } catch (InterruptedException ie) {
                throw ie;
            } catch (Exception ex) {
                last = ex;
                deletePartialQuietly(activePartialFile, activePartialUri);
                if (attempt < MAX_RETRIES) {
                    Thread.sleep(attempt * 1500L);
                }
            }
        }
        throw last != null ? last : new IllegalStateException("Download failed");
    }

    private File downloadOnce(
        DownloadTrackSpec spec,
        @Nullable DocumentFile safTargetDir,
        @Nullable String subFolderName,
        @Nullable byte[] coverBytes,
        int trackIndex,
        int totalTracks,
        boolean isCollection
    ) throws Exception {
        String safeTitle = sanitizeFolderName(spec.title, "Track_" + spec.id);
        String safeArtist = sanitizeFolderName(spec.artist, "Unknown");
        String fileName = isCollection
            ? String.format(Locale.US, "%02d - %s - %s.mp3", trackIndex + 1, safeArtist, safeTitle)
            : safeArtist + " - " + safeTitle + ".mp3";

        URL url = new URL(spec.streamUrl);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        activeConnections.add(conn);
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);

        File stagedFile = new File(getCacheDir(), "dl_" + System.nanoTime() + "_" + fileName);
        activePartialFile = stagedFile;
        activePartialUri = null;

        long totalBytes;
        long startNs = System.nanoTime();

        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("Stream HTTP " + code);
            }
            totalBytes = conn.getContentLengthLong();

            final long[] downloadedHolder = new long[]{0L};
            final long[] lastUiNs = new long[]{0L};

            try (InputStream in = conn.getInputStream();
                 OutputStream out = new FileOutputStream(stagedFile)) {
                if (spec.encrypted) {
                    CryptoHelper.decryptDeezerStream(spec.id, in, out, read -> {
                        if (cancelRequested) {
                            throw new InterruptedException("Cancelled");
                        }
                        downloadedHolder[0] += read;
                        reportProgress(safeTitle, trackIndex, totalTracks, isCollection, totalBytes, downloadedHolder[0], startNs, lastUiNs);
                    });
                } else {
                    byte[] buf = new byte[32768];
                    int read;
                    while ((read = in.read(buf)) != -1) {
                        if (cancelRequested) {
                            throw new InterruptedException("Cancelled");
                        }
                        out.write(buf, 0, read);
                        downloadedHolder[0] += read;
                        reportProgress(safeTitle, trackIndex, totalTracks, isCollection, totalBytes, downloadedHolder[0], startNs, lastUiNs);
                    }
                    out.flush();
                }
            }

            Id3TagWriter.writeTags(stagedFile, spec.title, spec.artist, spec.album, coverBytes, "image/jpeg");

            long elapsedSec = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000_000L);
            averageTrackDownloadSec = averageTrackDownloadSec < 0
                ? elapsedSec
                : ((averageTrackDownloadSec * trackIndex) + elapsedSec) / (trackIndex + 1.0);

            if (safTargetDir != null) {
                DocumentFile existing = safTargetDir.findFile(fileName);
                if (existing != null && existing.exists()) {
                    existing.delete();
                }
                DocumentFile safDoc = safTargetDir.createFile("audio/mpeg", fileName);
                if (safDoc == null) {
                    throw new IllegalStateException("SAF createFile failed");
                }
                activePartialUri = safDoc.getUri();
                copyFileToUri(stagedFile, safDoc.getUri());
                activePartialUri = null;
                activePartialFile = null;
                return stagedFile;
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Uri mediaUri = writeToMediaStoreAudio(stagedFile, fileName, subFolderName, spec);
                if (mediaUri != null) {
                    activePartialFile = null;
                    return stagedFile;
                }
            }

            File fallbackDir = prepareAppExternalMusicDirectory(subFolderName);
            File outFile = new File(fallbackDir, fileName);
            if (outFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                outFile.delete();
            }
            copyFileToFile(stagedFile, outFile);
            activePartialFile = null;
            return outFile;
        } finally {
            activeConnections.remove(conn);
            try {
                conn.disconnect();
            } catch (Exception ignored) {
            }
        }
    }

    @Nullable
    private Uri writeToMediaStoreAudio(File src, String fileName, @Nullable String subFolderName, DownloadTrackSpec spec) {
        try {
            ContentResolver resolver = getContentResolver();
            String relPath = Environment.DIRECTORY_MUSIC + "/" + DEFAULT_SUBDIR
                + (subFolderName != null && !subFolderName.isEmpty() ? "/" + subFolderName : "");

            ContentValues values = new ContentValues();
            values.put(MediaStore.Audio.Media.DISPLAY_NAME, fileName);
            values.put(MediaStore.Audio.Media.TITLE, spec.title);
            values.put(MediaStore.Audio.Media.ARTIST, spec.artist);
            values.put(MediaStore.Audio.Media.ALBUM, spec.album);
            values.put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.put(MediaStore.Audio.Media.RELATIVE_PATH, relPath);
                values.put(MediaStore.Audio.Media.IS_PENDING, 1);
            }

            Uri uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values);
            if (uri == null) {
                return null;
            }
            copyFileToUri(src, uri);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues done = new ContentValues();
                done.put(MediaStore.Audio.Media.IS_PENDING, 0);
                resolver.update(uri, done, null, null);
            }
            return uri;
        } catch (Exception ex) {
            emitLog("[MediaStore-Fallback] " + ex.getMessage());
            return null;
        }
    }

    private void copyFileToUri(File src, Uri dst) throws Exception {
        try (InputStream in = new FileInputStream(src);
             OutputStream out = getContentResolver().openOutputStream(dst, "w")) {
            if (out == null) {
                throw new IllegalStateException("openOutputStream failed");
            }
            byte[] buf = new byte[32768];
            int r;
            while ((r = in.read(buf)) != -1) {
                out.write(buf, 0, r);
            }
            out.flush();
        }
    }

    private void copyFileToFile(File src, File dst) throws Exception {
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[32768];
            int r;
            while ((r = in.read(buf)) != -1) {
                out.write(buf, 0, r);
            }
            out.flush();
        }
    }

    private void reportProgress(
        String safeTitle,
        int trackIndex,
        int totalTracks,
        boolean isCollection,
        long totalBytes,
        long downloadedBytes,
        long startNs,
        long[] lastUiNs
    ) {
        long nowNs = System.nanoTime();
        if (nowNs - lastUiNs[0] < 250_000_000L) {
            return;
        }
        lastUiNs[0] = nowNs;

        double elapsedSec = Math.max(0.05, (nowNs - startNs) / 1_000_000_000.0);
        double bytesPerSec = downloadedBytes / elapsedSec;

        int trackPct = totalBytes > 0 ? (int) Math.min(100L, (downloadedBytes * 100L) / totalBytes) : 0;
        int overallPct = isCollection
            ? Math.min(100, ((trackIndex * 100) + trackPct) / Math.max(1, totalTracks))
            : trackPct;
        int shownPct = isCollection ? overallPct : trackPct;

        long remainingSec = (totalBytes > 0 && bytesPerSec > 1)
            ? (long) ((totalBytes - downloadedBytes) / bytesPerSec)
            : 0L;
        String eta = formatDuration(remainingSec);
        String label = isCollection
            ? ("Track " + (trackIndex + 1) + "/" + totalTracks + ": " + safeTitle)
            : safeTitle;

        emitStatus(label, shownPct, eta, true);

        long nowMs = System.currentTimeMillis();
        if (nowMs - lastNotifUpdateMs >= 400L) {
            lastNotifUpdateMs = nowMs;
            promoteToForeground(safeTitle, shownPct, false);
        }
    }

    private void triggerMediaScan(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        try {
            MediaScannerConnection.scanFile(
                getApplicationContext(),
                new String[]{file.getAbsolutePath()},
                new String[]{"audio/mpeg"},
                null
            );
        } catch (Exception ignored) {
        }
    }

    private void promoteToForeground(String title, int percent, boolean done) {
        Notification notif = buildNotification(title, percent, done);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID_DOWNLOAD, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID_DOWNLOAD, notif);
        }
    }

    private Notification buildNotification(String trackTitle, int percent, boolean done) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
            | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent contentIntent = PendingIntent.getActivity(this, NOTIF_ID_DOWNLOAD, openIntent, flags);

        Intent cancelIntent = new Intent(this, DownloadForegroundService.class);
        cancelIntent.setAction(ACTION_CANCEL);
        PendingIntent cancelPending = PendingIntent.getService(this, NOTIF_ID_DOWNLOAD + 1, cancelIntent, flags);

        int clamped = Math.max(0, Math.min(100, percent));
        int iconRes = done ? R.drawable.ic_download : android.R.drawable.stat_sys_download;
        String text = done ? tr(currentLang, "Fertig – 100%", "Done – 100%") : clamped + "%";

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, NOTIF_CHANNEL_ID)
            .setSmallIcon(iconRes)
            .setContentTitle(trackTitle != null && !trackTitle.isEmpty() ? trackTitle : "dzHack")
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOnlyAlertOnce(true)
            .setOngoing(!done)
            .setAutoCancel(done)
            .setProgress(0, 0, false);

        if (!done) {
            builder.setProgress(100, clamped, false);
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel,
                tr(currentLang, "Abbrechen", "Cancel"), cancelPending);
        }
        return builder.build();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                NOTIF_CHANNEL_ID, "dzHack Downloads", NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.createNotificationChannel(ch);
            }
        }
    }

    private void stopForegroundCompat(boolean removeNotification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(removeNotification ? STOP_FOREGROUND_REMOVE : STOP_FOREGROUND_DETACH);
        } else {
            //noinspection deprecation
            stopForeground(removeNotification);
        }
    }

    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dzHack:ServiceLock");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(30 * 60 * 1000L);
            }
        } catch (Exception ignored) {
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignored) {
        }
    }

    private DocumentFile resolveSafTargetFolder(@Nullable String subFolderName) {
        if (currentTreeUri == null || currentTreeUri.isEmpty()) {
            return null;
        }
        try {
            DocumentFile root = DocumentFile.fromTreeUri(this, Uri.parse(currentTreeUri));
            if (root == null || !root.canWrite()) {
                return null;
            }
            if (subFolderName == null || subFolderName.isEmpty()) {
                return root;
            }
            DocumentFile existing = root.findFile(subFolderName);
            if (existing != null && existing.isDirectory()) {
                return existing;
            }
            DocumentFile created = root.createDirectory(subFolderName);
            return created != null ? created : root;
        } catch (Exception ignored) {
            return null;
        }
    }

    private File prepareAppExternalMusicDirectory(@Nullable String subFolderName) {
        File base = getExternalFilesDir(Environment.DIRECTORY_MUSIC);
        if (base == null) {
            base = getFilesDir();
        }
        File root = new File(base, DEFAULT_SUBDIR);
        File target = (subFolderName != null && !subFolderName.isEmpty()) ? new File(root, subFolderName) : root;
        if (!target.exists()) {
            //noinspection ResultOfMethodCallIgnored
            target.mkdirs();
        }
        return target;
    }

    private String sanitizeFolderName(String name, String fallback) {
        if (name == null || name.trim().isEmpty()) {
            return fallback;
        }
        String cleaned = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim().replaceAll("\\s+", " ");
        return cleaned.isEmpty() ? fallback : cleaned;
    }

    private String formatDuration(long seconds) {
        if (seconds <= 0) {
            return "< 1s";
        }
        long mins = seconds / 60;
        long secs = seconds % 60;
        return mins > 0 ? (mins + "m " + secs + "s") : (secs + "s");
    }

    private void deletePartialQuietly(@Nullable File f, @Nullable Uri u) {
        try {
            if (f != null && f.exists()) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        } catch (Exception ignored) {
        }
        try {
            if (u != null) {
                DocumentFile doc = DocumentFile.fromSingleUri(this, u);
                if (doc != null && doc.exists()) {
                    doc.delete();
                }
            }
        } catch (Exception ignored) {
        }
    }

    private String tr(String lang, String de, String en) {
        return "en".equals(lang) ? en : de;
    }

    private void emitLog(String msg) {
        synchronized (logBuffer) {
            if (logBuffer.size() >= MAX_LOG_BUFFER) {
                logBuffer.pollFirst();
            }
            logBuffer.offerLast(msg);
        }
        Listener l = listener;
        if (l != null) {
            l.onLog(msg);
        }
    }

    private void emitStatus(String title, int percent, String eta, boolean running) {
        Listener l = listener;
        if (l != null) {
            l.onStatus(title, percent, eta, running);
        }
    }

    private void notifyQueueChanged() {
        Listener l = listener;
        if (l != null) {
            l.onQueueChanged(queue.size());
        }
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        releaseWakeLock();
        worker.shutdownNow();
    }
}
