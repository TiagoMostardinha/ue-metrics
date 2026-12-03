package pt.ulr.probe.core.path

/**
 * Which network a run must use, chosen in the settings.
 *
 * [expectedPlmn] null means any network (e.g. testing with a personal SIM first);
 * [requireNr] false allows LTE/NSA, so only Wi-Fi counts as a wrong path.
 */
data class NetworkPolicy(val expectedPlmn: String? = null, val requireNr: Boolean = true) {
    companion object {
        val ANY = NetworkPolicy(expectedPlmn = null, requireNr = false)
    }
}
