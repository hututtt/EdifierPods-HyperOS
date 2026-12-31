package dev.hyperears.hook

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.util.Log
import dev.hyperears.bridge.ModuleContract
import dev.hyperears.settings.ModuleSettingsRuntime
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

internal abstract class HookContext {
    lateinit var module: XposedModule
    lateinit var appClassLoader: ClassLoader
    lateinit var packageName: String

    abstract fun install()

    fun findClass(name: String): Class<*> =
        Class.forName(name, false, appClassLoader)

    fun findClassOrNull(name: String): Class<*>? =
        runCatching { findClass(name) }.getOrNull()

    fun findMethod(
        className: String,
        methodName: String,
        vararg parameterTypes: Class<*>,
    ): Method = findClass(className)
        .getDeclaredMethod(methodName, *parameterTypes)
        .apply { isAccessible = true }

    fun hookBefore(method: Method, block: HookParam.() -> Unit) {
        module.hook(method).intercept { chain ->
            val parameter = HookParam(chain, null).apply(block)
            if (parameter.hasResult) parameter.result else chain.proceed()
        }
    }

    fun hookAfter(method: Method, block: HookParam.() -> Unit) {
        module.hook(method).intercept { chain ->
            val original = chain.proceed()
            HookParam(chain, original).apply(block).result
        }
    }

}

internal class HookParam(
    chain: XposedInterface.Chain,
    initialResult: Any?,
) {
    val args: List<Any?> = chain.args
    val instance: Any? = chain.thisObject

    var hasResult: Boolean = false
        private set

    var result: Any? = initialResult
        set(value) {
            hasResult = true
            field = value
        }
}

// The captured context is the host process's Application, which lives as
// long as the hooked process itself; there is no shorter-lived context to leak.
@SuppressLint("StaticFieldLeak")
internal object ModuleLog {
    private const val ROOT_TAG = "HyperEars"

    @Volatile
    var module: XposedModule? = null

    /** Host-process context captured by hooks, for the own-log broadcast. */
    @Volatile
    var context: Context? = null

    fun debug(component: String, message: String) =
        emit(Log.DEBUG, component, message)

    fun debug(component: String, message: () -> String) {
        if (!ModuleSettingsRuntime.current.diagnosticLogging) return
        emit(Log.DEBUG, component, message())
    }

    /**
     * Always-on, low-volume key events (card presentation decisions, noise-mode
     * click/readback timing). Users should not have to find a settings toggle
     * before a log is useful; callers must rate-limit themselves.
     */
    fun info(component: String, message: String) {
        module?.let { activeModule ->
            runCatching { activeModule.log(Log.INFO, "$ROOT_TAG/$component", message) }
        }
        // Also persist into the module app's own log file via broadcast: the
        // LSPosed module log exports empty when detailed logging is disabled
        // there, and hooked processes cannot write the app's files directly.
        val sender = context ?: currentApplication()
        sender?.let {
            runCatching {
                it.sendBroadcast(
                    ModuleContract.diagnosticLog(
                        component = component,
                        message = message,
                        process = Application.getProcessName().orEmpty(),
                    ),
                )
            }
        }
    }

    @SuppressLint("PrivateApi") // ActivityThread.currentApplication in the hooked host process.
    private fun currentApplication(): Context? = runCatching {
        Class.forName("android.app.ActivityThread")
            .getMethod("currentApplication")
            .invoke(null) as? Context
    }.getOrNull()?.also { context = it }

    fun warn(component: String, message: String, error: Throwable? = null) {
        if (error == null) emit(Log.WARN, component, message)
        else emit(Log.ERROR, component, message, error)
    }

    private fun emit(
        level: Int,
        component: String,
        message: String,
        error: Throwable? = null,
    ) {
        if (!ModuleSettingsRuntime.current.diagnosticLogging) return
        val activeModule = module ?: return
        val tag = "$ROOT_TAG/$component"
        runCatching {
            if (error == null) activeModule.log(level, tag, message)
            else activeModule.log(level, tag, message, error)
        }
    }
}

internal fun getObjectField(instance: Any?, fieldName: String): Any? {
    var type: Class<*>? = instance?.javaClass
    while (type != null) {
        runCatching {
            return type.getDeclaredField(fieldName)
                .apply { isAccessible = true }
                .get(instance)
        }
        type = type.superclass
    }
    throw NoSuchFieldException(fieldName)
}

internal fun maskBluetoothAddress(address: String?): String =
    address?.takeLast(5)?.let { "**:**:**:**:$it" } ?: "<unknown>"
