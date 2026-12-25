// Modified for MonetSU by MonetCarlos. See NOTICE.
package com.monetcarlos.monetsu.manager

import android.os.Bundle
import androidx.core.os.bundleOf
import moe.shizuku.api.BinderContainer
import com.monetcarlos.monetsu.manager.utils.Logger.LOGGER
import com.monetcarlos.monetsu.MonetSU
import com.monetcarlos.monetsu.MonetSUApiConstants.USER_SERVICE_ARG_TOKEN
import com.monetcarlos.monetsu.MonetSUProvider
import com.monetcarlos.monetsu.server.ktx.workerHandler
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MonetSUManagerProvider : MonetSUProvider() {

    companion object {
        private const val EXTRA_BINDER = "moe.shizuku.privileged.api.intent.extra.BINDER"
        private const val METHOD_SEND_USER_SERVICE = "sendUserService"
    }

    override fun onCreate(): Boolean {
        disableAutomaticSuiInitialization()
        context?.let(MonetSUSettings::initialize)
        return super.onCreate()
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (extras == null) return null
        if (method != METHOD_SEND_USER_SERVICE) {
            return super.call(method, arg, extras)
        }
        return try {
            extras.classLoader = BinderContainer::class.java.classLoader
            val token = extras.getString(USER_SERVICE_ARG_TOKEN) ?: return null
            val binder = extras.getParcelable<BinderContainer>(EXTRA_BINDER)?.binder ?: return null

            val countDownLatch = CountDownLatch(1)
            var reply: Bundle? = Bundle()
            val listener = object : MonetSU.OnBinderReceivedListener {
                override fun onBinderReceived() {
                    try {
                        MonetSU.attachUserService(binder, bundleOf(USER_SERVICE_ARG_TOKEN to token))
                        reply!!.putParcelable(EXTRA_BINDER, BinderContainer(MonetSU.getBinder()))
                    } catch (e: Throwable) {
                        LOGGER.e(e, "attachUserService $token")
                        reply = null
                    }
                    MonetSU.removeBinderReceivedListener(this)
                    countDownLatch.countDown()
                }
            }
            MonetSU.addBinderReceivedListenerSticky(listener, workerHandler)
            try {
                if (countDownLatch.await(5, TimeUnit.SECONDS)) reply else null
            } finally {
                MonetSU.removeBinderReceivedListener(listener)
            }
        } catch (e: Throwable) {
            LOGGER.e(e, "sendUserService")
            null
        }
    }
}
