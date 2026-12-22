package app.thegigcompanion.capture

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.app.NotificationManagerCompat
import app.thegigcompanion.android.location.ShiftStateStore

/**
 * The three optional v1.3 read-only auto-capture / overlay Android permissions.
 */
enum class AutoCapturePermissionType {
    ACCESSIBILITY,
    NOTIFICATION_LISTENER,
    OVERLAY_FALLBACK,
}

/**
 * Action resolved when the user taps a permission row in MainActivity.
 * - OFF toggle -> MUST show Prominent Disclosure first (Play Policy `pol-1`).
 * - ON toggle -> opens the Android Settings page directly so the driver can disable it.
 */
enum class PermissionTapAction {
    SHOW_PROMINENT_DISCLOSURE,
    OPEN_SETTINGS_DIRECTLY,
}

/**
 * Result of the user's explicit choice inside the Prominent Disclosure dialog.
 */
data class DisclosureDecisionResult(
    val consentRecorded: Boolean,
    val shouldOpenSettings: Boolean,
    val settingsAction: String?,
    val manualFlowsRemainEnabled: Boolean = true,
)

/**
 * Live ON/OFF snapshot of all three optional auto-capture & overlay permissions.
 */
data class AutoCapturePermissionStatus(
    val accessibilityEnabled: Boolean,
    val notificationListenerEnabled: Boolean,
    val overlayFallbackEnabled: Boolean,
    val disclosureAccepted: Boolean,
)

/**
 * Pure, testable Play-Policy Prominent Disclosure controller and live permission status reader.
 *
 * Guarantees:
 * - `pol-1`: Clicking any OFF toggle always routes through [PermissionTapAction.SHOW_PROMINENT_DISCLOSURE]
 *   before any Android Settings screen is opened.
 * - `pol-2`: Choosing "Not Now" never records consent and never blocks manual Offer Check,
 *   manual shift tracking, or Doorstep Pins.
 */
object AutoCaptureConsentManager {
    const val ACTION_ACCESSIBILITY_SETTINGS = "android.settings.ACCESSIBILITY_SETTINGS"
    const val ACTION_NOTIFICATION_LISTENER_SETTINGS = "android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"
    const val ACTION_MANAGE_OVERLAY_PERMISSION = "android.settings.action.MANAGE_OVERLAY_PERMISSION"

    val SUPPORTED_APP_NAMES: List<String> = listOf(
        "DoorDash",
        "Uber Eats",
        "Instacart",
        "Grubhub",
        "Walmart Spark",
    )

    fun resolveToggleTapAction(isCurrentlyEnabled: Boolean): PermissionTapAction {
        return if (isCurrentlyEnabled) {
            PermissionTapAction.OPEN_SETTINGS_DIRECTLY
        } else {
            PermissionTapAction.SHOW_PROMINENT_DISCLOSURE
        }
    }

    fun resolveSettingsAction(target: AutoCapturePermissionType): String = when (target) {
        AutoCapturePermissionType.ACCESSIBILITY -> ACTION_ACCESSIBILITY_SETTINGS
        AutoCapturePermissionType.NOTIFICATION_LISTENER -> ACTION_NOTIFICATION_LISTENER_SETTINGS
        AutoCapturePermissionType.OVERLAY_FALLBACK -> ACTION_MANAGE_OVERLAY_PERMISSION
    }

    /**
     * Pure outcome when the driver taps "Not Now" on the Prominent Disclosure (`pol-2`).
     * Never records consent and leaves all manual flows 100% functional.
     */
    fun onDisclosureDeclined(): DisclosureDecisionResult = DisclosureDecisionResult(
        consentRecorded = false,
        shouldOpenSettings = false,
        settingsAction = null,
        manualFlowsRemainEnabled = true,
    )

    /**
     * Pure outcome when the driver taps "I Agree & Open Settings" (`pol-1`).
     */
    fun onDisclosureAccepted(target: AutoCapturePermissionType): DisclosureDecisionResult =
        DisclosureDecisionResult(
            consentRecorded = true,
            shouldOpenSettings = true,
            settingsAction = resolveSettingsAction(target),
            manualFlowsRemainEnabled = true,
        )

    fun recordAcceptedAndBuildIntent(
        context: Context,
        target: AutoCapturePermissionType,
    ): Intent {
        ShiftStateStore.recordAutoCaptureDisclosureAccepted(context)
        return buildSettingsIntent(context, target)
    }

    fun buildSettingsIntent(
        context: Context,
        target: AutoCapturePermissionType,
    ): Intent {
        return when (target) {
            AutoCapturePermissionType.ACCESSIBILITY ->
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            AutoCapturePermissionType.NOTIFICATION_LISTENER ->
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            AutoCapturePermissionType.OVERLAY_FALLBACK ->
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                )
        }
    }

    fun readPermissionStatus(context: Context): AutoCapturePermissionStatus {
        return AutoCapturePermissionStatus(
            accessibilityEnabled = isAccessibilityServiceEnabled(context),
            notificationListenerEnabled = isNotificationListenerEnabled(context),
            overlayFallbackEnabled = isOverlayFallbackEnabled(context),
            disclosureAccepted = ShiftStateStore.isAutoCaptureDisclosureAccepted(context),
        )
    }

    fun isAccessibilityServiceEnabled(context: Context): Boolean {
        val pkg = context.packageName
        val serviceName = GigScreenReaderService::class.java.name
        val enabledSetting = try {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            )
        } catch (_: Exception) {
            null
        }
        if (isComponentEnabledInColonSeparatedList(enabledSetting, pkg, serviceName)) {
            return true
        }
        return try {
            val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
                ?: return false
            val enabledList = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            enabledList.any { info ->
                val si = info.resolveInfo?.serviceInfo
                si?.packageName == pkg && si.name == serviceName
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isNotificationListenerEnabled(context: Context): Boolean {
        val pkg = context.packageName
        val serviceName = GigNotificationListenerService::class.java.name
        val enabledSetting = try {
            Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners",
            )
        } catch (_: Exception) {
            null
        }
        if (isComponentEnabledInColonSeparatedList(enabledSetting, pkg, serviceName)) {
            return true
        }
        return try {
            NotificationManagerCompat.getEnabledListenerPackages(context).contains(pkg)
        } catch (_: Exception) {
            false
        }
    }

    fun isOverlayFallbackEnabled(context: Context): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Settings.canDrawOverlays(context)
            } else {
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Parses Android's colon-separated `enabled_accessibility_services` or
     * `enabled_notification_listeners` strings, matching both full and shorthand component names.
     */
    fun isComponentEnabledInColonSeparatedList(
        enabledServices: String?,
        packageName: String,
        serviceClassName: String,
    ): Boolean {
        if (enabledServices.isNullOrBlank()) return false
        val shortClassName = if (serviceClassName.startsWith("$packageName.")) {
            serviceClassName.removePrefix(packageName)
        } else {
            null
        }
        val simpleName = serviceClassName.substringAfterLast('.')

        return enabledServices
            .split(':')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .any { entry ->
                val slashIdx = entry.indexOf('/')
                if (slashIdx <= 0 || slashIdx >= entry.lastIndex) return@any false
                val entryPkg = entry.substring(0, slashIdx)
                val entryCls = entry.substring(slashIdx + 1)
                if (entryPkg != packageName) return@any false
                entryCls == serviceClassName ||
                    (shortClassName != null && entryCls == shortClassName) ||
                    entryCls == ".$simpleName"
            }
    }
}
