package net.typeblog.shelter.ui

import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.RemoteException
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.Animation
import android.view.animation.AnimationUtils
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import net.typeblog.shelter.R
import net.typeblog.shelter.services.ILoadIconCallback
import net.typeblog.shelter.services.IShelterService
import net.typeblog.shelter.util.ApplicationInfoWrapper
import net.typeblog.shelter.util.FirewallMode
import net.typeblog.shelter.util.LocalStorageManager

enum class AppFilterMode {
    ALL,
    RUNNING,
    FROZEN,
    SUSPENDED,
    AUTO_FREEZE,
    BURNER,
    NO_NET,
    CROSS_PROFILE,
    USER_ONLY,
    SYSTEM_ONLY
}

enum class AppSortMode {
    NAME_ASC,
    STATUS_FIRST,
    TARGET_SDK_DESC
}

class AppListAdapter(
    private var service: IShelterService?,
    private val defaultIcon: Drawable,
    private val isRemote: Boolean
) : RecyclerView.Adapter<AppListAdapter.ViewHolder>() {

    fun updateService(newService: IShelterService?) {
        service = newService
    }

    var onItemClick: ((ApplicationInfoWrapper, View) -> Unit)? = null
    var onActionModeStart: (() -> Boolean)? = null
    var onActionModeCancel: (() -> Unit)? = null

    private val origList = ArrayList<ApplicationInfoWrapper>()
    private val displayList = ArrayList<ApplicationInfoWrapper>()
    private val iconCache = HashMap<String, Bitmap>()
    private val handler = Handler(Looper.getMainLooper())

    private var searchQuery: String? = null
    private var filterMode: AppFilterMode = AppFilterMode.ALL
    private var sortMode: AppSortMode = AppSortMode.NAME_ASC
    private var allowMultiSelect = false
    private var multiSelectMode = false
    private val selectedPackages = ArrayList<String>()

    private var autoFreezeSet: Set<String> = emptySet()
    private var burnerSet: Set<String> = emptySet()
    private var crossProfileSet: Set<String> = emptySet()
    private var firewallRules: Map<Int, FirewallMode> = emptyMap()

    fun allowMultiSelect() {
        allowMultiSelect = true
    }

    fun isMultiSelectMode(): Boolean = multiSelectMode

    fun cancelMultiSelectMode() {
        multiSelectMode = false
        selectedPackages.clear()
        notifyDataSetChanged()
    }

    fun getSelectedItems(): List<ApplicationInfoWrapper> {
        if (!multiSelectMode || selectedPackages.isEmpty()) return emptyList()
        val byPkg = origList.associateBy { it.packageName }
        return selectedPackages.mapNotNull { byPkg[it] }
    }

    fun setMetadata(
        autoFreeze: Set<String>,
        burners: Set<String>,
        crossProfile: Set<String>,
        fwRules: Map<Int, FirewallMode>
    ) {
        autoFreezeSet = autoFreeze
        burnerSet = burners
        crossProfileSet = crossProfile
        firewallRules = fwRules
        applyFilters()
    }

    fun setData(apps: List<ApplicationInfoWrapper>) {
        origList.clear()
        origList.addAll(apps)
        applyFilters()
    }

    fun setSearchQuery(query: String?) {
        searchQuery = query?.takeIf { it.isNotBlank() }?.lowercase()
        applyFilters()
    }

    fun setFilterMode(mode: AppFilterMode) {
        filterMode = mode
        applyFilters()
    }

    fun setSortMode(mode: AppSortMode) {
        sortMode = mode
        applyFilters()
    }

    fun getSortMode(): AppSortMode = sortMode

    private fun applyFilters() {
        val q = searchQuery
        var seq = origList.asSequence()

        if (q != null) {
            seq = seq.filter {
                it.packageName.lowercase().contains(q) || it.label.lowercase().contains(q)
            }
        }

        seq = when (filterMode) {
            AppFilterMode.ALL -> seq
            AppFilterMode.RUNNING -> seq.filter { it.isRunning }
            AppFilterMode.FROZEN -> seq.filter { it.isHidden || !it.enabled }
            AppFilterMode.SUSPENDED -> seq.filter { it.isSuspended }
            AppFilterMode.AUTO_FREEZE -> seq.filter { it.packageName in autoFreezeSet }
            AppFilterMode.BURNER -> seq.filter { it.packageName in burnerSet }
            AppFilterMode.NO_NET -> seq.filter {
                it.isMeteredDataDisabled || (firewallRules[it.uid] != null && firewallRules[it.uid] != FirewallMode.ALLOW)
            }
            AppFilterMode.CROSS_PROFILE -> seq.filter { it.packageName in crossProfileSet }
            AppFilterMode.USER_ONLY -> seq.filter { !it.isSystem }
            AppFilterMode.SYSTEM_ONLY -> seq.filter { it.isSystem }
        }

        val sorted = when (sortMode) {
            AppSortMode.NAME_ASC -> seq.sortedWith(compareBy<ApplicationInfoWrapper> { it.isHidden }.thenBy { it.label.lowercase() })
            AppSortMode.STATUS_FIRST -> seq.sortedWith(
                compareByDescending<ApplicationInfoWrapper> { it.isRunning }
                    .thenByDescending { it.isSuspended }
                    .thenByDescending { it.isHidden }
                    .thenBy { it.label.lowercase() }
            )
            AppSortMode.TARGET_SDK_DESC -> seq.sortedWith(compareByDescending<ApplicationInfoWrapper> { it.targetSdk }.thenBy { it.label.lowercase() })
        }

        displayList.clear()
        displayList.addAll(sorted)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = displayList.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.app_list_item, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(displayList[position])
    }

    inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val icon: ImageView = view.findViewById(R.id.list_app_icon)
        private val title: TextView = view.findViewById(R.id.list_app_title)
        private val pkgText: TextView = view.findViewById(R.id.list_app_package)
        private val badges: TextView = view.findViewById(R.id.list_app_badges)
        private val selectOrder: TextView = view.findViewById(R.id.list_app_select_order)
        private var boundPkg: String? = null

        init {
            view.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION || pos >= displayList.size) return@setOnClickListener
                val app = displayList[pos]
                if (!multiSelectMode) {
                    onItemClick?.invoke(app, itemView)
                } else {
                    toggleSelection(app)
                }
            }
            view.setOnLongClickListener {
                if (!allowMultiSelect) return@setOnLongClickListener false
                val pos = bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION || pos >= displayList.size) return@setOnLongClickListener false
                val app = displayList[pos]
                if (!multiSelectMode && onActionModeStart?.invoke() == true) {
                    multiSelectMode = true
                    toggleSelection(app)
                    true
                } else false
            }
        }

        private fun toggleSelection(app: ApplicationInfoWrapper) {
            val pkg = app.packageName
            if (pkg in selectedPackages) {
                selectedPackages.remove(pkg)
                selectOrder.clearAnimation()
                val anim = AnimationUtils.loadAnimation(itemView.context, R.anim.scale_hide)
                anim.setAnimationListener(object : Animation.AnimationListener {
                    override fun onAnimationStart(animation: Animation?) = Unit
                    override fun onAnimationRepeat(animation: Animation?) = Unit
                    override fun onAnimationEnd(animation: Animation?) {
                        if (selectedPackages.isEmpty()) onActionModeCancel?.invoke()
                        notifyDataSetChanged()
                    }
                })
                selectOrder.startAnimation(anim)
            } else {
                selectedPackages.add(pkg)
                selectOrder.clearAnimation()
                selectOrder.startAnimation(AnimationUtils.loadAnimation(itemView.context, R.anim.scale_appear))
                notifyDataSetChanged()
            }
        }

        fun bind(info: ApplicationInfoWrapper) {
            boundPkg = info.packageName
            selectOrder.clearAnimation()

            val frozen = info.isHidden || (!isRemote && !info.enabled)
            title.text = info.label
            pkgText.text = "${info.packageName}  •  SDK ${info.targetSdk}"

            val ctx = itemView.context
            val pills = mutableListOf<String>()
            if (info.isRunning) pills.add(ctx.getString(R.string.badge_running))
            if (frozen) pills.add(ctx.getString(R.string.badge_frozen))
            if (info.isSuspended) pills.add(ctx.getString(R.string.badge_suspended))
            if (info.packageName in autoFreezeSet) pills.add(ctx.getString(R.string.badge_auto))
            if (info.packageName in burnerSet) pills.add(ctx.getString(R.string.badge_burner))
            if (info.isUninstallBlocked) pills.add(ctx.getString(R.string.badge_locked))
            val fw = firewallRules[info.uid]
            if (fw != null && fw != FirewallMode.ALLOW) {
                pills.add(fw.name.replace("BLOCK_", "NO-"))
            } else if (info.isMeteredDataDisabled) {
                pills.add(ctx.getString(R.string.badge_no_mobile))
            }
            if (info.packageName in crossProfileSet) pills.add(ctx.getString(R.string.badge_xprof))

            if (pills.isNotEmpty()) {
                badges.visibility = View.VISIBLE
                badges.text = pills.joinToString("  ")
            } else {
                badges.visibility = View.GONE
            }

            val selectedIdx = selectedPackages.indexOf(info.packageName)
            if (multiSelectMode && selectedIdx >= 0) {
                itemView.setBackgroundResource(
                    if (frozen) R.color.selectedAndDisabledAppBackground else R.color.selectedAppBackground
                )
                selectOrder.visibility = View.VISIBLE
                selectOrder.text = (selectedIdx + 1).toString()
            } else {
                if (frozen) {
                    itemView.setBackgroundResource(R.color.disabledAppBackground)
                } else {
                    itemView.background = null
                }
                selectOrder.visibility = View.GONE
            }

            val cached = synchronized(iconCache) { iconCache[info.packageName] }
            if (cached != null) {
                icon.setImageBitmap(cached)
            } else {
                icon.setImageDrawable(defaultIcon)
                val targetPkg = info.packageName
                try {
                    service?.loadIcon(info, object : ILoadIconCallback.Stub() {
                        override fun callback(bmp: Bitmap?) {
                            if (bmp == null) return
                            synchronized(iconCache) { iconCache[targetPkg] = bmp }
                            handler.post {
                                if (boundPkg == targetPkg) icon.setImageBitmap(bmp)
                            }
                        }
                    })
                } catch (_: RemoteException) {
                }
            }
        }
    }
}
