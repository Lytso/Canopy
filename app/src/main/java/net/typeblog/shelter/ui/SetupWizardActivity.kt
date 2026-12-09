package net.typeblog.shelter.ui

import android.app.admin.DevicePolicyManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContract
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import net.typeblog.shelter.R
import net.typeblog.shelter.receivers.ShelterDeviceAdminReceiver
import net.typeblog.shelter.util.AuthenticationUtility
import net.typeblog.shelter.util.LocalStorageManager
import net.typeblog.shelter.util.Utility

/**
 * Self-contained Material 3 AMOLED Setup Wizard (zero external submodule dependencies).
 */
class SetupWizardActivity : AppCompatActivity() {

    private lateinit var policyManager: DevicePolicyManager
    private lateinit var storage: LocalStorageManager
    private lateinit var titleView: TextView
    private lateinit var bodyView: TextView
    private lateinit var stepIndicator: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var backButton: MaterialButton
    private lateinit var nextButton: MaterialButton

    private var currentStep = 0

    private val provisionProfile =
        registerForActivityResult(ProfileProvisionContract()) { result -> setupProfileCb(result) }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        if (ACTION_PROFILE_PROVISIONED == intent.action && Utility.isWorkProfileAvailable(this)) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }

        setContentView(R.layout.activity_setup_wizard)
        policyManager = getSystemService(DevicePolicyManager::class.java)
        storage = LocalStorageManager.getInstance()

        titleView = findViewById(R.id.wizard_title)
        bodyView = findViewById(R.id.wizard_body)
        stepIndicator = findViewById(R.id.wizard_step_indicator)
        progressBar = findViewById(R.id.wizard_progress)
        backButton = findViewById(R.id.wizard_btn_back)
        nextButton = findViewById(R.id.wizard_btn_next)

        backButton.setOnClickListener {
            if (currentStep in 1..3) {
                currentStep--
                renderStep()
            }
        }
        nextButton.setOnClickListener {
            when (currentStep) {
                0, 1, 2 -> {
                    currentStep++
                    renderStep()
                }
                3 -> {
                    currentStep = 4
                    renderStep()
                    setupProfile()
                }
                6 -> finishWithResult(false)
            }
        }

        currentStep = if (ACTION_RESUME_SETUP == intent.action) 5 else 0
        renderStep()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (ACTION_PROFILE_PROVISIONED == intent.action && Utility.isWorkProfileAvailable(this)) {
            finishWithResult(true)
        }
    }

    private fun renderStep() {
        progressBar.visibility = View.GONE
        backButton.visibility = View.VISIBLE
        nextButton.visibility = View.VISIBLE
        nextButton.setText(R.string.wizard_next)

        when (currentStep) {
            0 -> {
                stepIndicator.text = "1 / 4"
                titleView.setText(R.string.setup_wizard_welcome)
                bodyView.setText(R.string.setup_wizard_welcome_text)
                backButton.visibility = View.GONE
            }
            1 -> {
                stepIndicator.text = "2 / 4"
                titleView.setText(R.string.setup_wizard_permissions)
                bodyView.setText(R.string.setup_wizard_permissions_text)
            }
            2 -> {
                stepIndicator.text = "3 / 4"
                titleView.setText(R.string.setup_wizard_compatibility)
                bodyView.setText(R.string.setup_wizard_compatibility_text)
            }
            3 -> {
                stepIndicator.text = "4 / 4"
                titleView.setText(R.string.setup_wizard_ready)
                bodyView.setText(R.string.setup_wizard_ready_text)
                nextButton.setText(R.string.wizard_provision)
            }
            4 -> {
                stepIndicator.text = ""
                titleView.setText(R.string.setup_wizard_please_wait)
                bodyView.setText(R.string.setup_wizard_please_wait_text)
                progressBar.visibility = View.VISIBLE
                backButton.visibility = View.GONE
                nextButton.visibility = View.GONE
            }
            5 -> {
                stepIndicator.text = ""
                titleView.setText(R.string.setup_wizard_action_required)
                bodyView.setText(R.string.setup_wizard_action_required_text)
                progressBar.visibility = View.VISIBLE
                backButton.visibility = View.GONE
                nextButton.visibility = View.GONE
            }
            6 -> {
                stepIndicator.text = ""
                titleView.setText(R.string.setup_wizard_failed)
                bodyView.setText(R.string.setup_wizard_failed_text)
                backButton.visibility = View.GONE
                nextButton.setText(android.R.string.ok)
            }
        }
    }

    private fun finishWithResult(succeeded: Boolean) {
        setResult(if (succeeded) RESULT_OK else RESULT_CANCELED)
        finish()
    }

    private fun setupProfile() {
        if (!policyManager.isProvisioningAllowed(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE)) {
            currentStep = 6
            renderStep()
            return
        }
        AuthenticationUtility.reset()
        try {
            provisionProfile.launch(null)
        } catch (_: ActivityNotFoundException) {
            currentStep = 6
            renderStep()
        }
    }

    private fun setupProfileCb(result: Boolean) {
        if (result) {
            if (Utility.isWorkProfileAvailable(this)) {
                finishWithResult(true)
                return
            }
            storage.setBoolean(LocalStorageManager.PREF_IS_SETTING_UP, true)
            currentStep = 5
            renderStep()
        } else {
            currentStep = 6
            renderStep()
        }
    }

    class SetupWizardContract : ActivityResultContract<Void?, Boolean>() {
        override fun createIntent(context: Context, input: Void?): Intent =
            Intent(context, SetupWizardActivity::class.java)

        override fun parseResult(resultCode: Int, intent: Intent?): Boolean =
            resultCode == RESULT_OK
    }

    class ResumeSetupContract : ActivityResultContract<Void?, Boolean>() {
        override fun createIntent(context: Context, input: Void?): Intent =
            Intent(context, SetupWizardActivity::class.java).apply { action = ACTION_RESUME_SETUP }

        override fun parseResult(resultCode: Int, intent: Intent?): Boolean =
            resultCode == RESULT_OK
    }

    private class ProfileProvisionContract : ActivityResultContract<Void?, Boolean>() {
        override fun createIntent(context: Context, input: Void?): Intent {
            val admin = ComponentName(context.applicationContext, ShelterDeviceAdminReceiver::class.java)
            return Intent(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE).apply {
                putExtra(DevicePolicyManager.EXTRA_PROVISIONING_SKIP_ENCRYPTION, true)
                putExtra(DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME, admin)
            }
        }

        override fun parseResult(resultCode: Int, intent: Intent?): Boolean =
            resultCode == RESULT_OK
    }

    companion object {
        const val ACTION_RESUME_SETUP = "net.typeblog.shelter.RESUME_SETUP"
        const val ACTION_PROFILE_PROVISIONED = "net.typeblog.shelter.PROFILE_PROVISIONED"
    }
}
