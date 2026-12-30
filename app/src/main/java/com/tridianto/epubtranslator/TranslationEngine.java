package com.tridianto.epubtranslator;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.jsoup.parser.Parser;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class TranslationEngine {

    public static final class FatalTranslationException extends IOException {
        public FatalTranslationException(String message) {
            super(message);
        }
    }

    private static final int CONNECT_TIMEOUT_MS = 20000;
    private static final int READ_TIMEOUT_MS = 90000;
    private static final int PROXY_CONNECT_TIMEOUT_MS = 8000;
    private static final int PROXY_READ_TIMEOUT_MS = 60000;
    private static final int MAX_RETRIES = 4;
    private static final int MAX_PROXY_ATTEMPTS = 5;
    private static final int DEEPL_MAX_TEXTS = 50;
    private static final int DEEPL_MAX_TEXT_BYTES = 64 * 1024;
    private static final String NL_TOKEN = " [[BRNL]] ";
    private static final String USER_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36";

    private final AppConfig.JobConfig config;
    private final ProxyRotator proxyRotator;
    private String lastDetectedMyMemoryLang = "";
    private boolean proxyFallbackNotified = false;

    public TranslationEngine(AppConfig.JobConfig config) {
        this.config = config;
        this.proxyRotator = config.proxyEnabled ? new ProxyRotator(config.proxyUrl) : null;
    }

    public List<String> translateBatch(List<String> texts, TranslationState state)
            throws IOException, TranslationState.CancelledException {
        if (texts == null || texts.isEmpty()) {
            return Collections.emptyList();
        }
        state.checkCancelled();

        if (AppConfig.ENGINE_GEMINI.equals(config.engine)) {
            return translateGeminiBatch(texts, state);
        } else if (AppConfig.ENGINE_DEEPL.equals(config.engine)) {
            return translateDeepLBatch(texts, state);
        } else if (AppConfig.ENGINE_MYMEMORY.equals(config.engine)) {
            return translateMyMemoryBatch(texts, state);
        } else {
            return translateGoogleBatch(texts, state);
        }
    }

    public static String testGeminiConnection(String apiKey, String model) throws IOException {
        String key = apiKey == null ? "" : apiKey.trim();
        if (key.isEmpty()) {
            throw new IOException("API Key Gemini masih kosong.");
        }
        String mdl = IoUtils.isBlank(model) ? AppConfig.GEMINI_MODEL_PRESETS[0] : model.trim();
        String url = "https://generativelanguage.googleapis.com/v1beta/models/"
                + urlEncode(mdl) + ":generateContent";

        JSONObject body = new JSONObject();
        try {
            JSONArray parts = new JSONArray();
            parts.put(new JSONObject().put("text", "Translate to Indonesian and reply with only the translated phrase: Good morning, adventurer."));
            JSONObject userMsg = new JSONObject().put("role", "user").put("parts", parts);
            body.put("contents", new JSONArray().put(userMsg));
            body.put("generationConfig", new JSONObject().put("temperature", 0.1));
        } catch (JSONException e) {
            throw new IOException("Gagal membangun request JSON: " + e.getMessage(), e);
        }

        Map<String, String> headers = new HashMap<>();
        headers.put("x-goog-api-key", key);
        headers.put("Content-Type", "application/json; charset=UTF-8");

        HttpResponse resp = doHttpRequest("POST", url, headers, body.toString().getBytes(StandardCharsets.UTF_8),
                key, null, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        if (resp.code < 200 || resp.code >= 300) {
            String err = extractGoogleApiError(resp.body, key);
            throw new IOException("HTTP " + resp.code + ": " + err);
        }
        String text = extractGeminiText(resp.body);
        if (IoUtils.isBlank(text)) {
            throw new IOException("Respons Gemini kosong.");
        }
        return "Berhasil (" + mdl + "): " + text.trim();
    }

    public static String testDeepLConnection(String apiKey) throws IOException {
        String key = apiKey == null ? "" : apiKey.trim();
        if (key.isEmpty()) {
            throw new IOException("API Key DeepL masih kosong.");
        }
        String url = deepLBaseUrl(key) + "/v2/translate";
        JSONObject payload = new JSONObject();
        try {
            JSONArray texts = new JSONArray();
            texts.put("Good morning, adventurer.");
            payload.put("text", texts);
            payload.put("target_lang", "ID");
        } catch (JSONException e) {
            throw new IOException("Gagal membangun request JSON DeepL: " + e.getMessage(), e);
        }
        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "DeepL-Auth-Key " + key);
        headers.put("Content-Type", "application/json; charset=UTF-8");
        headers.put("User-Agent", USER_AGENT);

        HttpResponse resp = doHttpRequest("POST", url, headers,
                payload.toString().getBytes(StandardCharsets.UTF_8), key, null,
                CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        if (resp.code < 200 || resp.code >= 300) {
            throw new IOException("HTTP " + resp.code + ": " + extractDeepLError(resp.body, key));
        }
        List<String> out = parseDeepLTranslations(resp.body);
        if (out.isEmpty() || IoUtils.isBlank(out.get(0))) {
            throw new IOException("Respons DeepL kosong.");
        }
        String plan = isDeepLFreeKey(key) ? "Free" : "Pro";
        return "Berhasil (DeepL " + plan + "): " + out.get(0).trim();
    }

    // ==================== GOOGLE TRANSLATE ====================

    private List<String> translateGoogleBatch(List<String> texts, TranslationState state)
            throws IOException, TranslationState.CancelledException {
        List<String> results = new ArrayList<>(texts.size());
        int idx = 0;
        while (idx < texts.size()) {
            state.checkCancelled();
            List<String> chunk = new ArrayList<>();
            int charCount = 0;
            while (idx < texts.size() && chunk.size() < 15) {
                String t = texts.get(idx);
                if (!chunk.isEmpty() && charCount + t.length() > 1600) {
                    break;
                }
                chunk.add(t);
                charCount += t.length() + 1;
                idx++;
                if (t.length() > 1200) {
                    break;
                }
            }

            if (chunk.size() == 1) {
                String single = chunk.get(0);
                results.add(translateGoogleSingle(single, state));
            } else {
                StringBuilder joined = new StringBuilder();
                for (int i = 0; i < chunk.size(); i++) {
                    if (i > 0) {
                        joined.append('\n');
                    }
                    joined.append(chunk.get(i).replace("\r\n", NL_TOKEN).replace("\r", NL_TOKEN).replace("\n", NL_TOKEN));
                }
                String translatedAll = callGoogleTranslateWithRetry(joined.toString(), state);
                String[] parts = translatedAll.split("\n", -1);
                if (parts.length == chunk.size() + 1 && parts[parts.length - 1].trim().isEmpty()) {
                    String[] trimmed = new String[chunk.size()];
                    System.arraycopy(parts, 0, trimmed, 0, chunk.size());
                    parts = trimmed;
                }
                boolean valid = (parts.length == chunk.size());
                if (valid) {
                    for (int i = 0; i < chunk.size(); i++) {
                        if (!IoUtils.isBlank(chunk.get(i)) && IoUtils.isBlank(parts[i])) {
                            valid = false;
                            break;
                        }
                    }
                }
                if (valid) {
                    for (String p : parts) {
                        results.add(p.replace(NL_TOKEN, "\n").replace("[[BRNL]]", "\n").trim());
                    }
                    delayAfterCall(state);
                } else {
                    state.log("Batch Google Translate bergeser barisnya (" + parts.length + "/" + chunk.size() + "), beralih ke per-paragraf…");
                    delayAfterCall(state);
                    for (String item : chunk) {
                        results.add(translateGoogleSingle(item, state));
                    }
                }
            }
        }
        return results;
    }

    private String translateGoogleSingle(String text, TranslationState state)
            throws IOException, TranslationState.CancelledException {
        if (IoUtils.isBlank(text) || !IoUtils.hasTranslatableLetter(text)) {
            return text;
        }
        List<String> pieces = splitByCharLimit(text, 3000);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < pieces.size(); i++) {
            state.checkCancelled();
            String part = pieces.get(i);
            String translated = callGoogleTranslateWithRetry(part, state);
            if (i > 0 && out.length() > 0 && !endsWithWhitespace(out)) {
                out.append(' ');
            }
            out.append(translated);
            delayAfterCall(state);
        }
        return out.toString();
    }

    private String callGoogleTranslateWithRetry(String text, TranslationState state)
            throws IOException, TranslationState.CancelledException {
        String sl = IoUtils.isBlank(config.srcLang) ? "auto" : config.srcLang;
        String tl = config.tgtLang;
        String queryBase = "https://translate.googleapis.com/translate_a/single?client=gtx&sl="
                + urlEncode(sl) + "&tl=" + urlEncode(tl) + "&dt=t";

        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", USER_AGENT);

        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            state.checkCancelled();
            try {
                HttpResponse resp;
                if (text.length() <= 700) {
                    String fullUrl = queryBase + "&q=" + urlEncode(text);
                    resp = doRequest("GET", fullUrl, headers, null, "", state);
                } else {
                    headers.put("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
                    byte[] body = ("q=" + urlEncode(text)).getBytes(StandardCharsets.UTF_8);
                    resp = doRequest("POST", queryBase, headers, body, "", state);
                }
                if (resp.code == 429 || resp.code >= 500) {
                    if (attempt == MAX_RETRIES) {
                        throw new IOException("Google Translate HTTP " + resp.code + " setelah beberapa percobaan.");
                    }
                    long waitMs = computeBackoffMs(attempt, resp.retryAfterSeconds);
                    state.log("Google Translate HTTP " + resp.code + ", tunggu " + (waitMs / 1000) + " dtk…");
                    state.sleepInterruptible(waitMs);
                    continue;
                }
                if (resp.code < 200 || resp.code >= 300) {
                    throw new IOException("Google Translate HTTP " + resp.code + ": " + trimSnippet(resp.body));
                }
                return parseGoogleResponse(resp.body);
            } catch (IOException e) {
                if (attempt == MAX_RETRIES) {
                    throw e;
                }
                long waitMs = computeBackoffMs(attempt, -1);
                state.log("Koneksi Google Translate terganggu, coba lagi dalam " + (waitMs / 1000) + " dtk…");
                state.sleepInterruptible(waitMs);
            }
        }
        throw new IOException("Gagal menghubungi Google Translate.");
    }

    private static String parseGoogleResponse(String jsonBody) throws IOException {
        try {
            JSONArray root = new JSONArray(jsonBody);
            JSONArray sentences = root.optJSONArray(0);
            if (sentences == null) {
                throw new IOException("Format respons Google Translate tidak dikenali.");
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < sentences.length(); i++) {
                JSONArray piece = sentences.optJSONArray(i);
                if (piece != null) {
                    sb.append(piece.optString(0, ""));
                }
            }
            return sb.toString();
        } catch (JSONException e) {
            throw new IOException("Gagal membaca JSON Google Translate: " + e.getMessage(), e);
        }
    }

    // ==================== MYMEMORY API ====================

    private List<String> translateMyMemoryBatch(List<String> texts, TranslationState state)
            throws IOException, TranslationState.CancelledException {
        List<String> results = new ArrayList<>(texts.size());
        for (String text : texts) {
            state.checkCancelled();
            if (IoUtils.isBlank(text) || !IoUtils.hasTranslatableLetter(text)) {
                results.add(text);
                continue;
            }
            String src = config.srcLang;
            if (IoUtils.isBlank(src) || "auto".equals(src)) {
                src = IoUtils.detectScriptLanguage(text);
                if (!src.equals(lastDetectedMyMemoryLang)) {
                    lastDetectedMyMemoryLang = src;
                    state.log("MyMemory mendeteksi bahasa sumber: " + src);
                }
            }
            if (src.equals(config.tgtLang)) {
                results.add(text);
                continue;
            }

            List<String> chunks = splitByUtf8Bytes(text, 430);
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < chunks.size(); i++) {
                state.checkCancelled();
                String translated = callMyMemoryWithRetry(chunks.get(i), src, config.tgtLang, state);
                if (i > 0 && out.length() > 0 && !endsWithWhitespace(out)) {
                    out.append(' ');
                }
                out.append(translated);
                delayAfterCall(state);
            }
            results.add(out.toString());
        }
        return results;
    }

    private String callMyMemoryWithRetry(String text, String src, String tgt, TranslationState state)
            throws IOException, TranslationState.CancelledException {
        StringBuilder urlSb = new StringBuilder("https://api.mymemory.translated.net/get?q=");
        urlSb.append(urlEncode(text));
        urlSb.append("&langpair=").append(urlEncode(src + "|" + tgt));
        if (!IoUtils.isBlank(config.myMemoryEmail)) {
            urlSb.append("&de=").append(urlEncode(config.myMemoryEmail));
        }
        String url = urlSb.toString();
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", USER_AGENT);

        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            state.checkCancelled();
            try {
                HttpResponse resp = doRequest("GET", url, headers, null, "", state);
                if (resp.code == 429) {
                    throw new FatalTranslationException("Kuota harian MyMemory habis (HTTP 429). Gunakan email MyMemory, ganti engine ke Google/Gemini, atau lanjutkan besok (progres aman di cache).");
                }
                if (resp.code >= 500) {
                    if (attempt == MAX_RETRIES) {
                        throw new IOException("MyMemory HTTP " + resp.code);
                    }
                    long waitMs = computeBackoffMs(attempt, resp.retryAfterSeconds);
                    state.log("MyMemory HTTP " + resp.code + ", tunggu " + (waitMs / 1000) + " dtk…");
                    state.sleepInterruptible(waitMs);
                    continue;
                }
                if (resp.code < 200 || resp.code >= 300) {
                    throw new IOException("MyMemory HTTP " + resp.code + ": " + trimSnippet(resp.body));
                }

                JSONObject obj = new JSONObject(resp.body);
                int status = obj.optInt("responseStatus", 200);
                JSONObject data = obj.optJSONObject("responseData");
                String translated = data == null ? "" : data.optString("translatedText", "");
                String details = obj.optString("responseDetails", "");

                String upperTr = translated.toUpperCase(Locale.US);
                String upperDet = details.toUpperCase(Locale.US);
                if (status == 429 || upperTr.contains("YOU USED ALL AVAILABLE FREE TRANSLATIONS")
                        || upperDet.contains("YOU USED ALL AVAILABLE FREE TRANSLATIONS")) {
                    throw new FatalTranslationException("Kuota gratis MyMemory harian sudah habis. Progres tersimpan di cache—bisa dilanjutkan besok atau ganti engine.");
                }
                if (status >= 400) {
                    throw new IOException("MyMemory status " + status + ": " + (details.isEmpty() ? translated : details));
                }
                if (translated.indexOf('&') >= 0 && translated.indexOf(';') >= 0) {
                    translated = Parser.unescapeEntities(translated, false);
                }
                return translated;
            } catch (FatalTranslationException e) {
                throw e;
            } catch (JSONException | IOException e) {
                if (attempt == MAX_RETRIES) {
                    throw new IOException("Gagal MyMemory: " + e.getMessage(), e);
                }
                long waitMs = computeBackoffMs(attempt, -1);
                state.log("MyMemory error (" + trimSnippet(e.getMessage()) + "), coba lagi dalam " + (waitMs / 1000) + " dtk…");
                state.sleepInterruptible(waitMs);
            }
        }
        throw new IOException("Gagal menghubungi MyMemory API.");
    }

    // ==================== DEEPL API ====================

    private static boolean isDeepLFreeKey(String key) {
        return key != null && key.trim().toLowerCase(Locale.US).endsWith(":fx");
    }

    private static String deepLBaseUrl(String key) {
        return isDeepLFreeKey(key) ? "https://api-free.deepl.com" : "https://api.deepl.com";
    }

    private static String toDeepLSourceLang(String code) {
        if (IoUtils.isBlank(code) || "auto".equals(code)) {
            return null;
        }
        if ("en".equals(code)) return "EN";
        if ("ja".equals(code)) return "JA";
        if ("zh-CN".equals(code) || "zh-TW".equals(code)) return "ZH";
        if ("ko".equals(code)) return "KO";
        if ("ru".equals(code)) return "RU";
        if ("fr".equals(code)) return "FR";
        if ("de".equals(code)) return "DE";
        if ("es".equals(code)) return "ES";
        if ("id".equals(code)) return "ID";
        if ("ms".equals(code)) return "MS";
        return code.toUpperCase(Locale.US);
    }

    private static String toDeepLTargetLang(String code) {
        if (IoUtils.isBlank(code)) {
            return null;
        }
        if ("en".equals(code)) return "EN-US";
        if ("zh-CN".equals(code)) return "ZH-HANS";
        if ("zh-TW".equals(code)) return "ZH-HANT";
        if ("ja".equals(code)) return "JA";
        if ("ko".equals(code)) return "KO";
        if ("ru".equals(code)) return "RU";
        if ("fr".equals(code)) return "FR";
        if ("de".equals(code)) return "DE";
        if ("es".equals(code)) return "ES";
        if ("id".equals(code)) return "ID";
        if ("ms".equals(code)) return "MS";
        return code.toUpperCase(Locale.US);
    }

    private List<String> translateDeepLBatch(List<String> texts, TranslationState state)
            throws IOException, TranslationState.CancelledException {
        if (IoUtils.isBlank(config.deeplKey)) {
            throw new FatalTranslationException("API Key DeepL belum diisi.");
        }
        String tgt = toDeepLTargetLang(config.tgtLang);
        if (IoUtils.isBlank(tgt)) {
            throw new FatalTranslationException("Bahasa tujuan DeepL belum dipilih.");
        }
        String src = toDeepLSourceLang(config.srcLang);

        List<String> results = new ArrayList<>(texts.size());
        for (int i = 0; i < texts.size(); i++) {
            results.add(null);
        }

        List<String> pendingTexts = new ArrayList<>();
        List<Integer> pendingIndices = new ArrayList<>();
        int pendingBytes = 0;
        for (int i = 0; i < texts.size(); i++) {
            state.checkCancelled();
            String t = texts.get(i);
            if (IoUtils.isBlank(t) || !IoUtils.hasTranslatableLetter(t)) {
                results.set(i, t);
                continue;
            }
            int bytes = IoUtils.utf8ByteLength(t);
            if (bytes > DEEPL_MAX_TEXT_BYTES) {
                results.set(i, translateDeepLSingle(t, src, tgt, state));
                continue;
            }
            if (!pendingTexts.isEmpty()
                    && (pendingTexts.size() >= DEEPL_MAX_TEXTS || pendingBytes + bytes > DEEPL_MAX_TEXT_BYTES)) {
                flushDeepLPending(pendingTexts, pendingIndices, results, src, tgt, state);
                pendingTexts.clear();
                pendingIndices.clear();
                pendingBytes = 0;
            }
            pendingTexts.add(t);
            pendingIndices.add(i);
            pendingBytes += bytes;
        }
        if (!pendingTexts.isEmpty()) {
            flushDeepLPending(pendingTexts, pendingIndices, results, src, tgt, state);
        }
        for (int i = 0; i < results.size(); i++) {
            if (results.get(i) == null) {
                results.set(i, texts.get(i));
            }
        }
        return results;
    }

    private void flushDeepLPending(
            List<String> pendingTexts,
            List<Integer> pendingIndices,
            List<String> results,
            String src,
            String tgt,
            TranslationState state) throws IOException, TranslationState.CancelledException {
        List<String> translated = callDeepLRequest(pendingTexts, src, tgt, state);
        boolean valid = translated.size() == pendingTexts.size();
        if (valid) {
            for (int i = 0; i < pendingTexts.size(); i++) {
                if (!IoUtils.isBlank(pendingTexts.get(i)) && IoUtils.isBlank(translated.get(i))) {
                    valid = false;
                    break;
                }
            }
        }
        if (valid) {
            for (int i = 0; i < translated.size(); i++) {
                results.set(pendingIndices.get(i), translated.get(i));
            }
            delayAfterCall(state);
        } else {
            state.log("Batch DeepL tidak sesuai (" + translated.size() + "/" + pendingTexts.size()
                    + "), beralih per-paragraf…");
            for (int i = 0; i < pendingTexts.size(); i++) {
                results.set(pendingIndices.get(i), translateDeepLSingle(pendingTexts.get(i), src, tgt, state));
            }
        }
    }

    private String translateDeepLSingle(String text, String src, String tgt, TranslationState state)
            throws IOException, TranslationState.CancelledException {
        if (IoUtils.isBlank(text) || !IoUtils.hasTranslatableLetter(text)) {
            return text;
        }
        List<String> pieces = splitByUtf8Bytes(text, DEEPL_MAX_TEXT_BYTES);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < pieces.size(); i++) {
            state.checkCancelled();
            List<String> one = callDeepLRequest(Collections.singletonList(pieces.get(i)), src, tgt, state);
            if (one.size() != 1) {
                throw new IOException("Jumlah terjemahan DeepL tidak sesuai (" + one.size() + "/1).");
            }
            String tr = one.get(0);
            if (i > 0 && out.length() > 0 && !endsWithWhitespace(out)) {
                out.append(' ');
            }
            out.append(tr);
            delayAfterCall(state);
        }
        return out.toString();
    }

    private List<String> callDeepLRequest(List<String> texts, String src, String tgt, TranslationState state)
            throws IOException, TranslationState.CancelledException {
        String url = deepLBaseUrl(config.deeplKey) + "/v2/translate";
        JSONObject payload = new JSONObject();
        try {
            JSONArray arr = new JSONArray();
            for (String t : texts) {
                arr.put(t);
            }
            payload.put("text", arr);
            payload.put("target_lang", tgt);
            if (!IoUtils.isBlank(src)) {
                payload.put("source_lang", src);
            }
        } catch (JSONException e) {
            throw new IOException("Gagal menyusun payload DeepL: " + e.getMessage(), e);
        }
        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "DeepL-Auth-Key " + config.deeplKey);
        headers.put("Content-Type", "application/json; charset=UTF-8");
        headers.put("User-Agent", USER_AGENT);
        byte[] bodyBytes = payload.toString().getBytes(StandardCharsets.UTF_8);

        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            state.checkCancelled();
            try {
                HttpResponse resp = doRequest("POST", url, headers, bodyBytes, config.deeplKey, state);
                if (resp.code == 456) {
                    throw new FatalTranslationException(
                            "Kuota DeepL habis (HTTP 456). Perpanjang paket atau tunggu periode berikutnya.");
                }
                if (resp.code == 400 || resp.code == 401 || resp.code == 403 || resp.code == 404) {
                    throw new FatalTranslationException("DeepL API HTTP " + resp.code + ": "
                            + extractDeepLError(resp.body, config.deeplKey));
                }
                if (resp.code == 429 || resp.code >= 500) {
                    if (attempt == MAX_RETRIES) {
                        throw new IOException("DeepL API HTTP " + resp.code + ": "
                                + extractDeepLError(resp.body, config.deeplKey));
                    }
                    long waitMs = computeBackoffMs(attempt, resp.retryAfterSeconds);
                    state.log("DeepL HTTP " + resp.code + ", tunggu " + (waitMs / 1000) + " dtk…");
                    state.sleepInterruptible(waitMs);
                    continue;
                }
                if (resp.code < 200 || resp.code >= 300) {
                    throw new IOException("DeepL API HTTP " + resp.code + ": "
                            + extractDeepLError(resp.body, config.deeplKey));
                }
                return parseDeepLTranslations(resp.body);
            } catch (FatalTranslationException e) {
                throw e;
            } catch (IOException e) {
                if (attempt == MAX_RETRIES) {
                    throw e;
                }
                long waitMs = computeBackoffMs(attempt, -1);
                state.log("DeepL error: " + IoUtils.redactSecret(trimSnippet(e.getMessage()), config.deeplKey)
                        + " — ulang dalam " + (waitMs / 1000) + " dtk…");
                state.sleepInterruptible(waitMs);
            }
        }
        throw new IOException("Gagal menghubungi DeepL API.");
    }

    private static List<String> parseDeepLTranslations(String jsonBody) throws IOException {
        try {
            JSONObject root = new JSONObject(jsonBody);
            JSONArray translations = root.optJSONArray("translations");
            if (translations == null) {
                throw new IOException("Format respons DeepL tidak dikenali.");
            }
            List<String> out = new ArrayList<>(translations.length());
            for (int i = 0; i < translations.length(); i++) {
                JSONObject item = translations.optJSONObject(i);
                if (item == null) {
                    out.add("");
                } else {
                    out.add(item.optString("text", ""));
                }
            }
            return out;
        } catch (JSONException e) {
            throw new IOException("Gagal membaca JSON DeepL: " + e.getMessage(), e);
        }
    }

    private static String extractDeepLError(String body, String secret) {
        String msg = "";
        if (!IoUtils.isBlank(body)) {
            try {
                JSONObject obj = new JSONObject(body);
                msg = obj.optString("message", "");
            } catch (JSONException ignored) {
            }
            if (msg.isEmpty()) {
                msg = trimSnippet(body);
            }
        }
        return IoUtils.redactSecret(msg, secret);
    }

    // ==================== GEMINI API ====================

    private List<String> translateGeminiBatch(List<String> texts, TranslationState state)
            throws IOException, TranslationState.CancelledException {
        if (IoUtils.isBlank(config.geminiKey)) {
            throw new FatalTranslationException("API Key Gemini belum diisi.");
        }
        List<String> out = new ArrayList<>(texts.size());
        int step = Math.max(1, config.geminiBatch);
        for (int start = 0; start < texts.size(); start += step) {
            state.checkCancelled();
            int end = Math.min(texts.size(), start + step);
            List<String> sub = texts.subList(start, end);
            List<String> translatedSub = callGeminiSubBatch(sub, state);
            out.addAll(translatedSub);
            delayAfterCall(state);
        }
        return out;
    }

    private List<String> callGeminiSubBatch(List<String> sub, TranslationState state)
            throws IOException, TranslationState.CancelledException {
        String url = "https://generativelanguage.googleapis.com/v1beta/models/"
                + urlEncode(config.geminiModel) + ":generateContent";

        String srcDesc = AppConfig.getLangDisplayName(config.srcLang);
        String tgtDesc = AppConfig.getLangDisplayName(config.tgtLang);
        StringBuilder sysSb = new StringBuilder();
        sysSb.append("You are an expert literary translator specializing in novels, light novels, and books. ");
        sysSb.append("Translate each entry from ").append(srcDesc).append(" into natural, fluent ").append(tgtDesc).append(". ");
        sysSb.append("Preserve tone, dialogue voice, paragraph flow, character names, and emotional nuance. ");
        sysSb.append("CRITICAL: Preserve any placeholder tokens matching [[T0]], [[/T0]], [[T1]], [[/T1]], [[V0]], [[V1]], etc. EXACTLY as written, without altering, translating, duplicating, or deleting them. ");
        sysSb.append("Return ONLY a valid JSON array where each element is {\"id\": <exact integer id>, \"t\": \"<translated text>\"} with the exact same count and ids as the input array.");
        if (!IoUtils.isBlank(config.geminiGlossary)) {
            sysSb.append("\nAdditional style/glossary instructions from the user:\n").append(config.geminiGlossary);
        }

        JSONArray inputArray = new JSONArray();
        try {
            for (int i = 0; i < sub.size(); i++) {
                JSONObject item = new JSONObject();
                item.put("id", i);
                item.put("t", sub.get(i));
                inputArray.put(item);
            }
        } catch (JSONException e) {
            throw new IOException("Gagal membuat input JSON Gemini: " + e.getMessage(), e);
        }

        JSONObject payload = new JSONObject();
        try {
            JSONObject sysPart = new JSONObject().put("text", sysSb.toString());
            payload.put("systemInstruction", new JSONObject().put("parts", new JSONArray().put(sysPart)));

            JSONObject userPart = new JSONObject().put("text", inputArray.toString());
            JSONObject userContent = new JSONObject()
                    .put("role", "user")
                    .put("parts", new JSONArray().put(userPart));
            payload.put("contents", new JSONArray().put(userContent));

            JSONObject genConfig = new JSONObject();
            genConfig.put("temperature", 0.3);
            genConfig.put("responseMimeType", "application/json");
            payload.put("generationConfig", genConfig);
        } catch (JSONException e) {
            throw new IOException("Gagal menyusun payload Gemini: " + e.getMessage(), e);
        }

        Map<String, String> headers = new HashMap<>();
        headers.put("x-goog-api-key", config.geminiKey);
        headers.put("Content-Type", "application/json; charset=UTF-8");

        byte[] bodyBytes = payload.toString().getBytes(StandardCharsets.UTF_8);

        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            state.checkCancelled();
            try {
                HttpResponse resp = doRequest("POST", url, headers, bodyBytes, config.geminiKey, state);
                if (resp.code == 400 || resp.code == 401 || resp.code == 403 || resp.code == 404) {
                    String err = extractGoogleApiError(resp.body, config.geminiKey);
                    throw new FatalTranslationException("Gemini API HTTP " + resp.code + " (" + config.geminiModel + "): " + err);
                }
                if (resp.code == 429 || resp.code >= 500) {
                    if (attempt == MAX_RETRIES) {
                        String err = extractGoogleApiError(resp.body, config.geminiKey);
                        throw new IOException("Gemini API HTTP " + resp.code + ": " + err);
                    }
                    long waitMs = computeBackoffMs(attempt, resp.retryAfterSeconds);
                    state.log("Gemini HTTP " + resp.code + " (rate limit/server), tunggu " + (waitMs / 1000) + " dtk…");
                    state.sleepInterruptible(waitMs);
                    continue;
                }
                if (resp.code < 200 || resp.code >= 300) {
                    String err = extractGoogleApiError(resp.body, config.geminiKey);
                    throw new IOException("Gemini API HTTP " + resp.code + ": " + err);
                }

                GeminiParsed parsed = parseGeminiCandidates(resp.body);
                if ("MAX_TOKENS".equals(parsed.finishReason) && sub.size() > 1) {
                    state.log("Output Gemini terpotong (MAX_TOKENS), memecah batch (" + sub.size() + ") menjadi dua…");
                    return splitAndRetryGemini(sub, state);
                }
                if (IoUtils.isBlank(parsed.text)) {
                    if (sub.size() > 1) {
                        state.log("Respons Gemini kosong (finishReason=" + parsed.finishReason + "), memecah batch…");
                        return splitAndRetryGemini(sub, state);
                    }
                    throw new IOException("Respons Gemini kosong (finishReason=" + parsed.finishReason + ").");
                }

                Map<Integer, String> mapped = parseGeminiTranslationArray(parsed.text);
                if (mapped == null) {
                    if (sub.size() > 1) {
                        state.log("Format JSON Gemini tidak sesuai, memecah batch (" + sub.size() + ") menjadi dua…");
                        return splitAndRetryGemini(sub, state);
                    }
                    // Single item fallback: strip fences and treat raw text only if clearly not JSON error
                    throw new IOException("JSON respons Gemini tidak valid untuk 1 segmen.");
                }

                List<String> finalOut = new ArrayList<>(sub.size());
                List<Integer> missingIndices = new ArrayList<>();
                for (int i = 0; i < sub.size(); i++) {
                    if (mapped.containsKey(i)) {
                        finalOut.add(mapped.get(i));
                    } else {
                        finalOut.add(null);
                        missingIndices.add(i);
                    }
                }
                if (!missingIndices.isEmpty()) {
                    if (sub.size() > 1) {
                        state.log("Gemini melewatkan " + missingIndices.size() + " segmen, mengulang yang kurang…");
                        for (int mi : missingIndices) {
                            List<String> singleRetry = callGeminiSubBatch(Collections.singletonList(sub.get(mi)), state);
                            finalOut.set(mi, singleRetry.get(0));
                            delayAfterCall(state);
                        }
                    } else {
                        throw new IOException("ID 0 tidak ditemukan di respons Gemini.");
                    }
                }
                return finalOut;
            } catch (FatalTranslationException e) {
                throw e;
            } catch (IOException e) {
                if (attempt == MAX_RETRIES) {
                    throw e;
                }
                long waitMs = computeBackoffMs(attempt, -1);
                state.log("Gemini error: " + IoUtils.redactSecret(trimSnippet(e.getMessage()), config.geminiKey)
                        + " — ulang dalam " + (waitMs / 1000) + " dtk…");
                state.sleepInterruptible(waitMs);
            }
        }
        throw new IOException("Gagal memproses batch Gemini.");
    }

    private List<String> splitAndRetryGemini(List<String> sub, TranslationState state)
            throws IOException, TranslationState.CancelledException {
        int mid = sub.size() / 2;
        List<String> result = new ArrayList<>(sub.size());
        result.addAll(callGeminiSubBatch(sub.subList(0, mid), state));
        delayAfterCall(state);
        result.addAll(callGeminiSubBatch(sub.subList(mid, sub.size()), state));
        return result;
    }

    private static final class GeminiParsed {
        final String text;
        final String finishReason;

        GeminiParsed(String text, String finishReason) {
            this.text = text;
            this.finishReason = finishReason;
        }
    }

    private static String extractGeminiText(String body) {
        return parseGeminiCandidates(body).text;
    }

    private static GeminiParsed parseGeminiCandidates(String body) {
        try {
            JSONObject root = new JSONObject(body);
            JSONArray candidates = root.optJSONArray("candidates");
            if (candidates == null || candidates.length() == 0) {
                JSONObject pf = root.optJSONObject("promptFeedback");
                String block = pf == null ? "NO_CANDIDATES" : pf.optString("blockReason", "NO_CANDIDATES");
                return new GeminiParsed("", block);
            }
            JSONObject first = candidates.optJSONObject(0);
            if (first == null) {
                return new GeminiParsed("", "EMPTY");
            }
            String finish = first.optString("finishReason", "");
            JSONObject content = first.optJSONObject("content");
            if (content == null) {
                return new GeminiParsed("", finish);
            }
            JSONArray parts = content.optJSONArray("parts");
            if (parts == null) {
                return new GeminiParsed("", finish);
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.optJSONObject(i);
                if (part == null) {
                    continue;
                }
                // Skip internal reasoning/thought parts on Gemini 2.5 thinking models
                if (part.optBoolean("thought", false)) {
                    continue;
                }
                String t = part.optString("text", "");
                if (!t.isEmpty()) {
                    sb.append(t);
                }
            }
            return new GeminiParsed(sb.toString(), finish);
        } catch (JSONException e) {
            return new GeminiParsed("", "JSON_ERROR");
        }
    }

    private static Map<Integer, String> parseGeminiTranslationArray(String rawText) {
        String cleaned = stripCodeFence(rawText.trim());
        int firstBracket = cleaned.indexOf('[');
        int lastBracket = cleaned.lastIndexOf(']');
        if (firstBracket >= 0 && lastBracket > firstBracket) {
            cleaned = cleaned.substring(firstBracket, lastBracket + 1);
        }
        try {
            JSONArray arr = new JSONArray(cleaned);
            Map<Integer, String> map = new HashMap<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj == null) {
                    continue;
                }
                if (obj.has("id") && obj.has("t") && !obj.isNull("t")) {
                    int idVal = obj.getInt("id");
                    if (idVal >= 0) {
                        map.put(idVal, obj.optString("t", ""));
                    }
                }
            }
            return map;
        } catch (JSONException e) {
            return null;
        }
    }

    private static String stripCodeFence(String s) {
        if (s.startsWith("```")) {
            int firstNl = s.indexOf('\n');
            if (firstNl > 0) {
                s = s.substring(firstNl + 1);
            }
            int endFence = s.lastIndexOf("```");
            if (endFence >= 0) {
                s = s.substring(0, endFence);
            }
        }
        return s.trim();
    }

    private static String extractGoogleApiError(String body, String secret) {
        String msg = "";
        if (!IoUtils.isBlank(body)) {
            try {
                JSONObject obj = new JSONObject(body);
                JSONObject err = obj.optJSONObject("error");
                if (err != null) {
                    msg = err.optString("message", "");
                }
            } catch (JSONException ignored) {
            }
            if (msg.isEmpty()) {
                msg = trimSnippet(body);
            }
        }
        return IoUtils.redactSecret(msg, secret);
    }

    // ==================== HTTP & TEXT HELPERS ====================

    private static final class HttpResponse {
        final int code;
        final String body;
        final int retryAfterSeconds;

        HttpResponse(int code, String body, int retryAfterSeconds) {
            this.code = code;
            this.body = body;
            this.retryAfterSeconds = retryAfterSeconds;
        }
    }

    private HttpResponse doRequest(
            String method,
            String urlStr,
            Map<String, String> headers,
            byte[] bodyBytes,
            String secretToRedact,
            TranslationState state) throws IOException, TranslationState.CancelledException {
        if (proxyRotator == null || !proxyRotator.hasSourceUrl()) {
            if (proxyRotator != null) {
                notifyProxyFallback(state);
            }
            return doHttpRequest(method, urlStr, headers, bodyBytes, secretToRedact,
                    null, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        }

        proxyRotator.ensureReady(state, false);
        int attempts = 0;
        while (attempts < MAX_PROXY_ATTEMPTS) {
            state.checkCancelled();
            ProxyRotator.ProxyEntry entry = proxyRotator.nextProxy();
            if (entry == null) {
                break;
            }
            attempts++;
            try {
                HttpResponse resp = doHttpRequest(method, urlStr, headers, bodyBytes, secretToRedact,
                        entry.proxy, PROXY_CONNECT_TIMEOUT_MS, PROXY_READ_TIMEOUT_MS);
                if (resp.code == 429) {
                    proxyRotator.markRateLimited(entry);
                    state.log("Proxy " + entry.address() + " kena HTTP 429, rotasi… ("
                            + attempts + "/" + MAX_PROXY_ATTEMPTS + ")");
                    continue;
                }
                if (resp.code == 403 || resp.code == 407 || resp.code >= 500) {
                    proxyRotator.markFailed(entry);
                    state.log("Proxy " + entry.address() + " HTTP " + resp.code + ", coba proxy lain…");
                    continue;
                }
                return resp;
            } catch (IOException e) {
                proxyRotator.markFailed(entry);
                state.log("Proxy " + entry.address() + " gagal (" + trimSnippet(e.getMessage())
                        + "), coba proxy lain…");
            }
        }
        notifyProxyFallback(state);
        return doHttpRequest(method, urlStr, headers, bodyBytes, secretToRedact,
                null, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
    }

    private void notifyProxyFallback(TranslationState state) {
        if (!proxyFallbackNotified) {
            proxyFallbackNotified = true;
            state.log("Proxy: tidak ada proxy sehat yang tersedia, memakai koneksi langsung sementara.");
        }
    }

    private static HttpResponse doHttpRequest(
            String method,
            String urlStr,
            Map<String, String> headers,
            byte[] bodyBytes,
            String secretToRedact,
            Proxy proxy,
            int connectTimeoutMs,
            int readTimeoutMs) throws IOException {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) (proxy == null ? url.openConnection() : url.openConnection(proxy));
            conn.setRequestMethod(method);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setInstanceFollowRedirects(true);
            conn.setUseCaches(false);
            if (headers != null) {
                for (Map.Entry<String, String> h : headers.entrySet()) {
                    conn.setRequestProperty(h.getKey(), h.getValue());
                }
            }
            if (bodyBytes != null) {
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(bodyBytes.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bodyBytes);
                }
            }
            int code = conn.getResponseCode();
            int retryAfter = parseRetryAfter(conn.getHeaderField("Retry-After"));
            InputStream stream = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
            String respBody = stream == null ? "" : IoUtils.readAllText(stream);
            if (stream != null) {
                stream.close();
            }
            return new HttpResponse(code, respBody, retryAfter);
        } catch (IOException e) {
            throw new IOException(IoUtils.redactSecret(e.getMessage(), secretToRedact), e);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static int parseRetryAfter(String headerVal) {
        if (IoUtils.isBlank(headerVal)) {
            return -1;
        }
        try {
            int sec = Integer.parseInt(headerVal.trim());
            return Math.max(1, Math.min(60, sec));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static long computeBackoffMs(int attempt, int retryAfterSeconds) {
        if (retryAfterSeconds > 0) {
            return retryAfterSeconds * 1000L;
        }
        long base = 2000L * (1L << Math.min(attempt, 4));
        return Math.min(30000L, base);
    }

    private void delayAfterCall(TranslationState state) throws TranslationState.CancelledException {
        if (config.delayMs > 0) {
            state.sleepInterruptible(config.delayMs);
        }
    }

    private static String urlEncode(String s) throws IOException {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IOException("UTF-8 encoding unsupported", e);
        }
    }

    private static String trimSnippet(String s) {
        if (s == null) {
            return "";
        }
        String oneLine = s.replace('\n', ' ').replace('\r', ' ').trim();
        if (oneLine.length() > 220) {
            return oneLine.substring(0, 220) + "…";
        }
        return oneLine;
    }

    private static boolean endsWithWhitespace(StringBuilder sb) {
        if (sb.length() == 0) {
            return false;
        }
        return Character.isWhitespace(sb.charAt(sb.length() - 1));
    }

    private static List<String> splitByCharLimit(String text, int maxChars) {
        List<String> out = new ArrayList<>();
        if (text.length() <= maxChars) {
            out.add(text);
            return out;
        }
        int start = 0;
        int len = text.length();
        while (start < len) {
            int end = Math.min(len, start + maxChars);
            if (end < len) {
                int cut = findSentenceBreak(text, start, end);
                if (cut > start) {
                    end = cut;
                } else if (Character.isHighSurrogate(text.charAt(end - 1))) {
                    end--;
                }
            }
            String part = text.substring(start, end).trim();
            if (!part.isEmpty()) {
                out.add(part);
            }
            start = end;
        }
        return out;
    }

    private static List<String> splitByUtf8Bytes(String text, int maxBytes) {
        List<String> out = new ArrayList<>();
        if (IoUtils.utf8ByteLength(text) <= maxBytes) {
            out.add(text);
            return out;
        }
        int start = 0;
        int len = text.length();
        while (start < len) {
            int bytes = 0;
            int idx = start;
            int lastBreak = -1;
            while (idx < len) {
                int cp = text.codePointAt(idx);
                int charCount = Character.charCount(cp);
                int cpBytes = utf8CodePointBytes(cp);
                if (bytes + cpBytes > maxBytes) {
                    break;
                }
                bytes += cpBytes;
                idx += charCount;
                if (cp == '.' || cp == '!' || cp == '?' || cp == '。' || cp == '！' || cp == '？'
                        || cp == ';' || cp == '；' || cp == ',' || cp == '，' || cp == ' ') {
                    if (idx > start + 20) {
                        lastBreak = idx;
                    }
                }
            }
            int end;
            if (idx >= len) {
                end = len;
            } else if (lastBreak > start) {
                end = lastBreak;
            } else {
                end = Math.max(start + 1, idx);
            }
            String part = text.substring(start, end).trim();
            if (!part.isEmpty()) {
                out.add(part);
            }
            start = end;
        }
        return out;
    }

    private static int utf8CodePointBytes(int cp) {
        if (cp <= 0x7F) return 1;
        if (cp <= 0x7FF) return 2;
        if (cp <= 0xFFFF) return 3;
        return 4;
    }

    private static int findSentenceBreak(String text, int start, int end) {
        int minAllowed = start + (end - start) / 2;
        for (int i = end - 1; i >= minAllowed; i--) {
            char c = text.charAt(i);
            if (c == '.' || c == '!' || c == '?' || c == '。' || c == '！' || c == '？' || c == '\n') {
                return i + 1;
            }
        }
        for (int i = end - 1; i >= minAllowed; i--) {
            if (Character.isWhitespace(text.charAt(i))) {
                return i + 1;
            }
        }
        return -1;
    }
}
