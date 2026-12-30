package com.tridianto.epubtranslator;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class IoUtils {

    private static final int BUFFER_SIZE = 8192;

    private IoUtils() {
    }

    public static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    public static String safeTrim(String s) {
        return s == null ? "" : s.trim();
    }

    public static byte[] readAllBytes(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[BUFFER_SIZE];
        int n;
        while ((n = in.read(buf)) != -1) {
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }

    public static String readAllText(InputStream in) throws IOException {
        return new String(readAllBytes(in), StandardCharsets.UTF_8);
    }

    public static void copyStream(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[BUFFER_SIZE];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
    }

    public static void copyFile(File src, File dst) throws IOException {
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try (InputStream in = new BufferedInputStream(new FileInputStream(src));
             OutputStream out = new BufferedOutputStream(new FileOutputStream(dst))) {
            copyStream(in, out);
        }
    }

    public static String sha256Hex(File file) throws IOException {
        MessageDigest md = getSha256();
        byte[] buf = new byte[65536];
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            int n;
            while ((n = in.read(buf)) != -1) {
                md.update(buf, 0, n);
            }
        }
        return toHex(md.digest());
    }

    public static String sha256Hex(String text) {
        MessageDigest md = getSha256();
        byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
        return toHex(digest);
    }

    private static MessageDigest getSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String toHex(byte[] bytes) {
        char[] hexChars = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = hexChars[v >>> 4];
            out[i * 2 + 1] = hexChars[v & 0x0F];
        }
        return new String(out);
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024L) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024.0) {
            return String.format(Locale.US, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024.0) {
            return String.format(Locale.US, "%.2f MB", mb);
        }
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }

    public static String stripEpubExtension(String name) {
        if (isBlank(name)) {
            return "book";
        }
        String clean = name.trim();
        if (clean.toLowerCase(Locale.US).endsWith(".epub")) {
            clean = clean.substring(0, clean.length() - 5);
        }
        return sanitizeFileName(clean);
    }

    public static String sanitizeFileName(String name) {
        if (isBlank(name)) {
            return "book";
        }
        String replaced = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]+", "_").trim();
        if (replaced.isEmpty()) {
            return "book";
        }
        if (replaced.length() > 100) {
            replaced = replaced.substring(0, 100);
        }
        return replaced;
    }

    public static String getParentDir(String zipPath) {
        if (zipPath == null) {
            return "";
        }
        String norm = zipPath.replace('\\', '/');
        int idx = norm.lastIndexOf('/');
        if (idx < 0) {
            return "";
        }
        return norm.substring(0, idx + 1);
    }

    public static String decodeZipHref(String href) {
        if (href == null) {
            return "";
        }
        String clean = href;
        int hash = clean.indexOf('#');
        if (hash >= 0) {
            clean = clean.substring(0, hash);
        }
        int q = clean.indexOf('?');
        if (q >= 0) {
            clean = clean.substring(0, q);
        }
        clean = clean.replace('\\', '/');
        try {
            // Protect literal '+' before URLDecoder turns '+' into space
            clean = URLDecoder.decode(clean.replace("+", "%2B"), "UTF-8");
        } catch (UnsupportedEncodingException | IllegalArgumentException ignored) {
            // Keep raw string if malformed percent sequence
        }
        return clean;
    }

    public static String normalizeZipPath(String baseDir, String relativeHref) {
        String decoded = decodeZipHref(relativeHref);
        if (decoded.isEmpty()) {
            return "";
        }
        String combined;
        if (decoded.startsWith("/")) {
            combined = decoded.substring(1);
        } else if (baseDir == null || baseDir.isEmpty()) {
            combined = decoded;
        } else {
            combined = baseDir + decoded;
        }
        String[] parts = combined.replace('\\', '/').split("/");
        List<String> resolved = new ArrayList<>();
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part)) {
                continue;
            }
            if ("..".equals(part)) {
                if (!resolved.isEmpty()) {
                    resolved.remove(resolved.size() - 1);
                }
            } else {
                resolved.add(part);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < resolved.size(); i++) {
            if (i > 0) {
                sb.append('/');
            }
            sb.append(resolved.get(i));
        }
        return sb.toString();
    }

    public static String redactSecret(String text, String secret) {
        if (text == null) {
            return "";
        }
        if (secret != null && secret.length() >= 6) {
            return text.replace(secret, "***");
        }
        return text;
    }

    public static String redactSecrets(String text, String... secrets) {
        String out = text == null ? "" : text;
        if (secrets != null) {
            for (String secret : secrets) {
                out = redactSecret(out, secret);
            }
        }
        return out;
    }

    public static boolean hasTranslatableLetter(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        int len = text.length();
        int i = 0;
        while (i < len) {
            int cp = text.codePointAt(i);
            if (Character.isLetter(cp)) {
                return true;
            }
            i += Character.charCount(cp);
        }
        return false;
    }

    public static int utf8ByteLength(String s) {
        if (s == null) {
            return 0;
        }
        return s.getBytes(StandardCharsets.UTF_8).length;
    }

    public static String detectScriptLanguage(String sample) {
        if (sample == null || sample.isEmpty()) {
            return "en";
        }
        int kana = 0;
        int hangul = 0;
        int cjk = 0;
        int cyrillic = 0;
        int arabic = 0;
        int thai = 0;
        int i = 0;
        int len = sample.length();
        while (i < len) {
            int cp = sample.codePointAt(i);
            Character.UnicodeBlock block = Character.UnicodeBlock.of(cp);
            if (block == Character.UnicodeBlock.HIRAGANA || block == Character.UnicodeBlock.KATAKANA
                    || block == Character.UnicodeBlock.KATAKANA_PHONETIC_EXTENSIONS) {
                kana++;
            } else if (block == Character.UnicodeBlock.HANGUL_SYLLABLES
                    || block == Character.UnicodeBlock.HANGUL_JAMO
                    || block == Character.UnicodeBlock.HANGUL_COMPATIBILITY_JAMO) {
                hangul++;
            } else if (block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                    || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A) {
                cjk++;
            } else if (block == Character.UnicodeBlock.CYRILLIC) {
                cyrillic++;
            } else if (block == Character.UnicodeBlock.ARABIC) {
                arabic++;
            } else if (block == Character.UnicodeBlock.THAI) {
                thai++;
            }
            i += Character.charCount(cp);
        }
        if (kana >= 2 || (kana >= 1 && cjk >= 1)) {
            return "ja";
        }
        if (hangul >= 2) {
            return "ko";
        }
        if (cjk >= 2) {
            return "zh-CN";
        }
        if (cyrillic >= 3) {
            return "ru";
        }
        if (arabic >= 3) {
            return "ar";
        }
        if (thai >= 3) {
            return "th";
        }
        return "en";
    }
}
