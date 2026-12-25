package com.monetcarlos.monetsu.manager

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.PersistableBundle
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes

internal enum class LauncherDestination(
    val id: String,
    @param:StringRes val label: Int,
    @param:DrawableRes val icon: Int,
) {
    CRASH_LOG("crash_log", R.string.ms_crash_log, R.drawable.ic_shortcut_crash_log);

    private val action get() = "com.monetcarlos.monetsu.shortcut.$id"

    companion object {
        private const val ICON_REVISION_KEY = "icon_revision"
        private const val ICON_REVISION = 3

        fun resolve(intent: Intent): LauncherDestination? = entries.firstOrNull { it.action == intent.action }

        fun publish(context: Context) {
            val manager = context.getSystemService(ShortcutManager::class.java) ?: return
            val launcher = context.packageManager.getLaunchIntentForPackage(context.packageName)?.component ?: return
            try {
                val shortcuts = entries.take(manager.maxShortcutCountPerActivity).mapIndexed { rank, target ->
                    val label = context.getString(target.label)
                    ShortcutInfo.Builder(context, target.id)
                        .setActivity(launcher)
                        .setShortLabel(label)
                        .setIcon(Icon.createWithResource(context, target.icon))
                        .setExtras(PersistableBundle().apply { putInt(ICON_REVISION_KEY, ICON_REVISION) })
                        .setRank(rank)
                        .setIntent(Intent(context, MainActivity::class.java).setAction(target.action)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                        .build()
                }
                manager.setDynamicShortcuts(shortcuts)
            } catch (error: RuntimeException) {
                Log.w("MonetSU", "Could not publish launcher shortcuts", error)
            }
        }
    }
}
