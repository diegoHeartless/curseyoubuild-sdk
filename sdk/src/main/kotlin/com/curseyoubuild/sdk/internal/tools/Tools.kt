package com.curseyoubuild.sdk.internal.tools

import android.app.Activity
import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybToolException
import com.curseyoubuild.sdk.internal.CybInstallation

/** Helpers shared by the tool groups. */
internal object Tools {

    fun requireActivity(installation: CybInstallation): Activity =
        installation.activities.currentActivity() ?: throw CybToolException(
            CybError.NO_ACTIVITY,
            "no activity is showing; bring the app to the foreground (for example `input.key: home` is the opposite of what you want)",
        )

    fun mapOfPairs(pairs: List<Pair<String, Any?>>): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>(pairs.size)
        pairs.forEach { map[it.first] = it.second }
        return map
    }
}
