package com.soul.islandmiddle

import android.app.Application
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 模块 App 进程：接收框架下发的 XposedService，Ui 侧用它写 RemotePreferences。
 * Hook 所在 SystemUI 进程只能读，不能写。
 */
class IslandApp : Application(), XposedServiceHelper.OnServiceListener {

    @Volatile
    var service: XposedService? = null
        private set

    private val listeners = CopyOnWriteArraySet<ServiceStateListener>()

    override fun onCreate() {
        super.onCreate()
        XposedServiceHelper.registerListener(this)
    }

    fun addServiceStateListener(listener: ServiceStateListener, notifyImmediately: Boolean = false) {
        listeners.add(listener)
        if (notifyImmediately) listener.onServiceChanged(service)
    }

    fun removeServiceStateListener(listener: ServiceStateListener) {
        listeners.remove(listener)
    }

    override fun onServiceBind(service: XposedService) {
        this.service = service
        listeners.forEach { it.onServiceChanged(service) }
    }

    override fun onServiceDied(service: XposedService) {
        if (this.service === service) this.service = null
        listeners.forEach { it.onServiceChanged(null) }
    }

    fun interface ServiceStateListener {
        fun onServiceChanged(service: XposedService?)
    }
}
