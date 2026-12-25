package com.qingyu.aichat.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.qingyu.aichat.AppGraph
import com.qingyu.aichat.BuildConfig
import com.qingyu.aichat.QingyuApp
import com.qingyu.aichat.R
import com.qingyu.aichat.databinding.ActivitySettingsBinding
import com.qingyu.aichat.databinding.DialogEditTextBinding
import com.qingyu.aichat.databinding.DialogModelPickerBinding
import com.qingyu.aichat.databinding.ViewQuotaWindowBinding
import com.qingyu.aichat.net.OpenCodeClient
import com.qingyu.aichat.settings.QuotaFormatter
import com.qingyu.aichat.settings.SettingsStore
import com.qingyu.aichat.update.UpdateManager
import com.qingyu.aichat.update.UpdateState
import java.io.File
import java.util.Locale

/** 设置页：API 凭据、Base URL、模型、连接测试、联网搜索、保留上限、软件更新、清空历史与隐私说明。 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var graph: AppGraph

    private var apiKeyVisible = false
    private var refreshingModels = false
    private var testing = false
    private var modelDialog: AlertDialog? = null
    private var pendingInstallAfterPermission = false
    private var quotaLoading = false
    private var quotaSummary: OpenCodeClient.UsageSummary? = null
    private var quotaError: String? = null
    private var quotaLastAttemptAt = 0L
    private var quotaRequestSeq = 0
    private val updateListener = UpdateManager.Listener { state ->
        if (!isFinishing && !isDestroyed) renderUpdateState(state)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        graph = (application as QingyuApp).graph
        setupClicks()
        applyApiKeyVisibility()
        refreshUi()
        graph.updates.addListener(updateListener)
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized) refreshUi()
        if (pendingInstallAfterPermission) {
            pendingInstallAfterPermission = false
            val current = graph.updates.state()
            if (current is UpdateState.Ready && packageManager.canRequestPackageInstalls()) {
                startInstall(current)
            }
        }
        refreshQuota(force = false)
    }

    override fun onDestroy() {
        if (::graph.isInitialized) graph.updates.removeListener(updateListener)
        super.onDestroy()
    }

    private fun setupClicks() {
        binding.btnBack.setOnClickListener { finish() }
        binding.btnToggleApiKey.setOnClickListener {
            apiKeyVisible = !apiKeyVisible
            applyApiKeyVisibility()
        }
        binding.btnSaveApiKey.setOnClickListener { saveApiKey() }
        binding.btnClearApiKey.setOnClickListener { confirmClearApiKey() }
        binding.btnSaveBaseUrl.setOnClickListener { saveBaseUrl() }
        binding.btnRefreshModels.setOnClickListener { refreshModels() }
        binding.btnSwitchModel.setOnClickListener { showModelPicker() }
        binding.btnTestConnection.setOnClickListener { testConnection() }
        binding.btnRefreshQuota.setOnClickListener { refreshQuota(force = true) }
        binding.switchWebSearch.setOnClickListener {
            graph.chat.setWebSearchEnabled(binding.switchWebSearch.isChecked)
        }
        binding.rowSearchEngine.setOnClickListener { showSearchEngineDialog() }
        binding.rowSearchCount.setOnClickListener { showSearchCountDialog() }
        binding.rowContextCount.setOnClickListener { showContextCountDialog() }
        binding.rowRetention.setOnClickListener { showRetentionDialog() }
        binding.rowClearHistory.setOnClickListener { confirmClearHistory() }
        binding.rowPrivacy.setOnClickListener { showPrivacyDialog() }
        binding.btnUpdateAction.setOnClickListener { onUpdateAction() }
        binding.btnUpdateCancel.setOnClickListener { graph.updates.cancelDownload() }
    }

    private fun refreshUi() {
        val hasKey = safeHasApiKey()
        binding.apiKeyStatus.text = getString(
            if (hasKey) R.string.settings_api_key_status_set else R.string.settings_api_key_status_unset
        )
        binding.apiKeyStatus.setTextColor(
            ContextCompat.getColor(this, if (hasKey) R.color.success else R.color.text_secondary)
        )
        binding.apiKeyInput.hint = getString(
            if (hasKey) R.string.settings_api_key_hidden else R.string.settings_api_key_hint
        )
        val fallback = try {
            graph.chat.apiKeyFallbackWarning()
        } catch (_: Throwable) {
            false
        }
        when {
            fallback && hasKey -> {
                binding.apiKeyNote.text = getString(R.string.settings_api_key_fallback)
                binding.apiKeyNote.isVisible = true
            }
            hasKey -> {
                binding.apiKeyNote.text = getString(R.string.settings_api_key_encrypted_note)
                binding.apiKeyNote.isVisible = true
            }
            else -> binding.apiKeyNote.isVisible = false
        }
        binding.btnClearApiKey.isEnabled = hasKey
        binding.baseUrlCurrent.text = getString(R.string.settings_base_url_current, graph.chat.apiBaseUrl())
        binding.modelCurrent.text = describeCurrentModel()
        binding.searchEngineValue.text = engineDisplayName(graph.chat.searchEngine())
        binding.searchCountValue.text = getString(R.string.settings_search_count_value, graph.chat.searchResultCount())
        val state = graph.chat.state()
        if (binding.switchWebSearch.isChecked != state.webSearchEnabled) {
            binding.switchWebSearch.isChecked = state.webSearchEnabled
        }
        binding.contextCountValue.text = getString(R.string.settings_context_count_value, state.contextMessageLimit)
        binding.retentionValue.text = getString(R.string.settings_retention_value, state.maxNonPinned)
        binding.aboutVersion.text = getString(R.string.settings_version, BuildConfig.VERSION_NAME)
        renderUpdateState(graph.updates.state())
        if (!refreshingModels) {
            binding.btnRefreshModels.isEnabled = true
            binding.btnRefreshModels.text = getString(R.string.settings_model_refresh)
        }
        if (!testing) {
            binding.btnTestConnection.isEnabled = true
            binding.btnTestConnection.text = getString(R.string.settings_test)
        }
        renderQuota()
    }

    private fun safeHasApiKey(): Boolean = try {
        graph.chat.hasApiKey()
    } catch (_: Throwable) {
        false
    }

    private fun safeHasStoredApiKey(): Boolean = try {
        graph.chat.hasStoredApiKey()
    } catch (_: Throwable) {
        false
    }

    private fun describeCurrentModel(): String {
        val state = graph.chat.state()
        val model = graph.chat.models().firstOrNull { it.id == state.selectedModelId }
        if (model == null) return getString(R.string.settings_model_none)
        val name = when {
            model.name.isNotBlank() -> model.name.trim()
            model.id.isNotBlank() -> model.id
            else -> getString(R.string.model_name_unknown)
        }
        val meta = when {
            model.isFree -> getString(R.string.model_meta_usage_free)
            model.monthlyUsageUsd != null -> getString(R.string.model_meta_usage, model.monthlyUsageUsd)
            else -> null
        }
        return if (meta != null) {
            getString(R.string.settings_model_usage_current, name, meta)
        } else {
            getString(R.string.settings_model_current, name)
        }
    }

    private fun engineDisplayName(engine: String): String {
        val values = resources.getStringArray(R.array.search_engine_values)
        val names = resources.getStringArray(R.array.search_engine_names)
        val index = values.indexOf(engine)
        return if (index >= 0 && index < names.size) names[index] else engine
    }

    // ---------------------------------------------------------------- API key

    private fun applyApiKeyVisibility() {
        val edit = binding.apiKeyInput
        val length = edit.text?.length ?: 0
        val selection = edit.selectionStart.takeIf { it in 0..length } ?: length
        edit.inputType = if (apiKeyVisible) {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        } else {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        edit.setSelection(selection.coerceIn(0, edit.text?.length ?: 0))
        binding.btnToggleApiKey.setImageResource(
            if (apiKeyVisible) R.drawable.ic_visibility else R.drawable.ic_visibility_off
        )
        binding.btnToggleApiKey.contentDescription = getString(
            if (apiKeyVisible) R.string.settings_api_key_toggle_hide else R.string.settings_api_key_toggle_show
        )
    }

    private fun saveApiKey() {
        val key = binding.apiKeyInput.text?.toString()?.trim().orEmpty()
        if (key.isEmpty()) {
            toast(R.string.settings_api_key_empty)
            return
        }
        val result = try {
            graph.chat.saveApiKey(key)
        } catch (e: Throwable) {
            toast(e.message?.takeIf { it.isNotBlank() } ?: getString(R.string.toast_failed))
            return
        }
        if (result.saved) {
            toast(
                if (result.encrypted) R.string.settings_api_key_saved else R.string.settings_api_key_saved_plain
            )
            binding.apiKeyInput.setText("")
            hideKeyboard()
            quotaSummary = null
            quotaError = null
            refreshUi()
            refreshQuota(force = true)
        } else {
            toast(result.message?.takeIf { it.isNotBlank() } ?: getString(R.string.toast_failed))
        }
    }

    private fun confirmClearApiKey() {
        if (!safeHasStoredApiKey()) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_api_key_clear_title)
            .setMessage(R.string.settings_api_key_clear_message)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.settings_api_key_clear_confirm) { _, _ ->
                graph.chat.clearApiKey()
                toast(R.string.settings_api_key_cleared)
                quotaSummary = null
                quotaError = null
                refreshUi()
                refreshQuota(force = true)
            }
            .show()
    }

    // ---------------------------------------------------------------- updater

    private fun onUpdateAction() {
        when (val current = graph.updates.state()) {
            is UpdateState.Available -> graph.updates.download()
            is UpdateState.Ready -> startInstall(current)
            is UpdateState.Failed -> {
                if (!graph.updates.hasConfiguredSource()) return
                if (current.manifest != null) graph.updates.download() else graph.updates.check()
            }
            is UpdateState.Checking, is UpdateState.Downloading -> Unit
            else -> graph.updates.check()
        }
    }

    private fun renderUpdateState(state: UpdateState) {
        binding.updateCurrentVersion.text = getString(
            R.string.settings_update_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE
        )
        val action = binding.btnUpdateAction
        val cancel = binding.btnUpdateCancel
        val progress = binding.updateProgress
        val status = binding.updateStatus
        val notes = binding.updateNotes
        progress.isVisible = false
        cancel.isVisible = false
        notes.isVisible = false
        val configured = graph.updates.hasConfiguredSource()
        when (state) {
            UpdateState.Idle -> {
                status.text = getString(
                    if (configured) R.string.settings_update_idle else R.string.settings_update_no_source
                )
                action.text = getString(R.string.settings_update_check)
                action.isEnabled = configured
            }
            UpdateState.Checking -> {
                status.text = getString(R.string.settings_update_checking)
                action.text = getString(R.string.settings_update_checking)
                action.isEnabled = false
            }
            is UpdateState.UpToDate -> {
                status.text = getString(R.string.settings_update_up_to_date, state.latestVersion)
                action.text = getString(R.string.settings_update_check_again)
                action.isEnabled = true
            }
            is UpdateState.Available -> {
                status.text = getString(
                    R.string.settings_update_available,
                    state.manifest.versionName,
                    formatUpdateBytes(state.manifest.size)
                )
                action.text = getString(R.string.settings_update_download, state.manifest.versionName)
                action.isEnabled = true
                showUpdateNotes(state.manifest.notes)
            }
            is UpdateState.Downloading -> {
                val total = if (state.total > 0L) state.total else state.manifest.size
                val percent = if (total > 0L) ((state.downloaded * 100L) / total).toInt().coerceIn(0, 100) else 0
                progress.isVisible = true
                progress.progress = percent
                status.text = getString(
                    R.string.settings_update_progress,
                    percent,
                    formatUpdateBytes(state.downloaded),
                    formatUpdateBytes(total)
                )
                action.text = getString(R.string.settings_update_downloading)
                action.isEnabled = false
                cancel.isVisible = true
            }
            is UpdateState.Ready -> {
                status.text = getString(R.string.settings_update_ready, state.manifest.versionName)
                action.text = getString(R.string.settings_update_install)
                action.isEnabled = true
                showUpdateNotes(state.manifest.notes)
            }
            is UpdateState.Failed -> {
                status.text = state.message
                action.text = getString(
                    if (state.manifest != null) R.string.settings_update_retry_download
                    else R.string.settings_update_recheck
                )
                action.isEnabled = configured
                if (state.manifest != null) showUpdateNotes(state.manifest.notes)
            }
        }
        status.setTextColor(
            ContextCompat.getColor(
                this,
                if (state is UpdateState.Failed) R.color.danger else R.color.text_secondary
            )
        )
    }

    private fun showUpdateNotes(notes: String) {
        val trimmed = notes.trim()
        if (trimmed.isEmpty()) return
        binding.updateNotes.text = getString(R.string.settings_update_notes, trimmed)
        binding.updateNotes.isVisible = true
    }

    private fun startInstall(state: UpdateState.Ready) {
        val updatesDir = File(filesDir, "updates").canonicalFile
        val file = try {
            state.file.canonicalFile
        } catch (e: Exception) {
            toast(R.string.settings_update_install_not_found)
            return
        }
        val withinCache = file.path.startsWith(updatesDir.path + File.separator)
        if (!withinCache || !file.isFile || file.length() != state.manifest.size) {
            toast(R.string.settings_update_install_not_found)
            return
        }
        if (!packageManager.canRequestPackageInstalls()) {
            pendingInstallAfterPermission = true
            toast(R.string.settings_update_install_need_permission)
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (e: Exception) {
                pendingInstallAfterPermission = false
                toast(getString(R.string.settings_update_install_failed, e.message ?: getString(R.string.chat_error_unknown)))
            }
            return
        }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                clipData = ClipData.newRawUri("apk", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (e: Exception) {
            toast(getString(R.string.settings_update_install_failed, e.message ?: getString(R.string.chat_error_unknown)))
        }
    }

    private fun formatUpdateBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return if (safe >= 1024L * 1024L) {
            String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
        } else {
            String.format(Locale.US, "%.0f KB", safe / 1024.0)
        }
    }

    // ---------------------------------------------------------------- base url

    private fun saveBaseUrl() {
        val url = binding.baseUrlInput.text?.toString()?.trim().orEmpty()
        if (graph.chat.setBaseUrl(url)) {
            binding.baseUrlInput.setText("")
            hideKeyboard()
            toast(R.string.settings_base_url_saved)
            quotaSummary = null
            quotaError = null
            refreshUi()
            refreshQuota(force = true)
        } else {
            toast(R.string.settings_base_url_invalid)
        }
    }

    // ---------------------------------------------------------------- quota

    private fun refreshQuota(force: Boolean) {
        if (!::graph.isInitialized || !::binding.isInitialized) return
        val now = System.currentTimeMillis()
        if (!force && (quotaLoading || now - quotaLastAttemptAt < QUOTA_AUTO_REFRESH_MS)) return
        quotaLastAttemptAt = now
        val seq = ++quotaRequestSeq
        if (!safeHasApiKey()) {
            quotaLoading = false
            quotaSummary = null
            quotaError = getString(R.string.settings_quota_need_key)
            renderQuota()
            return
        }
        quotaLoading = true
        quotaError = null
        renderQuota()
        graph.chat.fetchQuota { result ->
            if (isFinishing || isDestroyed || seq != quotaRequestSeq) return@fetchQuota
            quotaLoading = false
            result.onSuccess { summary ->
                quotaSummary = summary
                quotaError = null
                renderQuota()
            }.onFailure { error ->
                quotaError = error.message?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.chat_error_unknown)
                renderQuota()
            }
        }
    }

    private fun renderQuota() {
        if (!::binding.isInitialized) return
        binding.btnRefreshQuota.isEnabled = !quotaLoading
        binding.btnRefreshQuota.text = getString(
            if (quotaLoading) R.string.settings_quota_refreshing else R.string.settings_quota_refresh
        )
        val summary = quotaSummary
        val rolling = summary?.rolling
        val weekly = summary?.weekly
        val monthly = summary?.monthly
        val hasWindows = rolling != null || weekly != null || monthly != null
        binding.quotaWindows.isVisible = hasWindows
        if (hasWindows) {
            renderQuotaWindow(binding.quotaRolling, getString(R.string.settings_quota_rolling), rolling)
            renderQuotaWindow(binding.quotaWeekly, getString(R.string.settings_quota_weekly), weekly)
            renderQuotaWindow(binding.quotaMonthly, getString(R.string.settings_quota_monthly), monthly)
        }
        val error = quotaError
        val status = when {
            quotaLoading -> getString(R.string.settings_quota_loading)
            error != null -> getString(R.string.settings_quota_failed, error)
            summary == null -> null
            !hasWindows -> getString(R.string.settings_quota_empty)
            else -> null
        }
        if (status != null) {
            binding.quotaStatus.text = status
            binding.quotaStatus.setTextColor(
                ContextCompat.getColor(this, if (error != null) R.color.danger else R.color.text_secondary)
            )
            binding.quotaStatus.isVisible = true
        } else {
            binding.quotaStatus.isVisible = false
        }
        renderAllowance()
    }

    private fun renderQuotaWindow(
        view: ViewQuotaWindowBinding,
        label: String,
        window: OpenCodeClient.UsageWindow?
    ) {
        if (window == null) {
            view.root.isVisible = false
            return
        }
        view.root.isVisible = true
        view.quotaLabel.text = label
        view.quotaPercent.text = getString(R.string.settings_quota_percent, QuotaFormatter.formatPercent(window.usedPercent))
        view.quotaProgress.progress = QuotaFormatter.progress(window.usedPercent)
        val parsed = QuotaFormatter.parseStatus(window.status)
        val limited = parsed?.limited == true
        val percent = window.usedPercent ?: 0.0
        val tint = when {
            limited -> R.color.danger
            percent >= 90.0 -> R.color.warning
            else -> R.color.brand_primary
        }
        view.quotaProgress.progressTintList = ColorStateList.valueOf(ContextCompat.getColor(this, tint))
        view.quotaPercent.setTextColor(
            ContextCompat.getColor(this, if (limited) R.color.danger else R.color.text_primary)
        )
        val reset = QuotaFormatter.formatReset(window.resetsAt, System.currentTimeMillis())
        val resetText = when {
            reset == null -> getString(R.string.settings_quota_reset_unknown)
            reset.countdown != null -> getString(
                R.string.settings_quota_reset_countdown,
                reset.localTime,
                reset.countdown
            )
            else -> getString(R.string.settings_quota_reset, reset.localTime)
        }
        val statusText = when {
            parsed == null -> null
            parsed.limited -> getString(R.string.settings_quota_status_rate_limited)
            else -> getString(R.string.settings_quota_status_other, parsed.raw)
        }
        view.quotaReset.text = if (statusText != null) "$statusText · $resetText" else resetText
        view.quotaReset.setTextColor(
            ContextCompat.getColor(this, if (limited) R.color.danger else R.color.text_secondary)
        )
    }

    private fun renderAllowance() {
        val usd = graph.settings.lastAllowanceUsd
        val at = graph.settings.lastAllowanceAt
        binding.quotaAllowance.text = if (usd == null || at <= 0L) {
            getString(R.string.settings_quota_allowance_none)
        } else {
            getString(
                R.string.settings_quota_allowance,
                QuotaFormatter.formatAllowance(usd),
                QuotaFormatter.formatTimestamp(at)
            )
        }
    }

    // ---------------------------------------------------------------- models & connection

    private fun refreshModels() {
        if (refreshingModels) return
        refreshingModels = true
        binding.btnRefreshModels.isEnabled = false
        binding.btnRefreshModels.text = getString(R.string.settings_model_refreshing)
        graph.chat.refreshModels { result ->
            if (isFinishing || isDestroyed) return@refreshModels
            refreshingModels = false
            binding.btnRefreshModels.isEnabled = true
            binding.btnRefreshModels.text = getString(R.string.settings_model_refresh)
            result.onSuccess { list ->
                toast(getString(R.string.settings_model_refresh_ok, list.size))
                refreshUi()
            }.onFailure { error ->
                val detail = error.message?.takeIf { it.isNotBlank() } ?: getString(R.string.chat_error_unknown)
                toast(getString(R.string.settings_model_refresh_failed, detail))
            }
        }
    }

    private fun testConnection() {
        if (testing) return
        if (!safeHasApiKey() && graph.chat.requiresApiKey()) {
            toast(R.string.settings_test_need_key)
            return
        }
        testing = true
        binding.btnTestConnection.isEnabled = false
        binding.btnTestConnection.text = getString(R.string.settings_testing)
        binding.testResult.isVisible = false
        graph.chat.testConnection { result ->
            if (isFinishing || isDestroyed) return@testConnection
            testing = false
            binding.btnTestConnection.isEnabled = true
            binding.btnTestConnection.text = getString(R.string.settings_test)
            result.onSuccess { message ->
                val text = getString(
                    R.string.settings_test_ok,
                    message.trim().ifEmpty { getString(R.string.action_ok) }
                )
                binding.testResult.text = text
                binding.testResult.setTextColor(ContextCompat.getColor(this, R.color.success))
                binding.testResult.isVisible = true
                toast(text)
            }.onFailure { error ->
                val detail = error.message?.takeIf { it.isNotBlank() } ?: getString(R.string.chat_error_unknown)
                val text = getString(R.string.settings_test_failed, detail)
                binding.testResult.text = text
                binding.testResult.setTextColor(ContextCompat.getColor(this, R.color.danger))
                binding.testResult.isVisible = true
                toast(text)
            }
        }
    }

    private fun showModelPicker() {
        if (modelDialog?.isShowing == true) return
        val dialogBinding = DialogModelPickerBinding.inflate(layoutInflater)
        val adapter = ModelAdapter { model ->
            graph.chat.selectModel(model.id)
            modelDialog?.dismiss()
            refreshUi()
        }
        dialogBinding.modelList.layoutManager = LinearLayoutManager(this)
        dialogBinding.modelList.adapter = adapter
        val models = graph.chat.models()
        adapter.submit(models, graph.chat.state().selectedModelId)
        dialogBinding.modelListEmpty.isVisible = models.isEmpty()
        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dialogBinding.root)
            .create()
        modelDialog = dialog
        dialogBinding.btnModelRefresh.setOnClickListener {
            refreshModelsInPicker(dialogBinding, adapter)
        }
        dialog.setOnDismissListener { modelDialog = null }
        dialog.show()
    }

    private fun refreshModelsInPicker(dialogBinding: DialogModelPickerBinding, adapter: ModelAdapter) {
        val button = dialogBinding.btnModelRefresh
        if (!button.isEnabled) return
        val previousText = button.text
        button.isEnabled = false
        button.text = getString(R.string.settings_model_refreshing)
        graph.chat.refreshModels { result ->
            if (isFinishing || isDestroyed) return@refreshModels
            button.isEnabled = true
            button.text = previousText
            result.onSuccess { list ->
                adapter.submit(list, graph.chat.state().selectedModelId)
                dialogBinding.modelListEmpty.isVisible = list.isEmpty()
                refreshUi()
            }.onFailure { error ->
                val detail = error.message?.takeIf { it.isNotBlank() } ?: getString(R.string.chat_error_unknown)
                toast(getString(R.string.settings_model_refresh_failed, detail))
                if (adapter.itemCount == 0) dialogBinding.modelListEmpty.isVisible = true
            }
        }
    }

    // ---------------------------------------------------------------- search settings

    private fun showSearchEngineDialog() {
        val values = resources.getStringArray(R.array.search_engine_values)
        val names = resources.getStringArray(R.array.search_engine_names)
        val current = graph.chat.searchEngine()
        val checked = values.indexOf(current).coerceAtLeast(0)
        val items: Array<CharSequence> = Array(names.size) { index ->
            val value = values.getOrNull(index)
            if (value == "auto") {
                getString(R.string.settings_search_engine_auto_desc)
            } else {
                names[index]
            }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_search_engine_dialog_title)
            .setSingleChoiceItems(items, checked) { dialog, which ->
                val value = values.getOrNull(which) ?: "auto"
                graph.chat.setSearchEngine(value)
                dialog.dismiss()
                refreshUi()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showSearchCountDialog() {
        val options = resources.getStringArray(R.array.search_count_options)
        val counts = (3..10).toList()
        val current = graph.chat.searchResultCount()
        val checked = (current - 3).coerceIn(0, counts.size - 1)
        val items: Array<CharSequence> = Array(options.size) { index -> options[index] }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_search_count_dialog_title)
            .setSingleChoiceItems(items, checked) { dialog, which ->
                val count = counts.getOrNull(which) ?: 6
                graph.chat.setSearchResultCount(count)
                dialog.dismiss()
                refreshUi()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    // ---------------------------------------------------------------- storage & danger

    private fun showContextCountDialog() {
        val dialogBinding = DialogEditTextBinding.inflate(layoutInflater)
        val input = dialogBinding.editTextInput
        input.inputType = InputType.TYPE_CLASS_NUMBER
        input.filters = arrayOf<InputFilter>(InputFilter.LengthFilter(3))
        val minLimit = SettingsStore.MIN_CONTEXT_MESSAGE_LIMIT
        val maxLimit = SettingsStore.MAX_CONTEXT_MESSAGE_LIMIT
        val current = graph.chat.state().contextMessageLimit.coerceIn(minLimit, maxLimit)
        input.setText(current.toString())
        input.setSelection(input.text?.length ?: 0)
        input.hint = getString(R.string.settings_context_count_label)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_context_count_dialog_title)
            .setMessage(getString(R.string.settings_context_count_dialog_message, current))
            .setView(dialogBinding.root)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.settings_context_count_confirm, null)
            .create()
        dialog.setOnShowListener {
            val messageView = dialog.findViewById<TextView>(android.R.id.message)
            input.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val parsed = s?.toString()?.trim()?.toIntOrNull()
                    if (parsed != null && parsed in minLimit..maxLimit && messageView != null) {
                        messageView.text = getString(R.string.settings_context_count_dialog_message, parsed)
                    }
                }
            })
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val raw = input.text?.toString()?.trim().orEmpty()
                val value = raw.toIntOrNull()
                if (value == null || value !in minLimit..maxLimit) {
                    toast(R.string.settings_context_count_invalid)
                } else {
                    graph.chat.setContextMessageLimit(value)
                    toast(R.string.settings_context_count_saved)
                    dialog.dismiss()
                    refreshUi()
                }
            }
        }
        dialog.show()
    }

    private fun showRetentionDialog() {
        val dialogBinding = DialogEditTextBinding.inflate(layoutInflater)
        val input = dialogBinding.editTextInput
        input.inputType = InputType.TYPE_CLASS_NUMBER
        input.filters = arrayOf<InputFilter>(InputFilter.LengthFilter(3))
        val current = graph.chat.state().maxNonPinned.coerceIn(0, 500)
        input.setText(current.toString())
        input.setSelection(input.text?.length ?: 0)
        input.hint = getString(R.string.settings_retention_label)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_retention_dialog_title)
            .setMessage(getString(R.string.settings_retention_dialog_message, current))
            .setView(dialogBinding.root)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.settings_retention_confirm, null)
            .create()
        dialog.setOnShowListener {
            val messageView = dialog.findViewById<TextView>(android.R.id.message)
            input.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val parsed = s?.toString()?.trim()?.toIntOrNull()
                    if (parsed != null && parsed in 0..500 && messageView != null) {
                        messageView.text = getString(R.string.settings_retention_dialog_message, parsed)
                    }
                }
            })
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val raw = input.text?.toString()?.trim().orEmpty()
                val value = raw.toIntOrNull()
                if (value == null || value !in 0..500) {
                    toast(R.string.settings_retention_invalid)
                } else {
                    graph.chat.setMaxNonPinned(value)
                    toast(R.string.settings_retention_saved)
                    dialog.dismiss()
                    refreshUi()
                }
            }
        }
        dialog.show()
    }

    private fun confirmClearHistory() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_all_title)
            .setMessage(R.string.delete_all_message)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.delete_all_confirm) { _, _ ->
                graph.chat.deleteAllConversations()
                toast(R.string.toast_all_deleted)
                refreshUi()
            }
            .show()
    }

    private fun showPrivacyDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_privacy_title)
            .setMessage(R.string.settings_privacy_body)
            .setPositiveButton(R.string.action_close, null)
            .show()
    }

    private fun hideKeyboard() {
        val manager = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        manager?.hideSoftInputFromWindow(binding.root.windowToken, 0)
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun toast(resId: Int) {
        toast(getString(resId))
    }

    companion object {
        private const val QUOTA_AUTO_REFRESH_MS = 60_000L
    }
}
