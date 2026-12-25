package com.monetcarlos.monetsu.server.scheduler;

import android.content.pm.IPackageManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Process;
import android.os.ServiceManager;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public final class GosBridge implements GosPort {
    private static final Path WORK_PARENT = Path.of("/data/user_de/0/com.android.shell");
    private static final String[] INSPECT_TABLES = {
            "Global",
            "GlobalFeatureFlag",
            "Package",
            "FeatureFlag"
    };

    @Override
    public int readEnabledState(int userId) {
        try {
            IPackageManager pm = packageManager();
            return (int) IPackageManager.class
                    .getMethod("getApplicationEnabledSetting", String.class, int.class)
                    .invoke(pm, PACKAGE_NAME, userId);
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException("读取 GOS 启用状态失败", error);
        }
    }

    @Override
    public boolean setEnabledState(int userId, int targetState) {
        try {
            IPackageManager pm = packageManager();
            String caller = Process.myUid() == 0 ? "root" : "com.android.shell";
            IPackageManager.class
                    .getMethod("setApplicationEnabledSetting", String.class, int.class, int.class, int.class, String.class)
                    .invoke(pm, PACKAGE_NAME, targetState, 0, userId, caller);
            return readEnabledState(userId) == targetState;
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException("设置 GOS 启用状态失败: state=" + targetState, error);
        }
    }

    @Override
    public GosSnapshot inspectDatabase() {
        Path tempDir = null;
        java.lang.Process process = null;
        try {
            Files.createDirectories(WORK_PARENT);
            tempDir = Files.createTempDirectory(
                    WORK_PARENT,
                    "gos-inspect-",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
            );
            process = new ProcessBuilder("/system/bin/dumpsys", "gamemanager")
                    .redirectError(new File("/dev/null"))
                    .start();
            byte[] zipBytes = GosDumpParser.extractRoomZipBytes(process.getInputStream());
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("dumpsys gamemanager 执行超时");
            }
            if (process.exitValue() != 0) {
                throw new IllegalStateException("dumpsys gamemanager 退出码异常: " + process.exitValue());
            }
            GosDumpParser.unpackZipToDirectory(zipBytes, tempDir);
            Path dbPath = tempDir.resolve(GosDumpParser.DB_FILE_NAME);
            return readSnapshot(dbPath);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("提取 GOS 数据库被中断", interrupted);
        } catch (IOException error) {
            throw new IllegalStateException("提取 GOS 数据库失败", error);
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
            if (tempDir != null) {
                deleteDirectoryQuietly(tempDir);
            }
        }
    }

    private static GosSnapshot readSnapshot(Path dbPath) {
        GosSnapshot snapshot = new GosSnapshot();
        snapshot.capturedAtMs = System.currentTimeMillis();
        int flags = SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(dbPath.toString(), null, flags)) {
            for (String table : INSPECT_TABLES) {
                List<String> columns = readTableColumns(db, table);
                snapshot.tableColumns.put(table, columns);
                if (columns.isEmpty()) {
                    continue;
                }
                List<Map<String, String>> rows = readTableRows(db, table, columns);
                switch (table) {
                    case "Global" -> snapshot.global = rows;
                    case "GlobalFeatureFlag" -> snapshot.globalFeatureFlags = rows;
                    case "Package" -> snapshot.packages = rows;
                    case "FeatureFlag" -> snapshot.featureFlags = rows;
                    default -> throw new IllegalStateException("未处理的表: " + table);
                }
            }
        }
        return snapshot;
    }

    private static List<String> readTableColumns(SQLiteDatabase db, String table) {
        List<String> columns = new ArrayList<>();
        try (Cursor cursor = db.rawQuery("PRAGMA table_info(\"" + table + "\")", null)) {
            int nameIndex = cursor.getColumnIndex("name");
            if (nameIndex < 0) {
                throw new IllegalStateException("PRAGMA table_info 缺少 name 列: " + table);
            }
            while (cursor.moveToNext()) {
                String name = cursor.getString(nameIndex);
                if (name != null && !name.isEmpty()) {
                    columns.add(name);
                }
            }
        }
        return columns;
    }

    private static List<Map<String, String>> readTableRows(SQLiteDatabase db, String table, List<String> columns) {
        StringBuilder query = new StringBuilder("SELECT ");
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                query.append(", ");
            }
            query.append('"').append(columns.get(i).replace("\"", "\"\"")).append('"');
        }
        query.append(" FROM \"").append(table).append('"');

        List<Map<String, String>> rows = new ArrayList<>();
        try (Cursor cursor = db.rawQuery(query.toString(), null)) {
            while (cursor.moveToNext()) {
                Map<String, String> row = new LinkedHashMap<>();
                for (int i = 0; i < columns.size(); i++) {
                    String value = switch (cursor.getType(i)) {
                        case Cursor.FIELD_TYPE_NULL -> null;
                        case Cursor.FIELD_TYPE_INTEGER -> Long.toString(cursor.getLong(i));
                        case Cursor.FIELD_TYPE_FLOAT -> Double.toString(cursor.getDouble(i));
                        case Cursor.FIELD_TYPE_STRING -> cursor.getString(i);
                        case Cursor.FIELD_TYPE_BLOB -> "<blob:" + cursor.getBlob(i).length + ">";
                        default -> null;
                    };
                    row.put(columns.get(i), value);
                }
                rows.add(row);
            }
        }
        return rows;
    }

    private static IPackageManager packageManager() {
        return IPackageManager.Stub.asInterface(ServiceManager.getService("package"));
    }

    private static void deleteDirectoryQuietly(Path directory) {
        try (var stream = Files.list(directory)) {
            for (Path child : stream.toList()) {
                Files.deleteIfExists(child);
            }
        } catch (IOException ignored) {
        }
        try {
            Files.deleteIfExists(directory);
        } catch (IOException ignored) {
        }
    }
}
