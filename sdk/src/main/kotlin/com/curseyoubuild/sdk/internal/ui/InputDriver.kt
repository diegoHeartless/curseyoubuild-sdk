package com.curseyoubuild.sdk.internal.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybToolException

/** Synthesizes touch, text and key input. Every method must run on the main thread. */
internal object InputDriver {

    fun tap(activity: Activity, x: Float, y: Float, longPress: Boolean, durationMs: Long) {
        val downTime = SystemClock.uptimeMillis()
        val down = motionEvent(downTime, downTime, MotionEvent.ACTION_DOWN, x, y)
        if (!activity.dispatchTouchEvent(down)) {
            // The activity did not consume the event; deliver it to the decor view directly so taps
            // still reach dialogs and overlays that sit above the content view.
            activity.window?.decorView?.dispatchTouchEvent(down)
        }
        if (longPress) {
            Thread.sleep(durationMs.coerceIn(100, 10000))
            val move = motionEvent(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, x, y)
            activity.dispatchTouchEvent(move)
        }
        val up = motionEvent(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y)
        if (!activity.dispatchTouchEvent(up)) {
            activity.window?.decorView?.dispatchTouchEvent(up)
        }
    }

    fun tapView(activity: Activity, view: View, longPress: Boolean, durationMs: Long) {
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        val x = location[0] + view.width / 2f
        val y = location[1] + view.height / 2f
        tap(activity, x, y, longPress, durationMs)
    }

    fun typeText(
        activity: Activity,
        focused: View?,
        text: String,
        clear: Boolean,
        submit: Boolean,
    ): String {
        val target = focused ?: activity.window?.decorView?.findFocus()
        if (target is TextView) {
            if (clear) target.setText("")
            target.append(text)
            if (submit) {
                target.onEditorAction(EditorInfo.IME_ACTION_DONE)
            }
            revealKeyboard(activity, target)
            return "textview"
        }

        val connection = target?.onCreateInputConnection(EditorInfo())
            ?: throw CybToolException(
                CybError.NOT_SUPPORTED,
                "no focused input field; tap the field first or pass a selector",
            )

        if (clear) {
            connection.deleteSurroundingText(10_000, 10_000)
        }
        if (!connection.commitText(text, 1)) {
            throw CybToolException(CybError.TOOL_FAILED, "the input connection rejected the text")
        }
        if (submit) {
            connection.performEditorAction(EditorInfo.IME_ACTION_DONE)
        }
        revealKeyboard(activity, target)
        return "input_connection"
    }

    fun pressKey(activity: Activity, key: String) {
        when (key.lowercase()) {
            "back" -> {
                if (!activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)) ||
                    !activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
                ) {
                    activity.onBackPressed()
                }
            }

            "home" -> {
                val intent = Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                activity.startActivity(intent)
            }

            "recents" -> dispatchKey(activity, KeyEvent.KEYCODE_APP_SWITCH)
            "enter" -> dispatchKey(activity, KeyEvent.KEYCODE_ENTER)
            "tab" -> dispatchKey(activity, KeyEvent.KEYCODE_TAB)
            "escape" -> dispatchKey(activity, KeyEvent.KEYCODE_ESCAPE)
            "delete" -> dispatchKey(activity, KeyEvent.KEYCODE_DEL)
            else -> throw CybToolException(
                CybError.INVALID_ARGS,
                "unknown key '$key'; expected one of back, home, recents, enter, tab, escape, delete",
            )
        }
    }

    private fun dispatchKey(activity: Activity, keyCode: Int) {
        val down = KeyEvent(KeyEvent.ACTION_DOWN, keyCode)
        val up = KeyEvent(KeyEvent.ACTION_UP, keyCode)
        val handled = activity.dispatchKeyEvent(down) || activity.window?.decorView?.dispatchKeyEvent(down) == true
        activity.dispatchKeyEvent(up)
        if (!handled) {
            // Not a failure: the system may handle the key (home, recents) outside the activity.
            return
        }
    }

    private fun revealKeyboard(activity: Activity, view: View?) {
        val immutable = view ?: return
        val manager = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        runCatching { manager?.showSoftInput(immutable, InputMethodManager.SHOW_IMPLICIT) }
    }

    private fun motionEvent(downTime: Long, eventTime: Long, action: Int, x: Float, y: Float): MotionEvent =
        MotionEvent.obtain(downTime, eventTime, action, x, y, 0)
}
