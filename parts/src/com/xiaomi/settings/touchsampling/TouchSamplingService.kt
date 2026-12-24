/*
 * Copyright (C) 2025 The LineageOS Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.xiaomi.settings.touchsampling

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.preference.PreferenceManager
import com.xiaomi.settings.gamebar.ForegroundAppDetector
import vendor.xiaomi.hw.touchfeature.ITouchFeature

class TouchSamplingService : Service() {

    private var mTouchFeature: ITouchFeature? = null
    private var mScreenUnlockReceiver: BroadcastReceiver? = null
    private var mPreferenceChangeListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var mDefaultPreferenceChangeListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var mHandler: Handler? = null
    private var mLastAppliedState = -1

    private val pollRunnable = object : Runnable {
        override fun run() {
            val keepPolling = try {
                checkAndApplyPerAppState()
            } catch (e: Exception) {
                Log.e(TAG, "Error during per-app check", e)
                true
            }
            if (keepPolling) {
                mHandler?.postDelayed(this, POLL_INTERVAL_MS)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "TouchSamplingService started")

        mHandler = Handler(Looper.getMainLooper())

        // Initialize the touchfeature
        initTouchFeature()

        // Initialize and register the broadcast receiver
        registerScreenUnlockReceiver()

        // Initialize and register the SharedPreferences listeners
        registerPreferenceChangeListeners()

        // Apply the current state and start polling only if per-app mode needs it
        refreshState()
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (DEBUG) Log.d(TAG, "onStartCommand")
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        Log.d(TAG, "TouchSamplingService stopped")

        // Unregister the broadcast receiver
        if (mScreenUnlockReceiver != null) {
            unregisterReceiver(mScreenUnlockReceiver)
        }

        // Unregister the SharedPreferences change listeners
        val sharedPref = getSharedPreferences(
            TouchSamplingSettingsFragment.SHAREDHTSR, Context.MODE_PRIVATE
        )
        if (mPreferenceChangeListener != null) {
            sharedPref.unregisterOnSharedPreferenceChangeListener(mPreferenceChangeListener)
        }
        if (mDefaultPreferenceChangeListener != null) {
            PreferenceManager.getDefaultSharedPreferences(this)
                .unregisterOnSharedPreferenceChangeListener(mDefaultPreferenceChangeListener)
        }

        // Stop the polling handler
        if (mHandler != null) {
            mHandler!!.removeCallbacksAndMessages(null)
            mHandler = null
        }

        applyTouchSamplingRate(0)
    }

    override fun onBind(intent: Intent): IBinder? {
        return null
    }

    private fun initTouchFeature() {
        try {
            val name = "default"
            val fqName = ITouchFeature.DESCRIPTOR + "/" + name
            val binder = android.os.Binder.allowBlocking(
                android.os.ServiceManager.waitForDeclaredService(fqName)
            )
            mTouchFeature = ITouchFeature.Stub.asInterface(binder)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize ITouchFeature", e)
        }
    }

    /**
     * Registers a BroadcastReceiver to handle screen unlock and screen on events.
     */
    private fun registerScreenUnlockReceiver() {
        mScreenUnlockReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (Intent.ACTION_USER_PRESENT == intent.action || Intent.ACTION_SCREEN_ON == intent.action) {
                    Log.d(TAG, "Screen turned on or device unlocked. Reapplying touch sampling rate.")
                    // Drop the dedup state so the modes are actually written again,
                    // touch modes may have been reset across suspend/resume.
                    mLastAppliedState = -1
                    refreshState()
                }
            }
        }

        val filter = IntentFilter()
        filter.addAction(Intent.ACTION_USER_PRESENT)
        filter.addAction(Intent.ACTION_SCREEN_ON)
        registerReceiver(mScreenUnlockReceiver, filter)
    }

    /**
     * Registers listeners so changing the global toggle or per-app settings
     * immediately updates the applied mode and polling state.
     */
    private fun registerPreferenceChangeListeners() {
        val sharedPref = getSharedPreferences(
            TouchSamplingSettingsFragment.SHAREDHTSR, Context.MODE_PRIVATE
        )

        mPreferenceChangeListener =
            SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (TouchSamplingSettingsFragment.HTSR_STATE == key) {
                    Log.d(TAG, "Touch sampling preference changed. Refreshing state.")
                    refreshState()
                }
            }
        sharedPref.registerOnSharedPreferenceChangeListener(mPreferenceChangeListener)

        val defaultPref = PreferenceManager.getDefaultSharedPreferences(this)
        mDefaultPreferenceChangeListener =
            SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (TouchSamplingSettingsFragment.HTSR_AUTO_ENABLE_KEY == key ||
                    TouchSamplingSettingsFragment.HTSR_APPS_PREF == key
                ) {
                    Log.d(TAG, "Per-app touch sampling preference changed. Refreshing state.")
                    refreshState()
                }
            }
        defaultPref.registerOnSharedPreferenceChangeListener(mDefaultPreferenceChangeListener)
    }

    /**
     * Applies the requested touch mode through Xiaomi's ITouchFeature service.
     *
     * @param state 1 to enable high touch sampling rate, 0 to disable it.
     */
    private fun applyTouchSamplingRate(state: Int) {
        try {
            // Avoid reapplying the same state repeatedly
            if (mLastAppliedState == state) return

            if (mTouchFeature == null) {
                initTouchFeature()
            }
            val touchFeature = mTouchFeature ?: return

            if (state == 1) {
                touchFeature.setTouchMode(0, TOUCH_GAME_MODE, 1)
                touchFeature.setTouchMode(0, TOUCH_SUPER_REPORT, 1)
            } else {
                touchFeature.setTouchMode(0, TOUCH_SUPER_REPORT, 0)
                touchFeature.setTouchMode(0, TOUCH_GAME_MODE, 0)
            }
            mLastAppliedState = state
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set touch sampling state", e)
        }
    }

    /**
     * Re-reads the current preferences, applies the resulting mode immediately,
     * and schedules foreground polling only while per-app auto-enable is active.
     */
    private fun refreshState() {
        val needsPolling = try {
            checkAndApplyPerAppState()
        } catch (e: Exception) {
            Log.e(TAG, "Error while refreshing touch sampling state", e)
            true
        }
        mHandler?.removeCallbacks(pollRunnable)
        if (needsPolling) {
            mHandler?.postDelayed(pollRunnable, POLL_INTERVAL_MS)
        }
    }

    private fun checkAndApplyPerAppState(): Boolean {
        // Global setting takes precedence
        val sharedGlobal = getSharedPreferences(
            TouchSamplingSettingsFragment.SHAREDHTSR, Context.MODE_PRIVATE
        )
        val globalEnabled = sharedGlobal.getBoolean(TouchSamplingSettingsFragment.HTSR_STATE, false)
        if (globalEnabled) {
            applyTouchSamplingRate(1)
            return false
        }

        // Check per-app auto-enable
        val defaultPref = PreferenceManager.getDefaultSharedPreferences(this)
        val autoEnable = defaultPref.getBoolean(TouchSamplingSettingsFragment.HTSR_AUTO_ENABLE_KEY, false)
        if (!autoEnable) {
            applyTouchSamplingRate(0)
            return false
        }

        val autoApps = defaultPref.getStringSet(TouchSamplingSettingsFragment.HTSR_APPS_PREF, HashSet()) ?: HashSet()
        if (autoApps.isEmpty()) {
            applyTouchSamplingRate(0)
            return false
        }

        val foreground = ForegroundAppDetector.getForegroundPackageName(this)
        val enable = autoApps.contains(foreground)
        applyTouchSamplingRate(if (enable) 1 else 0)
        return true
    }

    companion object {
        private const val TAG = "TouchSamplingService"
        private val DEBUG = Log.isLoggable(TAG, Log.DEBUG)
        private const val POLL_INTERVAL_MS = 1000L
        private const val TOUCH_GAME_MODE = 0
        private const val TOUCH_SUPER_REPORT = 202
    }
}
