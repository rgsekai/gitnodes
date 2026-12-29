package moe.rgsekai.gitnodes.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import moe.rgsekai.gitnodes.GitNodesApp
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.config.ConfigStore
import moe.rgsekai.gitnodes.databinding.ActivityNotificationSettingsBinding
import moe.rgsekai.gitnodes.notifications.BackgroundNotificationWorker
import moe.rgsekai.gitnodes.webview.UrlRouter
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

class NotificationSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityNotificationSettingsBinding
    private lateinit var configStore: ConfigStore
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var pollingCancelled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        binding = ActivityNotificationSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.notifSettingsRoot) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        configStore = (application as GitNodesApp).configStore
        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        if (isDark && configStore.isOledDarkEnabled) {
            binding.notifSettingsRoot.setBackgroundColor(Color.BLACK)
        }

        binding.toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
        binding.toolbar.setNavigationOnClickListener { finish() }

        bindInitialState()
        bindListeners()
    }

    override fun onDestroy() {
        pollingCancelled = true
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun bindInitialState() {
        binding.oauthClientIdInput.setText(configStore.oauthClientId)
        val hasSavedToken = configStore.hasApiToken()
        binding.tokenInput.hint = if (hasSavedToken) {
            getString(R.string.notif_api_token_saved_hint)
        } else {
            getString(R.string.notif_api_token_hint)
        }
        binding.clearTokenButton.visibility = if (hasSavedToken) View.VISIBLE else View.GONE

        binding.usernameInput.setText(configStore.profileUsername)
        binding.watchedReposInput.setText(configStore.watchedRepos.joinToString(", "))

        binding.switchMaster.isChecked = configStore.isNotificationsMasterEnabled
        binding.switchWorkflows.isChecked = configStore.isLiveWorkflowsEnabled
        binding.switchLivePoll.isChecked = configStore.isLivePollingEnabled
        binding.switchIssues.isChecked = configStore.isIssuesNotifEnabled
        binding.switchPrs.isChecked = configStore.isPrNotifEnabled
        binding.switchReleases.isChecked = configStore.isReleaseAlertsEnabled
        binding.switchOther.isChecked = configStore.isOtherNotificationsEnabled
    }

    private fun bindListeners() {
        binding.clearTokenButton.setOnClickListener {
            configStore.clearApiToken()
            binding.clearTokenButton.visibility = View.GONE
            binding.tokenInput.hint = getString(R.string.notif_api_token_hint)
            setResult(RESULT_OK)
            Toast.makeText(this, R.string.notif_token_cleared, Toast.LENGTH_SHORT).show()
        }

        binding.getSignInCodeButton.setOnClickListener {
            startDeviceFlow()
        }

        binding.saveNotifSettingsButton.setOnClickListener {
            saveAndFinish()
        }
    }

    private fun startDeviceFlow() {
        val clientId = binding.oauthClientIdInput.text?.toString()?.trim().orEmpty()
        if (clientId.isEmpty()) {
            Toast.makeText(this, R.string.notif_oauth_client_id_required, Toast.LENGTH_SHORT).show()
            return
        }
        configStore.oauthClientId = clientId

        val deviceCodeUri = configStore.getConfig().buildDeviceCodeUri()
        val tokenUri = configStore.getConfig().buildDeviceAccessTokenUri()
        if (deviceCodeUri == null || tokenUri == null) {
            Toast.makeText(this, R.string.notif_empty_unconfigured, Toast.LENGTH_SHORT).show()
            return
        }

        binding.getSignInCodeButton.isEnabled = false
        binding.deviceFlowStatus.visibility = View.VISIBLE
        binding.deviceFlowStatus.setText(R.string.notif_device_flow_requesting)
        pollingCancelled = false

        executor.execute {
            val formBody = "client_id=${URLEncoder.encode(clientId, "UTF-8")}" +
                "&scope=${URLEncoder.encode("repo notifications read:user", "UTF-8")}"
            val responseJson = postFormJson(deviceCodeUri, formBody)
            if (responseJson == null) {
                mainHandler.post {
                    binding.getSignInCodeButton.isEnabled = true
                    binding.deviceFlowStatus.setText(R.string.notif_device_flow_failed)
                }
                return@execute
            }

            val deviceCode = responseJson.optString("device_code", "")
            val userCode = responseJson.optString("user_code", "")
            val verifyUrl = responseJson.optString("verification_uri", "")
            val intervalSec = responseJson.optInt("interval", 5).coerceAtLeast(5)
            val expiresIn = responseJson.optInt("expires_in", 900)

            if (deviceCode.isEmpty() || userCode.isEmpty() || verifyUrl.isEmpty()) {
                mainHandler.post {
                    binding.getSignInCodeButton.isEnabled = true
                    binding.deviceFlowStatus.setText(R.string.notif_device_flow_failed)
                }
                return@execute
            }

            mainHandler.post {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("Code", userCode))
                binding.deviceCodeDisplay.visibility = View.VISIBLE
                binding.deviceCodeDisplay.text = userCode
                binding.deviceFlowStatus.text = getString(R.string.notif_device_flow_waiting, userCode)

                val parsedVerify = Uri.parse(verifyUrl)
                if (UrlRouter.isSafeWebUri(parsedVerify)) {
                    UrlRouter.openExternal(this, parsedVerify, configStore.isExternalCustomTab)
                }
            }

            pollForDeviceToken(tokenUri, clientId, deviceCode, intervalSec, expiresIn)
        }
    }

    private fun pollForDeviceToken(
        tokenUri: Uri,
        clientId: String,
        deviceCode: String,
        intervalSec: Int,
        expiresInSec: Int
    ) {
        val deadlineMs = System.currentTimeMillis() + (expiresInSec * 1000L)
        var currentIntervalMs = intervalSec * 1000L

        while (!pollingCancelled && System.currentTimeMillis() < deadlineMs) {
            try {
                Thread.sleep(currentIntervalMs)
            } catch (_: InterruptedException) {
                return
            }
            if (pollingCancelled) return

            val body = "client_id=${URLEncoder.encode(clientId, "UTF-8")}" +
                "&device_code=${URLEncoder.encode(deviceCode, "UTF-8")}" +
                "&grant_type=${URLEncoder.encode("urn:ietf:params:oauth:grant-type:device_code", "UTF-8")}"

            val json = postFormJson(tokenUri, body) ?: continue
            val accessToken = json.optString("access_token", "").trim()
            if (accessToken.isNotEmpty()) {
                configStore.apiToken = accessToken
                mainHandler.post {
                    binding.getSignInCodeButton.isEnabled = true
                    binding.clearTokenButton.visibility = View.VISIBLE
                    binding.tokenInput.hint = getString(R.string.notif_api_token_saved_hint)
                    binding.deviceFlowStatus.setText(R.string.notif_device_flow_success)
                    setResult(RESULT_OK)
                    Toast.makeText(this, R.string.notif_device_flow_success, Toast.LENGTH_SHORT).show()
                }
                return
            }

            when (json.optString("error", "")) {
                "slow_down" -> currentIntervalMs += 5000L
                "expired_token", "access_denied" -> {
                    mainHandler.post {
                        binding.getSignInCodeButton.isEnabled = true
                        binding.deviceFlowStatus.setText(R.string.notif_device_flow_failed)
                    }
                    return
                }
            }
        }

        mainHandler.post {
            binding.getSignInCodeButton.isEnabled = true
            binding.deviceFlowStatus.setText(R.string.notif_device_flow_failed)
        }
    }

    private fun postFormJson(uri: Uri, formBody: String): JSONObject? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(uri.toString()).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            }
            connection.outputStream.use { it.write(formBody.toByteArray(Charsets.UTF_8)) }
            val text = connection.inputStream.bufferedReader().use { it.readText() }
            JSONObject(text)
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun saveAndFinish() {
        configStore.oauthClientId = binding.oauthClientIdInput.text?.toString().orEmpty()
        configStore.profileUsername = binding.usernameInput.text?.toString().orEmpty()
        val repos = binding.watchedReposInput.text?.toString().orEmpty()
            .split(",")
            .mapNotNull { ConfigStore.sanitizeRepoSlug(it)?.takeIf { s -> s.isNotEmpty() } }
        configStore.watchedRepos = repos

        val enteredToken = binding.tokenInput.text?.toString()?.trim().orEmpty()
        if (enteredToken.isNotEmpty()) {
            configStore.apiToken = enteredToken
        }

        configStore.isNotificationsMasterEnabled = binding.switchMaster.isChecked
        configStore.isLiveWorkflowsEnabled = binding.switchWorkflows.isChecked
        configStore.isLivePollingEnabled = binding.switchLivePoll.isChecked
        configStore.isIssuesNotifEnabled = binding.switchIssues.isChecked
        configStore.isPrNotifEnabled = binding.switchPrs.isChecked
        configStore.isReleaseAlertsEnabled = binding.switchReleases.isChecked
        configStore.isOtherNotificationsEnabled = binding.switchOther.isChecked

        BackgroundNotificationWorker.syncSchedule(this, configStore.isNotificationsMasterEnabled)
        setResult(RESULT_OK)
        finish()
    }
}
