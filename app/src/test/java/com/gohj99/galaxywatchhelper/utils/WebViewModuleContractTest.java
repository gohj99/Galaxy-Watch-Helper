package com.gohj99.galaxywatchhelper.utils;

import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.zip.*;
import static org.junit.Assert.*;

public class WebViewModuleContractTest {
    @Test public void assetsMustBelongToTheModuleRepository() {
        String url="https://github.com/gohj99/WearOS-Webview/releases/download/v0.4.0/SHA256SUMS";
        assertEquals(url, WebViewModuleContract.assetUrl(url));
        for (String invalid : new String[]{url.replace("https:", "http:"), url.replace("github.com", "github.com.evil.org"),
                url.replace("gohj99", "another"), url+"?redirect=1"}) {
            assertThrows(IllegalArgumentException.class, () -> WebViewModuleContract.assetUrl(invalid));
        }
    }

    @Test public void checksumMustMatchExactAssetAndCannotBeAmbiguous() {
        String hash="a".repeat(64);
        String manifest=hash+"  module.zip\n";
        assertEquals(hash, WebViewModuleContract.checksum(manifest, "module.zip"));
        assertThrows(IllegalArgumentException.class, () -> WebViewModuleContract.checksum(manifest, "other.zip"));
        assertThrows(IllegalArgumentException.class, () -> WebViewModuleContract.checksum(manifest+manifest, "module.zip"));
    }

    @Test public void oldReleaseCannotBeInstalledAsEnhancedModule() throws Exception {
        File file=fixture("id=wearos_webview\nversion=0.3.2\n");
        try { assertThrows(IOException.class, () -> WebViewModuleContract.inspect(file)); }
        finally { file.delete(); }
    }

    @Test public void protocolOneCanPrepareFirstBootEnhancement() throws Exception {
        File file=fixture("id=wearos_webview\nversion=0.4.0\nwebviewProtocol=1\n");
        try { assertEquals("0.4.0", WebViewModuleContract.inspect(file).getProperty("version")); }
        finally { file.delete(); }
    }

    private static File fixture(String properties) throws Exception {
        File file=File.createTempFile("webview-module", ".zip");
        try (ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(file))) {
            for (String name : new String[]{"module.prop", "control.sh", "post-fs-data.sh", "service.sh", "install-provider.sh", "preflight.jar", "payload.sha256"}) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write((name.equals("module.prop") ? properties : "fixture").getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return file;
    }
}
