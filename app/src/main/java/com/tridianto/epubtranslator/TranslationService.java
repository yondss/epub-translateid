package com.tridianto.epubtranslator;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import java.io.File;

public class TranslationService extends Service {

    public static final String ACTION_START = "com.tridianto.epubtranslator.action.START";
    public static final String ACTION_STOP = "com.tridianto.epubtranslator.action.STOP";

    public static final String EXTRA_SOURCE_PATH = "source_path";
    public static final String EXTRA_BOOK_ID = "book_id";
    public static final String EXTRA_DISPLAY_NAME = "display_name";
    public static final String EXTRA_SRC_LANG = "src_lang";
    public static final String EXTRA_TGT_LANG = "tgt_lang";
    public static final String EXTRA_ENGINE = "engine";
    public static final String EXTRA_GEMINI_KEY = "gemini_key";
    public static final String EXTRA_GEMINI_MODEL = "gemini_model";
    public static final String EXTRA_GEMINI_BATCH = "gemini_batch";
    public static final String EXTRA_GEMINI_GLOSSARY = "gemini_glossary";
    public static final String EXTRA_MYMEMORY_EMAIL = "mymemory_email";
    public static final String EXTRA_DEEPL_KEY = "deepl_key";
    public static final String EXTRA_PROXY_ENABLED = "proxy_enabled";
    public static final String EXTRA_PROXY_URL = "proxy_url";
    public static final String EXTRA_DELAY_MS = "delay_ms";
    public static final String EXTRA_BILINGUAL = "bilingual";
    public static final String EXTRA_TRANSLATE_META = "translate_meta";

    private static final String CHANNEL_ID = "epub_translation_channel";
    private static final int NOTIF_ID = 1001;
    private static final int NOTIF_DONE_ID = 1002;
    private static final long WAKELOCK_TIMEOUT_MS = 4L * 60L * 60L * 1000L;

    private Thread workerThread;
    private long lastNotifUpdateMs = 0L;

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        if (ACTION_STOP.equals(action)) {
            TranslationState.getInstance().requestCancel();
            return START_NOT_STICKY;
        }

        if (ACTION_START.equals(action)) {
            if (workerThread != null && workerThread.isAlive()) {
                TranslationState.getInstance().log("Proses terjemahan sudah berjalan.");
                return START_NOT_STICKY;
            }
            AppConfig.JobConfig config = readConfig(intent);
            if (IoUtils.isBlank(config.sourcePath) || IoUtils.isBlank(config.bookId)) {
                Notification emptyNotif = buildProgressNotification("Parameter tidak valid.", 0, false);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTIF_ID, emptyNotif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
                } else {
                    startForeground(NOTIF_ID, emptyNotif);
                }
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
                return START_NOT_STICKY;
            }

            TranslationState state = TranslationState.getInstance();
            state.beginJob("Menyiapkan proses terjemahan…", config.geminiKey, config.deeplKey);

            Notification startNotif = buildProgressNotification("Menyiapkan…", 0, true);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, startNotif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIF_ID, startNotif);
            }

            startWorker(config);
        }
        return START_NOT_STICKY;
    }

    private void startWorker(final AppConfig.JobConfig config) {
        workerThread = new Thread(new Runnable() {
            @Override
            public void run() {
                TranslationState state = TranslationState.getInstance();
                PowerManager.WakeLock wakeLock = null;
                TranslationState.Listener notifListener = new TranslationState.Listener() {
                    @Override
                    public void onStateChanged() {
                        long now = System.currentTimeMillis();
                        if (now - lastNotifUpdateMs >= 800L && state.isRunning()) {
                            lastNotifUpdateMs = now;
                            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                            if (nm != null) {
                                int pct = state.getProgressPercent();
                                nm.notify(NOTIF_ID, buildProgressNotification(state.getStatusText(), pct, state.getTotalChapters() <= 0));
                            }
                        }
                    }

                    @Override
                    public void onLogUpdated() {
                    }
                };

                try {
                    PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                    if (pm != null) {
                        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "EpubTranslator:TranslationLock");
                        wakeLock.setReferenceCounted(false);
                        wakeLock.acquire(WAKELOCK_TIMEOUT_MS);
                    }

                    state.addListener(notifListener);

                    File inputFile = new File(config.sourcePath);
                    String baseName = IoUtils.stripEpubExtension(config.displayFileName);
                    String suffix = "_" + config.tgtLang + (config.bilingual ? "_bilingual" : "") + ".epub";
                    String outFileName = baseName + suffix;
                    File outDir = new File(getFilesDir(), "workspace/output");
                    File outFile = new File(outDir, outFileName);

                    TranslationCache cache = TranslationCache.getInstance(getApplicationContext());
                    EpubProcessor processor = new EpubProcessor(config, cache);
                    processor.process(inputFile, outFile, state);

                    AppConfig.prefs(getApplicationContext()).edit()
                            .putString(AppConfig.KEY_LAST_OUTPUT_PATH, outFile.getAbsolutePath())
                            .putString(AppConfig.KEY_LAST_OUTPUT_NAME, outFileName)
                            .apply();

                    state.finishSuccess(outFile.getAbsolutePath(), outFileName,
                            "Selesai! File siap disimpan atau dibagikan.");
                    showCompletionNotification("Terjemahan selesai", outFileName + " siap disimpan.");
                } catch (TranslationState.CancelledException e) {
                    state.log("Dihentikan: " + e.getMessage() + " (progres tersimpan di cache)");
                    state.finishStopped("Dihentikan. Progres tersimpan dan bisa dilanjutkan kapan saja.");
                    showCompletionNotification("Terjemahan dihentikan", "Progres tersimpan di cache untuk dilanjutkan.");
                } catch (Exception e) {
                    String safeMsg = IoUtils.redactSecrets(e.getMessage(), config.geminiKey, config.deeplKey);
                    if (IoUtils.isBlank(safeMsg)) {
                        safeMsg = e.getClass().getSimpleName();
                    }
                    state.log("ERROR: " + safeMsg);
                    state.finishStopped("Gagal: " + safeMsg);
                    showCompletionNotification("Terjemahan gagal", safeMsg);
                } finally {
                    state.removeListener(notifListener);
                    if (wakeLock != null && wakeLock.isHeld()) {
                        wakeLock.release();
                    }
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    stopSelf();
                }
            }
        }, "EpubTranslatorWorker");
        workerThread.start();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        workerThread = null;
    }

    private AppConfig.JobConfig readConfig(Intent intent) {
        return new AppConfig.JobConfig(
                intent.getStringExtra(EXTRA_SOURCE_PATH),
                intent.getStringExtra(EXTRA_BOOK_ID),
                intent.getStringExtra(EXTRA_DISPLAY_NAME),
                intent.getStringExtra(EXTRA_SRC_LANG),
                intent.getStringExtra(EXTRA_TGT_LANG),
                intent.getStringExtra(EXTRA_ENGINE),
                intent.getStringExtra(EXTRA_GEMINI_KEY),
                intent.getStringExtra(EXTRA_GEMINI_MODEL),
                intent.getIntExtra(EXTRA_GEMINI_BATCH, 15),
                intent.getStringExtra(EXTRA_GEMINI_GLOSSARY),
                intent.getStringExtra(EXTRA_MYMEMORY_EMAIL),
                intent.getIntExtra(EXTRA_DELAY_MS, 300),
                intent.getBooleanExtra(EXTRA_BILINGUAL, false),
                intent.getBooleanExtra(EXTRA_TRANSLATE_META, true),
                intent.getStringExtra(EXTRA_DEEPL_KEY),
                intent.getBooleanExtra(EXTRA_PROXY_ENABLED, false),
                intent.getStringExtra(EXTRA_PROXY_URL)
        );
    }

    private void ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notif_channel_name),
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription(getString(R.string.notif_channel_desc));
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.createNotificationChannel(channel);
            }
        }
    }

    private Notification buildProgressNotification(String contentText, int percent, boolean indeterminate) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(
                this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stopIntent = new Intent(this, TranslationService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(
                this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_translate)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(contentText)
                .setContentIntent(openPi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(100, Math.max(0, Math.min(100, percent)), indeterminate)
                .addAction(0, getString(R.string.notif_action_stop), stopPi)
                .build();
    }

    private void showCompletionNotification(String title, String body) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(
                this, 2, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification notif = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_translate)
                .setContentTitle(title)
                .setContentText(body)
                .setContentIntent(openPi)
                .setAutoCancel(true)
                .build();
        try {
            nm.notify(NOTIF_DONE_ID, notif);
        } catch (SecurityException ignored) {
        }
    }
}
