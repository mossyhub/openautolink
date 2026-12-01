package com.openautolink.app.transport.bluetooth

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.ParcelUuid
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, manifest = Config.NONE, sdk = [32, 34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class GmConnectedPhoneSourceTest {
    @Test fun `only system GM target registers a sender restricted receiver`() {
        val c = CaptureContext(RuntimeEnvironment.getApplication())
        assertNull(GmConnectedPhoneSource.startIfSupported(c))
        qualifyGm(c, system = false)
        assertNull(GmConnectedPhoneSource.startIfSupported(c))
        qualifyGm(c)
        assertNotNull(GmConnectedPhoneSource.startIfSupported(c))
        assertEquals("android.permission.BLUETOOTH_PRIVILEGED", c.senderPermission)
        assertTrue(c.filter!!.hasAction(CarBluetoothConnectionObserver.HFP_CLIENT_ACTION))
        assertTrue(c.filter!!.hasAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED))
        if (Build.VERSION.SDK_INT >= 33) assertEquals(Context.RECEIVER_EXPORTED, c.flags)
    }

    @Test fun `source observes exact bonded HFP transitions but never chooses from the bond inventory`() {
        val c = CaptureContext(RuntimeEnvironment.getApplication())
        qualifyGm(c)
        val adapter = c.getSystemService(BluetoothManager::class.java)!!.adapter
        shadowOf(adapter).setEnabled(true)
        val first = adapter.getRemoteDevice("02:11:22:33:44:55")
        val second = adapter.getRemoteDevice("02:11:22:33:44:66")
        shadowOf(first).setBondState(BluetoothDevice.BOND_BONDED)
        shadowOf(first).setUuids(arrayOf(ParcelUuid.fromString("00000000-deca-fade-deca-deafdecacafe")))
        shadowOf(adapter).setBondedDevices(setOf(first, second))
        val source = GmConnectedPhoneSource.startIfSupported(c)!!
        assertNull(source.state.value.single())
        c.send(hfp(second, BluetoothProfile.STATE_CONNECTED, BluetoothProfile.STATE_CONNECTING))
        assertNull(source.state.value.single()) // Bond inventory isn't enough when device reports not bonded.
        c.send(hfp(first, BluetoothProfile.STATE_CONNECTED, BluetoothProfile.STATE_CONNECTING))
        assertTrue(source.state.value.single()!!.offersIap2)
        shadowOf(second).setBondState(BluetoothDevice.BOND_BONDED)
        c.send(hfp(second, BluetoothProfile.STATE_CONNECTED, BluetoothProfile.STATE_CONNECTING))
        assertNull(source.state.value.single())
        c.send(hfp(first, BluetoothProfile.STATE_DISCONNECTED, BluetoothProfile.STATE_CONNECTED))
        assertEquals(second.address, source.state.value.single()!!.address)
        assertTrue(source.state.value.replaces(first.address))
        c.send(Intent(BluetoothAdapter.ACTION_STATE_CHANGED).putExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.STATE_OFF))
        assertNull(source.state.value.single())
    }

    @Test fun `fresh protected HFP receipt required after real OFF even when adapter stays enabled`() {
        val c = CaptureContext(RuntimeEnvironment.getApplication())
        qualifyGm(c)
        val adapter = c.getSystemService(BluetoothManager::class.java)!!.adapter
        shadowOf(adapter).setEnabled(true)
        val a = adapter.getRemoteDevice("02:11:22:33:44:55")
        shadowOf(a).setBondState(BluetoothDevice.BOND_BONDED)
        val b = adapter.getRemoteDevice("02:11:22:33:44:66")
        shadowOf(b).setBondState(BluetoothDevice.BOND_BONDED)
        shadowOf(adapter).setBondedDevices(setOf(a, b))
        var power = GmIgnitionEpoch().observed(4)
        val source = GmConnectedPhoneSource.startIfSupported(c) { power }!!
        c.send(hfp(a, BluetoothProfile.STATE_CONNECTED, BluetoothProfile.STATE_CONNECTING))
        assertEquals(a.address, source.selectionForProjection()?.single()?.address)
        for (state in listOf(2, 3, 4)) {
            power = power.observed(state)
            assertNull(source.selectionForProjection()?.single())
        }
        c.send(hfp(b, BluetoothProfile.STATE_CONNECTED, BluetoothProfile.STATE_CONNECTING))
        assertEquals(b.address, source.selectionForProjection()?.single()?.address)
        power = power.observed(2).observed(3)
        c.send(hfp(a, BluetoothProfile.STATE_CONNECTED, BluetoothProfile.STATE_CONNECTING))
        assertNull(source.selectionForProjection()?.single())
        power = power.observed(5)
        assertEquals(a.address, source.selectionForProjection()?.single()?.address)
    }

    @Test fun `protected transitions follow A to B to A without any activity resume`() {
        val c = CaptureContext(RuntimeEnvironment.getApplication())
        qualifyGm(c)
        val adapter = c.getSystemService(BluetoothManager::class.java)!!.adapter
        shadowOf(adapter).setEnabled(true)
        val a = adapter.getRemoteDevice("02:11:22:33:44:55")
        val b = adapter.getRemoteDevice("02:11:22:33:44:66")
        shadowOf(a).setBondState(BluetoothDevice.BOND_BONDED)
        shadowOf(b).setBondState(BluetoothDevice.BOND_BONDED)
        val source = GmConnectedPhoneSource.startIfSupported(c) { GmIgnitionEpoch().observed(4) }!!
        // A pre-existing bond, even at process startup, is not a connected receipt.
        shadowOf(adapter).setBondedDevices(setOf(a, b))
        assertNull(source.selectionForProjection()?.single())
        c.send(hfp(a, BluetoothProfile.STATE_CONNECTED, BluetoothProfile.STATE_CONNECTING))
        assertEquals(a.address, source.selectionForProjection()?.single()?.address)
        c.send(hfp(b, BluetoothProfile.STATE_CONNECTED, BluetoothProfile.STATE_CONNECTING))
        assertNull(source.selectionForProjection()?.single()) // overlapping profiles are ambiguous
        c.send(hfp(a, BluetoothProfile.STATE_DISCONNECTED, BluetoothProfile.STATE_CONNECTED))
        assertEquals(b.address, source.selectionForProjection()?.single()?.address)
        assertTrue(source.selectionForProjection()!!.replaces(a.address))
        c.send(hfp(b, BluetoothProfile.STATE_DISCONNECTED, BluetoothProfile.STATE_CONNECTED))
        c.send(hfp(a, BluetoothProfile.STATE_CONNECTED, BluetoothProfile.STATE_CONNECTING))
        assertEquals(a.address, source.selectionForProjection()?.single()?.address)
        assertTrue(source.selectionForProjection()!!.replaces(b.address))
    }

    @Test fun `permission revocation invalidates current selection without a new broadcast`() {
        val c = CaptureContext(RuntimeEnvironment.getApplication())
        qualifyGm(c)
        val adapter = c.getSystemService(BluetoothManager::class.java)!!.adapter
        shadowOf(adapter).setEnabled(true)
        val a = adapter.getRemoteDevice("02:11:22:33:44:55")
        shadowOf(a).setBondState(BluetoothDevice.BOND_BONDED)
        shadowOf(adapter).setBondedDevices(setOf(a))
        val source = GmConnectedPhoneSource.startIfSupported(c) { GmIgnitionEpoch().observed(4) }!!
        c.send(hfp(a, BluetoothProfile.STATE_CONNECTED, BluetoothProfile.STATE_CONNECTING))
        assertEquals(a.address, source.selectionForProjection()?.single()?.address)
        val gate = VehiclePhoneWppGate()
        source.bindWppGate(gate, Any())
        val permit = gate.admit(a.address)!!
        assertTrue(permit())
        c.connectGranted = false
        assertNull(source.selectionForProjection())
        c.connectGranted = true
        assertNull("Regrant cannot revive a stale receipt", source.selectionForProjection()?.single())
        assertFalse("Regrant cannot revive a stale WPP permit", permit())
        assertTrue(gate.admit(a.address)!!())
    }

    @Test fun `held WPP permits stay revoked after same address re-pair without an HFP receipt`() {
        val c = CaptureContext(RuntimeEnvironment.getApplication())
        qualifyGm(c)
        val adapter = c.getSystemService(BluetoothManager::class.java)!!.adapter
        shadowOf(adapter).setEnabled(true)
        val device = adapter.getRemoteDevice("02:AB:22:33:44:55")
        val other = adapter.getRemoteDevice("02:11:22:33:44:66")
        shadowOf(device).setBondState(BluetoothDevice.BOND_BONDED)
        shadowOf(other).setBondState(BluetoothDevice.BOND_BONDED)
        shadowOf(adapter).setBondedDevices(setOf(device, other))
        val source = GmConnectedPhoneSource.startIfSupported(c) { GmIgnitionEpoch().observed(4) }!!
        val gate = VehiclePhoneWppGate()
        source.bindWppGate(gate, Any())
        assertFalse(source.state.value.hasConnectedPeers)
        val direct = gate.admit(device.address)!!
        val directWindow = DirectWppWindow({ 0L }, direct) { it == "192.0.2.2" }
        val companion = gate.admit("02:ab:22:33:44:55")!!
        val otherPermit = gate.admit(other.address)!!
        assertTrue(direct() && companion() && otherPermit())
        assertTrue(directWindow.open())

        shadowOf(device).setBondState(BluetoothDevice.BOND_NONE)
        shadowOf(adapter).setBondedDevices(setOf(other))
        c.send(bond(device, BluetoothDevice.BOND_NONE, BluetoothDevice.BOND_BONDED))
        // Do not invoke any offer while unpaired: the broadcast itself must retire the bond lifetime.
        shadowOf(device).setBondState(BluetoothDevice.BOND_BONDED)
        shadowOf(adapter).setBondedDevices(setOf(device, other))
        c.send(bond(device, BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_NONE))

        assertFalse(source.state.value.hasConnectedPeers)
        assertFalse("Held direct offer must not revive", direct())
        assertFalse("Opened predecessor window must not admit TCP", directWindow.take("192.0.2.2"))
        assertFalse("Held Companion offer must not revive", companion())
        assertTrue("Unrelated bonded peer must not be revoked", otherPermit())
        val fresh = gate.admit(device.address)!!
        assertTrue("A fresh offer needs a current bond, not HFP", fresh())
        val freshWindow = DirectWppWindow({ 0L }, fresh) { it == "192.0.2.2" }
        assertTrue(freshWindow.open())
        assertTrue(freshWindow.take("192.0.2.2"))
        assertFalse(direct())
        assertFalse(companion())

        c.send(hfp(other, BluetoothProfile.STATE_CONNECTED, BluetoothProfile.STATE_CONNECTING))
        assertEquals(other.address, source.state.value.single()?.address)
        assertTrue("An unrelated HFP receipt is not a bond revocation", fresh())
        assertNotNull("An unrelated HFP receipt must not block a new WPP offer", gate.admit(device.address))
    }

    private fun bond(device: BluetoothDevice, state: Int, previous: Int) =
        Intent(BluetoothDevice.ACTION_BOND_STATE_CHANGED).putExtra(BluetoothDevice.EXTRA_DEVICE, device)
            .putExtra(BluetoothDevice.EXTRA_BOND_STATE, state).putExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, previous)

    private fun hfp(device: BluetoothDevice, state: Int, previous: Int) =
        Intent(CarBluetoothConnectionObserver.HFP_CLIENT_ACTION).putExtra(BluetoothDevice.EXTRA_DEVICE, device)
            .putExtra(BluetoothProfile.EXTRA_STATE, state).putExtra(BluetoothProfile.EXTRA_PREVIOUS_STATE, previous)

    private fun qualifyGm(c: Context, system: Boolean = true) {
        val pm = shadowOf(c.packageManager)
        pm.setSystemFeature(PackageManager.FEATURE_AUTOMOTIVE, true)
        pm.installPackage(PackageInfo().apply {
            packageName = "com.gm.hmi.connection"
            applicationInfo = ApplicationInfo().apply {
                packageName = "com.gm.hmi.connection"
                if (system) flags = ApplicationInfo.FLAG_SYSTEM
            }
        })
    }

    private class CaptureContext(base: Context) : ContextWrapper(base) {
        var registered: BroadcastReceiver? = null
        var senderPermission: String? = null
        var filter: IntentFilter? = null
        var flags = 0
        var connectGranted = true
        override fun getApplicationContext(): Context = this
        override fun checkSelfPermission(permission: String): Int =
            if (permission == Manifest.permission.BLUETOOTH_CONNECT && connectGranted) PackageManager.PERMISSION_GRANTED
            else PackageManager.PERMISSION_DENIED

        override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter?, permission: String?, scheduler: Handler?): Intent? =
            registerReceiver(receiver, filter, permission, scheduler, 0)

        override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter?, permission: String?, scheduler: Handler?, flags: Int): Intent? {
            registered = receiver
            senderPermission = permission
            this.filter = filter
            this.flags = flags
            return null
        }

        fun send(intent: Intent) = registered!!.onReceive(this, intent)
    }
}
