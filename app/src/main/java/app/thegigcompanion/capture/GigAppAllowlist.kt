package app.thegigcompanion.capture

/**
 * Strict 5-app allowlist for read-only v1.3 offer & delivery-note capture.
 * Includes both official Google Play package IDs (`com.doordash.driverapp`, `com.instacart.shopper`)
 * and legacy/regional package aliases (`com.dd.driver`, `com.instacart.client.shopper`).
 * Any package outside this allowlist is ignored before inspection.
 */
enum class GigPlatform(
    val packageName: String,
    val displayName: String,
    val wireKey: String,
    val aliasPackages: Set<String> = emptySet(),
) {
    DOORDASH(
        packageName = "com.dd.driver",
        displayName = "DoorDash",
        wireKey = "doordash",
        aliasPackages = setOf("com.doordash.driverapp", "com.dasher.driver"),
    ),
    UBER_EATS(
        packageName = "com.ubercab.driver",
        displayName = "Uber Eats",
        wireKey = "uber_eats",
    ),
    INSTACART(
        packageName = "com.instacart.client.shopper",
        displayName = "Instacart",
        wireKey = "instacart",
        aliasPackages = setOf("com.instacart.shopper"),
    ),
    GRUBHUB(
        packageName = "com.grubhub.driver",
        displayName = "Grubhub",
        wireKey = "grubhub",
    ),
    WALMART_SPARK(
        packageName = "com.walmart.sparkdriver",
        displayName = "Walmart Spark",
        wireKey = "walmart_spark",
    );

    val allPackageNames: Set<String>
        get() = setOf(packageName) + aliasPackages

    companion object {
        private val byPackage: Map<String, GigPlatform> = buildMap {
            for (platform in GigPlatform.entries) {
                for (pkg in platform.allPackageNames) {
                    put(pkg, platform)
                }
            }
        }

        val allowedPackages: Set<String> = byPackage.keys

        fun fromPackage(packageName: String?): GigPlatform? {
            if (packageName.isNullOrBlank()) return null
            return byPackage[packageName.trim()]
        }

        fun fromDisplayNameOrWireKey(raw: String?): GigPlatform? {
            val cleaned = raw?.trim()?.lowercase()?.ifEmpty { null } ?: return null
            return GigPlatform.entries.firstOrNull { platform ->
                platform.wireKey.equals(cleaned, ignoreCase = true) ||
                    platform.displayName.equals(cleaned, ignoreCase = true) ||
                    cleaned.contains(platform.displayName.lowercase()) ||
                    (platform == WALMART_SPARK && cleaned.contains("spark"))
            }
        }

        fun isAllowed(packageName: String?): Boolean = fromPackage(packageName) != null
    }
}
