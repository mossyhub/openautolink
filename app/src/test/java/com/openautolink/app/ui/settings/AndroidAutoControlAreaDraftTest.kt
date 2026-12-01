package com.openautolink.app.ui.settings

import android.app.Application
import android.os.Looper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import com.openautolink.app.data.AppPreferences
import com.openautolink.app.data.AppPreferences.Companion.SAFE_AREA_BOTTOM
import com.openautolink.app.data.AppPreferences.Companion.SAFE_AREA_LEFT
import com.openautolink.app.data.AppPreferences.Companion.SAFE_AREA_RIGHT
import com.openautolink.app.data.AppPreferences.Companion.SAFE_AREA_TOP
import com.openautolink.app.data.CarPlaySettings
import com.openautolink.app.data.PhoneProjectionMode
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class AndroidAutoControlAreaDraftTest {
    private val legacy = listOf(7, 11, 13, 17)
    private val edited = listOf(19, 23, 29, 31)
    private val safeAreaKeys = listOf(SAFE_AREA_TOP, SAFE_AREA_BOTTOM, SAFE_AREA_LEFT, SAFE_AREA_RIGHT)
    private val aaEnabledKey = booleanPreferencesKey("android_auto_enabled")

    @Test fun doneIsMemoryOnlyAndOrdinarySavePersistsOnReopen() = withPreferenceFile { file ->
        openStore(file) { store ->
            io { store.edit { row -> safeAreaKeys.zip(legacy).forEach { (key, value) -> row[key] = value } } }
            withViewModel(store) { vm ->
                await("legacy control area loaded") { vm.settingsState.value.insets() == legacy }
                vm.updateSafeAreaInsets(19, 23, 29, 31)
                await("Done draft published") { vm.settingsState.value.insets() == edited }
                assertEquals("Done must not write the file", legacy, storedInsets(store))
                assertEquals("Runtime-facing settings must stay saved-only", legacy, vm.uiState.value.insets())
            }
        }
        openStore(file) { store ->
            assertEquals("Retiring an unsaved editor must not write the file", legacy, storedInsets(store))
            withViewModel(store) { vm ->
                await("legacy control area reloaded") { vm.settingsState.value.insets() == legacy }
                vm.updateSafeAreaInsets(19, 23, 29, 31)
                // A concurrent unrelated write must survive the final safe-area transaction.
                io { store.edit { it[AppPreferences.DIRECT_TRANSPORT] = AppPreferences.DIRECT_TRANSPORT_USB } }
                val save = vm.viewModelScope.async { vm.commitSettings(null) }
                await("ordinary Save completed") { save.isCompleted }
                assertTrue(vm.carPlayApplyError.value, io { save.await() })
            }
        }
        openStore(file) { store ->
            assertEquals(edited, storedInsets(store))
            assertEquals(AppPreferences.DIRECT_TRANSPORT_USB, io { store.data.first()[AppPreferences.DIRECT_TRANSPORT] })
        }
    }

    @Test fun heldLayoutSaveRejectsEditsAndFailedLayoutRetainsOriginalDraftForRetry() = withPreferenceFile { file ->
        openStore(file) { store ->
            withViewModel(store) { vm ->
                val defaults = listOf(AppPreferences.DEFAULT_SAFE_AREA_TOP, AppPreferences.DEFAULT_SAFE_AREA_BOTTOM,
                    AppPreferences.DEFAULT_SAFE_AREA_LEFT, AppPreferences.DEFAULT_SAFE_AREA_RIGHT)
                assertEquals(defaults, vm.settingsState.value.insets())
                vm.updateSafeAreaInsets(19, 23, 29, 31)
                await("Done draft published") { vm.settingsState.value.insets() == edited }

                val layoutEntered = CompletableDeferred<Unit>()
                val layoutResult = CompletableDeferred<Boolean>()
                val save = vm.viewModelScope.async {
                    vm.commitSettings {
                        layoutEntered.complete(Unit)
                        layoutResult.await()
                    }
                }
                try {
                    await("Save is held at the layout stage") { layoutEntered.isCompleted }
                    vm.updateSafeAreaInsets(101, 102, 103, 104)
                    shadowOf(Looper.getMainLooper()).idle()
                    assertEquals(edited, vm.settingsState.value.insets())
                    assertEquals(List(4) { null }, storedInsets(store))
                } finally {
                    layoutResult.complete(false)
                }
                await("failed Save completed") { save.isCompleted }
                assertFalse(io { save.await() })
                assertEquals(edited, vm.settingsState.value.insets())
                assertEquals(List(4) { null }, storedInsets(store))

                val retry = vm.viewModelScope.async {
                    vm.commitSettings {
                        // The layout acknowledgement is the last optional store; insets are not committed yet.
                        check(storedInsets(store) == List(4) { null })
                        true
                    }
                }
                await("retry completed") { retry.isCompleted }
                assertTrue(vm.carPlayApplyError.value, io { retry.await() })
            }
        }
        openStore(file) { store -> assertEquals(edited, storedInsets(store)) }
    }

    @Test fun atomicSetterKeepsLegacyScaleAndUnrelatedKeysAcrossReopen() = withPreferenceFile { file ->
        val rawLegacyValues = listOf(-7, 1001, 2003, 4007)
        openStore(file) { store ->
            io { store.edit { it[AppPreferences.DIRECT_TRANSPORT] = AppPreferences.DIRECT_TRANSPORT_USB } }
            val safeAreaWrites = mutableListOf<List<Int?>>()
            val countedStore = object : DataStore<Preferences> {
                override val data = store.data
                override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
                    store.updateData { before ->
                        transform(before).also { after ->
                            if (safeAreaKeys.any { before[it] != after[it] }) {
                                safeAreaWrites.add(safeAreaKeys.map { after[it] })
                            }
                        }
                    }
            }
            withViewModel(countedStore) { vm ->
                vm.updateSafeAreaInsets(-7, 1001, 2003, 4007)
                await("unscaled draft published") { vm.settingsState.value.insets() == rawLegacyValues }
                val save = vm.viewModelScope.async { vm.commitSettings(null) }
                await("ordinary Save completed") { save.isCompleted }
                assertTrue(vm.carPlayApplyError.value, io { save.await() })
                assertEquals("Four keys must be written by one transaction", listOf(rawLegacyValues), safeAreaWrites)
            }
        }
        openStore(file) { store ->
            assertEquals(rawLegacyValues, storedInsets(store))
            assertEquals(AppPreferences.DIRECT_TRANSPORT_USB, io { store.data.first()[AppPreferences.DIRECT_TRANSPORT] })
        }
    }

    @Test fun failedFinalPreferenceWriteRetainsDraftAndAllowsRetry() = withPreferenceFile { file ->
        openStore(file) { store ->
            val failWrite = java.util.concurrent.atomic.AtomicBoolean(true)
            val failingStore = object : DataStore<Preferences> {
                override val data = store.data
                override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
                    store.updateData { before ->
                        transform(before).also { after ->
                            if (safeAreaKeys.any { before[it] != after[it] } && failWrite.getAndSet(false)) {
                                throw java.io.IOException("injected final safe-area persistence failure")
                            }
                        }
                    }
            }
            withViewModel(failingStore) { vm ->
                vm.updateSafeAreaInsets(19, 23, 29, 31)
                await("Done draft published") { vm.settingsState.value.insets() == edited }
                val save = vm.viewModelScope.async { vm.commitSettings(null) }
                await("failed final preference write completed") { save.isCompleted }
                assertFalse(io { save.await() })
                assertEquals(List(4) { null }, storedInsets(store))
                assertEquals(edited, vm.settingsState.value.insets())
                val retry = vm.viewModelScope.async { vm.commitSettings(null) }
                await("preference-write retry completed") { retry.isCompleted }
                assertTrue(vm.carPlayApplyError.value, io { retry.await() })
                assertEquals(edited, storedInsets(store))
                val newer = listOf(41, 43, 47, 53)
                io { store.edit { row -> safeAreaKeys.zip(newer).forEach { (key, value) -> row[key] = value } } }
                await("successful Save cleared the draft overlay") { vm.settingsState.value.insets() == newer }
            }
        }
        openStore(file) { store -> assertEquals(listOf(41, 43, 47, 53), storedInsets(store)) }
    }

    @Test fun failedGlobalSaveRetainsBothAdmissionAndRetryCommitsPhonesAndTransportTogether() = withPreferenceFile { file ->
        val original = ConnectionRow(true, true, false, AppPreferences.DIRECT_TRANSPORT_WPP, "wireless")
        val committed = ConnectionRow(false, true, true, AppPreferences.DIRECT_TRANSPORT_USB, "wireless")
        val iphone = "12:34:56:78:90:12"
        openStore(file) { store ->
            io { store.edit { row ->
                row[aaEnabledKey] = true
                row[AppPreferences.WIRED_ONLY] = false
                row[AppPreferences.DIRECT_TRANSPORT] = AppPreferences.DIRECT_TRANSPORT_WPP
                row[AppPreferences.CARPLAY_SETTINGS] = CarPlaySettings.encode(CarPlaySettings(
                    enabled = true, connectionMode = "wireless", phoneAddress = iphone,
                    receiverAddress = "12:34:56:78:90:34", ssid = "original",
                ))
            } }
            val writes = java.util.concurrent.ConcurrentLinkedQueue<ConnectionRow>()
            val failSafeArea = java.util.concurrent.atomic.AtomicBoolean(false)
            val failConnection = java.util.concurrent.atomic.AtomicBoolean(false)
            val observed = object : DataStore<Preferences> {
                override val data = store.data
                override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                    var changed: ConnectionRow? = null
                    return store.updateData { before ->
                        transform(before).also { after ->
                            if (safeAreaKeys.any { before[it] != after[it] } && failSafeArea.getAndSet(false)) {
                                throw java.io.IOException("injected safe-area prerequisite failure")
                            }
                            if (connectionRow(before) != connectionRow(after)) {
                                if (failConnection.getAndSet(false)) throw java.io.IOException("injected connection write failure")
                                changed = connectionRow(after)
                            }
                        }
                    }.also { changed?.let(writes::add) }
                }
            }
            withViewModelAndPreferences(observed) { vm, preferences ->
                val policy = preferences.projectionConnectionPolicy
                await("original wireless AA admission loaded") { policy.wirelessAllowed }
                val originalTicket = requireNotNull(policy.aaWirelessTicket())
                vm.updatePhoneProjectionMode(PhoneProjectionMode.CARPLAY)
                vm.updateWiredOnly(true)
                vm.updateDirectTransport(AppPreferences.DIRECT_TRANSPORT_USB)
                vm.updateSafeAreaInsets(19, 23, 29, 31)
                vm.updateCarPlayDraft { it.copy(ssid = "saved early") }
                await("Phones and USB-only draft visible") { !vm.settingsState.value.androidAutoEnabled && vm.wiredOnly.value }
                var reconnects = 0
                var closes = 0
                fun save(layout: suspend () -> Boolean) = vm.viewModelScope.async {
                    applySettingsAndRestart({ vm.commitSettings(layout) }, { reconnects++ }, { closes++ })
                }
                fun assertUnchanged() {
                    assertEquals(original, io { connectionRow(store.data.first()) })
                    assertTrue(policy.permitsAndroidAuto("usb"))
                    assertTrue(policy.admitsAndroidAuto(originalTicket))
                    assertTrue(io { preferences.effectiveCarPlaySettings.first().enabled })
                    assertFalse(vm.settingsState.value.androidAutoEnabled)
                    assertTrue(vm.wiredOnly.value)
                    assertTrue(writes.isEmpty())
                    assertEquals(0, reconnects)
                    assertEquals(0, closes)
                    assertFalse(vm.consumeWiredOnlySaveChange())
                }
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Boolean>()
                val failedLayout = save { entered.complete(Unit); release.await() }
                try {
                    await("Save is held at the layout prerequisite") { entered.isCompleted }
                    assertUnchanged()
                    assertEquals("Unrelated CarPlay settings keep their partial-save behavior", "saved early",
                        io { preferences.carPlaySettings.first().ssid })
                } finally {
                    release.complete(false)
                }
                await("failed layout Save completed") { failedLayout.isCompleted }
                io { failedLayout.await() }
                assertUnchanged()

                failSafeArea.set(true)
                val failedSafeArea = save { true }
                await("failed safe-area Save completed") { failedSafeArea.isCompleted }
                io { failedSafeArea.await() }
                assertFalse("Save reached the injected safe-area failure", failSafeArea.get())
                assertUnchanged()
                assertEquals(List(4) { null }, storedInsets(store))

                failConnection.set(true)
                val failedConnection = save { true }
                await("failed connection Save completed") { failedConnection.isCompleted }
                io { failedConnection.await() }
                assertFalse("Save reached the injected atomic-write failure", failConnection.get())
                assertUnchanged()
                assertEquals(edited, storedInsets(store))

                val retry = save { true }
                await("successful retry completed") { retry.isCompleted }
                io { retry.await() }
                assertEquals(vm.carPlayApplyError.value, listOf(committed), writes.toList())
                assertEquals(committed, io { connectionRow(store.data.first()) })
                assertFalse(policy.permitsAndroidAuto("usb"))
                assertFalse(policy.admitsAndroidAuto(originalTicket))
                assertEquals("usb", io { preferences.effectiveCarPlaySettings.first().connectionMode })
                assertEquals(1, reconnects)
                assertEquals(1, closes)
                assertTrue(vm.consumeWiredOnlySaveChange())
            }
        }
        openStore(file) { store ->
            val row = io { store.data.first() }
            assertEquals(committed, connectionRow(row))
            assertEquals(iphone, CarPlaySettings.decode(row[AppPreferences.CARPLAY_SETTINGS]).phoneAddress)
        }
    }

    @Test fun failedLayoutDoesNotEnableCarPlayAndOrdinaryRetryUsesTheSameDraft() = withPreferenceFile { file ->
        openStore(file) { store ->
            io { store.edit { row ->
                row[AppPreferences.DIRECT_TRANSPORT] = AppPreferences.DIRECT_TRANSPORT_USB
                row[AppPreferences.CARPLAY_SETTINGS] = CarPlaySettings.encode(CarPlaySettings(
                    enabled = false, connectionMode = "usb", receiverAddress = "12:34:56:78:90:34",
                ))
            } }
            withViewModelAndPreferences(store) { vm, preferences ->
                await("original admission loaded and CarPlay preview ready") {
                    preferences.projectionConnectionPolicy.state.value.loaded && vm.carPlaySettings.value.connectionMode == "usb"
                }
                val original = ConnectionRow(true, false, false, AppPreferences.DIRECT_TRANSPORT_USB, "usb")
                vm.updatePhoneProjectionMode(PhoneProjectionMode.BOTH)
                vm.updateWiredOnly(false)
                vm.updateCarPlayDraft { it.copy(connectionMode = "wireless") }
                val save = vm.viewModelScope.async { vm.commitSettings { false } }
                await("failed layout Save completed") { save.isCompleted }
                assertFalse(io { save.await() })
                assertEquals(original, io { connectionRow(store.data.first()) })
                assertFalse(io { preferences.effectiveCarPlaySettings.first().enabled })
                await("CarPlay remains enabled only in the retained draft") { vm.carPlaySettings.value.enabled }

                val retry = vm.viewModelScope.async { vm.commitSettings(null) }
                await("no-layout retry completed") { retry.isCompleted }
                assertTrue(vm.carPlayApplyError.value, io { retry.await() })
                assertEquals(ConnectionRow(true, true, false, AppPreferences.DIRECT_TRANSPORT_WPP, "wireless"),
                    io { connectionRow(store.data.first()) })
                assertTrue(io { preferences.effectiveCarPlaySettings.first().enabled })
            }
        }
    }

    private data class ConnectionRow(val aa: Boolean, val carPlay: Boolean, val wired: Boolean, val aaMode: String, val cpMode: String)

    private fun connectionRow(row: Preferences): ConnectionRow {
        val cp = CarPlaySettings.decode(row[AppPreferences.CARPLAY_SETTINGS])
        return ConnectionRow(row[aaEnabledKey] ?: true, cp.enabled, row[AppPreferences.WIRED_ONLY] ?: false,
            row[AppPreferences.DIRECT_TRANSPORT] ?: AppPreferences.DEFAULT_DIRECT_TRANSPORT, cp.connectionMode)
    }

    private fun SettingsUiState.insets() = listOf(safeAreaTop, safeAreaBottom, safeAreaLeft, safeAreaRight)

    private fun storedInsets(store: DataStore<Preferences>): List<Int?> = io {
        val row = store.data.first()
        safeAreaKeys.map { row[it] }
    }

    private fun withPreferenceFile(block: (File) -> Unit) {
        val directory = Files.createTempDirectory(File("build/tmp").apply { mkdirs() }.toPath(), "aa-control-area-").toFile()
        try {
            block(File(directory, "settings.preferences_pb"))
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun openStore(file: File, block: (DataStore<Preferences>) -> Unit) {
        val job = SupervisorJob()
        val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job), produceFile = { file })
        try {
            block(store)
        } finally {
            io { job.cancelAndJoin() }
        }
    }

    private fun withViewModel(store: DataStore<Preferences>, block: (SettingsViewModel) -> Unit) =
        withViewModelAndPreferences(store) { vm, _ -> block(vm) }

    private fun withViewModelAndPreferences(store: DataStore<Preferences>, block: (SettingsViewModel, AppPreferences) -> Unit) {
        val preferences = AppPreferences::class.java.getDeclaredConstructor(DataStore::class.java)
            .apply { isAccessible = true }.newInstance(store)
        val policyScope = AppPreferences::class.java.getDeclaredField("connectionPolicyScope")
            .apply { isAccessible = true }.get(preferences) as CoroutineScope
        val models = ViewModelStore()
        var scopeJob: Job? = null
        mockkObject(AppPreferences.Companion)
        try {
            every { AppPreferences.getInstance(any()) } returns preferences
            val vm = SettingsViewModel(RuntimeEnvironment.getApplication())
            models.put("aa-control-area", vm)
            scopeJob = vm.viewModelScope.coroutineContext[Job]
            vm.viewModelScope.launch { vm.settingsState.collect {} }
            await("Settings ready") { vm.clusterLoaded.value && vm.carPlaySettingsLoaded.value }
            block(vm, preferences)
        } finally {
            try {
                models.clear()
                await("Settings scope retired") { scopeJob?.isCompleted != false }
            } finally {
                unmockkObject(AppPreferences.Companion)
                io { policyScope.coroutineContext[Job]?.cancelAndJoin() }
            }
        }
    }

    private fun await(label: String, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!predicate() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.yield()
        }
        assertTrue(label, predicate())
    }

    private fun <T> io(block: suspend () -> T): T = runBlocking { withTimeout(5_000) { block() } }
}
