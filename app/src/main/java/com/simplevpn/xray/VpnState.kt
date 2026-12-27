package com.simplevpn.xray

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    DISCONNECTING,
    ERROR
}

data class VpnUiState(
    val state: ConnectionState = ConnectionState.DISCONNECTED,
    val activeProfileId: String? = null,
    val activeProfileName: String? = null,
    val errorMessage: String? = null,
    val connectedSinceMs: Long = 0L,
    val txBytes: Long = 0L,
    val rxBytes: Long = 0L,
    val exitIp: String? = null,
    val exitCountryCode: String? = null,
    val exitCountryName: String? = null,
    val exitIpLoading: Boolean = false
)

object VpnStateHolder {
    private val _uiState = MutableStateFlow(VpnUiState())
    val uiState: StateFlow<VpnUiState> = _uiState.asStateFlow()

    fun update(transform: (VpnUiState) -> VpnUiState) {
        _uiState.value = transform(_uiState.value)
    }

    fun reset(errorMessage: String? = null) {
        _uiState.value = VpnUiState(
            state = if (errorMessage != null) ConnectionState.ERROR else ConnectionState.DISCONNECTED,
            errorMessage = errorMessage
        )
    }
}
