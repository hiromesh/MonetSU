// Modified for MonetSU by MonetCarlos. See NOTICE.
package com.monetcarlos.monetsu.server;

import static android.Manifest.permission.WRITE_SECURE_SETTINGS;
import static com.monetcarlos.monetsu.MonetSUApiConstants.ATTACH_APPLICATION_API_VERSION;
import static com.monetcarlos.monetsu.MonetSUApiConstants.ATTACH_APPLICATION_PACKAGE_NAME;
import static com.monetcarlos.monetsu.MonetSUApiConstants.BIND_APPLICATION_PERMISSION_GRANTED;
import static com.monetcarlos.monetsu.MonetSUApiConstants.BIND_APPLICATION_SERVER_PATCH_VERSION;
import static com.monetcarlos.monetsu.MonetSUApiConstants.BIND_APPLICATION_SERVER_SECONTEXT;
import static com.monetcarlos.monetsu.MonetSUApiConstants.BIND_APPLICATION_SERVER_UID;
import static com.monetcarlos.monetsu.MonetSUApiConstants.BIND_APPLICATION_SERVER_VERSION;
import static com.monetcarlos.monetsu.MonetSUApiConstants.BIND_APPLICATION_SHOULD_SHOW_REQUEST_PERMISSION_RATIONALE;
import static com.monetcarlos.monetsu.server.ServerConstants.MANAGER_APPLICATION_ID;

import android.content.Context;
import android.content.IContentProvider;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.ddm.DdmHandleAppName;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.ServiceManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import moe.shizuku.api.BinderContainer;
import moe.shizuku.server.IShizukuApplication;
import rikka.hidden.compat.ActivityManagerApis;
import rikka.hidden.compat.DeviceIdleControllerApis;
import rikka.hidden.compat.PackageManagerApis;
import rikka.hidden.compat.PermissionManagerApis;
import rikka.hidden.compat.UserManagerApis;
import rikka.rish.RishConfig;
import com.google.gson.Gson;
import com.monetcarlos.monetsu.MonetSUApiConstants;
import com.monetcarlos.monetsu.RuntimeLog;
import com.monetcarlos.monetsu.common.util.OsUtils;
import com.monetcarlos.monetsu.server.api.IContentProviderUtils;
import com.monetcarlos.monetsu.server.scheduler.ClockPort;
import com.monetcarlos.monetsu.server.scheduler.ExecutorPort;
import com.monetcarlos.monetsu.server.scheduler.GosBridge;
import com.monetcarlos.monetsu.server.scheduler.GosSnapshot;
import com.monetcarlos.monetsu.server.scheduler.NativeExecutorClient;
import com.monetcarlos.monetsu.server.scheduler.SchedulerConfig;
import com.monetcarlos.monetsu.server.scheduler.SchedulerConfigManager;
import com.monetcarlos.monetsu.server.scheduler.SchedulerController;
import com.monetcarlos.monetsu.server.scheduler.SystemEventMonitor;
import com.monetcarlos.monetsu.server.util.HandlerUtil;
import com.monetcarlos.monetsu.server.util.UserHandleCompat;

public class MonetSUService extends Service<MonetSUUserServiceManager, MonetSUClientManager, MonetSUConfigManager> {
    private static boolean rootDropped;

    public static void main(String[] args) {
        rootDropped = OsUtils.getUid() == 2000 && Arrays.asList(args).contains("--root-dropped");
        DdmHandleAppName.setAppName("monetsu_server", 0);
        RishConfig.setLibraryPath(System.getProperty("monetsu.library.path"));

        Looper.prepareMainLooper();
        new MonetSUService();
        Looper.loop();
    }

    private static void waitSystemService(String name) {
        while (ServiceManager.getService(name) == null) {
            try {
                LOGGER.i("service " + name + " is not started, wait 1s.");
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                LOGGER.w(e.getMessage(), e);
            }
        }
    }

    public static ApplicationInfo getManagerApplicationInfo() {
        return PackageManagerApis.getApplicationInfoNoThrow(MANAGER_APPLICATION_ID, 0, 0);
    }

    private final Handler mainHandler = new Handler(Looper.myLooper());
    private final MonetSUClientManager clientManager;
    private final SchedulerController schedulerController;
    private final SystemEventMonitor systemEventMonitor;
    private final int managerAppId;
    private final String startupSession = UUID.randomUUID().toString();
    private final Gson gson = new Gson();

    public MonetSUService() {
        super();
        HandlerUtil.setMainHandler(mainHandler);
        LOGGER.i("starting server...");

        waitSystemService("package");
        waitSystemService(Context.ACTIVITY_SERVICE);
        waitSystemService(Context.USER_SERVICE);
        waitSystemService(Context.APP_OPS_SERVICE);

        ApplicationInfo ai = getManagerApplicationInfo();
        if (ai == null) {
            System.exit(ServerConstants.MANAGER_APP_NOT_FOUND);
        }
        assert ai != null;
        managerAppId = ai.uid;

        clientManager = getClientManager();
        ExecutorPort executor = ExecutorPort.UNAVAILABLE;
        String executorError = null;
        try {
            NativeExecutorClient nativeClient = NativeExecutorClient.tryCreate(
                    System.getProperty("monetsu.library.path"), OsUtils.getUid());
            if (nativeClient != null) {
                executor = nativeClient;
            }
        } catch (RuntimeException error) {
            executorError = error.getMessage();
            LOGGER.e(error, "Native scheduler executor failed to start");
            RuntimeLog.add(RuntimeLog.Level.ERROR, "Native scheduler executor failed: " + executorError);
        }
        schedulerController = new SchedulerController(
                new SchedulerConfigManager(),
                new GosBridge(),
                executor,
                PackageManagerApis::getPackagesForUidNoThrow,
                ClockPort.system(),
                OsUtils.getUid()
        );
        systemEventMonitor = new SystemEventMonitor(schedulerController);
        if (executorError != null) {
            schedulerController.recordError(executorError);
        }

        final String installedApk = ai.sourceDir;
        ApkChangedObservers.start(installedApk, () -> {
            ApplicationInfo manager = getManagerApplicationInfo();
            if (manager == null) {
                LOGGER.w("manager app is uninstalled in user 0, exiting...");
                System.exit(ServerConstants.MANAGER_APP_NOT_FOUND);
            } else if (!installedApk.equals(manager.sourceDir)) {
                LOGGER.i("manager APK was replaced, exiting old service");
                System.exit(0);
            }
        });

        BinderSender.register(this, schedulerController);
        systemEventMonitor.start();
        mainHandler.post(this::sendBinderToManager);
    }

    @Override
    public MonetSUUserServiceManager onCreateUserServiceManager() {
        return new MonetSUUserServiceManager();
    }

    @Override
    public MonetSUClientManager onCreateClientManager() {
        return new MonetSUClientManager(getConfigManager());
    }

    @Override
    public MonetSUConfigManager onCreateConfigManager() {
        return new MonetSUConfigManager();
    }

    @Override
    public boolean checkCallerManagerPermission(String func, int callingUid, int callingPid) {
        return UserHandleCompat.getAppId(callingUid) == managerAppId;
    }

    @Override
    public boolean checkCallerPermission(String func, int callingUid, int callingPid, @Nullable ClientRecord clientRecord) {
        return UserHandleCompat.getAppId(callingUid) == managerAppId;
    }

    @Override
    public void exit() {
        enforceManagerPermission("exit");
        systemEventMonitor.close();
        schedulerController.shutdown();
        RuntimeLog.add("Service stop requested");
        LOGGER.i("exit");
        System.exit(0);
    }

    @Override
    public void attachUserService(IBinder binder, Bundle options) {
        enforceManagerPermission("func");
        super.attachUserService(binder, options);
    }

    @Override
    public void attachApplication(IShizukuApplication application, Bundle args) {
        if (application == null || args == null) return;
        String requestPackageName = args.getString(ATTACH_APPLICATION_PACKAGE_NAME);
        if (requestPackageName == null) return;
        int apiVersion = args.getInt(ATTACH_APPLICATION_API_VERSION, -1);

        int callingPid = Binder.getCallingPid();
        int callingUid = Binder.getCallingUid();
        List<String> packages = PackageManagerApis.getPackagesForUidNoThrow(callingUid);
        if (!packages.contains(requestPackageName)) {
            throw new SecurityException("Request package " + requestPackageName + "does not belong to uid " + callingUid);
        }

        boolean isManager = MANAGER_APPLICATION_ID.equals(requestPackageName);
        if (!isManager) return;

        ClientRecord clientRecord = clientManager.findClient(callingUid, callingPid);
        if (clientRecord == null) {
            clientRecord = clientManager.addClient(callingUid, callingPid, application, requestPackageName, apiVersion);
            if (clientRecord == null) return;
        }

        Bundle reply = new Bundle();
        reply.putInt(BIND_APPLICATION_SERVER_UID, OsUtils.getUid());
        reply.putInt(BIND_APPLICATION_SERVER_VERSION, apiVersion == -1 ? 12 : MonetSUApiConstants.SERVER_VERSION);
        reply.putString(BIND_APPLICATION_SERVER_SECONTEXT, OsUtils.getSELinuxContext());
        reply.putInt(BIND_APPLICATION_SERVER_PATCH_VERSION, MonetSUApiConstants.SERVER_PATCH_VERSION);
        reply.putBoolean(BIND_APPLICATION_PERMISSION_GRANTED, true);
        reply.putBoolean(BIND_APPLICATION_SHOULD_SHOW_REQUEST_PERMISSION_RATIONALE, false);
        try {
            PermissionManagerApis.grantRuntimePermission(MANAGER_APPLICATION_ID,
                    WRITE_SECURE_SETTINGS, UserHandleCompat.getUserId(callingUid));
        } catch (RemoteException | SecurityException e) {
            LOGGER.w(e, "grant WRITE_SECURE_SETTINGS");
        }
        try {
            application.bindApplication(reply);
        } catch (Throwable e) {
            LOGGER.w(e, "attachApplication");
        }
    }

    @Override
    public void showPermissionConfirmation(int requestCode, @NonNull ClientRecord clientRecord, int callingUid, int callingPid, int userId) {
        clientRecord.dispatchRequestPermissionResult(requestCode, false);
    }

    @Override
    public void dispatchPermissionConfirmationResult(int requestUid, int requestPid, int requestCode, Bundle data) {
        enforceManagerPermission("dispatchPermissionConfirmationResult");
    }

    @Override
    public int getFlagsForUid(int uid, int mask) {
        enforceManagerPermission("getFlagsForUid");
        return 0;
    }

    @Override
    public void updateFlagsForUid(int uid, int mask, int value) {
        enforceManagerPermission("updateFlagsForUid");
    }

    @Override
    public boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if (code == ServerConstants.BINDER_TRANSACTION_FREEZE_APPS ||
                code == ServerConstants.BINDER_TRANSACTION_SET_APP_FROZEN) {
            enforceManagerPermission("manageFrozenApps");
            data.enforceInterface(MonetSUApiConstants.BINDER_DESCRIPTOR);
            int userId = UserHandleCompat.getUserId(Binder.getCallingUid());
            long identity = Binder.clearCallingIdentity();
            try {
                if (code == ServerConstants.BINDER_TRANSACTION_FREEZE_APPS) {
                    AppFreeze.writeApps(reply, userId);
                } else {
                    boolean changed = AppFreeze.change(userId, data.readString(), data.readInt(),
                            data.readLong(), data.readBoolean(), data.readInt(), data.readInt());
                    reply.writeNoException();
                    reply.writeBoolean(changed);
                }
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Package enablement is unavailable", error);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
            return true;
        }
        if (code == ServerConstants.BINDER_TRANSACTION_ROOT_DROPPED) {
            enforceManagerPermission("getStartupIdentity");
            data.enforceInterface(MonetSUApiConstants.BINDER_DESCRIPTOR);
            reply.writeNoException();
            reply.writeBoolean(rootDropped);
            reply.writeInt(OsUtils.getPid());
            reply.writeString(startupSession);
            return true;
        }
        if (code == ServerConstants.BINDER_TRANSACTION_RUNTIME_LOG ||
                code == ServerConstants.BINDER_TRANSACTION_CLEAR_RUNTIME_LOG) {
            enforceManagerPermission("runtimeLog");
            data.enforceInterface(MonetSUApiConstants.BINDER_DESCRIPTOR);
            if (code == ServerConstants.BINDER_TRANSACTION_CLEAR_RUNTIME_LOG) {
                RuntimeLog.clear();
                reply.writeNoException();
                return true;
            }
            boolean enabled = data.readBoolean();
            boolean includeMetadata = data.dataAvail() > 0 && data.readBoolean();
            if (RuntimeLog.setEnabled(enabled) && enabled) {
                RuntimeLog.add("Service active in " + (OsUtils.getUid() == 0 ? "Root" : "ADB") + " mode");
            }
            reply.writeNoException();
            List<RuntimeLog.Entry> entries = RuntimeLog.snapshot();
            List<String> lines = new ArrayList<>(entries.size());
            for (RuntimeLog.Entry entry : entries) lines.add(entry.line);
            reply.writeStringList(lines);
            if (includeMetadata) {
                for (RuntimeLog.Entry entry : entries) {
                    reply.writeLong(entry.timestamp);
                    reply.writeInt(entry.level.ordinal());
                }
            }
            return true;
        }
        if (code == ServerConstants.BINDER_TRANSACTION_SCHEDULER_STATUS
                || code == ServerConstants.BINDER_TRANSACTION_SCHEDULER_GET_CONFIG
                || code == ServerConstants.BINDER_TRANSACTION_SCHEDULER_SET_CONFIG
                || code == ServerConstants.BINDER_TRANSACTION_SCHEDULER_SET_SCREEN
                || code == ServerConstants.BINDER_TRANSACTION_SCHEDULER_REPORT_THERMAL
                || code == ServerConstants.BINDER_TRANSACTION_SCHEDULER_INSPECT_GOS
                || code == ServerConstants.BINDER_TRANSACTION_SCHEDULER_SET_GOS_ENABLED
                || code == ServerConstants.BINDER_TRANSACTION_SCHEDULER_RESTORE_ALL
                || code == ServerConstants.BINDER_TRANSACTION_SCHEDULER_REPORT_FRAME) {
            return handleSchedulerTransaction(code, data, reply);
        }
        return super.onTransact(code, data, reply, flags);
    }

    private boolean handleSchedulerTransaction(int code, Parcel data, Parcel reply) {
        enforceManagerPermission("scheduler");
        data.enforceInterface(MonetSUApiConstants.BINDER_DESCRIPTOR);
        long identity = Binder.clearCallingIdentity();
        try {
            switch (code) {
                case ServerConstants.BINDER_TRANSACTION_SCHEDULER_STATUS -> {
                    reply.writeNoException();
                    reply.writeString(schedulerController.statusSnapshot().toJson());
                }
                case ServerConstants.BINDER_TRANSACTION_SCHEDULER_GET_CONFIG -> {
                    reply.writeNoException();
                    reply.writeString(schedulerController.getConfigJson());
                }
                case ServerConstants.BINDER_TRANSACTION_SCHEDULER_SET_CONFIG -> {
                    SchedulerConfig saved = schedulerController.updateConfigFromJson(data.readString());
                    reply.writeNoException();
                    reply.writeString(SchedulerConfigManager.serialize(saved));
                }
                case ServerConstants.BINDER_TRANSACTION_SCHEDULER_SET_SCREEN -> {
                    schedulerController.onScreenInteractiveChanged(data.readBoolean());
                    reply.writeNoException();
                }
                case ServerConstants.BINDER_TRANSACTION_SCHEDULER_REPORT_THERMAL -> {
                    schedulerController.reportThermal(data.readFloat(), data.readInt());
                    reply.writeNoException();
                }
                case ServerConstants.BINDER_TRANSACTION_SCHEDULER_INSPECT_GOS -> {
                    GosSnapshot snapshot = schedulerController.inspectGosDatabase();
                    reply.writeNoException();
                    reply.writeString(gson.toJson(snapshot));
                }
                case ServerConstants.BINDER_TRANSACTION_SCHEDULER_SET_GOS_ENABLED -> {
                    int state = schedulerController.setGosEnabled(data.readBoolean());
                    reply.writeNoException();
                    reply.writeInt(state);
                }
                case ServerConstants.BINDER_TRANSACTION_SCHEDULER_RESTORE_ALL -> {
                    schedulerController.restoreAll();
                    reply.writeNoException();
                }
                case ServerConstants.BINDER_TRANSACTION_SCHEDULER_REPORT_FRAME -> {
                    schedulerController.reportFrameSample(data.readInt(), data.readFloat());
                    reply.writeNoException();
                }
                default -> {
                    return false;
                }
            }
            return true;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    void sendBinderToManager() {
        for (int userId : UserManagerApis.getUserIdsNoThrow()) {
            sendBinderToManger(this, userId);
        }
    }

    static void sendBinderToManger(Binder binder, int userId) {
        try {
            DeviceIdleControllerApis.addPowerSaveTempWhitelistApp(MANAGER_APPLICATION_ID, 30 * 1000, userId,
                    316/* PowerExemptionManager#REASON_SHELL */, "shell");
        } catch (Throwable tr) {
            LOGGER.e(tr, "Failed to add %d:%s to power save temp whitelist", userId, MANAGER_APPLICATION_ID);
        }
        sendBinderToProvider(binder, MANAGER_APPLICATION_ID, userId, ClientProvider.MONETSU, true);
    }

    private static void sendBinderToProvider(Binder binder, String packageName, int userId, ClientProvider endpoint, boolean retry) {
        String name = endpoint.authority(packageName);
        IContentProvider provider = null;
        IBinder token = null;
        try {
            provider = ActivityManagerApis.getContentProviderExternal(name, userId, token, name);
            if (provider == null) {
                LOGGER.e("provider is null %s %d", name, userId);
                return;
            }
            if (!provider.asBinder().pingBinder()) {
                if (retry) {
                    ActivityManagerApis.forceStopPackageNoThrow(packageName, userId);
                    Thread.sleep(1000);
                    sendBinderToProvider(binder, packageName, userId, endpoint, false);
                }
                return;
            }
            Bundle extra = new Bundle();
            extra.putParcelable("moe.shizuku.privileged.api.intent.extra.BINDER", new BinderContainer(binder));
            Bundle reply = IContentProviderUtils.callCompat(provider, null, name, "sendBinder", null, extra);
            if (reply != null) {
                LOGGER.i("send binder to manager in user %d", userId);
            } else {
                LOGGER.w("failed to send binder to manager in user %d", userId);
            }
        } catch (Throwable tr) {
            LOGGER.e(tr, "failed send binder to manager in user %d", userId);
        } finally {
            if (provider != null) {
                try {
                    ActivityManagerApis.removeContentProviderExternal(name, token);
                } catch (Throwable tr) {
                    LOGGER.w(tr, "removeContentProviderExternal");
                }
            }
        }
    }

    @Override
    public void dispatchPackageChanged(Intent intent) throws RemoteException {
    }

    @Override
    public boolean isHidden(int uid) throws RemoteException {
        return false;
    }
}
