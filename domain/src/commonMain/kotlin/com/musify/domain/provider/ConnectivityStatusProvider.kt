package com.musify.domain.provider

import kotlinx.coroutines.flow.StateFlow

interface ConnectivityStatusProvider {
    val isOnline: StateFlow<Boolean>
}
