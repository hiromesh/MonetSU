package com.monetcarlos.monetsu.server.scheduler;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class GosDumpParserTest {
    private Path workDir;

    @Before
    public void setUp() throws IOException {
        Path base = Path.of("build", "test-gos-parser");
        Files.createDirectories(base);
        workDir = Files.createTempDirectory(base, "case-");
    }

    @After
    public void tearDown() throws IOException {
        if (workDir != null && Files.exists(workDir)) {
            try (var stream = Files.list(workDir)) {
                for (Path child : stream.toList()) {
                    Files.deleteIfExists(child);
                }
            }
            Files.deleteIfExists(workDir);
        }
    }

    @Test
    public void extractsAndUnpacksValidDumpPayload() throws IOException {
        byte[] dbContent = "SQLite format 3\0mock-db".getBytes(StandardCharsets.UTF_8);
        byte[] walContent = "wal-bytes".getBytes(StandardCharsets.UTF_8);
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("gos-db.db", dbContent);
        entries.put("gos-db.db-wal", walContent);
        entries.put("ignored.txt", "ignore-me".getBytes(StandardCharsets.UTF_8));

        String dump = buildDumpText(zipBytes(entries));
        byte[] extractedZip = GosDumpParser.extractRoomZipBytes(
                new ByteArrayInputStream(dump.getBytes(StandardCharsets.UTF_8))
        );
        List<Path> files = GosDumpParser.unpackZipToDirectory(extractedZip, workDir);

        assertEquals(2, files.size());
        assertArrayEquals(dbContent, Files.readAllBytes(workDir.resolve("gos-db.db")));
        assertArrayEquals(walContent, Files.readAllBytes(workDir.resolve("gos-db.db-wal")));
        assertTrue(Files.notExists(workDir.resolve("ignored.txt")));
    }

    @Test
    public void rejectsMissingMarkers() {
        String missingStart = "header\nIPM:\n*** GameOptimizer dump ends ***\n";
        assertThrows(IllegalStateException.class, () -> GosDumpParser.extractRoomZipBytes(
                new ByteArrayInputStream(missingStart.getBytes(StandardCharsets.UTF_8))
        ));

        String missingEnd = "*** GameOptimizer dump starts ***\nAAAA\n";
        assertThrows(IllegalStateException.class, () -> GosDumpParser.extractRoomZipBytes(
                new ByteArrayInputStream(missingEnd.getBytes(StandardCharsets.UTF_8))
        ));
    }

    @Test
    public void rejectsZipTraversalAndMissingDatabase() throws IOException {
        byte[] traversalZip = zipBytes(Map.of("../evil.db", "bad".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalStateException.class, () -> GosDumpParser.unpackZipToDirectory(traversalZip, workDir));

        byte[] emptyDbZip = zipBytes(Map.of("gos-db.db-shm", "shm".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalStateException.class, () -> GosDumpParser.unpackZipToDirectory(emptyDbZip, workDir));
    }

    private static String buildDumpText(byte[] rawZip) throws IOException {
        ByteArrayOutputStream deflated = new ByteArrayOutputStream();
        try (DeflaterOutputStream deflater = new DeflaterOutputStream(deflated)) {
            deflater.write(rawZip);
        }
        String encoded = Base64.getMimeEncoder(76, new byte[]{'\n'}).encodeToString(deflated.toByteArray());
        return "Service dump\n"
                + GosDumpParser.START_MARKER + "\n"
                + encoded + "\n"
                + GosDumpParser.END_MARKER + "\n"
                + "trailing line\n"
                + "*** GameOptimizer dump ends ***\n";
    }

    private static byte[] zipBytes(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
