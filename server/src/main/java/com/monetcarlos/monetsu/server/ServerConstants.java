// Modified for MonetSU by MonetCarlos. See NOTICE.
package com.monetcarlos.monetsu.server;

public class ServerConstants {

    public static final int MANAGER_APP_NOT_FOUND = 50;

    public static final String PERMISSION = "moe.shizuku.manager.permission.API_V23";
    public static final String MANAGER_APPLICATION_ID = "com.monetcarlos.monetsu";
    public static final String REQUEST_PERMISSION_ACTION = MANAGER_APPLICATION_ID + ".intent.action.REQUEST_PERMISSION";

    public static final int BINDER_TRANSACTION_RUNTIME_LOG = 10002;
    public static final int BINDER_TRANSACTION_CLEAR_RUNTIME_LOG = 10003;
    public static final int BINDER_TRANSACTION_ROOT_DROPPED = 10004;
    public static final int BINDER_TRANSACTION_FREEZE_APPS = 10011;
    public static final int BINDER_TRANSACTION_SET_APP_FROZEN = 10012;
    public static final int BINDER_TRANSACTION_SCHEDULER_STATUS = 10017;
    public static final int BINDER_TRANSACTION_SCHEDULER_GET_CONFIG = 10018;
    public static final int BINDER_TRANSACTION_SCHEDULER_SET_CONFIG = 10019;
    public static final int BINDER_TRANSACTION_SCHEDULER_SET_SCREEN = 10020;
    public static final int BINDER_TRANSACTION_SCHEDULER_REPORT_THERMAL = 10021;
    public static final int BINDER_TRANSACTION_SCHEDULER_INSPECT_GOS = 10022;
    public static final int BINDER_TRANSACTION_SCHEDULER_SET_GOS_ENABLED = 10023;
    public static final int BINDER_TRANSACTION_SCHEDULER_RESTORE_ALL = 10024;
    public static final int BINDER_TRANSACTION_SCHEDULER_REPORT_FRAME = 10025;
}
