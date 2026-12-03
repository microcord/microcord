package com.discord.widgets.user.usersheet

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import com.discord.R
import com.discord.databinding.UserProfileVoiceSettingsViewBinding
import kotlin.math.roundToInt

class UserProfileVoiceSettingsView(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    data class ViewState(
        val isMuted: Boolean,
        val isDeafened: Boolean?,
        val outputVolume: Float?,
    )

    private val binding = UserProfileVoiceSettingsViewBinding.inflate(LayoutInflater.from(context), this, true)

    /**
     * Set while [updateView] applies state, so the switches do not report it back as a tap: a state
     * emitted just before a tap would otherwise toggle the mute straight back.
     */
    private var applyingState = false

    fun setOnMuteChecked(callback: (Boolean) -> Unit) {
        binding.userSheetMuted.setOnCheckedChangeListener { _, checked -> if (!applyingState) callback(checked) }
    }

    fun setOnDeafenChecked(callback: (Boolean) -> Unit) {
        binding.userSheetDeafen.setOnCheckedChangeListener { _, checked -> if (!applyingState) callback(checked) }
    }

    fun setOnVolumeChange(callback: (Float, Boolean) -> Unit) {
        binding.userSheetVolumeSlider.setOnVolumeChange(callback)
    }

    fun updateView(state: ViewState) {
        applyingState = true
        val volumeVisible = state.outputVolume != null
        binding.userSheetVolumeLabel.visibility = if (volumeVisible) View.VISIBLE else View.GONE
        binding.userSheetVolumeSlider.visibility = if (volumeVisible) View.VISIBLE else View.GONE
        binding.userSheetMuted.isChecked = state.isMuted
        binding.userSheetDeafen.visibility = if (state.isDeafened == null) View.GONE else View.VISIBLE
        binding.userSheetDeafen.isChecked = state.isDeafened ?: false
        binding.userSheetVolumeSlider.findViewById<android.widget.SeekBar>(R.id.volume_slider_seek_bar).progress =
            state.outputVolume?.roundToInt() ?: 0
        applyingState = false
    }
}
