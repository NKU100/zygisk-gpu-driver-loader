package io.github.nku100.gpudriver;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.fail;

public final class DriverHelperTest {
    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void acceptsGitHubReleaseAssetUrl() throws Exception {
        URI uri = DriverHelper.validateInitialDownloadUri(
                "https://github.com/owner/repo/releases/download/v1/Turnip%20Driver.zip");

        assertEquals("github.com", uri.getHost());
        assertEquals("/owner/repo/releases/download/v1/Turnip%20Driver.zip", uri.getRawPath());
    }

    @Test
    public void rejectsUntrustedDownloadUrls() throws Exception {
        for (String value : Arrays.asList(
                "http://github.com/owner/repo/releases/download/v1/Driver.zip",
                "https://api.github.com/repos/owner/repo/releases",
                "https://github.com/owner/repo/archive/refs/tags/v1.zip",
                "https://github.com/owner/repo/releases/download/v1/Driver.zip?token=1",
                "https://github.com/owner/repo/releases/download/v1/Driver.zip#fragment",
                "https://github.com/owner/repo/releases/download/v1/Driver\\Driver.zip",
                "https://user@github.com/owner/repo/releases/download/v1/Driver.zip",
                "https://github.com/owner/../releases/download/v1/Driver.zip",
                "file:///tmp/Driver.zip"
        )) {
            assertFailure("INVALID_ARGUMENT", () -> DriverHelper.validateInitialDownloadUri(value));
        }
    }

    @Test
    public void acceptsGitHubAssetRedirectOverHttps() throws Exception {
        URI initial = URI.create("https://github.com/owner/repo/releases/download/v1/Driver.zip");
        URI target = DriverHelper.resolveDownloadRedirect(
                initial,
                "https://release-assets.githubusercontent.com/assets/Driver.zip?token=abc");

        assertEquals("release-assets.githubusercontent.com", target.getHost());
        assertEquals("token=abc", target.getRawQuery());
    }

    @Test
    public void rejectsUnsafeDownloadRedirects() throws Exception {
        URI initial = URI.create("https://github.com/owner/repo/releases/download/v1/Driver.zip");
        for (String location : Arrays.asList(
                "http://release-assets.githubusercontent.com/assets/Driver.zip",
                "https://evil.example/assets/Driver.zip",
                "https://githubusercontent.com.evil.example/assets/Driver.zip",
                "https://user@release-assets.githubusercontent.com/assets/Driver.zip",
                "file:///tmp/Driver.zip",
                ""
        )) {
            assertFailure("TRANSFER_FAILED", () -> DriverHelper.resolveDownloadRedirect(initial, location));
        }
    }

    @Test
    public void writesExactDownloadSizeAndMovesAtomically() throws Exception {
        Path drivers = temporaryFolder.newFolder("download-drivers").toPath();
        Path partial = drivers.resolve(".download-a1.zip.part");
        Path finalZip = drivers.resolve(".download-a1.zip");
        byte[] bytes = new byte[]{1, 2, 3, 4, 5};

        DriverHelper.saveDownloadedStream(
                new ByteArrayInputStream(bytes), bytes.length, partial, finalZip);

        assertArrayEquals(bytes, Files.readAllBytes(finalZip));
        assertFalse(Files.exists(partial));
    }

    @Test
    public void rejectsShortOversizedAndExistingDownloads() throws Exception {
        Path drivers = temporaryFolder.newFolder("download-failure").toPath();
        Path partial = drivers.resolve(".download-a1.zip.part");
        Path finalZip = drivers.resolve(".download-a1.zip");

        assertFailure("TRANSFER_FAILED", () -> DriverHelper.saveDownloadedStream(
                new ByteArrayInputStream(new byte[]{1, 2}), 3, partial, finalZip));
        assertFalse(Files.exists(partial));
        assertFalse(Files.exists(finalZip));

        assertFailure("TRANSFER_FAILED", () -> DriverHelper.saveDownloadedStream(
                new ByteArrayInputStream(new byte[]{1, 2, 3, 4}), 3, partial, finalZip));
        assertFalse(Files.exists(partial));
        assertFalse(Files.exists(finalZip));

        Files.write(finalZip, new byte[]{9});
        assertFailure("STORAGE_ERROR", () -> DriverHelper.saveDownloadedStream(
                new ByteArrayInputStream(new byte[]{1, 2, 3}), 3, partial, finalZip));
        assertArrayEquals(new byte[]{9}, Files.readAllBytes(finalZip));
        assertFalse(Files.exists(partial));
    }

    @Test
    public void rejectsOutOfRangeDownloadSize() throws Exception {
        Path drivers = temporaryFolder.newFolder("download-size").toPath();
        String url = "https://github.com/owner/repo/releases/download/v1/Driver.zip";

        assertFailure("INVALID_ARGUMENT", () -> DriverHelper.download(url, drivers, "a1", 0));
        assertFailure("LIMIT_EXCEEDED", () -> DriverHelper.download(
                url, drivers, "a1", 512L * 1024 * 1024 + 1));
    }

    private static void assertFailure(String expectedCode, ThrowingRunnable action) throws Exception {
        try {
            action.run();
            fail("Expected helper failure " + expectedCode);
        } catch (DriverHelper.HelperException error) {
            assertEquals(expectedCode, error.code);
        }
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
