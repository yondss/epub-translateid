package com.tridianto.epubtranslator;

import android.util.Base64;

import java.net.Authenticator;
import java.net.InetSocketAddress;
import java.net.PasswordAuthentication;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class ProxyManager {

    public static final String TYPE_HTTP = "http";
    public static final String TYPE_SOCKS5 = "socks5";

    private static final ThreadLocal<PasswordAuthentication> THREAD_AUTH = new ThreadLocal<>();
    private static final AtomicBoolean AUTH_INSTALLED = new AtomicBoolean(false);

    public static final class ProxyEntry {
        public final Proxy.Type type;
        public final String host;
        public final int port;
        public final String user;
        public final String pass;

        public ProxyEntry(Proxy.Type type, String host, int port, String user, String pass) {
            this.type = type;
            this.host = host;
            this.port = port;
            this.user = user == null ? "" : user;
            this.pass = pass == null ? "" : pass;
        }

        public boolean hasAuth() {
            return !user.isEmpty();
        }

        public Proxy toJavaProxy() {
            return new Proxy(type, new InetSocketAddress(host, port));
        }

        public String getBasicAuthHeader() {
            String creds = user + ":" + pass;
            return "Basic " + Base64.encodeToString(creds.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        }

        public String maskedLabel() {
            String scheme = (type == Proxy.Type.SOCKS) ? "socks5" : "http";
            return scheme + "://" + (hasAuth() ? "***@" : "") + host + ":" + port;
        }
    }

    private final List<ProxyEntry> proxies;
    private final AtomicInteger index = new AtomicInteger(0);

    public ProxyManager(String rawList, String defaultType) {
        this.proxies = parseList(rawList, defaultType);
        installGlobalAuthenticatorIfNeeded();
    }

    private static void installGlobalAuthenticatorIfNeeded() {
        if (AUTH_INSTALLED.compareAndSet(false, true)) {
            Authenticator.setDefault(new Authenticator() {
                @Override
                protected PasswordAuthentication getPasswordAuthentication() {
                    return THREAD_AUTH.get();
                }
            });
        }
    }

    public static void setThreadAuth(ProxyEntry entry) {
        if (entry != null && entry.hasAuth()) {
            THREAD_AUTH.set(new PasswordAuthentication(entry.user, entry.pass.toCharArray()));
        } else {
            THREAD_AUTH.remove();
        }
    }

    public static void clearThreadAuth() {
        THREAD_AUTH.remove();
    }

    public boolean hasProxies() {
        return !proxies.isEmpty();
    }

    public int size() {
        return proxies.size();
    }

    public ProxyEntry current() {
        if (proxies.isEmpty()) {
            return null;
        }
        int idx = Math.abs(index.get()) % proxies.size();
        return proxies.get(idx);
    }

    public ProxyEntry rotateNext() {
        if (proxies.isEmpty()) {
            return null;
        }
        int idx = Math.abs(index.incrementAndGet()) % proxies.size();
        return proxies.get(idx);
    }

    public static List<ProxyEntry> parseList(String rawList, String defaultType) {
        List<ProxyEntry> result = new ArrayList<>();
        if (IoUtils.isBlank(rawList)) {
            return result;
        }
        Proxy.Type fallbackType = TYPE_SOCKS5.equalsIgnoreCase(defaultType) ? Proxy.Type.SOCKS : Proxy.Type.HTTP;
        String[] tokens = rawList.split("[\\r\\n,;]+");
        for (String token : tokens) {
            String line = token.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            ProxyEntry entry = parseSingle(line, fallbackType);
            if (entry != null) {
                result.add(entry);
            }
        }
        return result;
    }

    private static ProxyEntry parseSingle(String raw, Proxy.Type fallbackType) {
        String work = raw.trim();
        Proxy.Type type = fallbackType;

        int schemeIdx = work.indexOf("://");
        if (schemeIdx > 0) {
            String scheme = work.substring(0, schemeIdx).toLowerCase(Locale.US);
            if (scheme.startsWith("socks")) {
                type = Proxy.Type.SOCKS;
            } else {
                type = Proxy.Type.HTTP;
            }
            work = work.substring(schemeIdx + 3);
        }

        // Buang path trailing jika ada
        int slashIdx = work.indexOf('/');
        if (slashIdx >= 0) {
            work = work.substring(0, slashIdx);
        }

        String user = "";
        String pass = "";
        String hostPort = work;

        // Format: user:pass@ip:port
        int atIdx = work.lastIndexOf('@');
        if (atIdx >= 0) {
            String authPart = work.substring(0, atIdx);
            hostPort = work.substring(atIdx + 1);
            int colon = authPart.indexOf(':');
            if (colon >= 0) {
                user = authPart.substring(0, colon);
                pass = authPart.substring(colon + 1);
            } else {
                user = authPart;
            }
        }

        // Dukungan format ip:port:user:pass
        String[] parts = hostPort.split(":");
        if (parts.length == 2) {
            return buildEntry(type, parts[0], parts[1], user, pass);
        } else if (parts.length == 4 && atIdx < 0) {
            return buildEntry(type, parts[0], parts[1], parts[2], parts[3]);
        }
        return null;
    }

    private static ProxyEntry buildEntry(Proxy.Type type, String hostRaw, String portRaw, String user, String pass) {
        String host = hostRaw.trim();
        if (host.isEmpty()) {
            return null;
        }
        try {
            int port = Integer.parseInt(portRaw.trim());
            if (port < 1 || port > 65535) {
                return null;
            }
            return new ProxyEntry(type, host, port, user.trim(), pass);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
