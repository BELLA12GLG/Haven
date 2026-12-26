package com.arcturus.haven.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.View
import androidx.preference.PreferenceFragmentCompat
import androidx.recyclerview.widget.RecyclerView
import com.arcturus.haven.R

abstract class SettingsPageFragment : PreferenceFragmentCompat() {
    protected open val highlightFirstPreference = false

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setDivider(null)
        val spacing = resources.getDimensionPixelSize(R.dimen.settings_page_spacing)
        val radius = resources.getDimension(R.dimen.settings_row_radius)
        val gap = resources.getDimensionPixelSize(R.dimen.settings_group_row_gap)
        val neutral = requireContext().getColor(R.color.md_theme_surfaceContainer)
        val accent = requireContext().getColor(R.color.md_theme_primaryContainer)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val outline = Path()
        val bounds = RectF()
        val radii = FloatArray(8)
        listView.setPaddingRelative(spacing, spacing / 2, spacing, spacing)
        listView.clipToPadding = false
        listView.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(outRect: Rect, child: View, parent: RecyclerView,
                                        state: RecyclerView.State) {
                val section = child.isAccessibilityHeading && parent.getChildAdapterPosition(child) > 0
                outRect.set(0, if (section) spacing else 0, 0, gap)
            }

            override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
                for (index in 0 until parent.childCount) {
                    val child = parent.getChildAt(index)
                    val position = parent.getChildAdapterPosition(child)
                    if (child.isAccessibilityHeading || position == RecyclerView.NO_POSITION) continue
                    val previous = parent.findViewHolderForAdapterPosition(position - 1)?.itemView
                    val next = parent.findViewHolderForAdapterPosition(position + 1)?.itemView
                    val hero = highlightFirstPreference && position == 0
                    val first = hero || position == 0 || previous?.isAccessibilityHeading == true
                    val last = hero || position == state.itemCount - 1 || next?.isAccessibilityHeading == true
                    radii.fill(if (first) radius else gap.toFloat(), 0, 4)
                    radii.fill(if (last) radius else gap.toFloat(), 4, 8)
                    bounds.set(child.left + child.translationX, child.top + child.translationY,
                        child.right + child.translationX, child.bottom + child.translationY)
                    outline.rewind()
                    outline.addRoundRect(bounds, radii, Path.Direction.CW)
                    paint.color = if (hero) accent else neutral
                    canvas.drawPath(outline, paint)
                }
            }
        })
    }
}
