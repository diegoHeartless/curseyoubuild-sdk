package com.curseyoubuild.sdk.internal

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.lang.ref.WeakReference

/**
 * Tracks which activity is in front, so `app.state` can name the current screen without screenshotting.
 *
 * Keeps only weak references: the SDK must never leak an activity that the system destroyed.
 */
internal class ActivityTracker : Application.ActivityLifecycleCallbacks {

    private val lock = Any()
    private var resumed: WeakReference<Activity>? = null
    private var created: WeakReference<Activity>? = null
    private var resumedName: String? = null
    private var createdName: String? = null
    private var resumedCount = 0
    private var lastTransitionAtMs = 0L
    private val history = ArrayDeque<String>()

    fun register(application: Application) {
        application.registerActivityLifecycleCallbacks(this)
    }

    fun currentActivity(): Activity? = synchronized(lock) { resumed?.get() ?: created?.get() }

    fun currentScreen(): String? = synchronized(lock) { resumedName ?: createdName }

    fun isForeground(): Boolean = synchronized(lock) { resumedCount > 0 }

    fun lastTransitionMs(): Long = synchronized(lock) { lastTransitionAtMs }

    fun history(limit: Int = 10): List<String> = synchronized(lock) {
        history.toList().takeLast(limit.coerceAtLeast(0))
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        synchronized(lock) {
            created = WeakReference(activity)
            createdName = activity.javaClass.name
            lastTransitionAtMs = System.currentTimeMillis()
            push(activity.javaClass.name)
        }
    }

    override fun onActivityStarted(activity: Activity) = Unit

    override fun onActivityResumed(activity: Activity) {
        synchronized(lock) {
            resumed = WeakReference(activity)
            resumedName = activity.javaClass.name
            resumedCount += 1
            lastTransitionAtMs = System.currentTimeMillis()
            push(activity.javaClass.name)
        }
    }

    override fun onActivityPaused(activity: Activity) {
        synchronized(lock) {
            if (resumedName == activity.javaClass.name) resumed = null
            resumedCount = (resumedCount - 1).coerceAtLeast(0)
            lastTransitionAtMs = System.currentTimeMillis()
        }
    }

    override fun onActivityStopped(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) {
        synchronized(lock) {
            if (created?.get() === activity) {
                created = null
                createdName = null
            }
            if (resumed?.get() === activity) {
                resumed = null
                resumedName = null
            }
        }
    }

    private fun push(name: String) {
        if (history.lastOrNull() == name) return
        history.addLast(name)
        while (history.size > 20) history.removeFirst()
    }
}
