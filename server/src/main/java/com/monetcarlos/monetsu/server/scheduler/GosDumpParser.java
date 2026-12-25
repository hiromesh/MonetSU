package com.monetcarlos.monetsu.server.scheduler;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public final class GosDumpParser {
    public static final String START_MARKER = "*** GameOptimizer dump starts ***";
    public static final String END_MARKER = "IPM:";
    public static final String DB_FILE_NAME = "gos-db.db";

    private static final Set<String> ALLOWED_ENTRIES = Set.of(
            "gos-db.db",
            "gos-db.db-wal",
            "gos-db.db-shm"
    );
    private static final int MAX_BASE64_CHARS = 32 * 1024 * 1024;
    private static final int MAX_ZIP_BYTES = 64 * 1024 * 1024;
    private static final int MAX_ENTRY_BYTES = 64 * 1024 * 1024;

    private GosDumpParser() {}

    public static byte[] extractRoomZipBytes(InputStream dumpStream) throws IOException {
        if (dumpStream == null) {
            throw new IllegalArgumentException("dumpsys 输入流不能为空");
        }
        StringBuilder base64 = new StringBuilder();
        boolean started = false;
        boolean ended = false;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(dumpStream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!started) {
                    if (line.trim().equals(START_MARKER)) {
                        started = true;
                    }
                    continue;
                }
                if (ended) {
                    // 排空剩余输出，避免提前关闭管道导致 dumpsys 异常退出。
                    continue;
                }
                String trimmed = line.trim();
                if (trimmed.equals(END_MARKER) || trimmed.startsWith(END_MARKER)) {
                    ended = true;
                    continue;
                }
                if (trimmed.isEmpty()) {
                    continue;
                }
                if (base64.length() + trimmed.length() > MAX_BASE64_CHARS) {
                    throw new IllegalStateException("GameOptimizer Base64 段超出大小上限");
                }
                base64.append(trimmed);
            }
        }
        if (!started || !ended) {
            throw new IllegalStateException("dumpsys gamemanager 输出缺少 GameOptimizer 起止标记");
        }
        if (base64.length() == 0) {
            throw new IllegalStateException("GameOptimizer Base64 数据为空");
        }

        byte[] compressed = Base64.getMimeDecoder().decode(base64.toString());
        try (InflaterInputStream inflater = new InflaterInputStream(new ByteArrayInputStream(compressed));
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = inflater.read(buffer)) != -1) {
                total += read;
                if (total > MAX_ZIP_BYTES) {
                    throw new IllegalStateException("解压后的 GOS 数据库 ZIP 超出大小上限");
                }
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }

    public static List<Path> unpackZipToDirectory(byte[] zipBytes, Path targetDir) throws IOException {
        if (zipBytes == null || zipBytes.length == 0) {
            throw new IllegalArgumentException("ZIP 字节数据不能为空");
        }
        if (!Files.isDirectory(targetDir)) {
            throw new IllegalArgumentException("目标目录不存在: " + targetDir);
        }
        Path normalizedDir = targetDir.toAbsolutePath().normalize();
        List<Path> extracted = new ArrayList<>();
        boolean hasDb = false;

        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                try {
                    if (entry.isDirectory()) {
                        continue;
                    }
                    String name = entry.getName();
                    if (name.contains("/") || name.contains("\\") || name.contains("..")) {
                        throw new IllegalStateException("拒绝非法 ZIP 条目路径: " + name);
                    }
                    if (!ALLOWED_ENTRIES.contains(name)) {
                        continue;
                    }
                    Path destination = normalizedDir.resolve(name).normalize();
                    if (!normalizedDir.equals(destination.getParent())) {
                        throw new IllegalStateException("ZIP 条目越界: " + name);
                    }
                    copyBounded(zip, destination, MAX_ENTRY_BYTES);
                    extracted.add(destination);
                    if (DB_FILE_NAME.equals(name)) {
                        hasDb = true;
                    }
                } finally {
                    zip.closeEntry();
                }
            }
        }
        if (!hasDb) {
            throw new IllegalStateException("GOS 数据库压缩包缺少 " + DB_FILE_NAME);
        }
        return extracted;
    }

    private static void copyBounded(InputStream input, Path destination, int limit) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int total = 0;
        int read;
        while ((read = input.read(chunk)) != -1) {
            total += read;
            if (total > limit) {
                throw new IllegalStateException("ZIP 条目超出大小上限: " + destination.getFileName());
            }
            buffer.write(chunk, 0, read);
        }
        Files.copy(new ByteArrayInputStream(buffer.toByteArray()), destination, StandardCopyOption.REPLACE_EXISTING);
    }
}
