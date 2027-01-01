package com.gohj99.galaxywatchhelper.utils

import android.content.Context
import android.content.Intent
import android.os.Process
import android.provider.Settings

/** UI overrides load in the scoped app. Entry restrictions are enforced by Android System. */
internal data class AppHookRule(
    val blockSwipe: Boolean = false,
    val dpi: Int? = null,
    val addedToScope: Boolean = false,
    val entries: AppEntryRule = AppEntryRule(),
) {
    val needsAppScope: Boolean get() = blockSwipe || dpi != null

    fun encodeUi(): String = "${if (blockSwipe) 1 else 0}:${dpi ?: 0}:${if (addedToScope) 1 else 0}"

    companion object {
        val dpiRange = 72..1000
        val userId: Int get() = Process.myUid() / 100_000

        // Vector reserves "system" for system_server, whose Android framework package is "android".
        fun supports(packageName: String) = packageName.isNotBlank() &&
            packageName != "android" && packageName != "system"

        fun key(packageName: String) = "gw_gwh_app_hook_${userId}_$packageName"

        fun readUi(context: Context, packageName: String): AppHookRule {
            val raw = Settings.Global.getString(context.contentResolver, key(packageName))
                ?: return AppHookRule()
            val parts = raw.split(':')
            if (parts.size != 3) return AppHookRule()
            return AppHookRule(
                blockSwipe = parts[0] == "1",
                dpi = parts[1].toIntOrNull()?.takeIf { it in dpiRange },
                addedToScope = parts[2] == "1",
            )
        }
    }
}

/** A single observed setting avoids Settings or package-manager calls under activity manager locks. */
internal data class AppEntryRule(
    val blockLaunch: Boolean = false,
    val blockServices: Boolean = false,
) {
    val restricted: Boolean get() = blockLaunch || blockServices
    val blockBackground: Boolean get() = blockLaunch && blockServices

    companion object {
        const val SETTING = "gw_gwh_app_entry_rules"
        private val protectedPackages = setOf(
            "android", "system", "com.gohj99.galaxywatchhelper",
            "com.android.systemui", "com.android.providers.settings",
        )

        fun homePackage(context: Context): String? = context.packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            android.content.pm.PackageManager.MATCH_DEFAULT_ONLY,
        )?.activityInfo?.packageName

        fun canRestrict(packageName: String, home: String?) =
            packageName !in protectedPackages && packageName != home

        fun read(context: Context): Map<String, AppEntryRule> {
            val raw = Settings.Global.getString(context.contentResolver, SETTING)
            if (raw.isNullOrEmpty()) return emptyMap()
            return buildMap {
                for (item in raw.split(',')) {
                    val flags = item.substringAfter('=').toIntOrNull() ?: continue
                    if (flags in 1..3) put(item.substringBefore('='), AppEntryRule(flags and 1 != 0, flags and 2 != 0))
                }
            }
        }

        fun encode(rules: Map<String, AppEntryRule>): String? =
            rules.takeIf { it.isNotEmpty() }?.entries?.joinToString(",") { (target, rule) ->
                val flags = (if (rule.blockLaunch) 1 else 0) + (if (rule.blockServices) 2 else 0)
                "$target=$flags"
            }
    }
}
