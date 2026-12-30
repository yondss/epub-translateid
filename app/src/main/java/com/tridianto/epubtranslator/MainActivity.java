package com.tridianto.epubtranslator;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.MotionEvent;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

public class MainActivity extends AppCompatActivity implements TranslationState.Listener {

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private MaterialButton btnSelectFile;
    private TextView tvFileName;
    private TextView tvBookMeta;
    private TextView tvCacheStatus;

    private AutoCompleteTextView ddSourceLang;
    private AutoCompleteTextView ddTargetLang;
    private AutoCompleteTextView ddEngine;

    private LinearLayout layoutGeminiOptions;
    private TextInputEditText etGeminiKey;
    private AutoCompleteTextView ddGeminiModel;
    private TextInputEditText etGeminiBatch;
    private TextInputEditText etGeminiGlossary;
    private MaterialButton btnTestGemini;

    private LinearLayout layoutMyMemoryOptions;
    private TextInputEditText etMyMemoryEmail;

    private LinearLayout layoutDeepLOptions;
    private TextInputEditText etDeepLKey;
    private MaterialButton btnTestDeepL;

    private MaterialSwitch switchProxy;
    private LinearLayout layoutProxyOptions;
    private AutoCompleteTextView ddProxySource;
    private TextInputEditText etProxyUrl;
    private MaterialButton btnTestProxy;

    private TextInputEditText etDelayMs;
    private MaterialSwitch switchBilingual;
    private MaterialSwitch switchMetadata;

    private MaterialButton btnStart;
    private MaterialButton btnStop;
    private LinearProgressIndicator progressBar;
    private TextView tvStatus;
    private TextView tvProgressDetail;

    private LinearLayout layoutOutputActions;
    private MaterialButton btnSave;
    private MaterialButton btnShare;
    private MaterialButton btnClearCache;

    private MaterialButton btnCopyLog;
    private MaterialButton btnClearLog;
    private ScrollView scrollLog;
    private TextView tvLog;

    private int selectedSourceIdx = 0;
    private int selectedTargetIdx = 0;
    private int selectedEngineIdx = 0;
    private int selectedProxySourceIdx = 0;

    private String currentInputPath = "";
    private String currentBookId = "";
    private String currentDisplayName = "";

    private Intent pendingStartServiceIntent = null;

    private ActivityResultLauncher<String[]> openDocLauncher;
    private ActivityResultLauncher<String> createDocLauncher;
    private ActivityResultLauncher<String> notifPermissionLauncher;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        bindViews();
        registerLaunchers();
        setupDropdowns();
        loadPreferences();
        setupListeners();
        restoreLastBookIfAvailable();
        refreshUiFromState();
        refreshLogFromState();
    }

    @Override
    protected void onStart() {
        super.onStart();
        TranslationState.getInstance().addListener(this);
        refreshUiFromState();
        refreshLogFromState();
    }

    @Override
    protected void onStop() {
        TranslationState.getInstance().removeListener(this);
        savePreferences();
        super.onStop();
    }

    @Override
    public void onStateChanged() {
        refreshUiFromState();
        if (!TranslationState.getInstance().isRunning()) {
            updateCacheBanner();
        }
    }

    @Override
    public void onLogUpdated() {
        refreshLogFromState();
    }

    private void bindViews() {
        btnSelectFile = findViewById(R.id.btnSelectFile);
        tvFileName = findViewById(R.id.tvFileName);
        tvBookMeta = findViewById(R.id.tvBookMeta);
        tvCacheStatus = findViewById(R.id.tvCacheStatus);

        ddSourceLang = findViewById(R.id.ddSourceLang);
        ddTargetLang = findViewById(R.id.ddTargetLang);
        ddEngine = findViewById(R.id.ddEngine);

        layoutGeminiOptions = findViewById(R.id.layoutGeminiOptions);
        etGeminiKey = findViewById(R.id.etGeminiKey);
        ddGeminiModel = findViewById(R.id.ddGeminiModel);
        etGeminiBatch = findViewById(R.id.etGeminiBatch);
        etGeminiGlossary = findViewById(R.id.etGeminiGlossary);
        btnTestGemini = findViewById(R.id.btnTestGemini);

        layoutMyMemoryOptions = findViewById(R.id.layoutMyMemoryOptions);
        etMyMemoryEmail = findViewById(R.id.etMyMemoryEmail);

        layoutDeepLOptions = findViewById(R.id.layoutDeepLOptions);
        etDeepLKey = findViewById(R.id.etDeepLKey);
        btnTestDeepL = findViewById(R.id.btnTestDeepL);

        switchProxy = findViewById(R.id.switchProxy);
        layoutProxyOptions = findViewById(R.id.layoutProxyOptions);
        ddProxySource = findViewById(R.id.ddProxySource);
        etProxyUrl = findViewById(R.id.etProxyUrl);
        btnTestProxy = findViewById(R.id.btnTestProxy);

        etDelayMs = findViewById(R.id.etDelayMs);
        switchBilingual = findViewById(R.id.switchBilingual);
        switchMetadata = findViewById(R.id.switchMetadata);

        btnStart = findViewById(R.id.btnStart);
        btnStop = findViewById(R.id.btnStop);
        progressBar = findViewById(R.id.progressBar);
        tvStatus = findViewById(R.id.tvStatus);
        tvProgressDetail = findViewById(R.id.tvProgressDetail);

        layoutOutputActions = findViewById(R.id.layoutOutputActions);
        btnSave = findViewById(R.id.btnSave);
        btnShare = findViewById(R.id.btnShare);
        btnClearCache = findViewById(R.id.btnClearCache);

        btnCopyLog = findViewById(R.id.btnCopyLog);
        btnClearLog = findViewById(R.id.btnClearLog);
        scrollLog = findViewById(R.id.scrollLog);
        tvLog = findViewById(R.id.tvLog);
    }

    private void registerLaunchers() {
        openDocLauncher = registerForActivityResult(
                new ActivityResultContracts.OpenDocument(),
                new ActivityResultCallback<Uri>() {
                    @Override
                    public void onActivityResult(Uri uri) {
                        if (uri != null) {
                            handleSelectedEpubUri(uri);
                        }
                    }
                });

        createDocLauncher = registerForActivityResult(
                new ActivityResultContracts.CreateDocument("application/epub+zip"),
                new ActivityResultCallback<Uri>() {
                    @Override
                    public void onActivityResult(Uri uri) {
                        if (uri != null) {
                            exportOutputToUri(uri);
                        }
                    }
                });

        notifPermissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(),
                new ActivityResultCallback<Boolean>() {
                    @Override
                    public void onActivityResult(Boolean granted) {
                        if (pendingStartServiceIntent != null) {
                            Intent launch = pendingStartServiceIntent;
                            pendingStartServiceIntent = null;
                            ContextCompat.startForegroundService(MainActivity.this, launch);
                        }
                    }
                });
    }

    private void setupDropdowns() {
        ArrayAdapter<String> srcAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_dropdown_item_1line, AppConfig.SOURCE_LANG_LABELS);
        ddSourceLang.setAdapter(srcAdapter);
        ddSourceLang.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                selectedSourceIdx = position;
                savePreferences();
            }
        });

        ArrayAdapter<String> tgtAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_dropdown_item_1line, AppConfig.TARGET_LANG_LABELS);
        ddTargetLang.setAdapter(tgtAdapter);
        ddTargetLang.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                selectedTargetIdx = position;
                savePreferences();
            }
        });

        ArrayAdapter<String> engAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_dropdown_item_1line, AppConfig.ENGINE_LABELS);
        ddEngine.setAdapter(engAdapter);
        ddEngine.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                selectedEngineIdx = position;
                updateEnginePanels();
                // Suggest safe default delay when switching engines
                String eng = AppConfig.ENGINE_CODES[selectedEngineIdx];
                if (AppConfig.ENGINE_GEMINI.equals(eng)) {
                    etDelayMs.setText("1500");
                } else if (AppConfig.ENGINE_MYMEMORY.equals(eng)) {
                    etDelayMs.setText("800");
                } else if (AppConfig.ENGINE_DEEPL.equals(eng)) {
                    etDelayMs.setText("500");
                } else {
                    etDelayMs.setText("300");
                }
                savePreferences();
            }
        });

        ArrayAdapter<String> modelAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_dropdown_item_1line, AppConfig.GEMINI_MODEL_PRESETS);
        ddGeminiModel.setAdapter(modelAdapter);

        ArrayAdapter<String> proxyAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_dropdown_item_1line, AppConfig.PROXY_SOURCE_LABELS);
        ddProxySource.setAdapter(proxyAdapter);
        ddProxySource.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                selectedProxySourceIdx = position;
                String presetUrl = AppConfig.PROXY_SOURCE_URLS[position];
                if (!IoUtils.isBlank(presetUrl)) {
                    etProxyUrl.setText(presetUrl);
                } else {
                    etProxyUrl.setText("");
                }
                savePreferences();
            }
        });
    }

    private void loadPreferences() {
        SharedPreferences prefs = AppConfig.prefs(this);
        selectedSourceIdx = AppConfig.indexOf(AppConfig.SOURCE_LANG_CODES,
                prefs.getString(AppConfig.KEY_SOURCE_LANG, "auto"));
        selectedTargetIdx = AppConfig.indexOf(AppConfig.TARGET_LANG_CODES,
                prefs.getString(AppConfig.KEY_TARGET_LANG, "id"));
        selectedEngineIdx = AppConfig.indexOf(AppConfig.ENGINE_CODES,
                prefs.getString(AppConfig.KEY_ENGINE, AppConfig.ENGINE_GOOGLE));

        ddSourceLang.setText(AppConfig.SOURCE_LANG_LABELS[selectedSourceIdx], false);
        ddTargetLang.setText(AppConfig.TARGET_LANG_LABELS[selectedTargetIdx], false);
        ddEngine.setText(AppConfig.ENGINE_LABELS[selectedEngineIdx], false);

        etGeminiKey.setText(prefs.getString(AppConfig.KEY_GEMINI_KEY, ""));
        ddGeminiModel.setText(prefs.getString(AppConfig.KEY_GEMINI_MODEL, AppConfig.GEMINI_MODEL_PRESETS[0]), false);
        etGeminiBatch.setText(String.valueOf(prefs.getInt(AppConfig.KEY_GEMINI_BATCH, 15)));
        etGeminiGlossary.setText(prefs.getString(AppConfig.KEY_GEMINI_GLOSSARY, ""));
        etMyMemoryEmail.setText(prefs.getString(AppConfig.KEY_MYMEMORY_EMAIL, ""));
        etDeepLKey.setText(prefs.getString(AppConfig.KEY_DEEPL_KEY, ""));
        etDelayMs.setText(String.valueOf(prefs.getInt(AppConfig.KEY_DELAY_MS, 300)));
        switchBilingual.setChecked(prefs.getBoolean(AppConfig.KEY_BILINGUAL, false));
        switchMetadata.setChecked(prefs.getBoolean(AppConfig.KEY_TRANSLATE_META, true));

        selectedProxySourceIdx = AppConfig.indexOf(AppConfig.PROXY_SOURCE_CODES,
                prefs.getString(AppConfig.KEY_PROXY_SOURCE, AppConfig.PROXY_SOURCE_MONOSANS));
        ddProxySource.setText(AppConfig.PROXY_SOURCE_LABELS[selectedProxySourceIdx], false);
        String savedProxyUrl = prefs.getString(AppConfig.KEY_PROXY_URL, "");
        if (IoUtils.isBlank(savedProxyUrl)) {
            savedProxyUrl = AppConfig.PROXY_SOURCE_URLS[selectedProxySourceIdx];
        }
        etProxyUrl.setText(savedProxyUrl);
        switchProxy.setChecked(prefs.getBoolean(AppConfig.KEY_PROXY_ENABLED, false));

        updateEnginePanels();
        updateProxyPanel();

        String savedOutPath = prefs.getString(AppConfig.KEY_LAST_OUTPUT_PATH, "");
        String savedOutName = prefs.getString(AppConfig.KEY_LAST_OUTPUT_NAME, "");
        if (!IoUtils.isBlank(savedOutPath) && new File(savedOutPath).exists()
                && IoUtils.isBlank(TranslationState.getInstance().getLastOutputPath())) {
            TranslationState.getInstance().setLastOutput(savedOutPath, savedOutName);
        }
    }

    private void savePreferences() {
        String model = ddGeminiModel.getText() == null ? AppConfig.GEMINI_MODEL_PRESETS[0] : ddGeminiModel.getText().toString().trim();
        if (model.isEmpty()) {
            model = AppConfig.GEMINI_MODEL_PRESETS[0];
        }
        AppConfig.prefs(this).edit()
                .putString(AppConfig.KEY_SOURCE_LANG, AppConfig.SOURCE_LANG_CODES[selectedSourceIdx])
                .putString(AppConfig.KEY_TARGET_LANG, AppConfig.TARGET_LANG_CODES[selectedTargetIdx])
                .putString(AppConfig.KEY_ENGINE, AppConfig.ENGINE_CODES[selectedEngineIdx])
                .putString(AppConfig.KEY_GEMINI_KEY, getTextTrimmed(etGeminiKey))
                .putString(AppConfig.KEY_GEMINI_MODEL, model)
                .putInt(AppConfig.KEY_GEMINI_BATCH, parseIntSafe(getTextTrimmed(etGeminiBatch), 15, 1, 30))
                .putString(AppConfig.KEY_GEMINI_GLOSSARY, getTextTrimmed(etGeminiGlossary))
                .putString(AppConfig.KEY_MYMEMORY_EMAIL, getTextTrimmed(etMyMemoryEmail))
                .putString(AppConfig.KEY_DEEPL_KEY, getTextTrimmed(etDeepLKey))
                .putBoolean(AppConfig.KEY_PROXY_ENABLED, switchProxy.isChecked())
                .putString(AppConfig.KEY_PROXY_SOURCE, AppConfig.PROXY_SOURCE_CODES[selectedProxySourceIdx])
                .putString(AppConfig.KEY_PROXY_URL, getTextTrimmed(etProxyUrl))
                .putInt(AppConfig.KEY_DELAY_MS, parseIntSafe(getTextTrimmed(etDelayMs), 300, 0, 30000))
                .putBoolean(AppConfig.KEY_BILINGUAL, switchBilingual.isChecked())
                .putBoolean(AppConfig.KEY_TRANSLATE_META, switchMetadata.isChecked())
                .apply();
    }

    private void updateEnginePanels() {
        String eng = AppConfig.ENGINE_CODES[selectedEngineIdx];
        layoutGeminiOptions.setVisibility(AppConfig.ENGINE_GEMINI.equals(eng) ? View.VISIBLE : View.GONE);
        layoutMyMemoryOptions.setVisibility(AppConfig.ENGINE_MYMEMORY.equals(eng) ? View.VISIBLE : View.GONE);
        layoutDeepLOptions.setVisibility(AppConfig.ENGINE_DEEPL.equals(eng) ? View.VISIBLE : View.GONE);
    }

    private void updateProxyPanel() {
        layoutProxyOptions.setVisibility(switchProxy.isChecked() ? View.VISIBLE : View.GONE);
    }

    @SuppressLint("ClickableViewAccessibility")
    private void setupListeners() {
        btnSelectFile.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openDocLauncher.launch(new String[]{"*/*"});
            }
        });

        btnTestGemini.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                testGeminiApi();
            }
        });

        btnTestDeepL.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                testDeepLApi();
            }
        });

        switchProxy.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                updateProxyPanel();
                savePreferences();
            }
        });

        btnTestProxy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                testProxySource();
            }
        });

        btnStart.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startTranslation();
            }
        });

        btnStop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                TranslationState.getInstance().requestCancel();
            }
        });

        btnSave.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String path = TranslationState.getInstance().getLastOutputPath();
                String name = TranslationState.getInstance().getLastOutputName();
                if (IoUtils.isBlank(path) || !new File(path).exists()) {
                    Toast.makeText(MainActivity.this, "File output belum tersedia.", Toast.LENGTH_SHORT).show();
                    return;
                }
                createDocLauncher.launch(IoUtils.isBlank(name) ? "translated.epub" : name);
            }
        });

        btnShare.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shareOutputEpub();
            }
        });

        btnClearCache.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmClearCache();
            }
        });

        btnCopyLog.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String txt = TranslationState.getInstance().getLogText();
                if (txt.isEmpty()) {
                    Toast.makeText(MainActivity.this, "Log masih kosong.", Toast.LENGTH_SHORT).show();
                    return;
                }
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("EPUB Translator Log", txt));
                    Toast.makeText(MainActivity.this, "Log disalin.", Toast.LENGTH_SHORT).show();
                }
            }
        });

        btnClearLog.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                TranslationState.getInstance().clearLog();
            }
        });

        scrollLog.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                v.getParent().requestDisallowInterceptTouchEvent(true);
                if (event.getAction() == MotionEvent.ACTION_UP || event.getAction() == MotionEvent.ACTION_CANCEL) {
                    v.getParent().requestDisallowInterceptTouchEvent(false);
                }
                return false;
            }
        });
    }

    private void restoreLastBookIfAvailable() {
        SharedPreferences prefs = AppConfig.prefs(this);
        String path = prefs.getString(AppConfig.KEY_LAST_INPUT_PATH, "");
        String bookId = prefs.getString(AppConfig.KEY_LAST_BOOK_ID, "");
        String disp = prefs.getString(AppConfig.KEY_LAST_DISPLAY_NAME, "");
        if (!IoUtils.isBlank(path) && new File(path).exists() && !IoUtils.isBlank(bookId)) {
            currentInputPath = path;
            currentBookId = bookId;
            currentDisplayName = IoUtils.isBlank(disp) ? new File(path).getName() : disp;
            inspectAndDisplayBook(new File(path), currentDisplayName, bookId);
        }
    }

    private void handleSelectedEpubUri(final Uri uri) {
        final String displayName = queryDisplayName(uri);
        tvFileName.setText("Menyalin " + displayName + "…");
        tvBookMeta.setVisibility(View.GONE);
        tvCacheStatus.setVisibility(View.GONE);
        btnSelectFile.setEnabled(false);

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File inputDir = new File(getFilesDir(), "workspace/input");
                    if (!inputDir.exists()) {
                        inputDir.mkdirs();
                    }
                    File tmpFile = new File(inputDir, "import_temp.epub");
                    try (InputStream is = getContentResolver().openInputStream(uri)) {
                        if (is == null) {
                            throw new IOException("Tidak dapat membuka file yang dipilih.");
                        }
                        try (OutputStream os = new BufferedOutputStream(new FileOutputStream(tmpFile))) {
                            IoUtils.copyStream(is, os);
                        }
                    }

                    // Validate ZIP signature + EPUB structure
                    if (!isZipMagic(tmpFile)) {
                        tmpFile.delete();
                        throw new IOException("File yang dipilih bukan arsip ZIP/EPUB yang valid.");
                    }
                    final EpubProcessor.BookInfo info = EpubProcessor.inspectEpub(tmpFile);
                    final String bookId = IoUtils.sha256Hex(tmpFile);
                    File storedFile = new File(inputDir, "source_" + bookId.substring(0, 16) + ".epub");
                    if (!storedFile.exists() || storedFile.length() != tmpFile.length()) {
                        if (storedFile.exists()) {
                            storedFile.delete();
                        }
                        if (!tmpFile.renameTo(storedFile)) {
                            IoUtils.copyFile(tmpFile, storedFile);
                            tmpFile.delete();
                        }
                    } else {
                        tmpFile.delete();
                    }

                    final String finalPath = storedFile.getAbsolutePath();
                    AppConfig.prefs(MainActivity.this).edit()
                            .putString(AppConfig.KEY_LAST_INPUT_PATH, finalPath)
                            .putString(AppConfig.KEY_LAST_BOOK_ID, bookId)
                            .putString(AppConfig.KEY_LAST_DISPLAY_NAME, displayName)
                            .apply();

                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            btnSelectFile.setEnabled(!TranslationState.getInstance().isRunning());
                            currentInputPath = finalPath;
                            currentBookId = bookId;
                            currentDisplayName = displayName;
                            showBookInfo(info, displayName);
                            updateCacheBanner();
                        }
                    });
                } catch (final Exception e) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            btnSelectFile.setEnabled(!TranslationState.getInstance().isRunning());
                            tvFileName.setText(getString(R.string.no_file_selected));
                            showErrorDialog("Gagal Membuka EPUB", e.getMessage());
                        }
                    });
                }
            }
        }, "EpubImportWorker").start();
    }

    private void inspectAndDisplayBook(final File file, final String displayName, final String bookId) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final EpubProcessor.BookInfo info = EpubProcessor.inspectEpub(file);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            showBookInfo(info, displayName);
                            updateCacheBanner();
                        }
                    });
                } catch (Exception ignored) {
                }
            }
        }, "EpubInspectWorker").start();
    }

    private void showBookInfo(EpubProcessor.BookInfo info, String displayName) {
        tvFileName.setText(displayName);
        String meta = "Judul: " + info.title
                + "\nPenulis: " + info.author
                + " • Bahasa: " + info.language
                + "\nJumlah bab: " + info.chapterCount + " • Ukuran: " + IoUtils.formatSize(info.fileSize);
        tvBookMeta.setText(meta);
        tvBookMeta.setVisibility(View.VISIBLE);
    }

    private void updateCacheBanner() {
        if (IoUtils.isBlank(currentBookId)) {
            tvCacheStatus.setVisibility(View.GONE);
            return;
        }
        TranslationCache cache = TranslationCache.getInstance(this);
        int count = cache.countCachedSegments(currentBookId);
        TranslationCache.BookProgress bp = cache.getProgress(currentBookId);
        if (count > 0) {
            String msg = "Cache tersimpan: " + count + " segmen siap auto-resume.";
            if (bp != null && bp.totalChapters > 0) {
                msg += " (Terakhir bab " + bp.doneChapters + "/" + bp.totalChapters + ")";
            }
            tvCacheStatus.setText(msg);
            tvCacheStatus.setVisibility(View.VISIBLE);
        } else {
            tvCacheStatus.setVisibility(View.GONE);
        }
    }

    private void testGeminiApi() {
        final String key = getTextTrimmed(etGeminiKey);
        final String model = ddGeminiModel.getText() == null ? AppConfig.GEMINI_MODEL_PRESETS[0]
                : ddGeminiModel.getText().toString().trim();
        if (key.isEmpty()) {
            showErrorDialog("API Key Kosong", "Masukkan Gemini API Key terlebih dahulu.");
            return;
        }
        btnTestGemini.setEnabled(false);
        btnTestGemini.setText("Menguji koneksi…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final String result = TranslationEngine.testGeminiConnection(key, model);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            btnTestGemini.setEnabled(true);
                            btnTestGemini.setText(R.string.btn_test_gemini);
                            new MaterialAlertDialogBuilder(MainActivity.this)
                                    .setTitle("Koneksi Gemini Berhasil")
                                    .setMessage(result)
                                    .setPositiveButton("OK", null)
                                    .show();
                        }
                    });
                } catch (final Exception e) {
                    final String msg = IoUtils.redactSecret(e.getMessage(), key);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            btnTestGemini.setEnabled(true);
                            btnTestGemini.setText(R.string.btn_test_gemini);
                            showErrorDialog("Koneksi Gemini Gagal", msg);
                        }
                    });
                }
            }
        }, "GeminiTestWorker").start();
    }

    private void testDeepLApi() {
        final String key = getTextTrimmed(etDeepLKey);
        if (key.isEmpty()) {
            showErrorDialog("API Key Kosong", "Masukkan DeepL API Key terlebih dahulu.");
            return;
        }
        btnTestDeepL.setEnabled(false);
        btnTestDeepL.setText("Menguji koneksi…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final String result = TranslationEngine.testDeepLConnection(key);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            btnTestDeepL.setEnabled(true);
                            btnTestDeepL.setText(R.string.btn_test_deepl);
                            new MaterialAlertDialogBuilder(MainActivity.this)
                                    .setTitle("Koneksi DeepL Berhasil")
                                    .setMessage(result)
                                    .setPositiveButton("OK", null)
                                    .show();
                        }
                    });
                } catch (final Exception e) {
                    final String msg = IoUtils.redactSecret(e.getMessage(), key);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            btnTestDeepL.setEnabled(true);
                            btnTestDeepL.setText(R.string.btn_test_deepl);
                            showErrorDialog("Koneksi DeepL Gagal", msg);
                        }
                    });
                }
            }
        }, "DeepLTestWorker").start();
    }

    private void testProxySource() {
        final String url = getTextTrimmed(etProxyUrl);
        if (url.isEmpty()) {
            showErrorDialog("URL Kosong", "Masukkan URL daftar proxy terlebih dahulu.");
            return;
        }
        btnTestProxy.setEnabled(false);
        btnTestProxy.setText("Mengambil & menguji proxy…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final String result = ProxyRotator.testSource(url, null);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            btnTestProxy.setEnabled(true);
                            btnTestProxy.setText(R.string.btn_test_proxy);
                            new MaterialAlertDialogBuilder(MainActivity.this)
                                    .setTitle("Tes Daftar Proxy")
                                    .setMessage(result)
                                    .setPositiveButton("OK", null)
                                    .show();
                        }
                    });
                } catch (final Exception e) {
                    final String msg = IoUtils.redactSecret(e.getMessage(), url);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            btnTestProxy.setEnabled(true);
                            btnTestProxy.setText(R.string.btn_test_proxy);
                            showErrorDialog("Tes Proxy Gagal", msg);
                        }
                    });
                }
            }
        }, "ProxyTestWorker").start();
    }

    private void startTranslation() {
        if (IoUtils.isBlank(currentInputPath) || !new File(currentInputPath).exists()) {
            showErrorDialog("File Belum Dipilih", "Silakan pilih file .epub terlebih dahulu.");
            return;
        }
        String src = AppConfig.SOURCE_LANG_CODES[selectedSourceIdx];
        String tgt = AppConfig.TARGET_LANG_CODES[selectedTargetIdx];
        String engine = AppConfig.ENGINE_CODES[selectedEngineIdx];

        if (!"auto".equals(src) && src.equals(tgt)) {
            showErrorDialog("Bahasa Sama", "Bahasa sumber dan bahasa tujuan tidak boleh sama.");
            return;
        }

        String geminiKey = getTextTrimmed(etGeminiKey);
        if (AppConfig.ENGINE_GEMINI.equals(engine) && geminiKey.isEmpty()) {
            showErrorDialog("API Key Diperlukan", "Masukkan Gemini API Key untuk menggunakan engine Gemini.");
            return;
        }

        String deeplKey = getTextTrimmed(etDeepLKey);
        if (AppConfig.ENGINE_DEEPL.equals(engine) && deeplKey.isEmpty()) {
            showErrorDialog("API Key Diperlukan", "Masukkan DeepL API Key untuk menggunakan engine DeepL.");
            return;
        }

        boolean proxyEnabled = switchProxy.isChecked();
        String proxyUrl = getTextTrimmed(etProxyUrl);
        if (proxyEnabled && proxyUrl.isEmpty()) {
            showErrorDialog("URL Proxy Kosong", "Masukkan URL daftar proxy atau pilih sumber proxy terlebih dahulu.");
            return;
        }

        String geminiModel = ddGeminiModel.getText() == null ? AppConfig.GEMINI_MODEL_PRESETS[0]
                : ddGeminiModel.getText().toString().trim();
        if (geminiModel.isEmpty()) {
            geminiModel = AppConfig.GEMINI_MODEL_PRESETS[0];
        }

        int batch = parseIntSafe(getTextTrimmed(etGeminiBatch), 15, 1, 30);
        int delayMs = parseIntSafe(getTextTrimmed(etDelayMs), 300, 0, 30000);
        savePreferences();

        Intent serviceIntent = new Intent(this, TranslationService.class);
        serviceIntent.setAction(TranslationService.ACTION_START);
        serviceIntent.putExtra(TranslationService.EXTRA_SOURCE_PATH, currentInputPath);
        serviceIntent.putExtra(TranslationService.EXTRA_BOOK_ID, currentBookId);
        serviceIntent.putExtra(TranslationService.EXTRA_DISPLAY_NAME, currentDisplayName);
        serviceIntent.putExtra(TranslationService.EXTRA_SRC_LANG, src);
        serviceIntent.putExtra(TranslationService.EXTRA_TGT_LANG, tgt);
        serviceIntent.putExtra(TranslationService.EXTRA_ENGINE, engine);
        serviceIntent.putExtra(TranslationService.EXTRA_GEMINI_KEY, geminiKey);
        serviceIntent.putExtra(TranslationService.EXTRA_GEMINI_MODEL, geminiModel);
        serviceIntent.putExtra(TranslationService.EXTRA_GEMINI_BATCH, batch);
        serviceIntent.putExtra(TranslationService.EXTRA_GEMINI_GLOSSARY, getTextTrimmed(etGeminiGlossary));
        serviceIntent.putExtra(TranslationService.EXTRA_MYMEMORY_EMAIL, getTextTrimmed(etMyMemoryEmail));
        serviceIntent.putExtra(TranslationService.EXTRA_DEEPL_KEY, deeplKey);
        serviceIntent.putExtra(TranslationService.EXTRA_PROXY_ENABLED, proxyEnabled);
        serviceIntent.putExtra(TranslationService.EXTRA_PROXY_URL, proxyUrl);
        serviceIntent.putExtra(TranslationService.EXTRA_DELAY_MS, delayMs);
        serviceIntent.putExtra(TranslationService.EXTRA_BILINGUAL, switchBilingual.isChecked());
        serviceIntent.putExtra(TranslationService.EXTRA_TRANSLATE_META, switchMetadata.isChecked());

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            pendingStartServiceIntent = serviceIntent;
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
        } else {
            ContextCompat.startForegroundService(this, serviceIntent);
        }
    }

    private void exportOutputToUri(final Uri destUri) {
        final String outPath = TranslationState.getInstance().getLastOutputPath();
        if (IoUtils.isBlank(outPath) || !new File(outPath).exists()) {
            showErrorDialog("File Tidak Ditemukan", "Silakan terjemahkan EPUB terlebih dahulu.");
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try (InputStream is = new BufferedInputStream(new FileInputStream(outPath));
                     OutputStream os = getContentResolver().openOutputStream(destUri)) {
                    if (os == null) {
                        throw new IOException("Tidak dapat menulis ke lokasi tujuan.");
                    }
                    IoUtils.copyStream(is, os);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(MainActivity.this, "EPUB berhasil disimpan!", Toast.LENGTH_LONG).show();
                        }
                    });
                } catch (final Exception e) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            showErrorDialog("Gagal Menyimpan", e.getMessage());
                        }
                    });
                }
            }
        }, "EpubExportWorker").start();
    }

    private void shareOutputEpub() {
        String outPath = TranslationState.getInstance().getLastOutputPath();
        if (IoUtils.isBlank(outPath)) {
            Toast.makeText(this, "File output belum tersedia.", Toast.LENGTH_SHORT).show();
            return;
        }
        File outFile = new File(outPath);
        if (!outFile.exists()) {
            Toast.makeText(this, "File output sudah tidak ada.", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", outFile);
            Intent sendIntent = new Intent(Intent.ACTION_SEND);
            sendIntent.setType("application/epub+zip");
            sendIntent.putExtra(Intent.EXTRA_STREAM, uri);
            sendIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(sendIntent, "Bagikan / Buka EPUB dengan…"));
        } catch (ActivityNotFoundException | IllegalArgumentException e) {
            showErrorDialog("Tidak Bisa Membagikan", e.getMessage());
        }
    }

    private void confirmClearCache() {
        if (IoUtils.isBlank(currentBookId)) {
            Toast.makeText(this, "Pilih buku terlebih dahulu.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (TranslationState.getInstance().isRunning()) {
            Toast.makeText(this, "Hentikan proses terlebih dahulu.", Toast.LENGTH_SHORT).show();
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle("Hapus Cache Buku Ini?")
                .setMessage("Semua progres terjemahan tersimpan untuk \"" + currentDisplayName + "\" akan dihapus dan proses berikutnya dimulai dari awal.")
                .setNegativeButton("Batal", null)
                .setPositiveButton("Hapus", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        TranslationCache.getInstance(MainActivity.this).clearBook(currentBookId);
                        updateCacheBanner();
                        Toast.makeText(MainActivity.this, "Cache buku dihapus.", Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    private void refreshUiFromState() {
        TranslationState st = TranslationState.getInstance();
        boolean running = st.isRunning();

        btnStart.setEnabled(!running);
        btnStop.setEnabled(running);
        btnSelectFile.setEnabled(!running);
        btnClearCache.setEnabled(!running);
        ddSourceLang.setEnabled(!running);
        ddTargetLang.setEnabled(!running);
        ddEngine.setEnabled(!running);
        etGeminiKey.setEnabled(!running);
        ddGeminiModel.setEnabled(!running);
        etGeminiBatch.setEnabled(!running);
        etGeminiGlossary.setEnabled(!running);
        btnTestGemini.setEnabled(!running);
        etMyMemoryEmail.setEnabled(!running);
        etDeepLKey.setEnabled(!running);
        btnTestDeepL.setEnabled(!running);
        switchProxy.setEnabled(!running);
        ddProxySource.setEnabled(!running);
        etProxyUrl.setEnabled(!running);
        btnTestProxy.setEnabled(!running);
        etDelayMs.setEnabled(!running);
        switchBilingual.setEnabled(!running);
        switchMetadata.setEnabled(!running);

        progressBar.setIndeterminate(running && st.getTotalChapters() <= 0);
        progressBar.setProgress(st.getProgressPercent());
        tvStatus.setText(st.getStatusText());

        if (st.getTotalChapters() > 0) {
            String detail = String.format(Locale.US,
                    "%d%% • Bab %d/%d • Segmen %d/%d • Cache hit %d",
                    st.getProgressPercent(),
                    st.getDoneChapters(),
                    st.getTotalChapters(),
                    st.getDoneSegments(),
                    st.getTotalSegments(),
                    st.getCacheHits());
            tvProgressDetail.setText(detail);
            tvProgressDetail.setVisibility(View.VISIBLE);
        } else {
            tvProgressDetail.setVisibility(View.GONE);
        }

        String outPath = st.getLastOutputPath();
        boolean hasOutput = !running && !IoUtils.isBlank(outPath) && new File(outPath).exists();
        layoutOutputActions.setVisibility(hasOutput ? View.VISIBLE : View.GONE);
    }

    private void refreshLogFromState() {
        String txt = TranslationState.getInstance().getLogText();
        if (txt.isEmpty()) {
            tvLog.setText(R.string.log_empty);
        } else {
            tvLog.setText(txt);
            scrollLog.post(new Runnable() {
                @Override
                public void run() {
                    scrollLog.fullScroll(View.FOCUS_DOWN);
                }
            });
        }
    }

    private String queryDisplayName(Uri uri) {
        String fallback = "book.epub";
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String name = c.getString(idx);
                    if (!IoUtils.isBlank(name)) {
                        return name;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    private static boolean isZipMagic(File f) {
        if (f.length() < 4) {
            return false;
        }
        try (InputStream is = new FileInputStream(f)) {
            byte[] header = new byte[4];
            int read = is.read(header);
            return read == 4 && header[0] == 'P' && header[1] == 'K';
        } catch (IOException e) {
            return false;
        }
    }

    private static String getTextTrimmed(TextInputEditText et) {
        if (et == null || et.getText() == null) {
            return "";
        }
        return et.getText().toString().trim();
    }

    private static int parseIntSafe(String raw, int fallback, int min, int max) {
        try {
            int val = Integer.parseInt(raw);
            return Math.max(min, Math.min(max, val));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private void showErrorDialog(String title, String message) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setMessage(IoUtils.isBlank(message) ? "Terjadi kesalahan tidak diketahui." : message)
                .setPositiveButton("OK", null)
                .show();
    }
}
