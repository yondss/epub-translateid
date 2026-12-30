package com.tridianto.epubtranslator;

import android.content.Context;
import android.content.SharedPreferences;

public final class AppConfig {

    public static final String PREFS_NAME = "epub_translator_prefs";

    public static final String ENGINE_GOOGLE = "google";
    public static final String ENGINE_MYMEMORY = "mymemory";
    public static final String ENGINE_GEMINI = "gemini";
    public static final String ENGINE_DEEPL = "deepl";

    public static final String[] ENGINE_CODES = new String[] {
            ENGINE_GOOGLE,
            ENGINE_MYMEMORY,
            ENGINE_GEMINI,
            ENGINE_DEEPL
    };

    public static final String[] ENGINE_LABELS = new String[] {
            "Google Translate (Gratis)",
            "MyMemory API (Gratis)",
            "Gemini API (Sastra / Natural)",
            "DeepL API (Natural)"
    };

    public static final String PROXY_SOURCE_MONOSANS = "monosans";
    public static final String PROXY_SOURCE_PROXIFLY = "proxifly";
    public static final String PROXY_SOURCE_THESPEEDX = "thespeedx";
    public static final String PROXY_SOURCE_PROXYSCRAPE = "proxyscrape";
    public static final String PROXY_SOURCE_CUSTOM = "custom";

    public static final String[] PROXY_SOURCE_CODES = new String[] {
            PROXY_SOURCE_MONOSANS,
            PROXY_SOURCE_PROXIFLY,
            PROXY_SOURCE_THESPEEDX,
            PROXY_SOURCE_PROXYSCRAPE,
            PROXY_SOURCE_CUSTOM
    };

    public static final String[] PROXY_SOURCE_LABELS = new String[] {
            "Monosans (HTTP, tercepat)",
            "Proxifly (HTTP)",
            "TheSpeedX (HTTP)",
            "ProxyScrape (HTTP)",
            "URL Kustom"
    };

    public static final String[] PROXY_SOURCE_URLS = new String[] {
            "https://raw.githubusercontent.com/monosans/proxy-list/main/proxies/http.txt",
            "https://cdn.jsdelivr.net/gh/proxifly/free-proxy-list@main/proxies/protocols/http/data.txt",
            "https://raw.githubusercontent.com/TheSpeedX/PROXY-List/master/http.txt",
            "https://api.proxyscrape.com/v4/free-proxy-list/get?request=display_proxies&protocol=http&proxy_format=ipport&format=text&timeout=5000",
            ""
    };

    public static final String[] SOURCE_LANG_CODES = new String[] {
            "auto", "en", "ja", "zh-CN", "zh-TW", "ko", "ru", "fr", "de", "es", "id"
    };

    public static final String[] SOURCE_LANG_LABELS = new String[] {
            "Deteksi Otomatis (auto)",
            "Inggris (en)",
            "Jepang (ja)",
            "Mandarin Sederhana (zh-CN)",
            "Mandarin Tradisional (zh-TW)",
            "Korea (ko)",
            "Rusia (ru)",
            "Prancis (fr)",
            "Jerman (de)",
            "Spanyol (es)",
            "Indonesia (id)"
    };

    public static final String[] TARGET_LANG_CODES = new String[] {
            "id", "en", "ja", "zh-CN", "zh-TW", "ko", "ms", "es", "fr", "de"
    };

    public static final String[] TARGET_LANG_LABELS = new String[] {
            "Indonesia (id)",
            "Inggris (en)",
            "Jepang (ja)",
            "Mandarin Sederhana (zh-CN)",
            "Mandarin Tradisional (zh-TW)",
            "Korea (ko)",
            "Melayu (ms)",
            "Spanyol (es)",
            "Prancis (fr)",
            "Jerman (de)"
    };

    public static final String[] GEMINI_MODEL_PRESETS = new String[] {
            "gemini-2.5-flash",
            "gemini-2.5-flash-lite",
            "gemini-2.5-pro",
            "gemini-2.0-flash"
    };

    public static final String KEY_SOURCE_LANG = "source_lang";
    public static final String KEY_TARGET_LANG = "target_lang";
    public static final String KEY_ENGINE = "engine";
    public static final String KEY_GEMINI_KEY = "gemini_api_key";
    public static final String KEY_GEMINI_MODEL = "gemini_model";
    public static final String KEY_GEMINI_BATCH = "gemini_batch";
    public static final String KEY_GEMINI_GLOSSARY = "gemini_glossary";
    public static final String KEY_MYMEMORY_EMAIL = "mymemory_email";
    public static final String KEY_DEEPL_KEY = "deepl_api_key";
    public static final String KEY_PROXY_ENABLED = "proxy_enabled";
    public static final String KEY_PROXY_SOURCE = "proxy_source";
    public static final String KEY_PROXY_URL = "proxy_url";
    public static final String KEY_DELAY_MS = "delay_ms";
    public static final String KEY_BILINGUAL = "bilingual";
    public static final String KEY_TRANSLATE_META = "translate_meta";
    public static final String KEY_LAST_INPUT_PATH = "last_input_path";
    public static final String KEY_LAST_BOOK_ID = "last_book_id";
    public static final String KEY_LAST_DISPLAY_NAME = "last_display_name";
    public static final String KEY_LAST_OUTPUT_PATH = "last_output_path";
    public static final String KEY_LAST_OUTPUT_NAME = "last_output_name";

    private AppConfig() {
    }

    public static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static int indexOf(String[] arr, String value) {
        if (value == null) {
            return 0;
        }
        for (int i = 0; i < arr.length; i++) {
            if (arr[i].equals(value)) {
                return i;
            }
        }
        return 0;
    }

    public static String getProxySourceUrl(String sourceCode) {
        int idx = indexOf(PROXY_SOURCE_CODES, sourceCode);
        return PROXY_SOURCE_URLS[idx];
    }

    public static String getLangDisplayName(String code) {
        if ("id".equals(code)) return "Indonesian";
        if ("en".equals(code)) return "English";
        if ("ja".equals(code)) return "Japanese";
        if ("zh-CN".equals(code)) return "Simplified Chinese";
        if ("zh-TW".equals(code)) return "Traditional Chinese";
        if ("ko".equals(code)) return "Korean";
        if ("ms".equals(code)) return "Malay";
        if ("ru".equals(code)) return "Russian";
        if ("fr".equals(code)) return "French";
        if ("de".equals(code)) return "German";
        if ("es".equals(code)) return "Spanish";
        if ("ar".equals(code)) return "Arabic";
        if ("th".equals(code)) return "Thai";
        if ("auto".equals(code)) return "auto-detected source language";
        return code;
    }

    public static final class JobConfig {
        public final String sourcePath;
        public final String bookId;
        public final String displayFileName;
        public final String srcLang;
        public final String tgtLang;
        public final String engine;
        public final String geminiKey;
        public final String geminiModel;
        public final int geminiBatch;
        public final String geminiGlossary;
        public final String myMemoryEmail;
        public final String deeplKey;
        public final boolean proxyEnabled;
        public final String proxyUrl;
        public final int delayMs;
        public final boolean bilingual;
        public final boolean translateMeta;

        public JobConfig(
                String sourcePath,
                String bookId,
                String displayFileName,
                String srcLang,
                String tgtLang,
                String engine,
                String geminiKey,
                String geminiModel,
                int geminiBatch,
                String geminiGlossary,
                String myMemoryEmail,
                int delayMs,
                boolean bilingual,
                boolean translateMeta,
                String deeplKey,
                boolean proxyEnabled,
                String proxyUrl) {
            this.sourcePath = sourcePath;
            this.bookId = bookId;
            this.displayFileName = displayFileName;
            this.srcLang = srcLang;
            this.tgtLang = tgtLang;
            this.engine = engine;
            this.geminiKey = geminiKey == null ? "" : geminiKey.trim();
            this.geminiModel = IoUtils.isBlank(geminiModel) ? GEMINI_MODEL_PRESETS[0] : geminiModel.trim();
            this.geminiBatch = Math.max(1, Math.min(30, geminiBatch));
            this.geminiGlossary = geminiGlossary == null ? "" : geminiGlossary.trim();
            this.myMemoryEmail = myMemoryEmail == null ? "" : myMemoryEmail.trim();
            this.delayMs = Math.max(0, Math.min(30000, delayMs));
            this.bilingual = bilingual;
            this.translateMeta = translateMeta;
            this.deeplKey = deeplKey == null ? "" : deeplKey.trim();
            this.proxyEnabled = proxyEnabled;
            this.proxyUrl = proxyUrl == null ? "" : proxyUrl.trim();
        }
    }
}
