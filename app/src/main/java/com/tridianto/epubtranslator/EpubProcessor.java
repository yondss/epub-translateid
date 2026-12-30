package com.tridianto.epubtranslator;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Entities;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

public final class EpubProcessor {

    private static final Set<String> BLOCK_TAGS = new HashSet<>(Arrays.asList(
            "p", "h1", "h2", "h3", "h4", "h5", "h6",
            "li", "blockquote", "dt", "dd", "figcaption", "caption", "td", "th"
    ));

    private static final Set<String> SKIP_CONTAINER_TAGS = new HashSet<>(Arrays.asList(
            "script", "style", "pre", "code", "svg", "math", "rt", "rp"
    ));

    private static final Set<String> VOID_OR_ATOMIC_TAGS = new HashSet<>(Arrays.asList(
            "br", "img", "hr", "svg", "math", "audio", "video", "canvas", "object", "iframe", "source", "wbr"
    ));

    private static final Pattern XML_ENCODING_PATTERN = Pattern.compile("encoding\\s*=\\s*(['\"])[^'\"]*\\1", Pattern.CASE_INSENSITIVE);
    private static final Pattern TOKEN_PATTERN = Pattern.compile("\\[\\[/?[TV]\\d+]]");

    public static final class BookInfo {
        public final String title;
        public final String author;
        public final String language;
        public final int chapterCount;
        public final String opfPath;
        public final long fileSize;

        public BookInfo(String title, String author, String language, int chapterCount, String opfPath, long fileSize) {
            this.title = title;
            this.author = author;
            this.language = language;
            this.chapterCount = chapterCount;
            this.opfPath = opfPath;
            this.fileSize = fileSize;
        }
    }

    private static final class PackageMeta {
        String opfPath = "";
        String ncxPath = "";
        String navPath = "";
        String title = "";
        String author = "";
        String language = "";
        final List<String> htmlPathsOrdered = new ArrayList<>();
        final Set<String> htmlPathsSet = new LinkedHashSet<>();
    }

    private static final class TagPair {
        final String openToken;
        final String closeToken;
        final String openHtml;
        final String closeHtml;

        TagPair(String openToken, String closeToken, String openHtml, String closeHtml) {
            this.openToken = openToken;
            this.closeToken = closeToken;
            this.openHtml = openHtml;
            this.closeHtml = closeHtml;
        }
    }

    private static class MaskedBlock {
        final String maskedText;
        final Map<String, String> voidHtmlMap = new LinkedHashMap<>();
        final List<TagPair> tagPairs = new ArrayList<>();

        MaskedBlock(String maskedText) {
            this.maskedText = maskedText;
        }
    }

    private interface TextApplyTarget {
        void apply(String translatedText);
    }

    private static final class TranslationTask {
        final String sourceText;
        final String cacheKey;
        final TextApplyTarget target;

        TranslationTask(String sourceText, String cacheKey, TextApplyTarget target) {
            this.sourceText = sourceText;
            this.cacheKey = cacheKey;
            this.target = target;
        }
    }

    private final AppConfig.JobConfig config;
    private final TranslationCache cache;
    private final TranslationEngine engine;

    private int totalSegmentsSeen = 0;
    private int doneSegmentsCount = 0;
    private int cacheHitsCount = 0;

    public EpubProcessor(AppConfig.JobConfig config, TranslationCache cache) {
        this.config = config;
        this.cache = cache;
        this.engine = new TranslationEngine(config);
    }

    public static BookInfo inspectEpub(File epubFile) throws IOException {
        if (epubFile == null || !epubFile.exists()) {
            throw new IOException("File EPUB tidak ditemukan.");
        }
        try (ZipFile zip = new ZipFile(epubFile, StandardCharsets.UTF_8)) {
            Map<String, String> entryMap = buildEntryLookup(zip);
            PackageMeta meta = parsePackageMeta(zip, entryMap);
            String title = IoUtils.isBlank(meta.title) ? IoUtils.stripEpubExtension(epubFile.getName()) : meta.title;
            String author = IoUtils.isBlank(meta.author) ? "Tidak diketahui" : meta.author;
            String lang = IoUtils.isBlank(meta.language) ? "-" : meta.language;
            return new BookInfo(title, author, lang, meta.htmlPathsOrdered.size(), meta.opfPath, epubFile.length());
        }
    }

    public void process(File inputEpub, File outputEpub, TranslationState state)
            throws IOException, TranslationState.CancelledException {
        totalSegmentsSeen = 0;
        doneSegmentsCount = 0;
        cacheHitsCount = 0;

        File parentDir = outputEpub.getParentFile();
        if (parentDir != null && !parentDir.exists()) {
            parentDir.mkdirs();
        }
        File tmpOutput = new File(outputEpub.getAbsolutePath() + ".tmp");
        if (tmpOutput.exists()) {
            tmpOutput.delete();
        }

        boolean success = false;
        try (ZipFile zip = new ZipFile(inputEpub, StandardCharsets.UTF_8)) {
            Map<String, String> entryMap = buildEntryLookup(zip);
            PackageMeta meta = parsePackageMeta(zip, entryMap);

            List<String> filesToTranslate = new ArrayList<>();
            if (config.translateMeta && !meta.opfPath.isEmpty()) {
                filesToTranslate.add(meta.opfPath);
            }
            if (config.translateMeta && !meta.ncxPath.isEmpty()) {
                filesToTranslate.add(meta.ncxPath);
            }
            filesToTranslate.addAll(meta.htmlPathsOrdered);

            int totalUnits = Math.max(1, filesToTranslate.size());
            int doneUnits = 0;

            state.log("Membuka EPUB: " + config.displayFileName);
            state.log("Judul: " + (IoUtils.isBlank(meta.title) ? "-" : meta.title)
                    + " | Penulis: " + (IoUtils.isBlank(meta.author) ? "-" : meta.author));
            state.log("Ditemukan " + meta.htmlPathsOrdered.size() + " dokumen bab XHTML/HTML.");
            state.log("Engine: " + config.engine
                    + (AppConfig.ENGINE_GEMINI.equals(config.engine) ? " (" + config.geminiModel + ")" : "")
                    + " | " + config.srcLang + " -> " + config.tgtLang
                    + (config.bilingual ? " | Mode Bilingual ON" : ""));

            int existingCache = cache.countCachedSegments(config.bookId);
            if (existingCache > 0) {
                state.log("Cache ditemukan: " + existingCache + " segmen siap dilanjutkan (auto-resume).");
            }

            Set<String> translatableHtmlLower = new HashSet<>();
            for (String p : meta.htmlPathsSet) {
                translatableHtmlLower.add(p.toLowerCase(Locale.US));
            }
            String opfLower = meta.opfPath.toLowerCase(Locale.US);
            String ncxLower = meta.ncxPath.toLowerCase(Locale.US);
            String navLower = meta.navPath.toLowerCase(Locale.US);

            try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(tmpOutput)))) {
                Set<String> writtenEntries = new HashSet<>();

                // EPUB spec requires mimetype to be the FIRST entry, STORED uncompressed
                byte[] mimeBytes = "application/epub+zip".getBytes(StandardCharsets.US_ASCII);
                ZipEntry mimeEntry = new ZipEntry("mimetype");
                mimeEntry.setMethod(ZipEntry.STORED);
                mimeEntry.setSize(mimeBytes.length);
                mimeEntry.setCompressedSize(mimeBytes.length);
                CRC32 crc = new CRC32();
                crc.update(mimeBytes);
                mimeEntry.setCrc(crc.getValue());
                zos.putNextEntry(mimeEntry);
                zos.write(mimeBytes);
                zos.closeEntry();
                writtenEntries.add("mimetype");

                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    state.checkCancelled();
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (entry.isDirectory()) {
                        continue;
                    }
                    String normName = name.replace('\\', '/');
                    if ("mimetype".equalsIgnoreCase(normName) || writtenEntries.contains(normName)) {
                        continue;
                    }
                    writtenEntries.add(normName);

                    String lowerName = normName.toLowerCase(Locale.US);
                    byte[] outBytes = null;

                    if (config.translateMeta && !opfLower.isEmpty() && lowerName.equals(opfLower)) {
                        doneUnits++;
                        state.updateProgress(doneUnits, totalUnits, doneSegmentsCount, totalSegmentsSeen, cacheHitsCount,
                                "Menerjemahkan metadata OPF…");
                        state.log("Memproses OPF: " + normName);
                        String xmlText = readEntryUtf8(zip, entry);
                        outBytes = translateOpf(xmlText, doneUnits, totalUnits, state).getBytes(StandardCharsets.UTF_8);
                    } else if (config.translateMeta && !ncxLower.isEmpty() && lowerName.equals(ncxLower)) {
                        doneUnits++;
                        state.updateProgress(doneUnits, totalUnits, doneSegmentsCount, totalSegmentsSeen, cacheHitsCount,
                                "Menerjemahkan daftar isi NCX…");
                        state.log("Memproses NCX: " + normName);
                        String xmlText = readEntryUtf8(zip, entry);
                        outBytes = translateNcx(xmlText, doneUnits, totalUnits, state).getBytes(StandardCharsets.UTF_8);
                    } else if (translatableHtmlLower.contains(lowerName)) {
                        boolean isNav = !navLower.isEmpty() && lowerName.equals(navLower);
                        doneUnits++;
                        String shortName = shortEntryName(normName);
                        state.updateProgress(doneUnits, totalUnits, doneSegmentsCount, totalSegmentsSeen, cacheHitsCount,
                                "Bab " + doneUnits + "/" + totalUnits + ": " + shortName);
                        state.log("Memproses (" + doneUnits + "/" + totalUnits + "): " + shortName + (isNav ? " [NAV]" : ""));
                        String htmlText = readEntryUtf8(zip, entry);
                        outBytes = translateXhtml(htmlText, isNav, doneUnits, totalUnits, shortName, state)
                                .getBytes(StandardCharsets.UTF_8);
                        cache.saveProgress(config.bookId, config.displayFileName, doneUnits, totalUnits,
                                doneSegmentsCount, totalSegmentsSeen, "");
                    }

                    ZipEntry newEntry = new ZipEntry(normName);
                    zos.putNextEntry(newEntry);
                    if (outBytes != null) {
                        zos.write(outBytes);
                    } else {
                        try (InputStream is = zip.getInputStream(entry)) {
                            IoUtils.copyStream(is, zos);
                        }
                    }
                    zos.closeEntry();
                }
            }

            if (outputEpub.exists()) {
                outputEpub.delete();
            }
            if (!tmpOutput.renameTo(outputEpub)) {
                IoUtils.copyFile(tmpOutput, outputEpub);
                tmpOutput.delete();
            }

            cache.saveProgress(config.bookId, config.displayFileName, totalUnits, totalUnits,
                    doneSegmentsCount, totalSegmentsSeen, outputEpub.getAbsolutePath());
            success = true;
            state.log("SELESAI! File output: " + outputEpub.getName() + " (" + IoUtils.formatSize(outputEpub.length()) + ")");
        } finally {
            if (!success && tmpOutput.exists()) {
                tmpOutput.delete();
            }
        }
    }

    // ==================== OPF / NCX ====================

    private String translateOpf(String xmlText, int doneUnits, int totalUnits, TranslationState state)
            throws IOException, TranslationState.CancelledException {
        Document doc = Jsoup.parse(xmlText, "", Parser.xmlParser());
        configureXmlOutput(doc);
        List<TranslationTask> tasks = new ArrayList<>();

        for (Element el : doc.getAllElements()) {
            String tag = el.tagName().toLowerCase(Locale.US);
            if ("dc:title".equals(tag) || "dc:description".equals(tag) || "title".equals(tag)) {
                if (el.children().isEmpty()) {
                    String raw = el.text();
                    if (IoUtils.hasTranslatableLetter(raw)) {
                        final Element targetEl = el;
                        final String lead = leadingWs(raw);
                        final String trail = trailingWs(raw);
                        String trimmed = raw.trim();
                        tasks.add(new TranslationTask(trimmed, makeCacheKey(trimmed), new TextApplyTarget() {
                            @Override
                            public void apply(String tr) {
                                targetEl.text(lead + tr + trail);
                            }
                        }));
                    }
                }
            } else if ("dc:language".equals(tag)) {
                el.text(config.tgtLang);
            }
        }

        executeTasks(tasks, doneUnits, totalUnits, "OPF", state);
        return ensureUtf8XmlDeclaration(doc.outerHtml(), xmlText);
    }

    private String translateNcx(String xmlText, int doneUnits, int totalUnits, TranslationState state)
            throws IOException, TranslationState.CancelledException {
        Document doc = Jsoup.parse(xmlText, "", Parser.xmlParser());
        configureXmlOutput(doc);
        List<TranslationTask> tasks = new ArrayList<>();

        for (Element el : doc.getAllElements()) {
            if ("navlabel".equalsIgnoreCase(el.tagName())) {
                for (Element child : el.children()) {
                    if ("text".equalsIgnoreCase(child.tagName())) {
                        String raw = child.text();
                        if (IoUtils.hasTranslatableLetter(raw)) {
                            final Element targetEl = child;
                            final String lead = leadingWs(raw);
                            final String trail = trailingWs(raw);
                            String trimmed = raw.trim();
                            tasks.add(new TranslationTask(trimmed, makeCacheKey(trimmed), new TextApplyTarget() {
                                @Override
                                public void apply(String tr) {
                                    targetEl.text(lead + tr + trail);
                                }
                            }));
                        }
                    }
                }
            }
        }

        executeTasks(tasks, doneUnits, totalUnits, "NCX", state);
        return ensureUtf8XmlDeclaration(doc.outerHtml(), xmlText);
    }

    // ==================== XHTML CHAPTERS ====================

    private String translateXhtml(
            String htmlText,
            boolean isNavDoc,
            int doneUnits,
            int totalUnits,
            String shortName,
            TranslationState state) throws IOException, TranslationState.CancelledException {

        Document doc = Jsoup.parse(htmlText, "", Parser.xmlParser());
        Element htmlEl = findFirstTagIgnoreCase(doc, "html");
        Element bodyEl = findFirstTagIgnoreCase(doc, "body");
        if (htmlEl == null || bodyEl == null) {
            doc = Jsoup.parse(htmlText, "", Parser.htmlParser());
            htmlEl = doc.selectFirst("html");
            bodyEl = doc.body();
            if (htmlEl != null && !htmlEl.hasAttr("xmlns")) {
                htmlEl.attr("xmlns", "http://www.w3.org/1999/xhtml");
            }
        }
        configureXmlOutput(doc);
        final Document.OutputSettings outSettings = doc.outputSettings();

        List<TranslationTask> tasks = new ArrayList<>();

        // Translate <title> if metadata enabled
        if (config.translateMeta) {
            Element titleEl = findFirstTagIgnoreCase(doc, "title");
            if (titleEl != null) {
                String raw = titleEl.text();
                if (IoUtils.hasTranslatableLetter(raw)) {
                    final Element targetTitle = titleEl;
                    String trimmed = raw.trim();
                    tasks.add(new TranslationTask(trimmed, makeCacheKey(trimmed), new TextApplyTarget() {
                        @Override
                        public void apply(String tr) {
                            targetTitle.text(tr);
                        }
                    }));
                }
            }
        }

        // Update html language attribute when not bilingual
        if (htmlEl != null && !config.bilingual) {
            htmlEl.attr("xml:lang", config.tgtLang);
            if (htmlEl.hasAttr("lang")) {
                htmlEl.attr("lang", config.tgtLang);
            }
        }

        if (bodyEl != null) {
            List<Element> targetBlocks = collectLeafBlocks(bodyEl);
            boolean useGeminiMasking = AppConfig.ENGINE_GEMINI.equals(config.engine);

            for (Element block : targetBlocks) {
                if (isInsideSkippedTag(block, bodyEl)) {
                    continue;
                }
                boolean applyBilingual = config.bilingual && !isNavDoc;
                boolean hasInlineChildren = !block.children().isEmpty();

                if (!hasInlineChildren) {
                    String raw = block.text();
                    if (!IoUtils.hasTranslatableLetter(raw)) {
                        continue;
                    }
                    final String lead = leadingWs(raw);
                    final String trail = trailingWs(raw);
                    final String trimmed = raw.trim();
                    final Element origEl = block;
                    tasks.add(new TranslationTask(trimmed, makeCacheKey(trimmed), new TextApplyTarget() {
                        @Override
                        public void apply(String tr) {
                            if (applyBilingual) {
                                insertBilingualPlain(origEl, lead + tr + trail, outSettings);
                            } else {
                                origEl.text(lead + tr + trail);
                            }
                        }
                    }));
                } else if (useGeminiMasking) {
                    final MaskedBlock masked = buildMaskedBlock(block, outSettings);
                    if (!IoUtils.hasTranslatableLetter(stripTokens(masked.maskedText))) {
                        continue;
                    }
                    final String lead = leadingWs(masked.maskedText);
                    final String trail = trailingWs(masked.maskedText);
                    final String trimmed = masked.maskedText.trim();
                    final Element origEl = block;
                    tasks.add(new TranslationTask(trimmed, makeCacheKey(trimmed), new TextApplyTarget() {
                        @Override
                        public void apply(String tr) {
                            String restored = restoreMaskedHtml(lead + tr + trail, masked, outSettings);
                            if (restored != null) {
                                if (applyBilingual) {
                                    insertBilingualHtml(origEl, restored);
                                } else {
                                    origEl.html(restored);
                                }
                            } else {
                                // Safe fallback: plain text + preserve void tags like <img>/<br/>
                                StringBuilder fallback = new StringBuilder();
                                fallback.append(Entities.escape(stripTokens(tr).trim(), outSettings));
                                for (String vh : masked.voidHtmlMap.values()) {
                                    fallback.append(vh);
                                }
                                if (applyBilingual) {
                                    insertBilingualHtml(origEl, fallback.toString());
                                } else {
                                    origEl.html(fallback.toString());
                                }
                            }
                        }
                    }));
                } else {
                    // Non-Gemini engines: preserve inline tags/images/links by translating leaf text nodes directly
                    final List<TextNode> textNodes = collectTranslatableTextNodes(block);
                    if (textNodes.isEmpty()) {
                        continue;
                    }
                    if (applyBilingual) {
                        Element targetClone = prepareBilingualClone(block);
                        List<TextNode> cloneNodes = collectTranslatableTextNodes(targetClone);
                        int count = Math.min(textNodes.size(), cloneNodes.size());
                        for (int i = 0; i < count; i++) {
                            final TextNode tn = cloneNodes.get(i);
                            String raw = tn.getWholeText();
                            if (!IoUtils.hasTranslatableLetter(raw)) {
                                continue;
                            }
                            final String lead = leadingWs(raw);
                            final String trail = trailingWs(raw);
                            String trimmed = raw.trim();
                            tasks.add(new TranslationTask(trimmed, makeCacheKey(trimmed), new TextApplyTarget() {
                                @Override
                                public void apply(String tr) {
                                    tn.text(lead + tr + trail);
                                }
                            }));
                        }
                    } else {
                        for (final TextNode tn : textNodes) {
                            String raw = tn.getWholeText();
                            if (!IoUtils.hasTranslatableLetter(raw)) {
                                continue;
                            }
                            final String lead = leadingWs(raw);
                            final String trail = trailingWs(raw);
                            String trimmed = raw.trim();
                            tasks.add(new TranslationTask(trimmed, makeCacheKey(trimmed), new TextApplyTarget() {
                                @Override
                                public void apply(String tr) {
                                    tn.text(lead + tr + trail);
                                }
                            }));
                        }
                    }
                }
            }

            // Fallback: if a chapter uses plain <div> with direct text (rare web-novel EPUBs)
            if (targetBlocks.isEmpty()) {
                List<TextNode> fallbackNodes = collectTranslatableTextNodes(bodyEl);
                for (final TextNode tn : fallbackNodes) {
                    String raw = tn.getWholeText();
                    if (!IoUtils.hasTranslatableLetter(raw)) {
                        continue;
                    }
                    final String lead = leadingWs(raw);
                    final String trail = trailingWs(raw);
                    String trimmed = raw.trim();
                    tasks.add(new TranslationTask(trimmed, makeCacheKey(trimmed), new TextApplyTarget() {
                        @Override
                        public void apply(String tr) {
                            tn.text(lead + tr + trail);
                        }
                    }));
                }
            }
        }

        executeTasks(tasks, doneUnits, totalUnits, shortName, state);
        return ensureUtf8XmlDeclaration(doc.outerHtml(), htmlText);
    }

    private void executeTasks(
            List<TranslationTask> tasks,
            int doneUnits,
            int totalUnits,
            String unitName,
            TranslationState state) throws IOException, TranslationState.CancelledException {
        if (tasks.isEmpty()) {
            return;
        }
        totalSegmentsSeen += tasks.size();

        List<String> allKeys = new ArrayList<>(tasks.size());
        for (TranslationTask t : tasks) {
            allKeys.add(t.cacheKey);
        }
        Map<String, String> cached = cache.getBatch(allKeys);

        List<TranslationTask> uncached = new ArrayList<>();
        for (TranslationTask t : tasks) {
            String hit = cached.get(t.cacheKey);
            if (hit != null) {
                t.target.apply(hit);
                doneSegmentsCount++;
                cacheHitsCount++;
            } else {
                uncached.add(t);
            }
        }

        if (uncached.isEmpty()) {
            state.updateProgress(doneUnits, totalUnits, doneSegmentsCount, totalSegmentsSeen, cacheHitsCount,
                    "Bab " + doneUnits + "/" + totalUnits + ": " + unitName + " (dari cache)");
            return;
        }

        int batchSize;
        if (AppConfig.ENGINE_GEMINI.equals(config.engine)) {
            batchSize = config.geminiBatch;
        } else if (AppConfig.ENGINE_DEEPL.equals(config.engine)) {
            batchSize = 20;
        } else if (AppConfig.ENGINE_GOOGLE.equals(config.engine)) {
            batchSize = 15;
        } else {
            batchSize = 4;
        }

        for (int start = 0; start < uncached.size(); start += batchSize) {
            state.checkCancelled();
            int end = Math.min(uncached.size(), start + batchSize);
            List<TranslationTask> subTasks = uncached.subList(start, end);
            List<String> sources = new ArrayList<>(subTasks.size());
            for (TranslationTask t : subTasks) {
                sources.add(t.sourceText);
            }

            List<String> translated = engine.translateBatch(sources, state);
            Map<String, String> toStore = new HashMap<>();
            for (int i = 0; i < subTasks.size(); i++) {
                TranslationTask t = subTasks.get(i);
                String tr = i < translated.size() && translated.get(i) != null ? translated.get(i) : t.sourceText;
                t.target.apply(tr);
                toStore.put(t.cacheKey, tr);
                doneSegmentsCount++;
            }
            cache.putBatch(config.bookId, toStore);
            state.updateProgress(doneUnits, totalUnits, doneSegmentsCount, totalSegmentsSeen, cacheHitsCount,
                    "Bab " + doneUnits + "/" + totalUnits + ": " + unitName + " (" + end + "/" + uncached.size() + " baru)");
        }
    }

    // ==================== BILINGUAL HELPERS ====================

    private static void insertBilingualPlain(Element origEl, String translatedText, Document.OutputSettings outSettings) {
        String tag = origEl.tagName().toLowerCase(Locale.US);
        if ("li".equals(tag)) {
            origEl.append("<br/><span class=\"epub-tr-bi\" style=\"display:block;margin-top:0.18em;\">"
                    + Entities.escape(translatedText, outSettings) + "</span>");
            return;
        }
        appendOpacityStyle(origEl);
        Element trEl = origEl.clone();
        stripAllIds(trEl);
        trEl.text(translatedText);
        origEl.after(trEl);
    }

    private static void insertBilingualHtml(Element origEl, String translatedHtml) {
        String tag = origEl.tagName().toLowerCase(Locale.US);
        if ("li".equals(tag)) {
            origEl.append("<br/><span class=\"epub-tr-bi\" style=\"display:block;margin-top:0.18em;\">"
                    + translatedHtml + "</span>");
            return;
        }
        appendOpacityStyle(origEl);
        Element trEl = origEl.clone();
        stripAllIds(trEl);
        trEl.html(translatedHtml);
        origEl.after(trEl);
    }

    private static Element prepareBilingualClone(Element origEl) {
        String tag = origEl.tagName().toLowerCase(Locale.US);
        if ("li".equals(tag)) {
            Element span = new Element("span");
            span.attr("class", "epub-tr-bi");
            span.attr("style", "display:block;margin-top:0.18em;");
            for (Node child : origEl.childNodes()) {
                span.appendChild(child.clone());
            }
            stripAllIds(span);
            origEl.append("<br/>");
            origEl.appendChild(span);
            return span;
        }
        appendOpacityStyle(origEl);
        Element trEl = origEl.clone();
        stripAllIds(trEl);
        origEl.after(trEl);
        return trEl;
    }

    private static void appendOpacityStyle(Element el) {
        String existing = el.attr("style");
        if (existing.contains("opacity")) {
            return;
        }
        String addition = "opacity:0.75;margin-bottom:0.2em;";
        if (IoUtils.isBlank(existing)) {
            el.attr("style", addition);
        } else if (existing.trim().endsWith(";")) {
            el.attr("style", existing + addition);
        } else {
            el.attr("style", existing + ";" + addition);
        }
    }

    private static void stripAllIds(Element root) {
        root.removeAttr("id");
        for (Element child : root.getAllElements()) {
            child.removeAttr("id");
        }
    }

    // ==================== INLINE MASKING FOR GEMINI ====================

    private static MaskedBlock buildMaskedBlock(Element block, Document.OutputSettings outSettings) {
        StringBuilder sb = new StringBuilder();
        MaskedBlock mb = new MaskedBlock("");
        maskChildNodes(block, sb, mb, outSettings);
        return new MaskedBlockCopy(sb.toString(), mb);
    }

    private static final class MaskedBlockCopy extends MaskedBlock {
        MaskedBlockCopy(String text, MaskedBlock source) {
            super(text);
            this.voidHtmlMap.putAll(source.voidHtmlMap);
            this.tagPairs.addAll(source.tagPairs);
        }
    }

    private static void maskChildNodes(
            Node parent,
            StringBuilder sb,
            MaskedBlock mb,
            Document.OutputSettings outSettings) {
        for (Node child : parent.childNodes()) {
            if (child instanceof TextNode) {
                sb.append(((TextNode) child).getWholeText());
            } else if (child instanceof Element) {
                Element el = (Element) child;
                String tag = el.tagName().toLowerCase(Locale.US);
                if ("rt".equals(tag) || "rp".equals(tag)) {
                    // Omit furigana readings from translated text so Japanese LN text stays clean
                    continue;
                }
                if ("ruby".equals(tag)) {
                    maskChildNodes(el, sb, mb, outSettings);
                    continue;
                }
                if (VOID_OR_ATOMIC_TAGS.contains(tag) || SKIP_CONTAINER_TAGS.contains(tag)
                        || (el.childNodes().isEmpty() && !tag.isEmpty())) {
                    String token = "[[V" + mb.voidHtmlMap.size() + "]]";
                    mb.voidHtmlMap.put(token, el.outerHtml());
                    sb.append(token);
                } else {
                    int id = mb.tagPairs.size();
                    String openTok = "[[T" + id + "]]";
                    String closeTok = "[[/T" + id + "]]";
                    String openHtml = buildOpenTagHtml(el, outSettings);
                    String closeHtml = "</" + el.tagName() + ">";
                    mb.tagPairs.add(new TagPair(openTok, closeTok, openHtml, closeHtml));
                    sb.append(openTok);
                    maskChildNodes(el, sb, mb, outSettings);
                    sb.append(closeTok);
                }
            }
        }
    }

    private static String buildOpenTagHtml(Element el, Document.OutputSettings outSettings) {
        StringBuilder sb = new StringBuilder();
        sb.append('<').append(el.tagName());
        for (Attribute attr : el.attributes()) {
            sb.append(' ').append(attr.getKey()).append("=\"")
                    .append(Entities.escape(attr.getValue(), outSettings))
                    .append('"');
        }
        sb.append('>');
        return sb.toString();
    }

    private static String restoreMaskedHtml(String translated, MaskedBlock mb, Document.OutputSettings outSettings) {
        // Verify every void token exists exactly once
        for (String vTok : mb.voidHtmlMap.keySet()) {
            if (countOccurrences(translated, vTok) != 1) {
                return null;
            }
        }
        // Verify every tag pair open/close exists once and open precedes close
        for (TagPair tp : mb.tagPairs) {
            if (countOccurrences(translated, tp.openToken) != 1
                    || countOccurrences(translated, tp.closeToken) != 1) {
                return null;
            }
            if (translated.indexOf(tp.openToken) > translated.indexOf(tp.closeToken)) {
                return null;
            }
        }

        // Escape plain text segments while replacing verified tokens with exact original HTML
        Map<String, String> tokenToHtml = new HashMap<>(mb.voidHtmlMap);
        for (TagPair tp : mb.tagPairs) {
            tokenToHtml.put(tp.openToken, tp.openHtml);
            tokenToHtml.put(tp.closeToken, tp.closeHtml);
        }

        Matcher m = TOKEN_PATTERN.matcher(translated);
        StringBuilder out = new StringBuilder();
        Deque<String> tagStack = new ArrayDeque<>();
        int lastEnd = 0;
        while (m.find()) {
            String tok = m.group();
            if (!tokenToHtml.containsKey(tok)) {
                return null;
            }
            if (tok.startsWith("[[T")) {
                tagStack.push(tok.substring(3, tok.length() - 2));
            } else if (tok.startsWith("[[/T")) {
                String id = tok.substring(4, tok.length() - 2);
                if (tagStack.isEmpty() || !id.equals(tagStack.pop())) {
                    return null;
                }
            }
            out.append(Entities.escape(translated.substring(lastEnd, m.start()), outSettings));
            out.append(tokenToHtml.get(tok));
            lastEnd = m.end();
        }
        if (!tagStack.isEmpty()) {
            return null;
        }
        out.append(Entities.escape(translated.substring(lastEnd), outSettings));
        return out.toString();
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) != -1) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    private static String stripTokens(String s) {
        return TOKEN_PATTERN.matcher(s).replaceAll("");
    }

    // ==================== DOM & PACKAGE HELPERS ====================

    private static List<Element> collectLeafBlocks(Element body) {
        List<Element> result = new ArrayList<>();
        for (Element el : body.getAllElements()) {
            String tag = el.tagName().toLowerCase(Locale.US);
            boolean isDiv = "div".equals(tag);
            if (!BLOCK_TAGS.contains(tag) && !isDiv) {
                continue;
            }
            boolean hasNestedBlock = false;
            for (Element desc : el.getAllElements()) {
                if (desc == el) {
                    continue;
                }
                String dTag = desc.tagName().toLowerCase(Locale.US);
                if (BLOCK_TAGS.contains(dTag) || "div".equals(dTag)) {
                    hasNestedBlock = true;
                    break;
                }
            }
            if (!hasNestedBlock) {
                if (isDiv) {
                    boolean hasDirectText = false;
                    for (Node child : el.childNodes()) {
                        if (child instanceof TextNode && IoUtils.hasTranslatableLetter(((TextNode) child).getWholeText())) {
                            hasDirectText = true;
                            break;
                        }
                    }
                    if (!hasDirectText) {
                        continue;
                    }
                }
                result.add(el);
            }
        }
        return result;
    }

    private static List<TextNode> collectTranslatableTextNodes(Element root) {
        List<TextNode> nodes = new ArrayList<>();
        collectTextNodesRecursive(root, nodes);
        return nodes;
    }

    private static void collectTextNodesRecursive(Node node, List<TextNode> out) {
        if (node instanceof Element) {
            String tag = ((Element) node).tagName().toLowerCase(Locale.US);
            if (SKIP_CONTAINER_TAGS.contains(tag)) {
                return;
            }
        }
        for (Node child : node.childNodes()) {
            if (child instanceof TextNode) {
                TextNode tn = (TextNode) child;
                if (IoUtils.hasTranslatableLetter(tn.getWholeText())) {
                    out.add(tn);
                }
            } else if (child instanceof Element) {
                collectTextNodesRecursive(child, out);
            }
        }
    }

    private static boolean isInsideSkippedTag(Element el, Element stopAt) {
        Element cur = el.parent();
        while (cur != null && cur != stopAt) {
            if (SKIP_CONTAINER_TAGS.contains(cur.tagName().toLowerCase(Locale.US))) {
                return true;
            }
            cur = cur.parent();
        }
        return false;
    }

    private static Element findFirstTagIgnoreCase(Document doc, String targetTag) {
        for (Element el : doc.getAllElements()) {
            if (targetTag.equalsIgnoreCase(el.tagName())) {
                return el;
            }
        }
        return null;
    }

    private static void configureXmlOutput(Document doc) {
        doc.outputSettings()
                .syntax(Document.OutputSettings.Syntax.xml)
                .escapeMode(Entities.EscapeMode.xhtml)
                .charset(StandardCharsets.UTF_8)
                .prettyPrint(false);
    }

    private static String ensureUtf8XmlDeclaration(String rendered, String original) {
        String trimmed = rendered == null ? "" : rendered.trim();
        if (trimmed.startsWith("<?xml")) {
            int declEnd = trimmed.indexOf("?>");
            if (declEnd > 0) {
                String decl = trimmed.substring(0, declEnd + 2);
                String fixedDecl = XML_ENCODING_PATTERN.matcher(decl).replaceAll("encoding=\"utf-8\"");
                return fixedDecl + trimmed.substring(declEnd + 2);
            }
            return trimmed;
        }
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" + trimmed;
    }

    private static PackageMeta parsePackageMeta(ZipFile zip, Map<String, String> entryMap) throws IOException {
        PackageMeta meta = new PackageMeta();
        String containerName = resolveZipEntry(entryMap, "META-INF/container.xml");
        if (containerName == null) {
            throw new IOException("File bukan EPUB valid (META-INF/container.xml tidak ditemukan).");
        }
        String containerXml = readEntryUtf8(zip, zip.getEntry(containerName));
        Document containerDoc = Jsoup.parse(containerXml, "", Parser.xmlParser());
        for (Element el : containerDoc.getAllElements()) {
            if ("rootfile".equalsIgnoreCase(el.tagName())) {
                String fullPath = el.attr("full-path");
                if (!IoUtils.isBlank(fullPath)) {
                    String resolvedOpf = resolveZipEntry(entryMap, IoUtils.normalizeZipPath("", fullPath));
                    if (resolvedOpf != null) {
                        meta.opfPath = resolvedOpf;
                        break;
                    }
                }
            }
        }

        if (meta.opfPath.isEmpty()) {
            // Fallback search for any .opf file
            for (String entryName : entryMap.values()) {
                if (entryName.toLowerCase(Locale.US).endsWith(".opf")) {
                    meta.opfPath = entryName;
                    break;
                }
            }
        }

        if (meta.opfPath.isEmpty()) {
            throw new IOException("File paket .opf tidak ditemukan di dalam EPUB.");
        }

        String opfDir = IoUtils.getParentDir(meta.opfPath);
        String opfXml = readEntryUtf8(zip, zip.getEntry(meta.opfPath));
        Document opfDoc = Jsoup.parse(opfXml, "", Parser.xmlParser());

        Map<String, String> idToPath = new HashMap<>();
        List<String> allManifestHtml = new ArrayList<>();
        String tocAttr = "";

        for (Element el : opfDoc.getAllElements()) {
            String tag = el.tagName().toLowerCase(Locale.US);
            if ("dc:title".equals(tag) && meta.title.isEmpty()) {
                meta.title = el.text().trim();
            } else if ("dc:creator".equals(tag) && meta.author.isEmpty()) {
                meta.author = el.text().trim();
            } else if ("dc:language".equals(tag) && meta.language.isEmpty()) {
                meta.language = el.text().trim();
            } else if ("spine".equals(tag) && tocAttr.isEmpty()) {
                tocAttr = el.attr("toc");
            } else if ("item".equals(tag)) {
                String id = el.attr("id");
                String href = el.attr("href");
                String mediaType = el.attr("media-type").toLowerCase(Locale.US);
                String props = el.attr("properties").toLowerCase(Locale.US);
                if (IoUtils.isBlank(href)) {
                    continue;
                }
                String resolved = resolveZipEntry(entryMap, IoUtils.normalizeZipPath(opfDir, href));
                if (resolved == null) {
                    continue;
                }
                idToPath.put(id, resolved);

                String lowerResolved = resolved.toLowerCase(Locale.US);
                if (mediaType.contains("dtbncx") || lowerResolved.endsWith(".ncx")) {
                    meta.ncxPath = resolved;
                }
                if (props.contains("nav")) {
                    meta.navPath = resolved;
                }
                if (mediaType.contains("xhtml") || mediaType.equals("text/html")
                        || lowerResolved.endsWith(".xhtml") || lowerResolved.endsWith(".html")
                        || lowerResolved.endsWith(".htm")) {
                    allManifestHtml.add(resolved);
                }
            }
        }

        if (meta.ncxPath.isEmpty() && !IoUtils.isBlank(tocAttr) && idToPath.containsKey(tocAttr)) {
            meta.ncxPath = idToPath.get(tocAttr);
        }

        // Spine order first
        for (Element el : opfDoc.getAllElements()) {
            if ("itemref".equalsIgnoreCase(el.tagName())) {
                String idref = el.attr("idref");
                String path = idToPath.get(idref);
                if (path != null && !meta.htmlPathsSet.contains(path)) {
                    meta.htmlPathsSet.add(path);
                    meta.htmlPathsOrdered.add(path);
                }
            }
        }
        // Remaining HTML/XHTML manifest items (e.g. nav/cover)
        for (String path : allManifestHtml) {
            if (!meta.htmlPathsSet.contains(path)) {
                meta.htmlPathsSet.add(path);
                meta.htmlPathsOrdered.add(path);
            }
        }
        return meta;
    }

    private static Map<String, String> buildEntryLookup(ZipFile zip) {
        Map<String, String> map = new LinkedHashMap<>();
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry e = entries.nextElement();
            if (!e.isDirectory()) {
                map.put(e.getName().replace('\\', '/').toLowerCase(Locale.US), e.getName());
            }
        }
        return map;
    }

    private static String resolveZipEntry(Map<String, String> entryMap, String normalizedPath) {
        if (IoUtils.isBlank(normalizedPath)) {
            return null;
        }
        return entryMap.get(normalizedPath.replace('\\', '/').toLowerCase(Locale.US));
    }

    private static String readEntryUtf8(ZipFile zip, ZipEntry entry) throws IOException {
        try (InputStream is = zip.getInputStream(entry)) {
            return IoUtils.readAllText(is);
        }
    }

    private static String shortEntryName(String path) {
        int idx = path.lastIndexOf('/');
        return idx >= 0 && idx + 1 < path.length() ? path.substring(idx + 1) : path;
    }

    private String makeCacheKey(String sourceText) {
        return TranslationCache.makeKey(config.bookId, config.engine, config.srcLang, config.tgtLang, sourceText);
    }

    private static String leadingWs(String s) {
        int i = 0;
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
            i++;
        }
        return s.substring(0, i);
    }

    private static String trailingWs(String s) {
        int end = s.length();
        while (end > 0 && Character.isWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(end);
    }
}
