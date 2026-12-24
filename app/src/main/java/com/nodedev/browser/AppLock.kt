package com.nodedev.browser

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Hides the browser until the phone's owner confirms with a fingerprint, face or the phone's own PIN.
 * Nothing about the fingerprint or PIN ever reaches Neorbit: Android only answers yes or no.
 */
object AppLock {
    var locked by mutableStateOf(false); private set
    var privateLocked by mutableStateOf(false); private set
    /** Goes up each time something gets locked, so the question is asked once and not over and over. */
    var event by mutableIntStateOf(0); private set

    private var leftAt = 0L
    private var asking = false
    private var ownErrand = false

    val wanted get() = Prefs.lockApp || Profiles.current.guarded

    /** The app was fully closed before this. */
    fun coldStart() { if (wanted) { locked = true; event++ } }

    /** Neorbit is no longer on the screen. */
    fun left() { if (!asking && leftAt == 0L) leftAt = SystemClock.elapsedRealtime() }

    /** Neorbit itself opened another screen, such as the file picker. Coming straight back does not lock. */
    fun onErrand() { ownErrand = true }

    fun returned() {
        if (asking || leftAt == 0L) return
        val away = SystemClock.elapsedRealtime() - leftAt
        leftAt = 0
        val errand = ownErrand && away < 120_000
        ownErrand = false
        if (errand || away < Prefs.lockDelay * 1000L) return
        if (wanted && !locked) { locked = true; event++ }
        if (Prefs.lockPrivate && !privateLocked && Browser.tabs.any { it.isPrivate }) { privateLocked = true; event++ }
    }

    fun askStarted() { asking = true }
    fun askEnded(stillVisible: Boolean) { asking = false; if (!stillVisible) left() }

    fun unlocked() { locked = false; privateLocked = false }
    /** Behind the lock, another profile took the place of the locked one. It may have a lock of its own. */
    fun profileChanged() { if (locked) { if (wanted) event++ else unlocked() } }
    fun noPrivateTabs() { privateLocked = false }

    /** True when the page in front may not be shown. */
    fun hides(tab: Tab?) = locked || (privateLocked && tab?.isPrivate == true)
}
