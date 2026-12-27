package com.simplevpn.xray

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.simplevpn.xray.databinding.ActivityMainBinding
import com.simplevpn.xray.databinding.DialogAddLinkBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var profileStore: ProfileStore
    private lateinit var adapter: ProfileAdapter

    private var profiles: List<VlessProfile> = emptyList()
    private var selectedProfileId: String? = null
    private val pingingIds = mutableSetOf<String>()
    private var pendingConnectProfileId: String? = null
    private var timerJob: Job? = null

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val targetId = pendingConnectProfileId ?: profileStore.getSelectedProfile()?.id
            pendingConnectProfileId = null
            if (targetId != null) {
                XrayVpnService.connect(this, targetId)
            }
        } else {
            pendingConnectProfileId = null
            Toast.makeText(this, "Разрешение на VPN не предоставлено", Toast.LENGTH_SHORT).show()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Notification is optional for VPN operation */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets()
        requestNotificationPermissionIfNeeded()

        profileStore = ProfileStore(this)
        setupUi()
        loadProfiles()
        observeVpnState()
    }

    private fun applyWindowInsets() {
        val basePaddingLeft = binding.rootContainer.paddingLeft
        val basePaddingRight = binding.rootContainer.paddingRight
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(
                basePaddingLeft + bars.left,
                bars.top,
                basePaddingRight + bars.right,
                bars.bottom
            )
            insets
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun setupUi() {
        binding.tvCoreVersion.text = XrayCoreHelper.getCoreVersion()
            .substringAfter("Xray-core ", "Xray-core")
            .let { if (it.startsWith("v")) "Xray $it" else "Xray v$it" }

        adapter = ProfileAdapter(
            onSelect = { profile -> selectProfile(profile) },
            onPing = { profile -> pingProfile(profile) },
            onDelete = { profile -> confirmDeleteProfile(profile) }
        )
        binding.rvProfiles.layoutManager = LinearLayoutManager(this)
        binding.rvProfiles.adapter = adapter

        binding.btnPower.setOnClickListener { onPowerClicked() }
        binding.btnAddLink.setOnClickListener { showAddLinkDialog() }
    }

    private fun loadProfiles() {
        profiles = profileStore.getProfiles()
        selectedProfileId = profileStore.getSelectedProfile()?.id
        if (selectedProfileId != null) {
            profileStore.setSelectedProfileId(selectedProfileId)
        }
        refreshProfilesList()
    }

    private fun refreshProfilesList() {
        val uiState = VpnStateHolder.uiState.value
        val activeConnectedId = if (uiState.state == ConnectionState.CONNECTED) {
            uiState.activeProfileId
        } else {
            null
        }
        adapter.submitList(profiles.toList())
        adapter.updateMeta(selectedProfileId, activeConnectedId, pingingIds.toSet())

        val isEmpty = profiles.isEmpty()
        binding.emptyCard.visibility = if (isEmpty) View.VISIBLE else View.GONE
        binding.rvProfiles.visibility = if (isEmpty) View.GONE else View.VISIBLE
    }

    private fun onPowerClicked() {
        when (VpnStateHolder.uiState.value.state) {
            ConnectionState.CONNECTED, ConnectionState.CONNECTING -> {
                XrayVpnService.disconnect(this)
            }

            ConnectionState.DISCONNECTING -> Unit

            ConnectionState.DISCONNECTED, ConnectionState.ERROR -> {
                val target = profileStore.getSelectedProfile()
                if (target == null) {
                    Toast.makeText(this, "Сначала добавьте ссылку vless://", Toast.LENGTH_SHORT).show()
                    showAddLinkDialog()
                    return
                }
                startVpnWithPermissionCheck(target.id)
            }
        }
    }

    private fun startVpnWithPermissionCheck(profileId: String) {
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            pendingConnectProfileId = profileId
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            XrayVpnService.connect(this, profileId)
        }
    }

    private fun selectProfile(profile: VlessProfile) {
        if (selectedProfileId == profile.id) return
        selectedProfileId = profile.id
        profileStore.setSelectedProfileId(profile.id)
        refreshProfilesList()

        val state = VpnStateHolder.uiState.value.state
        if (state == ConnectionState.CONNECTED) {
            startVpnWithPermissionCheck(profile.id)
        } else {
            updateSubStatus(VpnStateHolder.uiState.value)
        }
    }

    private fun pingProfile(profile: VlessProfile) {
        if (profile.id in pingingIds) return
        pingingIds.add(profile.id)
        refreshProfilesList()

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                XrayCoreHelper.measureDelay(applicationContext, profile)
            }
            pingingIds.remove(profile.id)
            val latencyMs = result.getOrElse { -1L }
            profiles = profileStore.updateLatency(profile.id, latencyMs)
            refreshProfilesList()
        }
    }

    private fun confirmDeleteProfile(profile: VlessProfile) {
        MaterialAlertDialogBuilder(this, R.style.Dialog_XraySimpleVpn)
            .setTitle(R.string.delete_title)
            .setMessage(profile.displayName)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete_confirm) { _, _ ->
                val state = VpnStateHolder.uiState.value
                if ((state.state == ConnectionState.CONNECTED || state.state == ConnectionState.CONNECTING) &&
                    state.activeProfileId == profile.id
                ) {
                    XrayVpnService.disconnect(this)
                }
                profiles = profileStore.deleteProfile(profile.id)
                selectedProfileId = profileStore.getSelectedProfile()?.id
                refreshProfilesList()
                updateSubStatus(VpnStateHolder.uiState.value)
            }
            .show()
    }

    private fun showAddLinkDialog() {
        val dialogBinding = DialogAddLinkBinding.inflate(layoutInflater)

        dialogBinding.btnPaste.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
            if (!clipText.isNullOrBlank()) {
                dialogBinding.etLink.setText(clipText.trim())
                dialogBinding.etLink.setSelection(dialogBinding.etLink.text?.length ?: 0)
                dialogBinding.tilLink.error = null
            } else {
                Toast.makeText(this, "Буфер обмена пуст", Toast.LENGTH_SHORT).show()
            }
        }

        val dialog = MaterialAlertDialogBuilder(this, R.style.Dialog_XraySimpleVpn)
            .setTitle(R.string.dialog_add_title)
            .setView(dialogBinding.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
            .create()

        dialog.setOnShowListener {
            val saveButton = dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
            saveButton.setOnClickListener {
                val input = dialogBinding.etLink.text?.toString().orEmpty()
                when (val result = VlessParser.parse(input)) {
                    is VlessParser.ParseResult.Error -> {
                        dialogBinding.tilLink.error = result.message
                    }

                    is VlessParser.ParseResult.Success -> {
                        profiles = profileStore.addProfile(result.profile)
                        selectedProfileId = result.profile.id
                        refreshProfilesList()
                        updateSubStatus(VpnStateHolder.uiState.value)
                        Toast.makeText(
                            this,
                            "Добавлен сервер: ${result.profile.displayName}",
                            Toast.LENGTH_SHORT
                        ).show()
                        dialog.dismiss()
                    }
                }
            }
        }

        dialog.show()
    }

    private fun observeVpnState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                VpnStateHolder.uiState.collect { uiState ->
                    renderState(uiState)
                }
            }
        }
    }

    private fun renderState(uiState: VpnUiState) {
        val statusRes = when (uiState.state) {
            ConnectionState.DISCONNECTED -> R.string.status_disconnected
            ConnectionState.CONNECTING -> R.string.status_connecting
            ConnectionState.CONNECTED -> R.string.status_connected
            ConnectionState.DISCONNECTING -> R.string.status_disconnecting
            ConnectionState.ERROR -> R.string.status_error
        }
        binding.tvStatus.setText(statusRes)

        val accentColor = ContextCompat.getColor(
            this,
            when (uiState.state) {
                ConnectionState.CONNECTED -> R.color.state_connected
                ConnectionState.CONNECTING, ConnectionState.DISCONNECTING -> R.color.state_connecting
                ConnectionState.ERROR -> R.color.state_error
                ConnectionState.DISCONNECTED -> R.color.state_disconnected
            }
        )
        val glowColor = ContextCompat.getColor(
            this,
            when (uiState.state) {
                ConnectionState.CONNECTED -> R.color.state_connected_glow
                ConnectionState.CONNECTING, ConnectionState.DISCONNECTING -> R.color.state_connecting_glow
                ConnectionState.ERROR -> R.color.state_disconnected_glow
                ConnectionState.DISCONNECTED -> R.color.state_disconnected_glow
            }
        )

        (binding.statusDot.background.mutate() as? GradientDrawable)?.setColor(accentColor)
        (binding.powerGlow.background.mutate() as? GradientDrawable)?.setColor(glowColor)
        (binding.btnPower.background.mutate() as? GradientDrawable)?.setStroke(dpToPx(3), accentColor)
        binding.ivPowerIcon.setColorFilter(accentColor)

        val isTransitioning = uiState.state == ConnectionState.CONNECTING ||
            uiState.state == ConnectionState.DISCONNECTING
        binding.progressConnecting.visibility = if (isTransitioning) View.VISIBLE else View.GONE
        binding.btnPower.contentDescription = if (uiState.state == ConnectionState.CONNECTED) {
            getString(R.string.tap_to_disconnect)
        } else {
            getString(R.string.tap_to_connect)
        }

        if (!uiState.errorMessage.isNullOrBlank()) {
            binding.tvError.visibility = View.VISIBLE
            binding.tvError.text = uiState.errorMessage
        } else {
            binding.tvError.visibility = View.GONE
        }

        updateSubStatus(uiState)

        if (uiState.state == ConnectionState.CONNECTED) {
            binding.statsLayout.visibility = View.VISIBLE
            binding.tvTraffic.text = "↑ ${formatBytes(uiState.txBytes)}  •  ↓ ${formatBytes(uiState.rxBytes)}"
            val ip = uiState.exitIp
            when {
                !ip.isNullOrBlank() -> {
                    val flag = ExitGeoIpLookup.countryCodeToFlag(uiState.exitCountryCode)
                    val label = if (flag.isNotEmpty()) "$flag $ip" else ip
                    binding.tvExitIp.text = label
                    binding.tvExitIp.visibility = View.VISIBLE
                }

                uiState.exitIpLoading -> {
                    binding.tvExitIp.text = "Определение IP…"
                    binding.tvExitIp.visibility = View.VISIBLE
                }

                else -> {
                    binding.tvExitIp.visibility = View.GONE
                }
            }
            startTimer(uiState.connectedSinceMs)
        } else {
            stopTimer()
            binding.tvExitIp.visibility = View.GONE
            binding.statsLayout.visibility = View.INVISIBLE
        }

        refreshProfilesList()
    }

    private fun updateSubStatus(uiState: VpnUiState) {
        val selected = profiles.firstOrNull { it.id == selectedProfileId }
        binding.tvSubStatus.text = when (uiState.state) {
            ConnectionState.CONNECTED -> uiState.activeProfileName ?: selected?.displayName.orEmpty()
            ConnectionState.CONNECTING -> uiState.activeProfileName ?: selected?.displayName.orEmpty()
            ConnectionState.DISCONNECTING -> "Закрываем соединение…"
            ConnectionState.ERROR -> getString(R.string.tap_to_connect)
            ConnectionState.DISCONNECTED -> selected?.displayName ?: getString(R.string.tap_to_connect)
        }
    }

    private fun startTimer(sinceMs: Long) {
        if (timerJob?.isActive == true) return
        val start = if (sinceMs > 0L) sinceMs else System.currentTimeMillis()
        timerJob = lifecycleScope.launch {
            while (isActive) {
                val elapsedSec = ((System.currentTimeMillis() - start) / 1000L).coerceAtLeast(0L)
                val hours = elapsedSec / 3600L
                val minutes = (elapsedSec % 3600L) / 60L
                val seconds = elapsedSec % 60L
                binding.tvTimer.text = String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
                delay(1000L)
            }
        }
    }

    private fun stopTimer() {
        timerJob?.cancel()
        timerJob = null
        binding.tvTimer.text = "00:00:00"
    }

    private fun formatBytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        return when {
            b < 1024L -> "$b Б"
            b < 1024L * 1024L -> String.format(Locale.US, "%.1f КБ", b / 1024.0)
            b < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f МБ", b / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f ГБ", b / (1024.0 * 1024.0 * 1024.0))
        }
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }
}
