package app.thegigcompanion.capture

/**
 * Strict 5-app allowlist for read-only v1.3 offer & delivery-note capture.
 * Any package outside this allowlist is ignored before inspection.
 */
enum class GigPlatform(
    val packageName: String,
    val displayName: String,
    val wireKey: String,
) {
    DOORDASH(
        packageName = "com.dd.driver",
        displayName = "DoorDash",
        wireKey = "doordash",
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

    companion object {
        private val byPackage: Map<String, GigPlatform> =
            entries.associateBy { it.packageName }

        val allowedPackages: Set<String> = byPackage.keys

        fun fromPackage(packageName: String?): GigPlatform? {
            if (packageName.isNullOrBlank()) return null
            return byPackage[packageName.trim()]
        }

        fun isAllowed(packageName: String?): Boolean = fromPackage(packageName) != null
    }
}
