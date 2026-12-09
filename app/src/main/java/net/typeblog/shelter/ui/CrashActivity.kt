package net.typeblog.shelter.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import net.typeblog.shelter.R

/**
 * Isolated AMOLED Bug Diagnostic & Crash Inspector screen.
 * Displays the root cause cleanly and lets the user copy the full log in 1 tap.
 */
class CrashActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_crash)

        val title = intent.getStringExtra(EXTRA_TITLE) ?: getString(R.string.crash_default_title)
        val summary = intent.getStringExtra(EXTRA_SUMMARY) ?: ""
        val report = intent.getStringExtra(EXTRA_REPORT) ?: ""

        findViewById<TextView>(R.id.tv_crash_title).text = title
        findViewById<TextView>(R.id.tv_crash_summary).text = summary
        findViewById<TextView>(R.id.tv_crash_stacktrace).text = report

        findViewById<MaterialButton>(R.id.btn_crash_copy).setOnClickListener {
            getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText("shelter_error_log", report))
            Toast.makeText(this, R.string.crash_copied, Toast.LENGTH_SHORT).show()
        }

        findViewById<MaterialButton>(R.id.btn_crash_restart).setOnClickListener {
            val i = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
            startActivity(i)
            finish()
        }

        findViewById<MaterialButton>(R.id.btn_crash_close).setOnClickListener {
            finish()
        }
    }

    companion object {
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_SUMMARY = "extra_summary"
        const val EXTRA_REPORT = "extra_report"
    }
}
