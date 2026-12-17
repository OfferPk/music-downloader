package com.offerpk.musicdownloader

import android.content.Context
import androidx.annotation.StringRes

/**
 * A user-facing message that pure logic (stream recovery, update
 * verdicts, integrity checks) can return without a Context: the
 * string-resource id plus its format arguments. The ViewModel or
 * engine that owns a Context resolves it with [resolve], so the
 * wording always comes from strings.xml in the phone language
 * (English / Urdu) instead of a hardcoded literal.
 */
data class LocalizedMessage(
    @StringRes val resId: Int,
    val args: List<Any> = emptyList(),
) {
    fun resolve(context: Context): String =
        if (args.isEmpty()) {
            context.getString(resId)
        } else {
            context.getString(resId, *args.toTypedArray())
        }
}
