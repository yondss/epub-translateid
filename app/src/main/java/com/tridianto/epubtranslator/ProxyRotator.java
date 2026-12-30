package com.tridianto.epubtranslator;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class ProxyRotator {

    public static final class ProxyEntry {
        public final String host;
        public final int port;
        public final Proxy proxy;
        public volatile long blockedUntilMs = 0L;

        ProxyEntry(String host, int port, Proxy proxy) {
            this.host = host;
            this.port = port;
            this.proxy = proxy;
        }

        public String address() {
            return host + ":" + port;
        }
    }

    private static final int FETCH_CONNECT_TIMEOUT_MS = 15000;
    private static final int FETCH_READ_TIMEOUT_MS = 25000;
    private static final int VALIDATE_CONNECT_TIMEOUT_MS = 4000;
    private static final int VALIDATE_READ_TIMEOUT_MS = 4000;
    private static final int VALIDATION_WORKERS = 24;
    private static final int MAX_CANDIDATES = 150;
    private static final int MAX_HEALTHY = 15;
    private static final long VALIDATION_TOTAL_TIMEOUT_MS = 35000L;
    private static final long RATE_LIMIT_COOLDOWN_MS = 3L * 60L * 1000L;
    private static final long FAILURE_COOLDOWN_MS = 10L * 60L * 1000L;
    private static final long MIN_REFRESH_INTERVAL_MS = 45000L;
    private static final String VALIDATE_URL = "https://api.ipify.org?format=json";
    private static final String USER_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36";

    private final String sourceUrl;
    private final List<ProxyEntry> proxies = new ArrayList<>();
    private final Object lock = new Object();

    private int cursor = 0;
    private boolean loaded = false;
    private long lastFetchMs = 0L;
    private int lastParsedCount = 0;
    private String lastError = "";

    public ProxyRotator(String sourceUrl) {
        this.sourceUrl = sourceUrl == null ? "" : sourceUrl.trim();
    }

    public boolean hasSourceUrl() {
        return !IoUtils.isBlank(sourceUrl);
    }

    public String getSummary() {
        synchronized (lock) {
            return "Proxy sehat: " + proxies.size() + " dari " + lastParsedCount + " kandidat.";
        }
    }

    public String getLastError() {
        synchronized (lock) {
            return lastError;
        }
    }

    public boolean ensureReady(TranslationState state, boolean force)
            throws TranslationState.CancelledException {
        if (IoUtils.isBlank(sourceUrl)) {
            setError("URL daftar proxy kosong.");
            return false;
        }
        synchronized (lock) {
            long now = System.currentTimeMillis();
            if (!force && loaded) {
                if (!proxies.isEmpty() && hasAvailableLocked(now)) {
                    return true;
                }
                if (now - lastFetchMs < MIN_REFRESH_INTERVAL_MS) {
                    return !proxies.isEmpty();
                }
            }
            loaded = true;
            lastFetchMs = now;
            lastError = "";
        }

        if (state != null) {
            state.log("Proxy: mengambil daftar dari " + sourceUrl);
        }

        List<ProxyEntry> candidates;
        try {
            candidates = fetchCandidates(sourceUrl, state);
        } catch (IOException e) {
            setError(IoUtils.redactSecret(e.getMessage(), sourceUrl));
            if (state != null) {
                state.log("Proxy: gagal mengambil daftar (" + getLastError() + "), lanjut koneksi langsung.");
            }
            return false;
        }

        synchronized (lock) {
            lastParsedCount = candidates.size();
        }
        if (candidates.isEmpty()) {
            setError("Tidak ada proxy HTTP valid di daftar.");
            if (state != null) {
                state.log("Proxy: daftar tidak berisi proxy HTTP yang valid, lanjut koneksi langsung.");
            }
            return false;
        }

        if (state != null) {
            state.log("Proxy: menguji " + candidates.size() + " kandidat…");
        }

        List<ProxyEntry> healthy = validateCandidates(candidates, state);
        synchronized (lock) {
            proxies.clear();
            proxies.addAll(healthy);
            cursor = 0;
        }
        if (healthy.isEmpty()) {
            setError("Tidak ada proxy yang lolos uji koneksi.");
            if (state != null) {
                state.log("Proxy: 0 proxy sehat dari " + candidates.size() + " kandidat, lanjut koneksi langsung.");
            }
            return false;
        }
        if (state != null) {
            state.log("Proxy: " + healthy.size() + " sehat dari " + candidates.size() + " kandidat.");
        }
        return true;
    }

    public ProxyEntry nextProxy() {
        synchronized (lock) {
            int n = proxies.size();
            if (n == 0) {
                return null;
            }
            long now = System.currentTimeMillis();
            for (int i = 0; i < n; i++) {
                int idx = (cursor + i) % n;
                ProxyEntry e = proxies.get(idx);
                if (e.blockedUntilMs <= now) {
                    cursor = (idx + 1) % n;
                    return e;
                }
            }
            return null;
        }
    }

    private boolean hasAvailableLocked(long now) {
        for (ProxyEntry e : proxies) {
            if (e.blockedUntilMs <= now) {
                return true;
            }
        }
        return false;
    }

    public void markRateLimited(ProxyEntry entry) {
        if (entry == null) {
            return;
        }
        entry.blockedUntilMs = System.currentTimeMillis() + RATE_LIMIT_COOLDOWN_MS;
    }

    public void markFailed(ProxyEntry entry) {
        if (entry == null) {
            return;
        }
        entry.blockedUntilMs = System.currentTimeMillis() + FAILURE_COOLDOWN_MS;
    }

    public int healthyCount() {
        synchronized (lock) {
            return proxies.size();
        }
    }

    public static String testSource(String url, TranslationState state)
            throws TranslationState.CancelledException {
        ProxyRotator rotator = new ProxyRotator(url);
        boolean ok = rotator.ensureReady(state, true);
        if (!ok) {
            String err = rotator.getLastError();
            return IoUtils.isBlank(err) ? "Tidak ada proxy sehat." : ("Gagal: " + err);
        }
        return rotator.getSummary();
    }

    private void setError(String msg) {
        synchronized (lock) {
            lastError = msg == null ? "" : msg;
        }
    }

    private static List<ProxyEntry> fetchCandidates(String sourceUrl, TranslationState state)
            throws IOException, TranslationState.CancelledException {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(sourceUrl);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(FETCH_CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(FETCH_READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code);
            }
            InputStream is = conn.getInputStream();
            String body;
            try {
                body = is == null ? "" : IoUtils.readAllText(is);
            } finally {
                if (is != null) {
                    is.close();
                }
            }
            List<ProxyEntry> out = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            String[] lines = body.split("\\r?\\n");
            for (int i = 0; i < lines.length && out.size() < MAX_CANDIDATES; i++) {
                if (state != null) {
                    state.checkCancelled();
                }
                ProxyEntry entry = parseProxyLine(lines[i]);
                if (entry == null) {
                    continue;
                }
                String key = entry.address();
                if (seen.add(key)) {
                    out.add(entry);
                }
            }
            return out;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static ProxyEntry parseProxyLine(String rawLine) {
        if (rawLine == null) {
            return null;
        }
        String line = rawLine.trim();
        if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) {
            return null;
        }
        int hash = line.indexOf('#');
        if (hash >= 0) {
            line = line.substring(0, hash).trim();
        }
        int ws = line.indexOf(' ');
        if (ws > 0) {
            line = line.substring(0, ws);
        }
        String lower = line.toLowerCase(Locale.US);
        if (lower.startsWith("http://")) {
            line = line.substring(7);
        } else if (lower.startsWith("https://")) {
            line = line.substring(8);
        } else if (line.contains("://")) {
            return null;
        }
        int slash = line.indexOf('/');
        if (slash >= 0) {
            line = line.substring(0, slash);
        }
        if (line.isEmpty() || line.indexOf('@') >= 0 || line.indexOf(' ') >= 0 || line.indexOf('\t') >= 0) {
            return null;
        }
        int colon = line.lastIndexOf(':');
        if (colon <= 0 || colon >= line.length() - 1) {
            return null;
        }
        String host = line.substring(0, colon).trim();
        String portStr = line.substring(colon + 1).trim();
        if (host.isEmpty() || host.indexOf(':') >= 0 || host.indexOf('[') >= 0) {
            return null;
        }
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '.' || c == '-')) {
                return null;
            }
        }
        int port;
        try {
            port = Integer.parseInt(portStr);
        } catch (NumberFormatException e) {
            return null;
        }
        if (port < 1 || port > 65535) {
            return null;
        }
        try {
            InetSocketAddress addr = new InetSocketAddress(host, port);
            Proxy proxy = new Proxy(Proxy.Type.HTTP, addr);
            return new ProxyEntry(host, port, proxy);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static List<ProxyEntry> validateCandidates(List<ProxyEntry> candidates, TranslationState state)
            throws TranslationState.CancelledException {
        if (candidates.isEmpty()) {
            return Collections.emptyList();
        }
        int workers = Math.min(VALIDATION_WORKERS, candidates.size());
        final AtomicInteger threadSeq = new AtomicInteger(1);
        ThreadFactory threadFactory = new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "ProxyCheck-" + threadSeq.getAndIncrement());
                t.setDaemon(true);
                return t;
            }
        };
        ExecutorService executor = Executors.newFixedThreadPool(workers, threadFactory);
        ExecutorCompletionService<ProxyEntry> completion = new ExecutorCompletionService<>(executor);
        AtomicBoolean stop = new AtomicBoolean(false);
        List<Future<ProxyEntry>> futures = new ArrayList<>();
        for (final ProxyEntry entry : candidates) {
            futures.add(completion.submit(() -> {
                if (stop.get()) {
                    return null;
                }
                return testProxy(entry, stop) ? entry : null;
            }));
        }

        List<ProxyEntry> healthy = new ArrayList<>();
        int completed = 0;
        long deadline = System.currentTimeMillis() + VALIDATION_TOTAL_TIMEOUT_MS;
        try {
            while (completed < futures.size() && healthy.size() < MAX_HEALTHY) {
                if (state != null) {
                    state.checkCancelled();
                }
                if (System.currentTimeMillis() >= deadline) {
                    break;
                }
                Future<ProxyEntry> f = completion.poll(200L, TimeUnit.MILLISECONDS);
                if (f == null) {
                    continue;
                }
                completed++;
                try {
                    ProxyEntry e = f.get();
                    if (e != null) {
                        healthy.add(e);
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TranslationState.CancelledException("Proses proxy terinterupsi.");
        } finally {
            stop.set(true);
            executor.shutdownNow();
        }
        return healthy;
    }

    private static boolean testProxy(ProxyEntry entry, AtomicBoolean stop) {
        HttpURLConnection conn = null;
        try {
            if (stop.get()) {
                return false;
            }
            URL url = new URL(VALIDATE_URL);
            conn = (HttpURLConnection) url.openConnection(entry.proxy);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(VALIDATE_CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(VALIDATE_READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
            if (is != null) {
                try {
                    byte[] buf = new byte[512];
                    int total = 0;
                    int read;
                    while (total < 2048 && (read = is.read(buf)) >= 0) {
                        total += read;
                    }
                } finally {
                    is.close();
                }
            }
            return code >= 200 && code < 400;
        } catch (IOException e) {
            return false;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
