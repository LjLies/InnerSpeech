// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.work

import android.content.Context
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * How hot the phone is, as Android tells every app from Android 10 on (docs/design.md, "A hot phone").
 * Android slows the processor down by then, and the models, which keep it busy, add to the heat.
 */
object Heat {
    /** Android's levels, in its order. Older phones, and those that don't say, stay at [NONE]. */
    enum class Level {
        NONE, LIGHT, MODERATE, SEVERE, CRITICAL, EMERGENCY, SHUTDOWN;

        /** What can wait should, and the user be told why it takes longer. */
        val hot: Boolean get() = this >= SEVERE
    }

    private val _level = MutableStateFlow(Level.NONE)
    val level: StateFlow<Level> = _level.asStateFlow()
    val now: Level get() = _level.value

    /** Follows it from now on; once, when the app starts. */
    fun init(context: Context) {
        if (Build.VERSION.SDK_INT < 29) return
        val power = context.getSystemService(PowerManager::class.java) ?: return
        // Some phones' makers left it out
        runCatching { power.addThermalStatusListener { set(it) } }
    }

    /** [status]: one of PowerManager's THERMAL_STATUS values. */
    internal fun set(status: Int) {
        _level.value = Level.entries[status.coerceIn(0, Level.entries.lastIndex)]
    }
}
