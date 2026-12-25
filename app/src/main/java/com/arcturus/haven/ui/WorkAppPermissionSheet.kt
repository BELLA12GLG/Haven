package com.arcturus.haven.ui

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.arcturus.haven.R
import com.arcturus.haven.services.IHavenService
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import java.util.concurrent.Executors
import java.util.function.Consumer
import kotlin.math.roundToInt

internal object WorkAppPermissionSheet {
    private val worker = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val grantStates = intArrayOf(
        DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT,
        DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED,
        DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED,
    )

    @JvmStatic
    fun show(
        activity: Activity,
        service: IHavenService,
        packageName: String,
        appLabel: String,
        launch: Runnable,
        freezeLabel: Int,
        freeze: Runnable?,
        more: Consumer<View>?,
        onDismiss: Runnable?,
    ): BottomSheetDialog? {
        if (activity.isFinishing || activity.isDestroyed) {
            onDismiss?.run()
            return null
        }

        // The launcher uses an AppCompat theme, while the permission sheet shares the
        // isolation manager's Material theme and widgets.
        val dialog = BottomSheetDialog(ContextThemeWrapper(activity, R.style.AppTheme))
        fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()
        fun text(value: CharSequence, appearance: Int) = TextView(dialog.context).apply {
            this.text = value
            setTextAppearance(appearance)
        }

        val content = LinearLayout(dialog.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(16))
        }
        content.addView(text(appLabel, com.google.android.material.R.style.TextAppearance_Material3_TitleLarge))
        content.addView(text(activity.getString(R.string.work_policy_app_permissions),
            com.google.android.material.R.style.TextAppearance_Material3_BodyMedium))
        val actions = LinearLayout(dialog.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START
        }
        fun addAction(title: Int, action: (View) -> Unit) {
            val button = MaterialButton(dialog.context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
            button.setText(title)
            button.maxLines = 2
            button.setOnClickListener { action(it) }
            actions.addView(button, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginEnd = dp(4) })
        }
        addAction(R.string.launch) { dialog.dismiss(); launch.run() }
        if (freeze != null) addAction(freezeLabel) { dialog.dismiss(); freeze.run() }
        if (more != null) addAction(R.string.work_app_more) { more.accept(it) }
        content.addView(actions)

        val rows = LinearLayout(dialog.context).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(dialog.context).apply {
            addView(rows)
            isFillViewport = false
        }
        content.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val availableHeight = activity.findViewById<View>(android.R.id.content)?.height
            ?.takeIf { it > 0 } ?: activity.resources.displayMetrics.heightPixels
        // BottomSheetDialog attaches the content directly to its FrameLayout.
        dialog.setContentView(content, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, minOf(dp(520), (availableHeight * .75f).toInt()),
        ))
        dialog.setOnDismissListener { onDismiss?.run() }

        var busy = false
        fun render(response: Bundle?, change: (String, Int) -> Unit) {
            rows.removeAllViews()
            val names = response?.getStringArray("names").orEmpty()
            val labels = response?.getStringArray("labels").orEmpty()
            val states = response?.getIntArray("states") ?: intArrayOf()
            val granted = response?.getBooleanArray("granted") ?: booleanArrayOf()
            if (response == null || labels.size != names.size || states.size != names.size || granted.size != names.size) {
                rows.addView(text(activity.getString(R.string.work_service_unavailable),
                    com.google.android.material.R.style.TextAppearance_Material3_BodyMedium))
            } else if (names.isEmpty()) {
                rows.addView(text(activity.getString(R.string.work_policy_no_permissions),
                    com.google.android.material.R.style.TextAppearance_Material3_BodyMedium))
            } else {
                names.indices.forEach { index ->
                    val row = LinearLayout(dialog.context).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(5), 0, dp(5))
                    }
                    val details = LinearLayout(dialog.context).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(text(labels[index], com.google.android.material.R.style.TextAppearance_Material3_BodyLarge))
                        val effective = if (granted[index]) R.string.work_policy_actual_granted
                            else R.string.work_policy_actual_denied
                        addView(text(activity.getString(effective),
                            com.google.android.material.R.style.TextAppearance_Material3_BodySmall))
                    }
                    row.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
                    val choice = MaterialButton(dialog.context, null,
                        com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                        setText(stateLabel(states[index]))
                        setOnClickListener { anchor ->
                            if (busy) return@setOnClickListener
                            PopupMenu(dialog.context, anchor).apply {
                                for (state in grantStates) menu.add(0, state, 0, stateLabel(state))
                                    .setCheckable(true).setChecked(state == states[index])
                                setOnMenuItemClickListener {
                                    change(names[index], it.itemId)
                                    true
                                }
                                show()
                            }
                        }
                    }
                    row.addView(choice)
                    rows.addView(row)
                }
            }
        }

        fun load(permission: String? = null, state: Int = 0) {
            if (busy) return
            busy = true
            worker.execute {
                val applied = permission == null ||
                    runCatching { service.setWorkProfilePermission(packageName, permission, state) }.getOrDefault(false)
                val response = runCatching { service.getWorkProfilePermissions(packageName) }.getOrNull()
                main.post {
                    busy = false
                    if (!dialog.isShowing || activity.isFinishing || activity.isDestroyed) return@post
                    if (!applied) Toast.makeText(activity, R.string.work_policy_failed, Toast.LENGTH_LONG).show()
                    render(response) { name, policy -> load(name, policy) }
                }
            }
        }
        rows.addView(text(activity.getString(R.string.work_policy_loading),
            com.google.android.material.R.style.TextAppearance_Material3_BodyMedium))
        dialog.show()
        dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        load()
        return dialog
    }

    private fun stateLabel(state: Int) = when (state) {
        DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED -> R.string.work_policy_grant
        DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED -> R.string.work_policy_deny
        else -> R.string.work_policy_default
    }
}
