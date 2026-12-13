package net.typeblog.shelter.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import net.typeblog.shelter.R
import net.typeblog.shelter.util.AuditEvent
import net.typeblog.shelter.util.AuditLogManager
import net.typeblog.shelter.util.AuthenticationUtility
import net.typeblog.shelter.util.CrashHandler
import net.typeblog.shelter.util.LocalStorageManager

class AuditLogFragment : BaseFragment() {

    private lateinit var recycler: RecyclerView
    private lateinit var tvTokenInfo: TextView
    private lateinit var tvEmpty: TextView
    private lateinit var btnViewLastCrash: MaterialButton
    private val adapter = AuditAdapter()

    private val exportConfig = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        try {
            val json = LocalStorageManager.getInstance().exportAllToJson()
            requireContext().contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) }
            Toast.makeText(requireContext(), R.string.toast_config_exported, Toast.LENGTH_SHORT).show()
            AuditLogManager.log("CONFIG", "MAIN", "-", "Exported JSON backup")
            reload()
        } catch (e: Exception) {
            Toast.makeText(requireContext(), getString(R.string.toast_failed, e.message ?: ""), Toast.LENGTH_LONG).show()
        }
    }

    private val importConfig = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        try {
            val json = requireContext().contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            if (!json.isNullOrBlank()) {
                val count = LocalStorageManager.getInstance().importAllFromJson(json)
                Toast.makeText(requireContext(), getString(R.string.toast_config_imported, count), Toast.LENGTH_LONG).show()
                AuditLogManager.log("CONFIG", "MAIN", "-", "Imported $count settings from JSON")
                reload()
            }
        } catch (e: Exception) {
            Toast.makeText(requireContext(), getString(R.string.toast_failed, e.message ?: ""), Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_audit_log, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        recycler = view.findViewById(R.id.audit_recycler)
        tvTokenInfo = view.findViewById(R.id.tv_automation_token)
        tvEmpty = view.findViewById(R.id.tv_audit_empty)
        btnViewLastCrash = view.findViewById(R.id.btn_view_last_crash)

        btnViewLastCrash.setOnClickListener {
            val report = CrashHandler.getLastCrashReport(ctx) ?: return@setOnClickListener
            val summary = report.lines().firstOrNull { it.startsWith("Root Cause:") } ?: report.take(180)
            CrashHandler.launchCrashActivity(ctx, getString(R.string.crash_default_title), summary, report)
        }

        recycler.layoutManager = LinearLayoutManager(ctx)
        recycler.adapter = adapter

        view.findViewById<MaterialButton>(R.id.btn_audit_export).setOnClickListener {
            exportConfig.launch("canopy_lytso_config.json")
        }
        view.findViewById<MaterialButton>(R.id.btn_audit_import).setOnClickListener {
            importConfig.launch(arrayOf("application/json", "*/*"))
        }
        view.findViewById<MaterialButton>(R.id.btn_audit_clear).setOnClickListener {
            AuditLogManager.clear()
            reload()
        }
        view.findViewById<MaterialButton>(R.id.btn_copy_api_cmd).setOnClickListener {
            val token = AuthenticationUtility.getOrCreateAutomationToken()
            val cmd = "am broadcast -n ${ctx.packageName}/net.typeblog.shelter.receivers.AutomationReceiver " +
                "-a com.lytso.canopy.automation.FREEZE_ALL --es token \"$token\""
            ctx.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText("canopy_api", cmd))
            Toast.makeText(ctx, R.string.toast_cmd_copied, Toast.LENGTH_SHORT).show()
        }
        view.findViewById<MaterialButton>(R.id.btn_regen_token).setOnClickListener {
            AuthenticationUtility.regenerateAutomationToken()
            refreshTokenText()
            Toast.makeText(ctx, R.string.toast_token_rotated, Toast.LENGTH_SHORT).show()
        }

        refreshTokenText()
        reload()
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun refreshTokenText() {
        val token = AuthenticationUtility.getOrCreateAutomationToken()
        tvTokenInfo.text = "Token: $token"
    }

    private fun reload() {
        val list = AuditLogManager.getEvents()
        adapter.submit(list)
        if (::tvEmpty.isInitialized) {
            tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        }
        if (::btnViewLastCrash.isInitialized) {
            val hasCrash = context?.let { CrashHandler.getLastCrashReport(it) != null } == true
            btnViewLastCrash.visibility = if (hasCrash) View.VISIBLE else View.GONE
        }
    }

    private class AuditAdapter : RecyclerView.Adapter<AuditAdapter.VH>() {
        private val items = mutableListOf<AuditEvent>()

        fun submit(list: List<AuditEvent>) {
            items.clear()
            items.addAll(list)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_audit_event, parent, false)
            return VH(v)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val ev = items[position]
            holder.header.text = "${ev.formattedTime()}  [${ev.category}]  (${ev.profile})  ${ev.pkg}"
            holder.detail.text = ev.detail
        }

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val header: TextView = v.findViewById(R.id.audit_item_header)
            val detail: TextView = v.findViewById(R.id.audit_item_detail)
        }
    }
}
