package io.github.nku100.gpudriver;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import javax.net.ssl.HttpsURLConnection;

public final class DriverHelper {
    private static final long MAX_ARCHIVE_BYTES = 512L * 1024 * 1024;
    private static final int DOWNLOAD_CONNECT_TIMEOUT_MS = 20_000;
    private static final int DOWNLOAD_READ_TIMEOUT_MS = 60_000;
    private static final int MAX_DOWNLOAD_REDIRECTS = 5;
    private static final int DOWNLOAD_BUFFER_BYTES = 64 * 1024;

    private DriverHelper() {}

    public static void main(String[] args) {
        try {
            if (args.length != 5 || !"download".equals(args[0])) throw new HelperException("INVALID_ARGUMENT");
            download(args[1], parsePathArgument(args[2]), args[3], parseExpectedSize(args[4]));
        } catch (HelperException error) {
            System.err.println(error.code);
            System.exit(2);
        } catch (Throwable error) {
            System.err.println("TRANSFER_FAILED");
            System.exit(2);
        }
    }

    static void download(String rawUrl, Path driversRoot, String nonce, long expectedSize)
            throws HelperException {
        if (nonce == null || !nonce.matches("[0-9a-f]{1,64}")) throw new HelperException("INVALID_ARGUMENT");
        if (expectedSize <= 0) throw new HelperException("INVALID_ARGUMENT");
        if (expectedSize > MAX_ARCHIVE_BYTES) throw new HelperException("LIMIT_EXCEEDED");
        URI initialUri = validateInitialDownloadUri(rawUrl);
        Path root = ensureDriversRoot(driversRoot);
        Path partial = root.resolve(".download-" + nonce + ".zip.part");
        Path finalZip = root.resolve(".download-" + nonce + ".zip");
        if (Files.exists(partial, LinkOption.NOFOLLOW_LINKS) ||
                Files.exists(finalZip, LinkOption.NOFOLLOW_LINKS)) {
            throw new HelperException("STORAGE_ERROR");
        }
        downloadRemote(initialUri, partial, finalZip, expectedSize);
    }

    private static void downloadRemote(URI initialUri, Path partial, Path finalZip, long expectedSize)
            throws HelperException {
        URI current = initialUri;
        for (int redirectCount = 0; ; redirectCount++) {
            HttpsURLConnection connection;
            try {
                URL url = current.toURL();
                java.net.URLConnection raw = url.openConnection();
                if (!(raw instanceof HttpsURLConnection)) throw new HelperException("TRANSFER_FAILED");
                connection = (HttpsURLConnection) raw;
            } catch (IOException error) {
                throw new HelperException("TRANSFER_FAILED", error);
            }
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(DOWNLOAD_CONNECT_TIMEOUT_MS);
                connection.setReadTimeout(DOWNLOAD_READ_TIMEOUT_MS);
                connection.setRequestMethod("GET");
                connection.setUseCaches(false);
                connection.setRequestProperty("Accept", "application/octet-stream");
                connection.setRequestProperty("User-Agent", "GPU-Driver-Loader");
                int status;
                try {
                    status = connection.getResponseCode();
                } catch (IOException error) {
                    throw new HelperException("TRANSFER_FAILED", error);
                }
                if (isRedirectStatus(status)) {
                    if (redirectCount >= MAX_DOWNLOAD_REDIRECTS) {
                        throw new HelperException("TRANSFER_FAILED");
                    }
                    String location = connection.getHeaderField("Location");
                    current = resolveDownloadRedirect(current, location);
                    continue;
                }
                if (status != HttpURLConnection.HTTP_OK) throw new HelperException("TRANSFER_FAILED");
                long contentLength = connection.getContentLengthLong();
                if (contentLength >= 0 && contentLength != expectedSize) {
                    throw new HelperException("TRANSFER_FAILED");
                }
                InputStream input;
                try {
                    input = connection.getInputStream();
                } catch (IOException error) {
                    throw new HelperException("TRANSFER_FAILED", error);
                }
                try (InputStream stream = input) {
                    saveDownloadedStream(stream, expectedSize, partial, finalZip);
                } catch (HelperException error) {
                    throw error;
                } catch (IOException error) {
                    throw new HelperException("TRANSFER_FAILED", error);
                }
                return;
            } catch (HelperException error) {
                throw error;
            } catch (IOException error) {
                throw new HelperException("TRANSFER_FAILED", error);
            } finally {
                connection.disconnect();
            }
        }
    }

    static URI validateInitialDownloadUri(String rawUrl) throws HelperException {
        if (rawUrl == null || rawUrl.isEmpty() || rawUrl.indexOf('?') >= 0 ||
                rawUrl.indexOf('#') >= 0 || rawUrl.indexOf('\\') >= 0 ||
                rawUrl.indexOf('\0') >= 0 || containsControl(rawUrl)) {
            throw new HelperException("INVALID_ARGUMENT");
        }
        URI uri;
        try {
            uri = new URI(rawUrl);
        } catch (URISyntaxException error) {
            throw new HelperException("INVALID_ARGUMENT", error);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) ||
                !"github.com".equalsIgnoreCase(uri.getHost()) ||
                uri.getRawUserInfo() != null ||
                (uri.getPort() != -1 && uri.getPort() != 443) ||
                uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new HelperException("INVALID_ARGUMENT");
        }
        String rawPath = uri.getRawPath();
        if (rawPath == null || !rawPath.startsWith("/")) {
            throw new HelperException("INVALID_ARGUMENT");
        }
        String[] segments = rawPath.substring(1).split("/", -1);
        if (segments.length < 6 ||
                !segments[0].matches("[A-Za-z0-9-]{1,39}") ||
                !segments[1].matches("[A-Za-z0-9._-]{1,100}") ||
                ".".equals(segments[1]) || "..".equals(segments[1]) ||
                !"releases".equals(segments[2]) || !"download".equals(segments[3])) {
            throw new HelperException("INVALID_ARGUMENT");
        }
        for (int index = 4; index < segments.length; index++) {
            String segment = segments[index];
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                throw new HelperException("INVALID_ARGUMENT");
            }
        }
        return uri;
    }

    static URI resolveDownloadRedirect(URI current, String location) throws HelperException {
        if (current == null || location == null) throw new HelperException("TRANSFER_FAILED");
        String trimmed = location.trim();
        if (trimmed.isEmpty() || trimmed.indexOf('\\') >= 0 || trimmed.indexOf('\0') >= 0 ||
                containsControl(trimmed)) {
            throw new HelperException("TRANSFER_FAILED");
        }
        URI target;
        try {
            target = current.resolve(trimmed);
        } catch (IllegalArgumentException error) {
            throw new HelperException("TRANSFER_FAILED", error);
        }
        return validateRedirectTarget(target);
    }

    static URI validateRedirectTarget(URI target) throws HelperException {
        if (target == null || !"https".equalsIgnoreCase(target.getScheme()) ||
                target.getHost() == null || target.getRawUserInfo() != null ||
                (target.getPort() != -1 && target.getPort() != 443)) {
            throw new HelperException("TRANSFER_FAILED");
        }
        String host = target.getHost().toLowerCase(Locale.ROOT);
        if (!"github.com".equals(host) && !host.endsWith(".githubusercontent.com")) {
            throw new HelperException("TRANSFER_FAILED");
        }
        return target;
    }

    static void saveDownloadedStream(InputStream input, long expectedSize, Path partialPath, Path finalPath)
            throws HelperException {
        if (input == null || partialPath == null || finalPath == null || expectedSize <= 0) {
            throw new HelperException("INVALID_ARGUMENT");
        }
        if (Files.exists(finalPath, LinkOption.NOFOLLOW_LINKS)) {
            throw new HelperException("STORAGE_ERROR");
        }
        boolean partialCreated = false;
        boolean completed = false;
        try {
            try (OutputStream output = Files.newOutputStream(partialPath,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                partialCreated = true;
                byte[] buffer = new byte[DOWNLOAD_BUFFER_BYTES];
                long total = 0;
                while (true) {
                    int count;
                    try {
                        count = input.read(buffer);
                    } catch (IOException error) {
                        throw new HelperException("TRANSFER_FAILED", error);
                    }
                    if (count < 0) break;
                    if (count == 0) continue;
                    total += count;
                    if (total > expectedSize) throw new HelperException("TRANSFER_FAILED");
                    try {
                        output.write(buffer, 0, count);
                    } catch (IOException error) {
                        throw new HelperException("STORAGE_ERROR", error);
                    }
                }
                if (total != expectedSize) throw new HelperException("TRANSFER_FAILED");
            }
            if (Files.exists(finalPath, LinkOption.NOFOLLOW_LINKS)) {
                throw new HelperException("STORAGE_ERROR");
            }
            try {
                Files.move(partialPath, finalPath, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException error) {
                throw new HelperException("STORAGE_ERROR", error);
            }
            completed = true;
        } catch (HelperException error) {
            throw error;
        } catch (IOException error) {
            throw new HelperException("STORAGE_ERROR", error);
        } finally {
            if (partialCreated && !completed) deleteIfExists(partialPath);
        }
    }

    private static Path ensureDriversRoot(Path driversRoot) throws HelperException {
        if (driversRoot == null) throw new HelperException("INVALID_ARGUMENT");
        Path root;
        try {
            Files.createDirectories(driversRoot);
            root = driversRoot.toRealPath(LinkOption.NOFOLLOW_LINKS);
        } catch (IOException | SecurityException error) {
            throw new HelperException("STORAGE_ERROR", error);
        }
        if (Files.isSymbolicLink(root) || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw new HelperException("STORAGE_ERROR");
        }
        return root;
    }

    private static Path parsePathArgument(String value) throws HelperException {
        if (value == null || value.isEmpty() || value.indexOf('\0') >= 0 || containsControl(value)) {
            throw new HelperException("INVALID_PATH");
        }
        try {
            return Paths.get(value);
        } catch (InvalidPathException error) {
            throw new HelperException("INVALID_PATH", error);
        }
    }

    private static long parseExpectedSize(String raw) throws HelperException {
        if (raw == null || !raw.matches("[0-9]{1,19}")) throw new HelperException("INVALID_ARGUMENT");
        long value;
        try {
            value = Long.parseLong(raw);
        } catch (NumberFormatException error) {
            throw new HelperException("INVALID_ARGUMENT", error);
        }
        if (value <= 0) throw new HelperException("INVALID_ARGUMENT");
        if (value > MAX_ARCHIVE_BYTES) throw new HelperException("LIMIT_EXCEEDED");
        return value;
    }

    private static boolean isRedirectStatus(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static boolean containsControl(String value) {
        for (int index = 0; index < value.length(); index++) {
            if (Character.isISOControl(value.charAt(index))) return true;
        }
        return false;
    }

    private static void deleteIfExists(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // Best-effort cleanup is constrained to nonce-owned paths.
        }
    }

    static final class HelperException extends IOException {
        final String code;

        HelperException(String code) {
            super(code);
            this.code = code;
        }

        HelperException(String code, Throwable cause) {
            super(code, cause);
            this.code = code;
        }
    }
}
