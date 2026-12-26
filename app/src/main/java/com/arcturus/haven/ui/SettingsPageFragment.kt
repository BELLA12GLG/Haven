package com.arcturus.haven.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.view.View
import androidx.preference.PreferenceFragmentCompat
import androidx.recyclerview.widget.RecyclerView
import com.arcturus.haven.R

abstract class SettingsPageFragment : PreferenceFragmentCompat() {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setDivider(null)
        val spacing = resources.getDimensionPixelSize(R.dimen.settings_page_spacing)
        val radius = resources.getDimension(R.dimen.settings_row_radius)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = requireContext().getColor(R.color.md_theme_surfaceContainer)
        }
        listView.setPaddingRelative(spacing, spacing / 2, spacing, spacing)
        listView.clipToPadding = false
        listView.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(outRect: Rect, child: View, parent: RecyclerView,
                                        state: RecyclerView.State) {
                // AndroidX marks preference categories as accessibility headings.
                val top = if (child.isAccessibilityHeading && parent.getChildAdapterPosition(child) > 0) {
                    spacing
                } else spacing / 4
                outRect.set(0, top, 0, spacing / 4)
            }

            override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
                for (index in 0 until parent.childCount) {
                    val child = parent.getChildAt(index)
                    if (child.isAccessibilityHeading) continue
                    val x = child.translationX
                    val y = child.translationY
                    canvas.drawRoundRect(child.left + x, child.top + y, child.right + x,
                        child.bottom + y, radius, radius, fill)
                }
            }
        })
    }
}
