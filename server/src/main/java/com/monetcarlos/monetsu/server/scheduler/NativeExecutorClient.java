package com.monetcarlos.monetsu.server.scheduler;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import android.net.Credentials;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Process;

public final class NativeExecutorClient implements ExecutorPort {
    private static final String BINARY_NAME = "libmonetsu_sched.so";
    private static final Gson GSON = new GsonBuilder().create();
    private static final long CONNECT_TIMEOUT_MS = 3_000L;

    private final Path binaryPath;
    private LocalServerSocket serverSocket;
    private LocalSocket clientSocket;
    private BufferedReader reader;
    private BufferedWriter writer;
    private java.lang.Process daemonProcess;
    private Map<String, String> topology;

    private NativeExecutorClient(Path binaryPath) {
        this.binaryPath = binaryPath;
    }

    public static NativeExecutorClient tryCreate(String libraryDir, int serverUid) {
        if (serverUid != 0 || libraryDir == null || libraryDir.isBlank()) {
            return null;
        }
        Path candidate = Path.of(libraryDir, BINARY_NAME);
        if (!candidate.toFile().isFile()) {
            return null;
        }
        NativeExecutorClient client = new NativeExecutorClient(candidate);
        client.connect();
        return client;
    }

    private synchronized void connect() {
        String socketName = "monetsu_sched_" + Process.myPid() + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        ExecutorService acceptor = Executors.newSingleThreadExecutor();
        try {
            serverSocket = new LocalServerSocket(socketName);
            daemonProcess = new ProcessBuilder(binaryPath.toString(), "--socket=" + socketName)
                    .redirectError(new File("/dev/null"))
                    .redirectOutput(new File("/dev/null"))
                    .start();
            Future<LocalSocket> accepted = acceptor.submit((Callable<LocalSocket>) serverSocket::accept);
            clientSocket = accepted.get(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            Credentials peer = clientSocket.getPeerCredentials();
            if (peer == null || peer.getUid() != 0) {
                throw new SecurityException("拒绝非 root 对端连接原生执行器");
            }
            reader = new BufferedReader(new InputStreamReader(clientSocket.getInputStream(), StandardCharsets.UTF_8));
            writer = new BufferedWriter(new OutputStreamWriter(clientSocket.getOutputStream(), StandardCharsets.UTF_8));
            topology = sendCommandLocked("INFO");
        } catch (IOException | InterruptedException | ExecutionException | TimeoutException | RuntimeException error) {
            if (error instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            closeQuietly();
            throw new IllegalStateException("启动原生调度执行器失败: " + binaryPath, error);
        } finally {
            acceptor.shutdownNow();
            if (serverSocket != null) {
                try {
                    serverSocket.close();
                } catch (IOException ignored) {
                }
                serverSocket = null;
            }
        }
    }

    @Override
    public synchronized boolean isAvailable() {
        return clientSocket != null && daemonProcess != null && daemonProcess.isAlive();
    }

    @Override
    public synchronized void applyLaunchBoost(int pid, int uid) {
        sendCommandLocked(NativeExecutorProtocol.formatBoost(pid, uid));
    }

    @Override
    public synchronized void applyGame(int pid, int uid, String packageName, SchedulerConfig.GameCorePolicy corePolicy) {
        sendCommandLocked(NativeExecutorProtocol.formatGame(pid, uid, corePolicy));
    }

    @Override
    public synchronized void reportFrame(int pid, float frameMs) {
        sendCommandLocked(NativeExecutorProtocol.formatFrame(pid, frameMs));
    }

    @Override
    public synchronized void reportThermal(float tempC, int thermalStatus) {
        sendCommandLocked(NativeExecutorProtocol.formatThermal(tempC, thermalStatus));
    }

    @Override
    public synchronized void reportThermalStatus(int thermalStatus) {
        sendCommandLocked(NativeExecutorProtocol.formatThermalStatus(thermalStatus));
    }

    @Override
    public synchronized String queryTopologyJson() {
        if (topology == null) {
            return null;
        }
        return GSON.toJson(topology);
    }

    @Override
    public synchronized String queryTelemetryJson() {
        if (!isAvailable()) {
            return null;
        }
        return GSON.toJson(sendCommandLocked("STATUS"));
    }

    @Override
    public synchronized void restoreAll() {
        if (!isAvailable()) {
            return;
        }
        sendCommandLocked("RESTORE");
    }

    @Override
    public synchronized void close() {
        if (isAvailable()) {
            try {
                sendCommandLocked("EXIT");
            } catch (RuntimeException ignored) {
            }
        }
        closeQuietly();
    }

    private Map<String, String> sendCommandLocked(String command) {
        if (!isAvailable() || writer == null || reader == null) {
            throw new IllegalStateException("原生调度执行器未连接");
        }
        try {
            writer.write(command);
            writer.write('\n');
            writer.flush();
            String reply = reader.readLine();
            return NativeExecutorProtocol.parseOkReply(reply);
        } catch (IOException error) {
            closeQuietly();
            throw new IllegalStateException("原生调度执行器通信断开: " + command, error);
        }
    }

    private void closeQuietly() {
        if (writer != null) {
            try {
                writer.close();
            } catch (IOException ignored) {
            }
            writer = null;
        }
        if (reader != null) {
            try {
                reader.close();
            } catch (IOException ignored) {
            }
            reader = null;
        }
        if (clientSocket != null) {
            try {
                clientSocket.close();
            } catch (IOException ignored) {
            }
            clientSocket = null;
        }
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            serverSocket = null;
        }
        if (daemonProcess != null) {
            daemonProcess.destroy();
            daemonProcess = null;
        }
    }
}
