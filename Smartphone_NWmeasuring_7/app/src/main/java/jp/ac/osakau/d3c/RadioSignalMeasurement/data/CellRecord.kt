package jp.ac.osakau.d3c.RadioSignalMeasurement.data

import kotlinx.serialization.Serializable

/**
 * A single measured cell (one [android.telephony.CellInfo]).
 *
 * Only the fields relevant to the cell's RAT are populated; the rest stay null.
 * Neighbor cells frequently expose only PCI + signal, so most identity fields
 * may be null even for a valid record.
 *
 * Identity derivations:
 *   LTE:  enb    = eci / 256,  sector = eci % 256
 *   NR:   gnb    = nci >> (36 - GNB_ID_LENGTH),  the raw [nci] is always kept
 *
 * @param rat        Radio access technology: "LTE" | "NR" | "GSM" | "WCDMA"
 * @param role       Serving role: "PRIMARY" | "SECONDARY" | "NEIGHBOR"
 * @param registered Whether the cell is registered on the device
 * @param pci        Physical Cell ID (LTE PCI or NR-PCI)
 * @param arfcn      Channel number (EARFCN for LTE, NR-ARFCN for NR)
 * @param band       Frequency band label (e.g. "B3", "n78"); null if unknown
 * @param rsrp       RSRP [dBm]   (SS-RSRP for NR)
 * @param rsrq       RSRQ [dB]    (SS-RSRQ for NR)
 * @param snr        SNR  [dB]    (RSSNR for LTE, SS-SINR for NR)
 * @param rssi       RSSI [dBm]   (LTE only; NR does not provide it)
 */
@Serializable
data class CellRecord(
    var rat: String = "",
    var role: String = "NEIGHBOR",
    var registered: Boolean = false,
    // PLMN / area
    var mcc: String? = null,
    var mnc: String? = null,
    var tac: Int? = null,
    // LTE identity
    var eci: Long? = null,
    var enb: Long? = null,
    var sector: Int? = null,
    // NR identity
    var nci: Long? = null,
    var gnb: Long? = null,
    // shared identity
    var pci: Int? = null,
    var arfcn: Int? = null,
    var band: String? = null,
    // Channel bandwidth in MHz. LTE only (CellIdentityLte.getBandwidth, API 28+,
    // which reports kHz — converted on the way in); not exposed for NR. Often
    // UNAVAILABLE for neighbor cells. Double because LTE also allows 1.4 MHz.
    var bandwidthMhz: Double? = null,
    // Downlink / uplink carrier frequency in MHz, derived from arfcn + band.
    // For NR, uplink is only known on TDD bands (= downlink); FDD NR is null.
    var dlFreqMhz: Double? = null,
    var ulFreqMhz: Double? = null,
    // per-cell signal qualities
    // For NR these are the SS (SSB beam) based measurements: SS-RSRP/SS-RSRQ/SS-SINR.
    var rsrp: Int? = null,
    var rsrq: Int? = null,
    var snr: Int? = null,
    var rssi: Int? = null,
    // LTE-only extras. cqi/timingAdvance are also exposed by the SignalStrength
    // path (which has no cell identity), so they double as a fingerprint to
    // check whether that record refers to the same cell as a CellInfo PRIMARY:
    // timingAdvance in particular reflects distance to a specific cell.
    var cqi: Int? = null,
    var timingAdvance: Int? = null,
    // NR CSI-RS based measurements (API 31+; null on older devices or when unreported).
    // Note: Android exposes CSI-RS *measurements* and CQI, but not the SSB beam
    // index (Beam ID) nor the raw CSI-RS resource grid.
    var csiRsrp: Int? = null,
    var csiRsrq: Int? = null,
    var csiSinr: Int? = null,
    var csiCqiTableIndex: Int? = null,
    var csiCqi: List<Int>? = null,
    // NR timing advance in microseconds (API 34+; null otherwise).
    var timingAdvanceMicros: Int? = null,
) {
    companion object {
        /**
         * Assumed gNB-ID bit length used to split [nci] into [gnb].
         * Android does not expose the operator's actual length, so a fixed
         * value is used; the raw [nci] is always retained so [gnb] can be
         * recomputed downstream for operators using a different length.
         */
        const val GNB_ID_LENGTH = 24

        /** Total NR Cell Identity (NCI) length in bits per 3GPP TS 38.413. */
        const val NCI_LENGTH = 36

        /**
         * Best-effort mapping from ARFCN to band label, used as a fallback when
         * CellIdentity.getBands() returns nothing. Covers bands common in Japan.
         */
        fun lteBandFromEarfcn(earfcn: Int): String? = when (earfcn) {
            in 0..599 -> "B1"
            in 1200..1949 -> "B3"
            in 2750..3449 -> "B7"
            in 3450..3799 -> "B8"
            in 5010..5179 -> "B18"
            in 5180..5279 -> "B19"
            in 5850..5999 -> "B21"
            in 9210..9659 -> "B28"
            in 39650..41589 -> "B41"
            in 41590..43589 -> "B42"
            else -> null
        }

        /**
         * Best-effort mapping from NR-ARFCN to band label (FR1 bands common in
         * Japan), used as a fallback when getBands() returns nothing.
         */
        fun nrBandFromArfcn(nrarfcn: Int): String? = when (nrarfcn) {
            in 151600..160600 -> "n28"
            in 361000..376000 -> "n3"
            in 620000..653333 -> "n78"
            in 653334..680000 -> "n77"
            in 693334..733333 -> "n79"
            else -> null
        }

        // Per-band downlink/uplink reference frequencies, keyed by DL EARFCN range
        // (range start == 3GPP N_Offs-DL). UL low == DL low for TDD bands.
        // Source: 3GPP TS 36.101. F = lowMHz + 0.1 * (earfcn - range.first).
        private data class LteFreqBand(
            val range: IntRange, val dlLowMhz: Double, val ulLowMhz: Double
        )
        private val lteFreqBands = listOf(
            LteFreqBand(0..599, 2110.0, 1920.0),       // B1
            LteFreqBand(600..1199, 1930.0, 1850.0),    // B2
            LteFreqBand(1200..1949, 1805.0, 1710.0),   // B3
            LteFreqBand(1950..2399, 2110.0, 1710.0),   // B4
            LteFreqBand(2400..2649, 869.0, 824.0),     // B5
            LteFreqBand(2750..3449, 2620.0, 2500.0),   // B7
            LteFreqBand(3450..3799, 925.0, 880.0),     // B8
            LteFreqBand(4750..4949, 1475.9, 1427.9),   // B11
            LteFreqBand(5010..5179, 729.0, 699.0),     // B12
            LteFreqBand(5180..5279, 746.0, 777.0),     // B13
            LteFreqBand(5730..5849, 734.0, 704.0),     // B17
            LteFreqBand(5850..5999, 860.0, 815.0),     // B18
            LteFreqBand(6000..6149, 875.0, 830.0),     // B19
            LteFreqBand(6150..6449, 791.0, 832.0),     // B20
            LteFreqBand(6450..6599, 1495.9, 1447.9),   // B21
            LteFreqBand(8690..9039, 859.0, 814.0),     // B26
            LteFreqBand(9210..9659, 758.0, 703.0),     // B28
            LteFreqBand(37750..38249, 2570.0, 2570.0), // B38 (TDD)
            LteFreqBand(38250..38649, 1880.0, 1880.0), // B39 (TDD)
            LteFreqBand(38650..39649, 2300.0, 2300.0), // B40 (TDD)
            LteFreqBand(39650..41589, 2496.0, 2496.0), // B41 (TDD)
            LteFreqBand(41590..43589, 3400.0, 3400.0), // B42 (TDD)
        )

        /** LTE (downlink, uplink) frequency in MHz from a downlink EARFCN, or null. */
        fun lteDlUlFreqMhz(earfcn: Int): Pair<Double, Double>? {
            val b = lteFreqBands.firstOrNull { earfcn in it.range } ?: return null
            val off = 0.1 * (earfcn - b.range.first)
            return (b.dlLowMhz + off) to (b.ulLowMhz + off)
        }

        /**
         * NR downlink frequency in MHz from an NR-ARFCN, via the 3GPP TS 38.104
         * global frequency raster. Null for out-of-range values.
         */
        fun nrDlFreqMhz(nrarfcn: Int): Double? = when (nrarfcn) {
            in 0..599999 -> nrarfcn * 5.0 / 1000.0
            in 600000..2016666 -> 3000.0 + (nrarfcn - 600000) * 15.0 / 1000.0
            in 2016667..3279165 -> 24250.08 + (nrarfcn - 2016667) * 60.0 / 1000.0
            else -> null
        }

        /**
         * True for known TDD NR bands, where uplink frequency equals downlink.
         * For FDD NR bands the uplink can't be derived from the single DL ARFCN
         * Android exposes, so callers should report uplink as unknown there.
         */
        fun nrBandIsTdd(band: String?): Boolean = band in setOf(
            "n34", "n38", "n39", "n40", "n41", "n48", "n50", "n77", "n78", "n79",
            "n90", "n96", "n102", "n257", "n258", "n259", "n260", "n261"
        )
    }
}
