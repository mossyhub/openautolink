package com.openautolink.app.cluster

import com.openautolink.app.navigation.ManeuverState
import com.openautolink.app.navigation.VehicleEnergyForecast
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared navigation state for cluster sessions.
 *
 * Singleton — populated by SessionManager when nav_state arrives from the bridge.
 * Consumed by [ClusterMainSession] to relay Trip data via NavigationManager.
 *
 * Separate from NavigationDisplay (which is per-session) because the cluster service
 * runs in its own process/session lifecycle independent of the main activity.
 */
object ClusterNavigationState {

    private val _state = MutableStateFlow<ManeuverState?>(null)
    val state: StateFlow<ManeuverState?> = _state.asStateFlow()
    private val _routeActive = MutableStateFlow(false)
    internal val routeActive: StateFlow<Boolean> = _routeActive.asStateFlow()
    private var routeEpoch = 0L
    private val _recoveryDemand = MutableStateFlow<Long?>(null)
    internal val recoveryDemand: StateFlow<Long?> = _recoveryDemand.asStateFlow()

    // Revocation survives StateFlow conflation and the consumer's Trip debounce.
    private val _terminalValidity = MutableStateFlow(0L)
    internal val terminalValidity: StateFlow<Long> = _terminalValidity.asStateFlow()
    internal fun isTerminal(maneuver: ManeuverState?): Boolean {
        val name = maneuver?.type?.name?.lowercase() ?: return false
        return listOf("destination", "destination_left", "destination_right", "arrive")
            .any { name.contains(it) }
    }

    internal val isRouteSuppressed: Boolean
        get() = synchronized(ClusterBindingLifecycle.lock) {
            _routeActive.value && _recoveryDemand.value == null
        }

    /** Host stop belongs to the route, not to the replaceable consumer. */
    internal fun suppressCurrentRoute() {
        synchronized(ClusterBindingLifecycle.lock) {
            _recoveryDemand.value = null
        }
    }

    /** Latest route-aware result from Maps and the VEM capacity snapshot used with it. */
    val vehicleEnergyForecast = MutableStateFlow<VehicleEnergyForecast?>(null)
    @Volatile var batteryCapacityWh: Int = 0

    /** Distance unit preference: "auto", "metric", or "imperial". */
    @Volatile
    var distanceUnits: String = "auto"

    /** True when navigation is actively routing. */
    val isActive: Boolean get() = _routeActive.value

    fun update(maneuver: ManeuverState) = com.openautolink.app.carplay.MetadataHostOwnership.process.legacy { updateHost(maneuver) }

    internal fun updateHost(maneuver: ManeuverState?) {
        synchronized(ClusterBindingLifecycle.lock) {
            if (isTerminal(_state.value) && !isTerminal(maneuver)) _terminalValidity.value++
            if (!_routeActive.value) _recoveryDemand.value = ++routeEpoch
            _routeActive.value = true
            _state.value = maneuver
        }
    }

    fun clear() = com.openautolink.app.carplay.MetadataHostOwnership.process.legacy { clearHost() }

    internal fun clearHost() {
        synchronized(ClusterBindingLifecycle.lock) {
            _terminalValidity.value++
            _state.value = null
            _routeActive.value = false
            _recoveryDemand.value = null
            vehicleEnergyForecast.value = null
            com.openautolink.app.chargeprep.ChargePrepMute.endRoute()
        }
    }
}
