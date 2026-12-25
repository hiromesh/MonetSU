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
}
