package com.arcturus.haven.ui

import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.RemoteException
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.arcturus.haven.R
import com.arcturus.haven.services.IGetAppsCallback
import com.arcturus.haven.services.IHavenService
import com.arcturus.haven.services.ILoadIconCallback
import com.arcturus.haven.util.ApplicationInfoWrapper
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox

class WorkAppPicker : Fragment(R.layout.fragment_work_app_picker) {
    val pageTitle: String get() = requireArguments().getString(TITLE).orEmpty()

    private val main = Handler(Looper.getMainLooper())
    private val baseline by lazy { requireArguments().packages(INITIAL) }
    private var selection = mutableSetOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selection = (savedInstanceState?.packages(SELECTION) ?: baseline).toMutableSet()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(SELECTION, ArrayList(selection))
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val search = view.findViewById<EditText>(R.id.work_app_picker_search)
        val status = view.findViewById<TextView>(R.id.work_app_picker_status)
        val partialNotice = view.findViewById<TextView>(R.id.work_app_picker_partial)
        val count = view.findViewById<TextView>(R.id.work_app_picker_count)
        val group = view.findViewById<TextView>(R.id.work_app_picker_group)
        val toggle = view.findViewById<MaterialCheckBox>(R.id.work_app_picker_select_visible)
        val save = view.findViewById<MaterialButton>(R.id.work_app_picker_save)
        save.text = requireArguments().getString(SAVE_LABEL) ?: getString(R.string.work_app_picker_save)
        val list = view.findViewById<RecyclerView>(R.id.work_app_picker_list)
        val service = SettingsActivity.workService(requireActivity().intent)
        val title = requireArguments().getString(GROUP)
        group.text = title
        group.isVisible = !title.isNullOrEmpty()

        var apps = emptyList<App>()
        var visible = emptyList<App>()
        var message = R.string.work_app_picker_loading
        lateinit var adapter: AppAdapter
        fun render() {
            val query = search.text.toString().trim()
            visible = apps.filter {
                it.label.contains(query, ignoreCase = true) ||
                    it.packageName.contains(query, ignoreCase = true)
            }
            adapter.submitList(visible.map { Row(it, it.packageName in selection) })
            count.text = getString(R.string.work_app_picker_count, selection.size)
            val checkedCount = visible.count { it.packageName in selection }
            toggle.checkedState = when {
                checkedCount == 0 -> MaterialCheckBox.STATE_UNCHECKED
                checkedCount == visible.size -> MaterialCheckBox.STATE_CHECKED
                else -> MaterialCheckBox.STATE_INDETERMINATE
            }
            toggle.isEnabled = visible.isNotEmpty()
            save.isEnabled = message == 0
            status.isVisible = visible.isEmpty()
            if (status.isVisible) {
                status.setText(when {
                    message != 0 -> message
                    apps.isEmpty() -> R.string.work_app_picker_empty
                    else -> R.string.work_app_picker_no_matches
                })
            }
        }

        adapter = AppAdapter(service, main) { name ->
            if (!selection.add(name)) selection.remove(name)
            render()
        }
        list.layoutManager = LinearLayoutManager(requireContext())
        list.adapter = adapter
        search.doAfterTextChanged { render() }
        toggle.setOnClickListener {
            val names = visible.map(App::packageName)
            if (names.all(selection::contains)) selection.removeAll(names.toSet())
            else selection.addAll(names)
            render()
        }
        save.setOnClickListener {
            if (parentFragmentManager.isStateSaved) return@setOnClickListener
            save.isEnabled = false
            if (selection != baseline) {
                parentFragmentManager.setFragmentResult(
                    requireNotNull(requireArguments().getString(RESULT_KEY)),
                    Bundle().apply {
                        putString(TARGET, requireArguments().getString(TARGET))
                        putStringArrayList(ADDED, ArrayList(selection - baseline))
                        putStringArrayList(REMOVED, ArrayList(baseline - selection))
                    },
                )
            }
            parentFragmentManager.popBackStack()
        }
        render()

        val timeout = Runnable {
            if (this.view === view) {
                message = R.string.work_service_unavailable
                render()
            }
        }
        main.postDelayed(timeout, 8_000)
        if (service == null) {
            main.removeCallbacks(timeout)
            timeout.run()
            return
        }
        try {
            val callback = object : IGetAppsCallback.Stub() {
                override fun callback(result: MutableList<ApplicationInfoWrapper>?) {
                    val partial = if (result == null) false else runCatching {
                        service.isWorkInventoryPartial
                    }.getOrDefault(true)
                    main.post {
                        if (this@WorkAppPicker.view !== view) return@post
                        main.removeCallbacks(timeout)
                        if (result == null) {
                            timeout.run()
                            return@post
                        }
                        val installed = result.mapNotNull { app ->
                            val info = app.info ?: return@mapNotNull null
                            val name = info.packageName ?: return@mapNotNull null
                            if (app.isSystem || info.flags and ApplicationInfo.FLAG_INSTALLED == 0) {
                                return@mapNotNull null
                            }
                            App(name, app.label?.takeIf(String::isNotBlank) ?: name, app)
                        }.associateBy(App::packageName)
                        val unavailable = (baseline - installed.keys).sorted().map { name ->
                            App(name, getString(R.string.work_app_picker_unavailable_app), null)
                        }
                        apps = installed.values + unavailable
                        partialNotice.isVisible = partial
                        message = 0
                        render()
                    }
                }
            }
            if (requireArguments().getBoolean(AUTOMATION_ONLY)) service.getWorkAutomationApps(callback)
            else service.getApps(callback, false)
        } catch (_: RemoteException) {
            main.removeCallbacks(timeout)
            timeout.run()
        } catch (_: SecurityException) {
            main.removeCallbacks(timeout)
            timeout.run()
        }
    }

    override fun onDestroyView() {
        view?.findViewById<RecyclerView>(R.id.work_app_picker_list)?.adapter = null
        main.removeCallbacksAndMessages(null)
        super.onDestroyView()
    }

    private data class App(val packageName: String, val label: String, val info: ApplicationInfoWrapper?)
    private data class Row(val app: App, val checked: Boolean)

    private class AppAdapter(
        private val service: IHavenService?,
        private val main: Handler,
        private val toggle: (String) -> Unit,
    ) : ListAdapter<Row, AppAdapter.Holder>(object : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(oldItem: Row, newItem: Row) =
            oldItem.app.packageName == newItem.app.packageName

        override fun areContentsTheSame(oldItem: Row, newItem: Row) = oldItem == newItem
    }) {
        private val icons = LruCache<String, Bitmap>(64)

        init {
            stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
            LayoutInflater.from(parent.context).inflate(R.layout.app_list_item, parent, false) as MaterialCardView,
        ).also { holder ->
            holder.card.isCheckable = true
            holder.card.findViewById<View>(R.id.list_app_select_order).visibility = View.INVISIBLE
            holder.card.setCheckedIconResource(R.drawable.ic_feed_check)
            holder.card.checkedIconTint = ContextCompat.getColorStateList(
                parent.context, R.color.md_theme_onPrimaryContainer,
            )
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val (app, checked) = getItem(position)
            holder.card.isChecked = checked
            holder.card.setCardBackgroundColor(holder.card.context.getColor(
                if (checked) R.color.md_theme_primaryContainer else R.color.md_theme_surfaceContainer,
            ))
            holder.card.setOnClickListener { toggle(app.packageName) }
            holder.label.text = app.label
            holder.label.maxLines = 2
            holder.packageName.text = app.packageName
            holder.packageName.maxLines = 2
            if (holder.boundApp == app.packageName) return
            holder.boundApp = app.packageName
            val cached = icons.get(app.packageName)
            if (cached != null) {
                holder.icon.setImageBitmap(cached)
                return
            }
            holder.icon.setImageDrawable(holder.icon.context.packageManager.defaultActivityIcon)
            if (app.info == null) return
            try {
                service?.loadIcon(app.info, object : ILoadIconCallback.Stub() {
                    override fun callback(icon: Bitmap?) {
                        if (icon == null) return
                        main.post {
                            icons.put(app.packageName, icon)
                            if (holder.boundApp == app.packageName) holder.icon.setImageBitmap(icon)
                        }
                    }
                })
            } catch (_: RemoteException) {
                // Keep the placeholder if the work profile goes away.
            } catch (_: SecurityException) {
                // Keep the placeholder if icon access is revoked.
            }
        }

        override fun onViewRecycled(holder: Holder) {
            holder.boundApp = null
            super.onViewRecycled(holder)
        }

        class Holder(val card: MaterialCardView) : RecyclerView.ViewHolder(card) {
            val icon: ImageView = card.findViewById(R.id.list_app_icon)
            val label: TextView = card.findViewById(R.id.list_app_title)
            val packageName: TextView = card.findViewById(R.id.list_app_package)
            var boundApp: String? = null
        }
    }

    companion object {
        internal const val TARGET = "target"
        private const val TITLE = "title"
        private const val GROUP = "group"
        private const val SAVE_LABEL = "saveLabel"
        private const val AUTOMATION_ONLY = "automationOnly"
        private const val RESULT_KEY = "result_key"
        private const val INITIAL = "initial"
        private const val SELECTION = "selection"
        private const val ADDED = "added"
        private const val REMOVED = "removed"

        internal fun create(resultKey: String, target: String, title: String,
                            selected: Set<String>, group: String? = null, saveLabel: String? = null,
                            automationOnly: Boolean = false) = WorkAppPicker().apply {
            arguments = Bundle().apply {
                putString(RESULT_KEY, resultKey)
                putString(TARGET, target)
                putString(TITLE, title)
                putStringArrayList(INITIAL, ArrayList(selected))
                putString(GROUP, group)
                putString(SAVE_LABEL, saveLabel)
                putBoolean(AUTOMATION_ONLY, automationOnly)
            }
        }

        internal fun applyChanges(result: Bundle, current: Set<String>): Set<String> =
            (current - result.packages(REMOVED)) + result.packages(ADDED)

        private fun Bundle.packages(key: String) = getStringArrayList(key).orEmpty().toSet()
    }
}
