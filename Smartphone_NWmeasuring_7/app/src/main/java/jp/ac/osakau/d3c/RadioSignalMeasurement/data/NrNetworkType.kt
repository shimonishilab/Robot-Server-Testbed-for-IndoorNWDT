package jp.ac.osakau.d3c.RadioSignalMeasurement.data

/**
 * Mobile network type, derived from TelephonyDisplayInfo.
 *
 * `LTE` is the catch-all for "registered, but not 5G" — in practice LTE, but it
 * also covers the 3G/2G fallbacks this app does not measure.
 */
enum class NrNetworkType(val text: String) {
    NR_SA("NR_SA"),
    NR_NSA("NR_NSA"),
    LTE("LTE"),
    NO_DATA("NO_DATA")
}

/**
 * Where NR measurements actually turned up in a sample.
 *
 * This is deliberately separate from [NrNetworkType]. The `NR_NSA` label comes
 * from the LTE anchor's TelephonyDisplayInfo and says only that a 5G leg is
 * attached — it does not mean any NR numbers were measured. In NSA the SS-RSRP
 * usually arrives on the SignalStrength path (`servingSignal`) and frequently
 * not on the CellInfo path (`cells`) at all, so the two have to be reported
 * independently.
 *
 * The two paths are also judged differently. `servingSignal` counts only when it
 * carries a real NR metric; `cells` counts on an NR entry being present at all,
 * because the modem routinely reports an NR cell there with an identity and no
 * RSRP. Whether numbers arrived is visible in the `cells` records themselves.
 *
 *  - [SERVING] — NR metrics in `servingSignal` only (the usual NSA case)
 *  - [CELLS]   — an NR entry in `cells` only
 *  - [BOTH]    — NR metrics in `servingSignal` and an NR entry in `cells`
 *                (typical for SA); logged and displayed as `SERVING+CELLS`
 *  - [NONE]    — neither path had NR this sample
 */
enum class NrDataSource(val text: String) {
    SERVING("SERVING"),
    CELLS("CELLS"),
    BOTH("SERVING+CELLS"),
    NONE("NONE")
}
