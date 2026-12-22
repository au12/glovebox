package com.au12.glovebox.canary

/**
 * Which of someone's cars a VIN could be, from the VIN alone: its first letters say who made the car and its tenth
 * which model year it is (cars made for North America). Used the first time a CANary is in a car Glovebox hasn't seen
 * it in, so that a drive is never put on the wrong car because it happened to be the phone's.
 */
object VinGuess {
    data class Car(val id: Int, val year: Int, val make: String)

    private val makers = listOf(
        "bmw" to listOf("WBA", "WBS", "WBY", "WBX", "WB1", "WB3", "WB4", "WB5", "4US", "5UX", "5YM", "5UJ", "3MW", "3MF", "X4X"),
        "mini" to listOf("WMW", "WMZ"),
        "volkswagen" to listOf("WVW", "WVG", "WV1", "WV2", "WV3", "1VW", "1V2", "2V4", "2V8", "3VW", "3VV", "9BW", "LFV", "LSV"),
        "audi" to listOf("WAU", "WUA", "WA1", "TRU", "93U"),
        "skoda" to listOf("TMB"), "seat" to listOf("VSS"), "porsche" to listOf("WP0", "WP1"),
        "mercedes" to listOf("WDB", "WDC", "WDD", "WDF", "W1K", "W1N", "W1V", "W1W", "W1Y", "4JG", "55S", "8BM"),
        "toyota" to listOf("JTD", "JTE", "JTK", "JTL", "JTM", "JTN", "JT2", "JT3", "JT4", "JT5", "JT6", "JT7", "JT8", "4T1", "4T3", "4T4", "5TB", "5TD", "5TE", "5TF", "5TY", "5YF", "2T1", "2T3", "3TM", "3TY", "7MU", "SB1", "VNK"),
        "lexus" to listOf("JTH", "JTJ", "2T2", "58A"),
        "honda" to listOf("JHM", "JHL", "1HG", "19X", "2HG", "2HK", "2HJ", "3CZ", "5FN", "5FP", "5J6", "7FA", "SHH", "SHS"),
        "acura" to listOf("JH4", "19U", "5J8"),
        "ford" to listOf("1FA", "1FB", "1FC", "1FD", "1FM", "1FT", "2FA", "2FM", "2FT", "3FA", "3FM", "3FT", "WF0", "NM0", "MAJ"),
        "lincoln" to listOf("1LN", "2LM", "3LN", "5LM"),
        "chevrolet" to listOf("1G1", "1GC", "1GN", "1GB", "2G1", "2GN", "3G1", "3GC", "3GN", "KL1", "KL7", "KL8"),
        "gmc" to listOf("1GK", "1GT", "2GK", "2GT", "3GK", "3GT"), "cadillac" to listOf("1G6", "1GY", "3GY"), "buick" to listOf("1G4", "2G4", "5GA", "KL4", "LRB"),
        "nissan" to listOf("JN1", "JN8", "1N4", "1N6", "3N1", "3N6", "3N8", "5N1", "KNM"), "infiniti" to listOf("JNK", "JNR", "3PC", "5N3"),
        "hyundai" to listOf("KMH", "KM8", "5NM", "5NP", "5NT", "3KP"), "kia" to listOf("KNA", "KND", "5XX", "5XY", "3KM"), "genesis" to listOf("KMT", "KMU"),
        "mazda" to listOf("JM1", "JM3", "JM7", "1YV", "3MZ", "3MV", "3MY", "4F2", "4F4", "7MM"),
        "subaru" to listOf("JF1", "JF2", "4S3", "4S4", "4S6"), "volvo" to listOf("YV1", "YV4", "7JR", "7JD", "LYV", "LVY"),
        "jeep" to listOf("1C4", "1J4", "1J8", "3C4", "ZAC"), "ram" to listOf("1C6", "3C6", "3C7"), "dodge" to listOf("1B3", "1C3", "1D7", "2B3", "2C3", "2D3", "3D7"), "chrysler" to listOf("2C4", "2C8"),
        "tesla" to listOf("5YJ", "7SA", "LRW", "XP7"), "mitsubishi" to listOf("JA3", "JA4", "4A3", "4A4", "ML3"), "land rover" to listOf("SAL"), "jaguar" to listOf("SAJ", "SAD"),
        "fiat" to listOf("ZFA", "3C3"), "alfa" to listOf("ZAR", "ZAS"), "renault" to listOf("VF1"), "peugeot" to listOf("VF3"), "citroen" to listOf("VF7"), "opel" to listOf("W0L", "W0V"),
    )
    private const val YEARS = "ABCDEFGHJKLMNPRSTVWXY123456789"

    fun make(vin: String): String? = vin.takeIf { it.length == 17 }?.uppercase()?.let { v -> makers.firstOrNull { v.take(3) in it.second }?.first }

    /** The model year the tenth letter can stand for (it repeats every 30 years), newest first; empty when it says nothing. */
    fun years(vin: String): List<Int> {
        val i = vin.uppercase().getOrNull(9)?.let(YEARS::indexOf) ?: -1
        return if (vin.length != 17 || i < 0) emptyList() else listOf(2010 + i, 1980 + i)
    }

    /** The one car it can be; null when it can be several, or none. */
    fun match(vin: String, cars: List<Car>): Car? {
        val make = make(vin) ?: return null
        val same = cars.filter { it.make.lowercase().let { m -> m.contains(make) || make.contains(m.ifBlank { "?" }) || (make == "volkswagen" && m == "vw") } }
        val year = years(vin)
        return same.filter { it.year in year }.singleOrNull() ?: same.singleOrNull().takeIf { year.isEmpty() }
    }
}
