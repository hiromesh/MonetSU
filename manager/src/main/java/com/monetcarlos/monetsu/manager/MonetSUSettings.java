// Modified for MonetSU by MonetCarlos. See NOTICE.
package com.monetcarlos.monetsu.manager;

import android.app.UiModeManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatDelegate;

import com.monetcarlos.monetsu.manager.utils.EmptySharedPreferencesImpl;

public class MonetSUSettings {

    public static final String NAME = "settings";
    public static final String NIGHT_MODE = "night_mode";
    public static final String LANGUAGE = "language";
    public static final String GLASS_HDR_HIGHLIGHTS = "glass_hdr_highlights";
    public static final String HDR_OPTION_BACKGROUNDS = "hdr_option_backgrounds";
    public static final boolean DEFAULT_HDR_OPTION_BACKGROUNDS = true;
    public static final String ROOT_DROP_TO_SHELL = "root_drop_to_shell";
    public static final String HIDE_FROM_RECENTS = "hide_from_recents";

    private static SharedPreferences sPreferences;

    public static SharedPreferences getPreferences() {
        return sPreferences;
    }

    @NonNull
    private static Context getSettingsStorageContext(@NonNull Context context) {
        Context storageContext = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
                ? context.createDeviceProtectedStorageContext()
                : context;

        return new ContextWrapper(storageContext) {
            @Override
            public SharedPreferences getSharedPreferences(String name, int mode) {
                try {
                    return super.getSharedPreferences(name, mode);
                } catch (IllegalStateException e) {
                    return new EmptySharedPreferencesImpl();
                }
            }
        };
    }

    public static void initialize(Context context) {
        if (sPreferences == null) {
            sPreferences = getSettingsStorageContext(context)
                    .getSharedPreferences(NAME, Context.MODE_PRIVATE);
        }
    }

    @AppCompatDelegate.NightMode
    public static int getNightMode() {
        int mode = getPreferences().getInt(NIGHT_MODE, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
        return switch (mode) {
            case AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.MODE_NIGHT_YES -> mode;
            default -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
        };
    }

    public static void setNightMode(Context context, @AppCompatDelegate.NightMode int mode) {
        getPreferences().edit().putInt(NIGHT_MODE, mode).apply();
        applyNightMode(context);
    }

    public static void applyNightMode(Context context) {
        int platformMode = switch (getNightMode()) {
            case AppCompatDelegate.MODE_NIGHT_NO -> UiModeManager.MODE_NIGHT_NO;
            case AppCompatDelegate.MODE_NIGHT_YES -> UiModeManager.MODE_NIGHT_YES;
            default -> UiModeManager.MODE_NIGHT_AUTO;
        };
        context.getSystemService(UiModeManager.class).setApplicationNightMode(platformMode);
    }
}
