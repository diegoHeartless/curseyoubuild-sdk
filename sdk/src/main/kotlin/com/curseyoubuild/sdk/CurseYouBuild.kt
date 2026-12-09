package com.curseyoubuild.sdk

import android.content.Context
import android.content.Intent
import com.curseyoubuild.protocol.CybProtocol
import com.curseyoubuild.sdk.internal.CybRuntime

/**
 * Public entry point of the verification SDK.
 *
 * The SDK normally installs itself: a `ContentProvider` in the library manifest runs before
 * `Application.onCreate`, so a `debugImplementation` dependency is enough. Call [install] explicitly
 * when you disabled that provider or want non-default [CybConfig].
 *
 * Everything is debug-only — [install] refuses to start in a non-debuggable build, so the debug
 * server can never be reached in a release APK.
 */
object CurseYouBuild {

    /** Broadcast action the pairing screen responds to; also declared in `<queries>`. */
    const val ACTION_PAIR: String = CybProtocol.ACTION_PAIR

    /**
     * Starts the debug server.
     *
     * @return true when the server is listening (or was already running).
     */
    @JvmStatic
    @JvmOverloads
    fun install(context: Context, config: CybConfig = CybConfig()): Boolean =
        CybRuntime.install(context, config) != null

    @JvmStatic
    fun uninstall() = CybRuntime.uninstall()

    @JvmStatic
    fun isRunning(): Boolean = CybRuntime.installation()?.isRunning() == true

    /** Bound port, or 0 when the server is not running. */
    @JvmStatic
    fun port(): Int = CybRuntime.installation()?.boundPort ?: 0

    /** Base URL of the debug server, e.g. `http://127.0.0.1:8765`; null when not running. */
    @JvmStatic
    fun endpoint(): String? = port().takeIf { it > 0 }?.let { "http://${CybProtocol.LOOPBACK_HOST}:$it" }

    @JvmStatic
    fun isPaired(): Boolean = CybRuntime.installation()?.tokens?.isPaired() == true

    /** Current pairing PIN, rotating it when expired; null when the SDK is not running. */
    @JvmStatic
    fun pairingCode(): String? = CybRuntime.installation()?.pairing?.currentOrRotate()

    /** Opens the pairing screen, which shows package name, port and the PIN. */
    @JvmStatic
    fun openPairingScreen(context: Context) {
        val intent = Intent(context, CybPairingActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}
