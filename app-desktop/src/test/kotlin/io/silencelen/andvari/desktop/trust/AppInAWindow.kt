package io.silencelen.andvari.desktop.trust

import androidx.compose.ui.geometry.Rect
import io.silencelen.andvari.core.app.DesktopAppApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.IdentityHashMap
import kotlin.test.assertNotNull

/**
 * The whole app in a window, over [api]. Its clock moves only as a test says ([later]), and each call that it makes to [api], or
 * to a part of it, is counted by its name ([count]). [keeping] holds the switch "Keep me signed in".
 */
internal class AppInAWindow(api: DesktopAppApi, width: Int = 900, height: Int = 3000, keeping: SignInKeeping = SignInKeeping.Never) {
    private val calls = mutableListOf<String>()
    private val parts = IdentityHashMap<Any, Any>()
    private var nowMs = 0L
    val api: DesktopAppApi = part(api) as DesktopAppApi
    val model = TrustModel(this.api, CoroutineScope(Dispatchers.Unconfined), { nowMs }, keeping).also { it.onSnapshot(this.api.snapshot) }
    val window = OnlyTellingWindow(width, height) { TrustApp(model, null, "log") }

    fun later(ms: Long) {
        nowMs += ms
    }

    /** How often the app called one of [names]. */
    fun count(vararg names: String): Int = calls.count { it in names }

    /** Where the one button that reads [name], or is named so, stands. */
    fun button(name: String, inTheDialog: Boolean = false): Rect = window.buttons(name, inTheDialog)
        .let { all -> assertNotNull(all.singleOrNull(), "rig: one button is named \"$name\", not ${all.size}: ${window.lines()}") }

    /** A click on that button, long after it came up. */
    fun clicks(name: String, inTheDialog: Boolean = false) {
        later(5_000)
        window.clicksAt(button(name, inTheDialog).center)
        later(5_000)
    }

    /** A click on that button, now: the clock stands still. */
    fun clicksNow(name: String, inTheDialog: Boolean = false) = window.clicksAt(button(name, inTheDialog).center)

    private fun part(of: Any): Any = parts.getOrPut(of) {
        val types = generateSequence<Class<*>>(of.javaClass) { it.superclass }.flatMap { it.interfaces.asSequence() }.toSet()
        Proxy.newProxyInstance(of.javaClass.classLoader, types.toTypedArray()) { proxy, method, args ->
            when {
                method.declaringClass != Any::class.java -> answered(of, method, args)
                method.name == "equals" -> proxy === args[0]
                method.name == "hashCode" -> System.identityHashCode(proxy)
                else -> "$of, counted"
            }
        }
    }

    private fun answered(of: Any, method: Method, args: Array<Any?>?): Any? {
        calls += method.name
        val answer = try {
            method.invoke(of, *(args ?: emptyArray()))
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
        return if (answer != null && method.returnType.isInterface && method.returnType.name.startsWith("io.silencelen.andvari.core.app.")) part(answer) else answer
    }
}
