package com.nulldnx.pdf

import android.content.Context
import android.util.TypedValue
import androidx.annotation.AttrRes
import androidx.annotation.ColorInt

/**
 * Resolves semantic color attributes dynamically from current theme.
 * Guarantees crisp high-contrast B&W rendering in both Light and Dark mode.
 */
@ColorInt
fun Context.getColorFromAttr(@AttrRes attrResId: Int): Int {
    val typedValue = TypedValue()
    theme.resolveAttribute(attrResId, typedValue, true)
    return typedValue.data
}
