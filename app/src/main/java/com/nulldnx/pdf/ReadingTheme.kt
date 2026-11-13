package com.nulldnx.pdf

import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter

enum class ReadingTheme(val displayName: String) {
    ORIGINAL("Original"),
    INVERT_NIGHT("Noche (Invertido)"),
    SEPIA("Sepia Cálido");

    fun getColorFilter(): ColorFilter? {
        return when (this) {
            ORIGINAL -> null
            INVERT_NIGHT -> {
                val invertMatrix = ColorMatrix(
                    floatArrayOf(
                        -1.0f,  0.0f,  0.0f, 0.0f, 255.0f,
                         0.0f, -1.0f,  0.0f, 0.0f, 255.0f,
                         0.0f,  0.0f, -1.0f, 0.0f, 255.0f,
                         0.0f,  0.0f,  0.0f, 1.0f,   0.0f
                    )
                )
                ColorMatrixColorFilter(invertMatrix)
            }
            SEPIA -> {
                // Warm paper sepia matrix
                val sepiaMatrix = ColorMatrix(
                    floatArrayOf(
                        0.393f * 1.1f, 0.769f, 0.189f, 0.0f, 20.0f,
                        0.349f * 1.05f, 0.686f, 0.168f, 0.0f, 10.0f,
                        0.272f * 0.9f, 0.534f, 0.131f, 0.0f, -10.0f,
                        0.0f,          0.0f,   0.0f,   1.0f,   0.0f
                    )
                )
                ColorMatrixColorFilter(sepiaMatrix)
            }
        }
    }

    fun next(): ReadingTheme {
        val values = entries
        val nextIdx = (ordinal + 1) % values.size
        return values[nextIdx]
    }
}
