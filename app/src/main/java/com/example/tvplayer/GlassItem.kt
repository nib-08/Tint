package com.example.tvplayer

import android.content.Context
import android.util.AttributeSet
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout

/**
 * A list row / grid tile with a frosted-glass background.
 * When the remote moves onto it, it grows a little and glows (cheap GPU animation).
 */
class GlassItem @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    companion object {
        /** Switched on/off from the Home settings. */
        var animations = true
        private val ease = DecelerateInterpolator()
    }

    init {
        outlineProvider = null   // no shadows = lighter on a weak TV
    }

    override fun setSelected(selected: Boolean) {
        val was = isSelected
        super.setSelected(selected)
        if (was == selected || !animations) return
        val s = if (selected) 1.05f else 1f
        animate()
            .scaleX(s)
            .scaleY(s)
            .translationZ(if (selected) 12f else 0f)   // keeps the grown tile on top of its neighbours
            .setDuration(150)
            .setInterpolator(ease)
            .start()
    }

    /** Called when the list re-uses this view for another movie. */
    fun reset() {
        animate().cancel()
        scaleX = 1f
        scaleY = 1f
        translationZ = 0f
        super.setSelected(false)
    }
}
