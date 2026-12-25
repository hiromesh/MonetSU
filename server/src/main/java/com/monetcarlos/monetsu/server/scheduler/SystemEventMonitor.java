package com.monetcarlos.monetsu.server.scheduler;

import android.hardware.display.IDisplayManager;
import android.hardware.display.IDisplayManagerCallback;
import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.ServiceManager;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public final class SystemEventMonitor {
    private static final int TEMPERATURE_TYPE_SKIN = 3;
    private static final long FRAME_POLL_INTERVAL_MS = 250L;
    private static final long THERMAL_POLL_INTERVAL_MS = 1000L;
    private static final int DUMPSYS_TIMEOUT_SECONDS = 2;
    private static final int MAX_DUMPSYS_BYTES = 256 * 1024;
    private static final int MAX_EMPTY_LAYER_POLLS = 2;
    private static final String DISPLAY_CALLBACK_DESCRIPTOR = "android.hardware.display.IDisplayManagerCallback";
    private static final String THERMAL_LISTENER_DESCRIPTOR = "android.os.IThermalStatusListener";

    private final SchedulerController controller;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "monetsu-sched-monitor");
        thread.setDaemon(true);
        return thread;
    });

    private final Object scheduleLock = new Object();
    private boolean closed;
    private boolean gameSamplingActive;
    private int targetPid = -1;
    private String targetPackage;
    private ScheduledFuture<?> frameTask;
    private ScheduledFuture<?> thermalTask;

    // 仅由单线程 worker 读写。
    private String cachedPackage;
    private String cachedLayer;
    private long lastPresentTimeNs;
    private int emptyLayerPolls;
    private volatile java.lang.Process activeDumpsys;

    private Object powerManager;
    private Method isInteractiveMethod;
    private IDisplayManagerCallback displayCallback;
    private Object thermalService;
    private Method getThermalStatusMethod;
    private Method getTemperaturesWithTypeMethod;
    private Method getTemperatureValueMethod;
    private Method unregisterThermalListenerMethod;
    private Object thermalListenerProxy;

    public SystemEventMonitor(SchedulerController controller) {
        this.controller = controller;
    }

    public void start() {
        initPowerAndDisplay();
        initThermalService();
        controller.setStateListener(this::onSchedulerStateChanged);
    }

    public void close() {
        ScheduledFuture<?> frame;
        ScheduledFuture<?> thermal;
        synchronized (scheduleLock) {
            closed = true;
            gameSamplingActive = false;
            frame = frameTask;
            thermal = thermalTask;
            frameTask = null;
            thermalTask = null;
        }
        if (frame != null) {
            frame.cancel(false);
        }
        if (thermal != null) {
            thermal.cancel(false);
        }
        java.lang.Process process = activeDumpsys;
        if (process != null) {
            process.destroyForcibly();
        }
        unregisterThermalListener();
        controller.setStateListener(null);
        worker.shutdownNow();
    }

    private void initPowerAndDisplay() {
        try {
            IBinder powerBinder = ServiceManager.getService("power");
            if (powerBinder == null) {
                throw new IllegalStateException("系统服务 power 不可用");
            }
            Class<?> powerStub = Class.forName("android.os.IPowerManager$Stub");
            powerManager = powerStub.getMethod("asInterface", IBinder.class).invoke(null, powerBinder);
            isInteractiveMethod = powerManager.getClass().getMethod("isInteractive");
            controller.onScreenInteractiveChanged(queryInteractive());

            IBinder displayBinder = ServiceManager.getService("display");
            if (displayBinder == null) {
                throw new IllegalStateException("系统服务 display 不可用");
            }
            IDisplayManager displayManager = IDisplayManager.Stub.asInterface(displayBinder);
            displayCallback = (IDisplayManagerCallback) createOneWayBinderProxy(
                    DISPLAY_CALLBACK_DESCRIPTOR,
                    "TRANSACTION_onDisplayEvent",
                    data -> submitTask(SystemEventMonitor.this::syncInteractiveState)
            );
            displayManager.registerCallback(displayCallback);
        } catch (ReflectiveOperationException | RemoteException | RuntimeException error) {
            controller.recordError("屏幕状态监听初始化失败: " + error.getMessage());
        }
    }

    private void initThermalService() {
        try {
            IBinder thermalBinder = ServiceManager.getService("thermalservice");
            if (thermalBinder == null) {
                throw new IllegalStateException("系统服务 thermalservice 不可用");
            }
            Class<?> thermalStub = Class.forName("android.os.IThermalService$Stub");
            thermalService = thermalStub.getMethod("asInterface", IBinder.class).invoke(null, thermalBinder);
            Class<?> serviceClass = thermalService.getClass();
            getThermalStatusMethod = serviceClass.getMethod("getCurrentThermalStatus");
            getTemperaturesWithTypeMethod = serviceClass.getMethod("getCurrentTemperaturesWithType", int.class);
            Class<?> temperatureClass = Class.forName("android.os.Temperature");
            getTemperatureValueMethod = temperatureClass.getMethod("getValue");

            Class<?> listenerInterface = Class.forName(THERMAL_LISTENER_DESCRIPTOR);
            thermalListenerProxy = createOneWayBinderProxy(
                    THERMAL_LISTENER_DESCRIPTOR,
                    "TRANSACTION_onStatusChange",
                    data -> {
                        int status = data.readInt();
                        submitTask(() -> reportCurrentThermal(status));
                    }
            );
            serviceClass.getMethod("registerThermalStatusListener", listenerInterface)
                    .invoke(thermalService, thermalListenerProxy);
            unregisterThermalListenerMethod = serviceClass.getMethod("unregisterThermalStatusListener", listenerInterface);
            reportCurrentThermal(queryThermalStatus());
        } catch (ReflectiveOperationException | RuntimeException error) {
            controller.recordError("热状态监听初始化失败: " + error.getMessage());
        }
    }

    private static Object createOneWayBinderProxy(
            String descriptor,
            String transactionFieldName,
            Consumer<Parcel> onTargetTransaction
    ) throws ReflectiveOperationException {
        Class<?> iface = Class.forName(descriptor);
        Class<?> stub = Class.forName(descriptor + "$Stub");
        Field codeField = stub.getDeclaredField(transactionFieldName);
        codeField.setAccessible(true);
        int targetCode = codeField.getInt(null);

        Binder binder = new Binder() {
            @Override
            protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
                if (code == targetCode) {
                    data.enforceInterface(descriptor);
                    onTargetTransaction.accept(data);
                    return true;
                }
                if (code == IBinder.INTERFACE_TRANSACTION) {
                    reply.writeString(descriptor);
                    return true;
                }
                // 忽略高版本系统新增的单向回调事务，避免缺少抽象方法导致崩溃。
                if (code >= IBinder.FIRST_CALL_TRANSACTION && code <= IBinder.LAST_CALL_TRANSACTION) {
                    return true;
                }
                return super.onTransact(code, data, reply, flags);
            }
        };
        binder.attachInterface(null, descriptor);
        return Proxy.newProxyInstance(
                iface.getClassLoader(),
                new Class<?>[]{iface, IInterface.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("asBinder".equals(name)) {
                        return binder;
                    }
                    if ("equals".equals(name)) {
                        return proxy == args[0];
                    }
                    if ("hashCode".equals(name)) {
                        return System.identityHashCode(proxy);
                    }
                    if ("toString".equals(name)) {
                        return descriptor + "Proxy";
                    }
                    throw new UnsupportedOperationException("未实现的方法: " + name);
                }
        );
    }

    private void unregisterThermalListener() {
        if (thermalService == null || thermalListenerProxy == null || unregisterThermalListenerMethod == null) {
            return;
        }
        try {
            unregisterThermalListenerMethod.invoke(thermalService, thermalListenerProxy);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    private void onSchedulerStateChanged(
            SchedulerState state,
            boolean screenInteractive,
            int activePid,
            String activePackage
    ) {
        boolean shouldSample = screenInteractive
                && activePid > 0
                && activePackage != null
                && (state == SchedulerState.GAME_ACTIVE || state == SchedulerState.THERMAL_GUARD);

        synchronized (scheduleLock) {
            if (closed) {
                return;
            }
            targetPid = shouldSample ? activePid : -1;
            targetPackage = shouldSample ? activePackage : null;
            if (shouldSample && !gameSamplingActive) {
                gameSamplingActive = true;
                frameTask = worker.scheduleWithFixedDelay(
                        this::pollFrameInterval,
                        FRAME_POLL_INTERVAL_MS,
                        FRAME_POLL_INTERVAL_MS,
                        TimeUnit.MILLISECONDS
                );
                thermalTask = worker.scheduleWithFixedDelay(
                        this::pollThermal,
                        0L,
                        THERMAL_POLL_INTERVAL_MS,
                        TimeUnit.MILLISECONDS
                );
            } else if (!shouldSample && gameSamplingActive) {
                gameSamplingActive = false;
                if (frameTask != null) {
                    frameTask.cancel(false);
                    frameTask = null;
                }
                if (thermalTask != null) {
                    thermalTask.cancel(false);
                    thermalTask = null;
                }
                worker.execute(this::resetFrameCache);
            }
        }
    }

    private void submitTask(Runnable task) {
        synchronized (scheduleLock) {
            if (closed) {
                return;
            }
            worker.execute(task);
        }
    }

    private void syncInteractiveState() {
        if (isClosed()) {
            return;
        }
        try {
            controller.onScreenInteractiveChanged(queryInteractive());
        } catch (ReflectiveOperationException | RuntimeException error) {
            controller.recordError("读取屏幕状态失败: " + error.getMessage());
        }
    }

    private void pollThermal() {
        if (isClosed()) {
            return;
        }
        try {
            reportCurrentThermal(queryThermalStatus());
        } catch (ReflectiveOperationException | RuntimeException error) {
            controller.recordError("读取系统热状态失败: " + error.getMessage());
        }
    }

    private void reportCurrentThermal(int status) {
        if (isClosed()) {
            return;
        }
        Float skinTempC = querySkinTemperatureC();
        if (skinTempC != null) {
            controller.reportThermal(skinTempC, status);
        } else {
            controller.reportThermalStatus(status);
        }
    }

    private boolean queryInteractive() throws ReflectiveOperationException {
        Object result = isInteractiveMethod.invoke(powerManager);
        if (!(result instanceof Boolean value)) {
            throw new IllegalStateException("isInteractive 返回值类型非法");
        }
        return value;
    }

    private int queryThermalStatus() throws ReflectiveOperationException {
        if (thermalService == null || getThermalStatusMethod == null) {
            throw new IllegalStateException("thermalservice 尚未就绪");
        }
        Object result = getThermalStatusMethod.invoke(thermalService);
        if (!(result instanceof Integer status)) {
            throw new IllegalStateException("getCurrentThermalStatus 返回值类型非法");
        }
        return status;
    }

    private Float querySkinTemperatureC() {
        if (thermalService == null || getTemperaturesWithTypeMethod == null || getTemperatureValueMethod == null) {
            return null;
        }
        try {
            Object raw = getTemperaturesWithTypeMethod.invoke(thermalService, TEMPERATURE_TYPE_SKIN);
            if (!(raw instanceof Object[] temperatures)) {
                return null;
            }
            float maxSkin = Float.NaN;
            for (Object entry : temperatures) {
                if (entry == null) {
                    continue;
                }
                Object valueObj = getTemperatureValueMethod.invoke(entry);
                if (!(valueObj instanceof Float value) || !Float.isFinite(value)) {
                    continue;
                }
                if (value > -20.0f && value < 130.0f && (Float.isNaN(maxSkin) || value > maxSkin)) {
                    maxSkin = value;
                }
            }
            return Float.isNaN(maxSkin) ? null : maxSkin;
        } catch (ReflectiveOperationException | RuntimeException error) {
            controller.recordError("读取表皮温度失败: " + error.getMessage());
            return null;
        }
    }

    private void pollFrameInterval() {
        int pid;
        String pkg;
        synchronized (scheduleLock) {
            if (closed || !gameSamplingActive || targetPid <= 0 || targetPackage == null) {
                return;
            }
            pid = targetPid;
            pkg = targetPackage;
        }
        if (!pkg.equals(cachedPackage)) {
            resetFrameCache();
            cachedPackage = pkg;
        }
        try {
            if (cachedLayer == null) {
                selectActiveLayer(pkg);
                return;
            }
            String latencyOutput = runDumpsys("/system/bin/dumpsys", "SurfaceFlinger", "--latency", cachedLayer);
            SurfaceFlingerLatencyParser.ParseResult parsed =
                    SurfaceFlingerLatencyParser.extractNewFrameIntervals(latencyOutput, lastPresentTimeNs);
            if (!parsed.hasValidRows) {
                emptyLayerPolls++;
                if (emptyLayerPolls >= MAX_EMPTY_LAYER_POLLS) {
                    cachedLayer = null;
                    lastPresentTimeNs = 0L;
                    emptyLayerPolls = 0;
                }
                return;
            }
            emptyLayerPolls = 0;
            lastPresentTimeNs = parsed.maxPresentTimeNs;
            if (!parsed.newIntervalsMs.isEmpty()) {
                float representativeMs = SurfaceFlingerLatencyParser.summarizeFrameMs(parsed.newIntervalsMs);
                controller.reportFrameSample(pid, representativeMs);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException error) {
            cachedLayer = null;
            lastPresentTimeNs = 0L;
            emptyLayerPolls = 0;
            controller.recordError("采集帧间隔失败: " + error.getMessage());
        }
    }

    private void selectActiveLayer(String pkg) throws IOException, InterruptedException {
        String listOutput = runDumpsys("/system/bin/dumpsys", "SurfaceFlinger", "--list");
        List<String> candidates = SurfaceFlingerLatencyParser.selectCandidateLayers(listOutput, pkg);
        String bestLayer = null;
        int bestTier = Integer.MAX_VALUE;
        long bestPresentNs = 0L;
        for (String candidate : candidates) {
            int tier = SurfaceFlingerLatencyParser.layerTier(candidate);
            if (tier > bestTier) {
                break;
            }
            String output = runDumpsys("/system/bin/dumpsys", "SurfaceFlinger", "--latency", candidate);
            SurfaceFlingerLatencyParser.ParseResult result =
                    SurfaceFlingerLatencyParser.extractNewFrameIntervals(output, 0L);
            if (result.hasValidRows && (tier < bestTier || result.maxPresentTimeNs >= bestPresentNs)) {
                bestLayer = candidate;
                bestTier = tier;
                bestPresentNs = result.maxPresentTimeNs;
            }
        }
        if (bestLayer != null) {
            cachedLayer = bestLayer;
            lastPresentTimeNs = bestPresentNs;
            emptyLayerPolls = 0;
        }
    }

    private void resetFrameCache() {
        cachedPackage = null;
        cachedLayer = null;
        lastPresentTimeNs = 0L;
        emptyLayerPolls = 0;
    }

    private boolean isClosed() {
        synchronized (scheduleLock) {
            return closed;
        }
    }

    private String runDumpsys(String... command) throws IOException, InterruptedException {
        java.lang.Process process = new ProcessBuilder(command)
                .redirectError(new File("/dev/null"))
                .start();
        activeDumpsys = process;
        try (InputStream stream = process.getInputStream()) {
            ByteArrayOutputStream output = new ByteArrayOutputStream(4096);
            byte[] buffer = new byte[4096];
            int total = 0;
            int read;
            while ((read = stream.read(buffer)) != -1) {
                if (total < MAX_DUMPSYS_BYTES) {
                    int keep = Math.min(read, MAX_DUMPSYS_BYTES - total);
                    output.write(buffer, 0, keep);
                    total += keep;
                }
            }
            if (!process.waitFor(DUMPSYS_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("dumpsys SurfaceFlinger 执行超时");
            }
            if (process.exitValue() != 0) {
                throw new IllegalStateException("dumpsys SurfaceFlinger 退出码异常: " + process.exitValue());
            }
            return output.toString(StandardCharsets.UTF_8);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
            if (activeDumpsys == process) {
                activeDumpsys = null;
            }
        }
    }
}
