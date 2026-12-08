package com.discord.views.premium

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.FrameLayout
import com.discord.R

/** Retained for layout inflation in `widget_settings_gifting.xml`; Google Play Billing was removed. */
class GiftSelectView(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs, 0) {
    init {
        val view = LayoutInflater.from(context)
            .inflate(R.layout.widget_choose_plan_adapter_plan_item, this, false)
        addView(view)
    }
}
