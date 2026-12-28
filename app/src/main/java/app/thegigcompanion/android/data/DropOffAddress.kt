package app.thegigcompanion.android.data

/** Builds and compares drop-off addresses, so a pin is only used at the delivery it belongs to. */
object DropOffAddress {
    private val UNIT_REGEX = Regex("""\s(?:apt|apartment|unit|ste|suite)\s+(.+)$""")
    private val UNIT_PREFIX_REGEX = Regex("""^(?:(?:apt|apartment|unit|ste|suite)\b\.?|#)\s*""", RegexOption.IGNORE_CASE)
    private val SHORT_WORDS = mapOf(
        "street" to "st", "avenue" to "ave", "road" to "rd", "drive" to "dr", "lane" to "ln",
        "boulevard" to "blvd", "court" to "ct", "parkway" to "pkwy", "highway" to "hwy", "place" to "pl",
        "circle" to "cir", "terrace" to "ter", "trail" to "trl",
        "north" to "n", "south" to "s", "east" to "e", "west" to "w",
    )

    /** The address a pin is saved under, such as "100 sample st apt 204". */
    fun key(street: String, unit: String? = null): String {
        val base = DoorstepPinStore.normalizeAddressKey(street)
        val cleanUnit = unit?.let(::cleanUnit)
        return if (cleanUnit == null || UNIT_REGEX.containsMatchIn(base)) base else "$base apt $cleanUnit"
    }

    /** Customers type anything into the unit box, such as "APT" or "house". Only a real unit is kept. */
    private fun cleanUnit(raw: String): String? = DoorstepPinStore
        .normalizeAddressKey(raw.trim().replace(UNIT_PREFIX_REGEX, ""))
        .takeIf { it.length in 1..12 && (it.any(Char::isDigit) || it.length == 1) }

    /** A pin without a unit covers the whole building. A pin with one is only for that unit. */
    fun matches(pinKey: String, deliveryKey: String): Boolean {
        val (pinStreet, pinUnit) = split(pinKey)
        val (street, unit) = split(deliveryKey)
        return street.isNotEmpty() && pinStreet == street && (pinUnit == null || pinUnit == unit)
    }

    /** The same street address, whatever the unit. */
    fun sameBuilding(a: String, b: String): Boolean = split(a).first.let { it.isNotEmpty() && it == split(b).first }

    /** The street address without its unit, spelled one way. */
    fun building(raw: String): String = split(raw).first

    /** The street address and the unit, if any. */
    internal fun split(raw: String): Pair<String, String?> {
        val key = DoorstepPinStore.normalizeAddressKey(raw)
        val unit = UNIT_REGEX.find(key)
        val street = if (unit == null) key else key.substring(0, unit.range.first)
        return street.split(' ').joinToString(" ") { SHORT_WORDS[it] ?: it } to unit?.groupValues?.get(1)
    }
}
