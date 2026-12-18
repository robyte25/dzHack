package com.robert.dzHack;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.os.PowerManager;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import androidx.documentfile.provider.DocumentFile;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class DownloadForegroundService extends Service {

    public static final String ACTION_ENQUEUE = "com.robert.dzHack.action.ENQUEUE";
    public static final String ACTION_CANCEL = "com.robert.dzHack.action.CANCEL";
    public static final String EXTRA_URL = "extra_url";
    public static final String EXTRA_ARL = "extra_arl";
    public static final String EXTRA_LANG = "extra_lang";
    public static final String EXTRA_TREE_URI = "extra_tree_uri";

    private static final String PREFS_NAME = "dzHack_prefs";
    private static final String DEFAULT_SUBDIR = "dzHack";
    private static final String NOTIF_CHANNEL_ID = "dzhack_downloads";
    private static final int NOTIF_ID_DOWNLOAD = 1001;
    private static final int MAX_RETRIES = 3;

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

        public QueueJob(String url, String arl, String lang, String treeUri) {
            this.url = url;
            this.arl = arl;
            this.lang = lang;
            this.treeUri = treeUri;
        }
    }

    public final class LocalBinder extends Binder {
        public DownloadForegroundService getService() {
            return DownloadForegroundService.this;
        }
    }

    private final IBinder binder = new LocalBinder();
    private final ConcurrentLinkedQueue<QueueJob> queue = new ConcurrentLinkedQueue<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final DeezerClient deezerClient = new DeezerClient();

    private volatile Listener listener;
    private volatile boolean processing = false;
    private volatile boolean cancelRequested = false;
    private volatile HttpURLConnection activeConnection = null;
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
                    if (treeUri == null) {
                        treeUri = prefs.getString("download_tree_uri", "");
                    }
                    enqueueJob(new QueueJob(url.trim(), arl, lang, treeUri));
                }
            }
        }
        return START_STICKY;
    }

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
        notifyQueueChanged();
    }

    public boolean isRunning() {
        return processing || !queue.isEmpty();
    }

    public int getQueueSize() {
        return queue.size();
    }

    public void enqueueJob(QueueJob job) {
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

        HttpURLConnection conn = activeConnection;
        if (conn != null) {
            try {
                conn.disconnect();
            } catch (Exception ignored) {
            }
        }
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
                    currentTreeUri = job.treeUri != null ? job.treeUri : "";
                    notifyQueueChanged();
                    processSingleJob(job);
                }
            } finally {
                processing = false;
                notifyQueueChanged();
                if (!cancelRequested) {
                    promoteToForeground(tr(currentLang, "Downloads abgeschlossen", "Downloads complete"), 100, true);
                    emitStatus(tr(currentLang, "Fertig", "Done"), 100, "0s", false);
                    stopForegroundCompat(false);
                    stopSelf();
                }
            }
        });
    }

    private void processSingleJob(QueueJob job) {
        averageTrackDownloadSec = -1.0;
        lastNotifUpdateMs = 0L;
        emitLog("========================================");
        emitLog(tr(currentLang, "[Queue] Starte Job: " + job.url, "[Queue] Starting job: " + job.url));
        emitStatus(tr(currentLang, "Vorbereitung...", "Preparing..."), 0, "--", true);

        try {
            String resolvedUrl = ShortLinkResolver.resolve(job.url, this::emitLog);
            LinkParser.ParsedLink parsed = LinkParser.parse(resolvedUrl);
            emitLog("[Parser] type=" + parsed.type + " | id=" + parsed.id);

            if (parsed.type == null || parsed.id == null) {
                emitLog(tr(currentLang, "[Flow] Link nicht erkannt: " + resolvedUrl,
                    "[Flow] Link not recognized: " + resolvedUrl));
                return;
            }

            String arl = job.arl != null ? job.arl.replaceAll("[\\r\\n\\t\\s]+", "").trim() : "";
            if (!arl.isEmpty()) {
                deezerClient.initGwSession(arl, this::emitLog);
            }

            List<String> trackIds;
            File fallbackTargetDir;
            DocumentFile safTargetDir;
            boolean isCollection = false;

            if ("track".equals(parsed.type)) {
                trackIds = Collections.singletonList(parsed.id);
                fallbackTargetDir = prepareTargetDirectory(null);
                safTargetDir = resolveSafTargetFolder(null);
            } else if ("album".equals(parsed.type)) {
                isCollection = true;
                DeezerClient.CollectionBatch album = deezerClient.fetchAlbumBatch(parsed.id, arl, this::emitLog);
                trackIds = album.trackIds;
                String folderName = sanitizeFolderName(album.title, "Album_" + album.id);
                fallbackTargetDir = prepareTargetDirectory(folderName);
                safTargetDir = resolveSafTargetFolder(folderName);
            } else if ("playlist".equals(parsed.type)) {
                isCollection = true;
                DeezerClient.CollectionBatch playlist = deezerClient.fetchPlaylistBatch(parsed.id, arl, this::emitLog);
                trackIds = playlist.trackIds;
                String folderName = sanitizeFolderName(playlist.title, "Playlist_" + playlist.id);
                fallbackTargetDir = prepareTargetDirectory(folderName);
                safTargetDir = resolveSafTargetFolder(folderName);
            } else {
                emitLog(tr(currentLang, "[Flow] Typ nicht unterstützt: " + parsed.type,
                    "[Flow] Type not supported: " + parsed.type));
                return;
            }

            if (trackIds.isEmpty()) {
                emitLog(tr(currentLang, "[Flow] Keine Tracks gefunden.", "[Flow] No tracks found."));
                return;
            }

            int totalTracks = trackIds.size();
            int mediaFormat = 3;
            Map<String, byte[]> coverCache = new HashMap<>();

            for (int i = 0; i < totalTracks && !cancelRequested; i++) {
                String trackId = trackIds.get(i);
                emitLog("[Batch] Track " + (i + 1) + "/" + totalTracks + " (ID=" + trackId + ")");

                try {
                    TrackItem item = fetchTrackWithRetry(trackId, arl, mediaFormat);
                    if (cancelRequested) {
                        break;
                    }

                    int initialPct = isCollection ? ((i * 100) / Math.max(1, totalTracks)) : 0;
                    promoteToForeground(item.title, initialPct, false);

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

                    if (cancelRequested) {
                        break;
                    }

                    File savedFile = downloadTrackWithRetry(item, safTargetDir, fallbackTargetDir, i, totalTracks, isCollection);
                    Id3TagWriter.writeTags(savedFile, item.title, item.artist, item.album, coverBytes, "image/jpeg");
                    triggerMediaScan(savedFile);

                    emitLog(tr(currentLang,
                        "[ID3+Scan] Gespeichert & gescannt: " + savedFile.getName(),
                        "[ID3+Scan] Saved & scanned: " + savedFile.getName()));
                } catch (InterruptedException ie) {
                    throw ie;
                } catch (Exception ex) {
                    emitLog(tr(currentLang,
                        "[Batch-Warnung] Track " + trackId + " übersprungen: " + ex.getMessage(),
                        "[Batch-Warning] Track " + trackId + " skipped: " + ex.getMessage()));
                }
            }
        } catch (InterruptedException ie) {
            deletePartialQuietly(activePartialFile, activePartialUri);
            emitLog(tr(currentLang, "[Abbruch] Job abgebrochen.", "[Cancel] Job cancelled."));
        } catch (Exception ex) {
            deletePartialQuietly(activePartialFile, activePartialUri);
            emitLog(tr(currentLang, "[Fehler] " + ex.getMessage(), "[Error] " + ex.getMessage()));
        }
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
                    long backoffMs = attempt * 1000L;
                    emitLog(tr(currentLang,
                        "[Retry] Track-Meta Versuch " + attempt + "/" + MAX_RETRIES + " fehlgeschlagen, warte " + backoffMs + "ms...",
                        "[Retry] Metadata attempt " + attempt + "/" + MAX_RETRIES + " failed, waiting " + backoffMs + "ms..."));
                    Thread.sleep(backoffMs);
                }
            }
        }
        throw last != null ? last : new IllegalStateException("Track fetch failed");
    }

    private File downloadTrackWithRetry(
        TrackItem item,
        @Nullable DocumentFile safTargetDir,
        File fallbackTargetDir,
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
                return downloadOnce(item, safTargetDir, fallbackTargetDir, trackIndex, totalTracks, isCollection);
            } catch (InterruptedException ie) {
                throw ie;
            } catch (Exception ex) {
                last = ex;
                deletePartialQuietly(activePartialFile, activePartialUri);
                if (attempt < MAX_RETRIES) {
                    long backoffMs = attempt * 1500L;
                    emitLog(tr(currentLang,
                        "[Retry] Download Versuch " + attempt + "/" + MAX_RETRIES + " fehlgeschlagen (" + ex.getMessage() + "), neuer Versuch...",
                        "[Retry] Download attempt " + attempt + "/" + MAX_RETRIES + " failed (" + ex.getMessage() + "), retrying..."));
                    Thread.sleep(backoffMs);
                }
            }
        }
        throw last != null ? last : new IllegalStateException("Download failed");
    }

    private File downloadOnce(
        TrackItem item,
        @Nullable DocumentFile safTargetDir,
        File fallbackTargetDir,
        int trackIndex,
        int totalTracks,
        boolean isCollection
    ) throws Exception {
        String safeTitle = sanitizeFolderName(item.title, "Track_" + item.id);
        String safeArtist = sanitizeFolderName(item.artist, "Unknown");
        String fileName = isCollection
            ? String.format(Locale.US, "%02d - %s - %s.mp3", trackIndex + 1, safeArtist, safeTitle)
            : safeArtist + " - " + safeTitle + ".mp3";

        URL url = new URL(item.streamUrl);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        activeConnection = conn;
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);

        File outFile = new File(fallbackTargetDir, fileName);
        File partFile = new File(fallbackTargetDir, fileName + ".part");
        activePartialFile = partFile;
        activePartialUri = null;

        DocumentFile safDoc = null;
        OutputStream targetOut;
        long totalBytes;
        long startNs = System.nanoTime();

        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("Stream HTTP " + code);
            }
            totalBytes = conn.getContentLengthLong();

            if (safTargetDir != null) {
                DocumentFile existing = safTargetDir.findFile(fileName);
                if (existing != null && existing.exists()) {
                    existing.delete();
                }
                safDoc = safTargetDir.createFile("audio/mpeg", fileName);
                if (safDoc == null) {
                    throw new IllegalStateException("SAF createFile failed");
                }
                activePartialUri = safDoc.getUri();
                targetOut = getContentResolver().openOutputStream(safDoc.getUri(), "w");
                if (targetOut == null) {
                    throw new IllegalStateException("SAF openOutputStream failed");
                }
                activePartialFile = null;
            } else {
                if (partFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    partFile.delete();
                }
                targetOut = new FileOutputStream(partFile);
            }

            boolean decrypt = shouldDecryptStream(item, item.streamUrl);
            final long[] downloadedHolder = new long[]{0L};
            final long[] lastUiNs = new long[]{0L};

            try (InputStream in = conn.getInputStream();
                 OutputStream out = targetOut) {
                if (decrypt) {
                    CryptoHelper.decryptDeezerStream(String.valueOf(item.id), in, out, read -> {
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

            long elapsedSec = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000_000L);
            averageTrackDownloadSec = averageTrackDownloadSec < 0
                ? elapsedSec
                : ((averageTrackDownloadSec * trackIndex) + elapsedSec) / (trackIndex + 1.0);

            if (safDoc != null) {
                activePartialUri = null;
                File cacheCopy = new File(getCacheDir(), fileName);
                try (InputStream in = getContentResolver().openInputStream(safDoc.getUri());
                     FileOutputStream tmpOut = new FileOutputStream(cacheCopy)) {
                    if (in != null) {
                        byte[] buf = new byte[8192];
                        int r;
                        while ((r = in.read(buf)) != -1) {
                            tmpOut.write(buf, 0, r);
                        }
                    }
                }
                return cacheCopy;
            } else {
                if (outFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    outFile.delete();
                }
                if (!partFile.renameTo(outFile)) {
                    throw new IllegalStateException("Rename failed");
                }
                activePartialFile = null;
                return outFile;
            }
        } finally {
            try {
                conn.disconnect();
            } catch (Exception ignored) {
            }
            if (activeConnection == conn) {
                activeConnection = null;
            }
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

        long remainingSec;
        if (isCollection) {
            long remTracks = Math.max(0, totalTracks - trackIndex - 1);
            long curRem = (totalBytes > 0 && bytesPerSec > 1) ? (long) ((totalBytes - downloadedBytes) / bytesPerSec) : 0L;
            double perTrack = averageTrackDownloadSec > 0 ? averageTrackDownloadSec
                : ((totalBytes > 0 && bytesPerSec > 1) ? (totalBytes / bytesPerSec) : 30.0);
            remainingSec = curRem + (long) (remTracks * perTrack);
        } else {
            remainingSec = (totalBytes > 0 && bytesPerSec > 1) ? (long) ((totalBytes - downloadedBytes) / bytesPerSec) : 0L;
        }

        String eta = formatDuration(remainingSec);
        String label = isCollection
            ? (tr(currentLang, "Track ", "Track ") + (trackIndex + 1) + "/" + totalTracks + ": " + safeTitle)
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            && ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }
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
        int iconRes = done ? android.R.drawable.stat_sys_download_done : android.R.drawable.stat_sys_download;
        String text = done ? tr(currentLang, "Fertig – 100%", "Done – 100%") : clamped + "%";

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, NOTIF_CHANNEL_ID)
            .setSmallIcon(iconRes)
            .setContentTitle(trackTitle != null && !trackTitle.isEmpty() ? trackTitle : "dzHack")
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOnlyAlertOnce(true)
            .setOngoing(!done)
            .setAutoCancel(done);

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

    private File prepareTargetDirectory(@Nullable String subFolderName) {
        File base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC);
        File root = new File(base, DEFAULT_SUBDIR);
        File target = (subFolderName != null && !subFolderName.isEmpty()) ? new File(root, subFolderName) : root;
        if (!target.exists()) {
            //noinspection ResultOfMethodCallIgnored
            target.mkdirs();
        }
        return target;
    }

    private boolean shouldDecryptStream(TrackItem item, String streamUrl) {
        try {
            Field f = item.getClass().getField("encrypted");
            Object val = f.get(item);
            if (val instanceof Boolean) {
                return (Boolean) val;
            }
        } catch (Exception ignored) {
        }
        return streamUrl != null && streamUrl.contains("dzcdn.net");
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
