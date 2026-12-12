package com.gohj99.galaxywatchhelper.utils;

import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.zip.ZipFile;

/** Small download/installation contract; no WebView payload is bundled with GWH. */
public final class WebViewModuleContract {
    public static final String RELEASE_API = "https://api.github.com/repos/gohj99/WearOS-Webview/releases/latest";
    public static final String RELEASE_PAGE = "https://github.com/gohj99/WearOS-Webview/releases";
    public static final String UPDATE_JSON = RELEASE_PAGE + "/latest/download/update.json";
    public static final long MAX_ZIP_BYTES = 512L * 1024 * 1024;

    private WebViewModuleContract() {}

    public static String assetUrl(String value) {
        URI uri = URI.create(value);
        if (!"https".equals(uri.getScheme()) || !"github.com".equals(uri.getHost())
                || uri.getPort() != -1 || uri.getUserInfo() != null || uri.getQuery() != null
                || uri.getFragment() != null || !uri.getPath().startsWith("/gohj99/WearOS-Webview/releases/download/")) {
            throw new IllegalArgumentException("Unexpected WebView release asset URL");
        }
        return uri.toASCIIString();
    }

    public static String checksum(String manifest, String filename) {
        String found = null;
        for (String line : manifest.split("\\r?\\n")) {
            String[] parts = line.trim().split("\\s+", 2);
            if (parts.length != 2 || !parts[0].matches("[a-fA-F0-9]{64}")) continue;
            String name = parts[1].startsWith("*") ? parts[1].substring(1) : parts[1];
            if (!name.equals(filename)) continue;
            if (found != null) throw new IllegalArgumentException("Duplicate module checksum");
            found = parts[0].toLowerCase(java.util.Locale.ROOT);
        }
        if (found == null) throw new IllegalArgumentException("Release has no checksum for " + filename);
        return found;
    }

    public static Properties inspect(File file) throws IOException {
        try (ZipFile zip = new ZipFile(file)) {
            String[] required = {"module.prop", "control.sh", "post-fs-data.sh", "service.sh",
                    "install-provider.sh", "preflight.jar", "payload.sha256"};
            for (String name : required) {
                if (zip.getEntry(name) == null) throw new IOException("Module does not support GWH enhancement: " + name);
            }
            if (zip.getEntry("module.prop").getSize() > 16384) throw new IOException("Oversized module metadata");
            Properties properties = new Properties();
            try (InputStream input = zip.getInputStream(zip.getEntry("module.prop"))) {
                ByteArrayOutputStream metadata = new ByteArrayOutputStream();
                byte[] buffer = new byte[1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (metadata.size() + count > 16384) throw new IOException("Oversized module metadata");
                    metadata.write(buffer, 0, count);
                }
                properties.load(new StringReader(new String(metadata.toByteArray(), StandardCharsets.UTF_8)));
            }
            if (!"wearos_webview".equals(properties.getProperty("id"))
                    || !"1".equals(properties.getProperty("webviewProtocol"))) {
                throw new IOException("Release does not support WebView protocol 1; a newer release is required");
            }
            String version = properties.getProperty("version", "");
            if (!version.matches("[A-Za-z0-9][A-Za-z0-9._+-]{0,63}")) throw new IOException("Invalid module version");
            return properties;
        }
    }
}
