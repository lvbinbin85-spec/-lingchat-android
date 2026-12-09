package com.lingchat.app

import android.content.Context
import java.lang.reflect.Proxy

/**
 * Optional bridge to the official vivo Push SDK.
 *
 * The SDK is distributed through the vivo developer platform and is deliberately
 * not copied from an unofficial Maven mirror. Add the official SDK JAR to app/libs
 * before enabling the provider. Reflection keeps non-vivo builds compilable while
 * the provider SDK is not present.
 */
object VivoPushBridge {
    fun start(context: Context, onReady: (String) -> Unit, onFailure: (String) -> Unit) {
        try {
            val appContext = context.applicationContext
            val clientClass = Class.forName("com.vivo.push.PushClient")
            val listenerClass = Class.forName("com.vivo.push.IPushActionListener")
            val client = clientClass.getMethod("getInstance", Context::class.java)
                .invoke(null, appContext)

            val supported = runCatching {
                clientClass.getMethod("isSupport").invoke(client) as? Boolean
            }.getOrNull()
            if (supported == false) {
                onFailure("这台 vivo/iQOO 设备或当前系统版本不支持 vivo Push")
                return
            }

            clientClass.getMethod("initialize").invoke(client)

            val completed = java.util.concurrent.atomic.AtomicBoolean(false)
            val listener = Proxy.newProxyInstance(
                listenerClass.classLoader,
                arrayOf(listenerClass)
            ) { _, method, args ->
                if (method.name == "onStateChanged") {
                    val state = (args?.firstOrNull() as? Number)?.toInt()
                    if (state == 0 && completed.compareAndSet(false, true)) {
                        val regId = clientClass.getMethod("getRegId").invoke(client) as? String
                        if (regId.isNullOrBlank()) {
                            onFailure("vivo Push SDK 已启动，但没有返回 RegId")
                        } else {
                            onReady(regId)
                        }
                    } else if (state != 0 && state != null && completed.compareAndSet(false, true)) {
                        onFailure("vivo Push SDK 开通失败，状态码：$state")
                    }
                }
                null
            }

            clientClass.getMethod("turnOnPush", listenerClass).invoke(client, listener)
        } catch (error: ClassNotFoundException) {
            onFailure("尚未加入 vivo 官方 Push SDK，请先从 vivo 开放平台下载 SDK")
        } catch (error: Exception) {
            onFailure(error.cause?.message ?: error.message ?: "vivo Push SDK 初始化失败")
        }
    }

    fun stop(context: Context) {
        runCatching {
            val clientClass = Class.forName("com.vivo.push.PushClient")
            val listenerClass = Class.forName("com.vivo.push.IPushActionListener")
            val client = clientClass.getMethod("getInstance", Context::class.java)
                .invoke(null, context.applicationContext)
            val listener = Proxy.newProxyInstance(
                listenerClass.classLoader,
                arrayOf(listenerClass)
            ) { _, _, _ -> null }
            clientClass.getMethod("turnOffPush", listenerClass).invoke(client, listener)
        }
    }
}
