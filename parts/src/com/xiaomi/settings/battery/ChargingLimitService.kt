/*
 * Copyright (C) 2023-2026 Paranoid Android
 *
 * SPDX-License-Identifier: Apache-2.0
 */

package com.xiaomi.settings.battery

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.IBinder
import androidx.preference.PreferenceManager

class ChargingLimitService : Service() {
    private var mReceiverRegistered = false
    private var lastBypassState: Boolean? = null

    private val mBatteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (Intent.ACTION_BATTERY_CHANGED == intent.action) {
                updateChargingState(context.createDeviceProtectedStorageContext(), intent)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val appContext = applicationContext
        val storageContext = appContext.createDeviceProtectedStorageContext()
        val prefs = PreferenceManager.getDefaultSharedPreferences(storageContext)
        if (intent?.hasExtra(EXTRA_BYPASS_ENABLED) == true) {
            prefs.edit()
                .putBoolean(
                    BatteryUtils.PREF_BYPASS_CHARGING,
                    intent.getBooleanExtra(EXTRA_BYPASS_ENABLED, false)
                )
                .putBoolean(
                    BatteryUtils.PREF_CHARGING_CTRL,
                    intent.getBooleanExtra(EXTRA_LIMIT_ENABLED, false)
                )
                .putInt(
                    BatteryUtils.PREF_CHARGING_LIMIT,
                    intent.getIntExtra(EXTRA_LIMIT, BatteryUtils.DEFAULT_CHARGING_LIMIT)
                )
                .apply()
        }

        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val batteryStatus = appContext.registerReceiver(null, filter)
        updateChargingState(storageContext, batteryStatus)

        if (!mReceiverRegistered) {
            appContext.registerReceiver(mBatteryReceiver, filter)
            mReceiverRegistered = true
        }
        return START_STICKY
    }

    private fun updateChargingState(context: Context, intent: Intent?) {
        intent ?: return
        val storageContext = context.createDeviceProtectedStorageContext()
        val prefs = PreferenceManager.getDefaultSharedPreferences(storageContext)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val bypassRequested = prefs.getBoolean(BatteryUtils.PREF_BYPASS_CHARGING, false)
        val effectiveBypass = bypassRequested && plugged

        if (bypassRequested && !plugged) {
            prefs.edit().putBoolean(BatteryUtils.PREF_BYPASS_CHARGING, false).apply()
        }

        if (lastBypassState != effectiveBypass &&
            BatteryUtils.setSmartChargeMode(
                effectiveBypass,
                false,
                BatteryUtils.DEFAULT_CHARGING_LIMIT
            )
        ) {
            lastBypassState = effectiveBypass
        }

        if (effectiveBypass) {
            if (prefs.getBoolean(BatteryUtils.PREF_CHARGING_SUSPENDED, false)) {
                prefs.edit().putBoolean(BatteryUtils.PREF_CHARGING_SUSPENDED, false).apply()
            }
            BatteryUtils.setChargingSuspendAsync(false)
            return
        }

        val isEnabled = prefs.getBoolean(BatteryUtils.PREF_CHARGING_CTRL, false)

        if (!isEnabled) {
            if (prefs.getBoolean(BatteryUtils.PREF_CHARGING_SUSPENDED, false)) {
                prefs.edit().putBoolean(BatteryUtils.PREF_CHARGING_SUSPENDED, false).apply()
            }
            BatteryUtils.setChargingSuspendAsync(false)
            return
        }

        val stopAt = prefs.getInt(
            BatteryUtils.PREF_CHARGING_LIMIT,
            BatteryUtils.DEFAULT_CHARGING_LIMIT
        )
        val startAt = prefs.getInt(
            BatteryUtils.PREF_CHARGING_START_LIMIT,
            BatteryUtils.DEFAULT_CHARGING_START_LIMIT
        )
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        if (level >= 0) {
            val hasSuspendedState = prefs.contains(BatteryUtils.PREF_CHARGING_SUSPENDED)
            val wasSuspended = if (hasSuspendedState) {
                prefs.getBoolean(BatteryUtils.PREF_CHARGING_SUSPENDED, false)
            } else {
                BatteryUtils.isChargingSuspended()
            }
            val shouldSuspend = BatteryUtils.shouldSuspendCharging(
                isEnabled,
                level,
                stopAt,
                startAt,
                wasSuspended
            )
            if (!hasSuspendedState || shouldSuspend != wasSuspended) {
                prefs.edit().putBoolean(BatteryUtils.PREF_CHARGING_SUSPENDED, shouldSuspend).apply()
            }
            BatteryUtils.setChargingSuspendAsync(shouldSuspend)
        }
    }

    override fun onDestroy() {
        if (mReceiverRegistered) {
            applicationContext.unregisterReceiver(mBatteryReceiver)
            mReceiverRegistered = false
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val EXTRA_BYPASS_ENABLED = "com.xiaomi.settings.extra.BYPASS_ENABLED"
        const val EXTRA_LIMIT_ENABLED = "com.xiaomi.settings.extra.LIMIT_ENABLED"
        const val EXTRA_LIMIT = "com.xiaomi.settings.extra.CHARGING_LIMIT"
    }
}
