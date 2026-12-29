package com.openautolink.app.chargeprep

import android.content.Context

/** Android Auto shares a charger's street address but not its name, which Maps needs to find the charger itself. */
internal enum class ChargerNetwork(val label: String, val searchName: String) {
    ANY("Any", "EV charging station"),
    TESLA("Tesla", "Tesla Supercharger"),
    ELECTRIFY_AMERICA("Electrify America", "Electrify America Charging Station"),
    EVGO("EVgo", "EVgo Charging Station"),
    CHARGEPOINT("ChargePoint", "ChargePoint Charging Station"),
    IONNA("IONNA", "IONNA Charging Station");

    companion object {
        private const val FILE = "charge_prep_networks"
        private const val MAX_REMEMBERED = 50

        /** Remembered per address: one network's name must never steer a route to another's site. Blank means none shared. */
        fun forAddress(context: Context, address: String): ChargerNetwork {
            val saved = prefs(context).getString(address, null)
            return entries.firstOrNull { it.name == saved } ?: ANY
        }

        fun remember(context: Context, address: String, network: ChargerNetwork) {
            val prefs = prefs(context)
            val edit = prefs.edit()
            if (!prefs.contains(address) && prefs.all.size >= MAX_REMEMBERED) edit.clear()
            edit.putString(address, network.name).apply()
        }

        private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    }
}
