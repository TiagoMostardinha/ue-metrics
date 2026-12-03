package pt.ulr.probe

import android.content.Context
import pt.ulr.probe.core.path.NetworkPolicy
import pt.ulr.probe.core.schema.TestSettings

/** Test parameters and device identity, kept in SharedPreferences and edited on the settings screen. */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("ulr", Context.MODE_PRIVATE)
    private val defaults = TestSettings(server = "10.45.0.1")

    fun load(): TestSettings = TestSettings(
        server = prefs.getString("server", defaults.server)!!,
        dlPort = prefs.getInt("dl_port", defaults.dlPort),
        ulPort = prefs.getInt("ul_port", defaults.ulPort),
        ulS = prefs.getInt("ul_s", defaults.ulS),
        dlS = prefs.getInt("dl_s", defaults.dlS),
        omitS = prefs.getInt("omit_s", defaults.omitS),
        streams = prefs.getInt("streams", defaults.streams),
        gapMs = prefs.getLong("gap_ms", defaults.gapMs),
        cc = prefs.getString("cc", defaults.cc)!!,
    )

    fun save(s: TestSettings) {
        prefs.edit()
            .putString("server", s.server)
            .putInt("dl_port", s.dlPort)
            .putInt("ul_port", s.ulPort)
            .putInt("ul_s", s.ulS)
            .putInt("dl_s", s.dlS)
            .putInt("omit_s", s.omitS)
            .putInt("streams", s.streams)
            .putLong("gap_ms", s.gapMs)
            .putString("cc", s.cc)
            .apply()
    }

    /** Device id used in run ids and records; lowercase letters, digits and dashes. */
    fun deviceId(): String = prefs.getString("dev", null) ?: "ue01"

    fun setDeviceId(dev: String) = prefs.edit().putString("dev", dev).apply()

    /** Network a run must use: an MCC+MNC to enforce (empty = any network) and whether NR is required. */
    fun policy(): NetworkPolicy = NetworkPolicy(
        expectedPlmn = prefs.getString("plmn", "")?.takeIf { it.isNotBlank() },
        requireNr = prefs.getBoolean("require_nr", true),
    )

    fun setPolicy(plmn: String, requireNr: Boolean) =
        prefs.edit().putString("plmn", plmn).putBoolean("require_nr", requireNr).apply()
}
