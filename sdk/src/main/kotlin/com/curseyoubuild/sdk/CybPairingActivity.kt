package com.curseyoubuild.sdk

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.curseyoubuild.protocol.CybProtocol
import com.curseyoubuild.sdk.internal.CybInstallation
import com.curseyoubuild.sdk.internal.CybRuntime
import java.util.Locale

/**
 * Pairing screen: shows the port and, in PIN builds, the short-lived PIN the agent must present.
 *
 * The PIN never leaves the device through any channel other than this screen, which is what keeps
 * the loopback server safe on a shared network: an attacker would need to read this screen to pair.
 * In signature mode there is no PIN to show, so the screen lists the provisioned key ids instead.
 */
class CybPairingActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var introView: TextView
    private lateinit var pinView: TextView
    private lateinit var expiresView: TextView
    private lateinit var statusView: TextView
    private lateinit var newCodeButton: Button

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildContentView())
        refresh()
    }

    override fun onStart() {
        super.onStart()
        handler.post(ticker)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(ticker)
    }

    private fun buildContentView(): View {
        val padding = dp(24)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            setBackgroundColor(Color.WHITE)
        }

        root.addView(label("Curse You Build", 22f, Color.BLACK, bold = true))
        introView = label(
            "Debug tool access for this app. Share the code below only with the tool you are using " +
                "— it grants read access to the app state and the ability to drive the UI.",
            13f,
            Color.DKGRAY,
        )
        root.addView(introView)

        statusView = label("", 13f, Color.parseColor("#B00020"))
        root.addView(statusView)

        pinView = TextView(this).apply {
            textSize = 40f
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER_HORIZONTAL
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(0, dp(24), 0, dp(8))
            setTextIsSelectable(true)
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        root.addView(pinView)

        expiresView = label("", 14f, Color.DKGRAY)
        expiresView.gravity = Gravity.CENTER_HORIZONTAL
        root.addView(expiresView)

        root.addView(
            label(
                "Endpoint: ${endpointText()}",
                13f,
                Color.DKGRAY,
            ).apply { setPadding(0, dp(24), 0, 0) },
        )

        root.addView(
            label(
                "The server listens on 127.0.0.1 only. Each pairing issues a new token; " +
                    "rotate the code when you are done debugging.",
                12f,
                Color.GRAY,
            ).apply { setPadding(0, dp(8), 0, 0) },
        )

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(24), 0, 0)
        }
        newCodeButton = Button(this).apply {
            text = "New code"
            setOnClickListener {
                CybRuntime.installation()?.pairing?.rotate()
                refresh()
            }
        }
        buttons.addView(
            newCodeButton,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        buttons.addView(
            Button(this).apply {
                text = "Hide"
                setOnClickListener { finish() }
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        root.addView(buttons)

        return ScrollView(this).apply { addView(root) }
    }

    private fun refresh() {
        val installation = CybRuntime.installation()
        if (installation == null || !installation.isRunning()) {
            statusView.text = "The debug server is not running. Is this a debug build with the SDK installed?"
            pinView.text = "------"
            expiresView.text = ""
            return
        }

        if (installation.signatureMode) {
            refreshSignatureMode(installation)
            return
        }

        statusView.text = ""
        introView.text = "Debug tool access for this app. Share the code below only with the tool you " +
            "are using — it grants read access to the app state and the ability to drive the UI."
        newCodeButton.visibility = View.VISIBLE
        pinView.visibility = View.VISIBLE
        val pin = installation.pairing.currentOrRotate()
        pinView.text = if (pin.length == CybProtocol.PIN_LENGTH) {
            "${pin.take(3)} ${pin.drop(3)}"
        } else {
            pin
        }

        val remainingMs = installation.pairing.expiresInMs()
        expiresView.text = if (remainingMs <= 0) {
            "Code expired — press \"New code\""
        } else {
            String.format(Locale.US, "Valid for %d:%02d", remainingMs / 60_000, (remainingMs / 1000) % 60)
        }
    }

    /** Signature builds need no PIN: the caller proves itself with a key provisioned at build time. */
    private fun refreshSignatureMode(installation: CybInstallation) {
        statusView.text = ""
        introView.text = "Debug tool access for this app is guarded by app-signature keys. " +
            "There is no PIN: pair with a key whose id is listed below."
        pinView.visibility = View.GONE
        newCodeButton.visibility = View.GONE

        val keyIds = installation.allowList.keyIds()
        val pairedKey = installation.tokens.pairedKeyId()
        expiresView.text = buildString {
            append("Provisioned keys: ")
            append(if (keyIds.isEmpty()) "none" else keyIds.joinToString(", "))
            if (pairedKey != null) append("\nPaired key: ").append(pairedKey)
        }
    }

    private fun endpointText(): String {
        val installation = CybRuntime.installation() ?: return "not running"
        if (!installation.isRunning()) return "not running"
        return "http://${CybProtocol.LOOPBACK_HOST}:${installation.boundPort}"
    }

    private fun label(text: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(color)
            if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
        }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        resources.displayMetrics,
    ).toInt()
}
