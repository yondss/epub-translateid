package com.tridianto.epubtranslator;

import android.os.Handler;
import android.os.Looper;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

public final class TranslationState {

    public interface Listener {
        void onStateChanged();
        void onLogUpdated();
    }

    public static final class CancelledException extends Exception {
        public CancelledException(String message) {
            super(message);
        }
    }

    private static final int MAX_LOG_LINES = 400;
    private static final TranslationState INSTANCE = new TranslationState();

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final ArrayDeque<String> logLines = new ArrayDeque<>();
    private final Object logLock = new Object();
    private final AtomicBoolean cancelRequested = new AtomicBoolean(false);

    private volatile boolean running = false;
    private volatile int progressPercent = 0;
    private volatile int doneChapters = 0;
    private volatile int totalChapters = 0;
    private volatile int doneSegments = 0;
    private volatile int totalSegments = 0;
    private volatile int cacheHits = 0;
    private volatile String statusText = "Siap menerjemahkan.";
    private volatile String lastOutputPath = "";
    private volatile String lastOutputName = "";
    private volatile boolean completedSuccess = false;
    private volatile String[] secretsToRedact = new String[0];

    private TranslationState() {
    }

    public static TranslationState getInstance() {
        return INSTANCE;
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public void beginJob(String initialStatus, String... secrets) {
        this.secretsToRedact = secrets == null ? new String[0] : secrets.clone();
        this.cancelRequested.set(false);
        this.running = true;
        this.completedSuccess = false;
        this.progressPercent = 0;
        this.doneChapters = 0;
        this.totalChapters = 0;
        this.doneSegments = 0;
        this.totalSegments = 0;
        this.cacheHits = 0;
        this.statusText = initialStatus;
        notifyStateChanged();
    }

    public void updateProgress(
            int doneChapters,
            int totalChapters,
            int doneSegments,
            int totalSegments,
            int cacheHits,
            String statusText) {
        this.doneChapters = doneChapters;
        this.totalChapters = totalChapters;
        this.doneSegments = doneSegments;
        this.totalSegments = totalSegments;
        this.cacheHits = cacheHits;
        if (totalChapters > 0) {
            int pct = (int) Math.round((doneChapters * 100.0) / totalChapters);
            this.progressPercent = Math.max(0, Math.min(100, pct));
        }
        if (statusText != null) {
            this.statusText = statusText;
        }
        notifyStateChanged();
    }

    public void finishSuccess(String outputPath, String outputName, String statusMessage) {
        this.lastOutputPath = outputPath == null ? "" : outputPath;
        this.lastOutputName = outputName == null ? "" : outputName;
        this.progressPercent = 100;
        this.completedSuccess = true;
        this.running = false;
        this.statusText = statusMessage;
        notifyStateChanged();
    }

    public void finishStopped(String statusMessage) {
        this.running = false;
        this.completedSuccess = false;
        this.statusText = statusMessage;
        notifyStateChanged();
    }

    public void requestCancel() {
        cancelRequested.set(true);
        if (running) {
            statusText = "Menghentikan proses…";
            notifyStateChanged();
        }
    }

    public boolean isCancelled() {
        return cancelRequested.get();
    }

    public void checkCancelled() throws CancelledException {
        if (cancelRequested.get()) {
            throw new CancelledException("Proses dihentikan oleh pengguna.");
        }
    }

    public void sleepInterruptible(long millis) throws CancelledException {
        long remaining = Math.max(0L, millis);
        while (remaining > 0L) {
            checkCancelled();
            long step = Math.min(100L, remaining);
            try {
                Thread.sleep(step);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CancelledException("Proses terinterupsi.");
            }
            remaining -= step;
        }
    }

    public void log(String message) {
        String safe = IoUtils.redactSecrets(message, secretsToRedact);
        String ts;
        synchronized (logLock) {
            ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
            if (logLines.size() >= MAX_LOG_LINES) {
                logLines.pollFirst();
            }
            logLines.addLast("[" + ts + "] " + safe);
        }
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                for (Listener l : listeners) {
                    l.onLogUpdated();
                }
            }
        });
    }

    public void clearLog() {
        synchronized (logLock) {
            logLines.clear();
        }
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                for (Listener l : listeners) {
                    l.onLogUpdated();
                }
            }
        });
    }

    public String getLogText() {
        StringBuilder sb = new StringBuilder();
        synchronized (logLock) {
            for (String line : logLines) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(line);
            }
        }
        return sb.toString();
    }

    private void notifyStateChanged() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                for (Listener l : listeners) {
                    l.onStateChanged();
                }
            }
        });
    }

    public boolean isRunning() {
        return running;
    }

    public int getProgressPercent() {
        return progressPercent;
    }

    public int getDoneChapters() {
        return doneChapters;
    }

    public int getTotalChapters() {
        return totalChapters;
    }

    public int getDoneSegments() {
        return doneSegments;
    }

    public int getTotalSegments() {
        return totalSegments;
    }

    public int getCacheHits() {
        return cacheHits;
    }

    public String getStatusText() {
        return statusText;
    }

    public String getLastOutputPath() {
        return lastOutputPath;
    }

    public String getLastOutputName() {
        return lastOutputName;
    }

    public void setLastOutput(String path, String name) {
        this.lastOutputPath = path == null ? "" : path;
        this.lastOutputName = name == null ? "" : name;
        notifyStateChanged();
    }

    public boolean isCompletedSuccess() {
        return completedSuccess;
    }
}
