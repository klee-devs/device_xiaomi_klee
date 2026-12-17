/*
 * Copyright (C) 2023-2026 Paranoid Android
 *
 * SPDX-License-Identifier: Apache-2.0
 */

package com.xiaomi.settings.battery

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.widget.Toast
import androidx.preference.Preference
import com.android.settingslib.widget.SliderPreference
import com.android.settingslib.widget.MainSwitchPreference
import com.android.settingslib.widget.SettingsBasePreferenceFragment
import com.xiaomi.settings.R

class ChargingControlFragment : SettingsBasePreferenceFragment(),
    Preference.OnPreferenceChangeListener {

    private var mBypassSwitch: MainSwitchPreference? = null
    private var mLimitPref: SliderPreference? = null
    private var mStartLimitPref: SliderPreference? = null
    private var mMasterSwitch: MainSwitchPreference? = null
    private var mBatteryReceiverRegistered = false

    private val mBatteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (Intent.ACTION_BATTERY_CHANGED == intent.action) {
                updateChargerState(intent)
            }
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.charging_control_settings, rootKey)

        mBypassSwitch = findPreference<MainSwitchPreference>(BatteryUtils.PREF_BYPASS_CHARGING)?.apply {
            onPreferenceChangeListener = this@ChargingControlFragment
        }

        mLimitPref = findPreference<SliderPreference>(BatteryUtils.PREF_CHARGING_LIMIT)?.apply {
            sliderIncrement = 5
            setTickVisible(true)
            onPreferenceChangeListener = this@ChargingControlFragment
            updateSummary(value)
        }

        mStartLimitPref = findPreference<SliderPreference>(
            BatteryUtils.PREF_CHARGING_START_LIMIT
        )?.apply {
            sliderIncrement = 5
            setTickVisible(true)
            onPreferenceChangeListener = this@ChargingControlFragment
            updateStartSummary(value)
        }

        mMasterSwitch = findPreference<MainSwitchPreference>(BatteryUtils.PREF_CHARGING_CTRL)?.apply {
            onPreferenceChangeListener = this@ChargingControlFragment
        }

        updateLimitAvailability()
    }

    override fun onResume() {
        super.onResume()
        val context = requireContext()
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        updateChargerState(context.registerReceiver(null, filter))
        if (!mBatteryReceiverRegistered) {
            context.registerReceiver(mBatteryReceiver, filter)
            mBatteryReceiverRegistered = true
        }
    }

    override fun onPause() {
        unregisterBatteryReceiver()
        super.onPause()
    }

    override fun onPreferenceChange(preference: Preference, newValue: Any): Boolean {
        var stopAt = mLimitPref?.value ?: BatteryUtils.DEFAULT_CHARGING_LIMIT
        var startAt = mStartLimitPref?.value ?: BatteryUtils.DEFAULT_CHARGING_START_LIMIT
        var thresholdChanged = false

        if (preference == mLimitPref) {
            stopAt = newValue as Int
            thresholdChanged = true
        } else if (preference == mStartLimitPref) {
            startAt = newValue as Int
            thresholdChanged = true
        }

        if (thresholdChanged && startAt >= stopAt) {
            Toast.makeText(
                requireContext(),
                R.string.charging_threshold_error,
                Toast.LENGTH_SHORT
            ).show()
            return false
        }

        if (preference == mLimitPref) {
            updateSummary(stopAt)
        } else if (preference == mStartLimitPref) {
            updateStartSummary(startAt)
        }

        val bypassEnabled = if (preference == mBypassSwitch) {
            newValue as Boolean
        } else {
            mBypassSwitch?.isChecked ?: false
        }
        val limitEnabled = if (preference == mMasterSwitch) {
            newValue as Boolean
        } else {
            mMasterSwitch?.isChecked ?: false
        }
        updateLimitAvailability(bypassEnabled)

        // Let the preference framework persist the new values before the service reads them.
        view?.post {
            context?.let { currentContext ->
                currentContext.startService(
                    Intent(currentContext, ChargingLimitService::class.java).apply {
                        putExtra(ChargingLimitService.EXTRA_BYPASS_ENABLED, bypassEnabled)
                        putExtra(ChargingLimitService.EXTRA_LIMIT_ENABLED, limitEnabled)
                        putExtra(ChargingLimitService.EXTRA_LIMIT, stopAt)
                    }
                )
            }
        }
        return true
    }

    private fun updateChargerState(intent: Intent?) {
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)?.let { it != 0 } ?: false
        mBypassSwitch?.isEnabled = plugged
        if (!plugged && mBypassSwitch?.isChecked == true) {
            mBypassSwitch?.isChecked = false
            context?.let { currentContext ->
                currentContext.startService(
                    Intent(currentContext, ChargingLimitService::class.java).apply {
                        putExtra(ChargingLimitService.EXTRA_BYPASS_ENABLED, false)
                    }
                )
            }
        }
        updateLimitAvailability()
    }

    private fun updateLimitAvailability(
        bypassEnabled: Boolean = mBypassSwitch?.isChecked ?: false
    ) {
        mMasterSwitch?.isEnabled = !bypassEnabled
    }

    private fun unregisterBatteryReceiver() {
        if (mBatteryReceiverRegistered) {
            context?.unregisterReceiver(mBatteryReceiver)
            mBatteryReceiverRegistered = false
        }
    }

    private fun updateSummary(value: Int) {
        mLimitPref?.summary = getString(R.string.charging_limit_summary, value)
    }

    private fun updateStartSummary(value: Int) {
        mStartLimitPref?.summary = getString(R.string.charging_start_limit_summary, value)
    }

    override fun onDestroyView() {
        unregisterBatteryReceiver()
        mBypassSwitch?.onPreferenceChangeListener = null
        mLimitPref?.onPreferenceChangeListener = null
        mStartLimitPref?.onPreferenceChangeListener = null
        mMasterSwitch?.onPreferenceChangeListener = null
        mBypassSwitch = null
        mLimitPref = null
        mStartLimitPref = null
        mMasterSwitch = null
        super.onDestroyView()
    }
}
