package com.openautolink.app.transport.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import com.openautolink.app.carplay.OalCarPlayRuntime
import com.openautolink.app.diagnostics.OalLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map

/** GM's protected HFP-client receipts are read-only; none of these operations select a BT profile. */
internal class GmConnectedPhoneSource private constructor(
    private val context: Context,
    private val power: () -> GmIgnitionEpoch,
) {
    private val mutable = MutableStateFlow(VehiclePhoneHandoffState())
    private val wppBonds = VehiclePhoneWppBonds()
    val state = mutable.asStateFlow()
    private data class StampedSelection(val generation: Long, val state: VehiclePhoneHandoffState)
    private val selection = MutableStateFlow(StampedSelection(-1, mutable.value))
    val projectionUpdates = selection.map { Unit }
    val ignitionOn: Boolean get() = power().running

    fun selectionForProjection(): VehiclePhoneHandoffState? {
        if (!canRead()) {
            // Observed permission/radio loss retires routing hints. Regrant must
            // not resurrect a receipt from before that loss; ordinary bonded
            // WPP eligibility remains independent of this optional snapshot.
            if (selection.value.generation != -1L) {
                mutable.value = mutable.value.reset()
                audioOwners = emptySet()
                selection.value = StampedSelection(-1, mutable.value)
            }
            return null
        }
        val exact = selection.value
        if (!power().permits(exact.generation)) return null
        val state = exact.state
        if (state.hasConnectedPeers && state.single() == null) {
            return state // Ambiguous overlap is a real state; it must not become an unselected fallback.
        }
        val peer = state.single() ?: return state
        return state.takeIf { stillBonded(peer.address) }
    }
    @Volatile private var audioOwners: Set<String> = emptySet()
    val hasActiveHfpAudio: Boolean get() = audioOwners.isNotEmpty()
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private var lastHfpReceipt: String? = null

    private fun recordHfpReceipt(receipt: String) {
        if (lastHfpReceipt != receipt) {
            lastHfpReceipt = receipt
            OalLog.i("GmPhoneSelection", "GM HFP receipt: $receipt")
        }
    }

    internal fun runtimeConnectGranted(): Boolean =
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    // Binder permission, not a permission OAL requests. Only the Bluetooth/system sender can feed this source.
    @SuppressLint("MissingPermission")
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val eventGeneration = power().generation
            try {
                if (selection.value.generation != eventGeneration) mutable.value = mutable.value.reset()
                val current = mutable.value
                if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                    if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR) != BluetoothAdapter.STATE_ON) {
                        wppBonds.revokeAll()
                        mutable.value = current.reset()
                        audioOwners = emptySet()
                    }
                    return
                }
                if (!canRead()) {
                    if (intent.action == CarBluetoothConnectionObserver.HFP_CLIENT_ACTION) {
                        recordHfpReceipt(if (runtimeConnectGranted()) "blocked_adapter" else "blocked_connect_permission")
                    }
                    mutable.value = current.reset(); audioOwners = emptySet(); return
                }
                @Suppress("DEPRECATION")
                val device = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                device ?: return
                val address = device.address
                when (intent.action) {
                    CarBluetoothConnectionObserver.HFP_CLIENT_ACTION -> {
                        val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                        val previous = intent.getIntExtra(BluetoothProfile.EXTRA_PREVIOUS_STATE, -1)
                        if (state == BluetoothProfile.STATE_CONNECTED && device.bondState == BluetoothDevice.BOND_BONDED) {
                            val iap2 = device.offersIap2()
                            recordHfpReceipt(if (iap2) "connected_iap2" else "connected_capability_unknown")
                            mutable.value = current.connected(address, iap2)
                            // Only ask SDP for GM's already-connected peer, never for the bond list.
                            if (!iap2 && !current.contains(address) && mutable.value.contains(address) &&
                                context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED) {
                                runCatching { device.fetchUuidsWithSdp() }
                            }
                        } else if (state == BluetoothProfile.STATE_DISCONNECTED &&
                            (previous == BluetoothProfile.STATE_CONNECTED || previous == BluetoothProfile.STATE_DISCONNECTING ||
                                current.contains(address))) {
                            recordHfpReceipt("disconnected")
                            mutable.value = current.disconnected(address)
                            audioOwners = audioOwners - address
                        }
                    }
                    CarBluetoothConnectionObserver.HFP_AUDIO_ACTION -> {
                        val wasActive = hasActiveHfpAudio
                        when (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)) {
                            0 -> audioOwners = audioOwners - address
                            1, 2 -> if (audioOwners.size < 16 && device.bondState == BluetoothDevice.BOND_BONDED) audioOwners = audioOwners + address
                        }
                        if (wasActive != hasActiveHfpAudio) mutable.value = current.pulse()
                    }
                    BluetoothDevice.ACTION_UUID -> if (current.contains(address) && device.bondState == BluetoothDevice.BOND_BONDED && device.offersIap2()) {
                        mutable.value = current.iap2Found(address)
                    }
                    BluetoothDevice.ACTION_BOND_STATE_CHANGED -> if (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1) == BluetoothDevice.BOND_NONE) {
                        // Retire this bond's WPP permits even when there was no HFP receipt.
                        wppBonds.revoke(address)
                        val next = current.disconnected(address)
                        mutable.value = if (next === current) current.pulse() else next
                        audioOwners = audioOwners - address
                    }
                }
            } catch (_: SecurityException) {
                wppBonds.revokeAll()
                mutable.value = mutable.value.reset()
            } catch (_: RuntimeException) {
                // Invalid platform receipt supplies no phone authority.
                mutable.value = mutable.value.reset()
            } finally {
                selection.value = StampedSelection(eventGeneration, mutable.value)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun BluetoothDevice.offersIap2(): Boolean = uuids.orEmpty().any {
        it.uuid.toString().equals(OalCarPlayRuntime.IAP2_PHONE_UUID, ignoreCase = true)
    }

    @SuppressLint("MissingPermission")
    fun canRead(): Boolean {
        val readable = runtimeConnectGranted() && runCatching { adapter?.isEnabled == true }.getOrDefault(false)
        if (!readable) wppBonds.revokeAll()
        return readable
    }

    @SuppressLint("MissingPermission")
    fun stillBonded(address: String): Boolean = canRead() && runCatching {
        adapter?.bondedDevices?.any { it.address.equals(address, ignoreCase = true) } == true
    }.getOrDefault(false)

    /** Bind WPP offers independently of the optional HFP selection snapshot. */
    fun bindWppGate(gate: VehiclePhoneWppGate, owner: Any, enabled: () -> Boolean = { true }) {
        fun allowed() = enabled() && !hasActiveHfpAudio
        gate.bind(owner) { address ->
            if (!allowed()) return@bind null
            val bondCurrent = wppBonds.capture(address, ::stillBonded) ?: return@bind null
            if (!allowed()) return@bind null
            return@bind { bondCurrent() && allowed() }
        }
    }

    private fun register() {
        val filter = IntentFilter().apply {
            addAction(CarBluetoothConnectionObserver.HFP_CLIENT_ACTION)
            addAction(CarBluetoothConnectionObserver.HFP_AUDIO_ACTION)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_UUID)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        }
        val trustedSender = "android.permission.BLUETOOTH_PRIVILEGED"
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, trustedSender, null, Context.RECEIVER_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") context.registerReceiver(receiver, filter, trustedSender, null)
    }

    companion object {
        fun startIfSupported(
            context: Context,
            power: () -> GmIgnitionEpoch = com.openautolink.app.input.IgnitionMonitor::gmProjectionEpoch,
        ): GmConnectedPhoneSource? {
            val pm = context.packageManager
            if (!pm.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)) return null
            return try {
                @Suppress("DEPRECATION") val gm = pm.getApplicationInfo("com.gm.hmi.connection", 0)
                if (gm.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) return null
                GmConnectedPhoneSource(context.applicationContext, power).also {
                    it.register()
                    OalLog.i("GmPhoneSelection", "GM HFP receiver registered; connectGranted=${it.runtimeConnectGranted()}")
                }
            } catch (_: PackageManager.NameNotFoundException) { null }
            catch (_: SecurityException) { null }
        }
    }
}
