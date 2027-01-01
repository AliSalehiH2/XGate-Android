package com.xgate.android.core

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.xgate.android.model.ServerNode
import com.xgate.android.model.SubscriptionInfo
import com.xgate.android.model.VpnRouteMode

data class MergedNodeEntry(
    val node: ServerNode,
    val sourceTag: String, // "MAIN", "EXTRA", "LINK"
    val isCustom: Boolean
)

class PrefsStore(context: Context) {
    private val sp = context.getSharedPreferences("xgate_prefs", Context.MODE_PRIVATE)
    private val gson = Gson()

    private fun readSecret(key: String, default: String = ""): String {
        val raw = sp.getString(key, null) ?: return default
        if (raw.isEmpty()) return default
        if (!SecurePrefsCipher.isEncrypted(raw)) {
            // Transparently migrate legacy plaintext secret to Android Keystore AES-256-GCM
            val enc = SecurePrefsCipher.encrypt(raw)
            if (SecurePrefsCipher.isEncrypted(enc)) {
                sp.edit().putString(key, enc).apply()
            }
            return raw
        }
        return SecurePrefsCipher.decrypt(raw).ifEmpty { default }
    }

    private fun writeSecret(key: String, value: String) {
        sp.edit().putString(key, SecurePrefsCipher.encrypt(value)).apply()
    }

    var subscriptionUrl: String
        get() = readSecret(KEY_SUB_URL, SubscriptionParser.DEFAULT_SUBSCRIPTION_URL)
        set(value) = writeSecret(KEY_SUB_URL, value.trim())

    var selectedNodeId: String?
        get() = sp.getString(KEY_SELECTED_NODE_ID, null)
        set(value) = sp.edit().putString(KEY_SELECTED_NODE_ID, value).apply()

    var routeMode: VpnRouteMode
        get() {
            val raw = sp.getString(KEY_ROUTE_MODE, VpnRouteMode.BYPASS_IRAN.name)
            return runCatching { VpnRouteMode.valueOf(raw!!) }.getOrDefault(VpnRouteMode.BYPASS_IRAN)
        }
        set(value) = sp.edit().putString(KEY_ROUTE_MODE, value.name).apply()

    var autoFailover: Boolean
        get() = sp.getBoolean(KEY_AUTO_FAILOVER, true)
        set(value) = sp.edit().putBoolean(KEY_AUTO_FAILOVER, value).apply()

    var turboFastMode: Boolean
        get() = sp.getBoolean(KEY_TURBO_FAST_MODE, false)
        set(value) = sp.edit().putBoolean(KEY_TURBO_FAST_MODE, value).apply()

    var appLanguage: String
        get() = sp.getString(KEY_APP_LANGUAGE, "auto") ?: "auto"
        set(value) = sp.edit().putString(KEY_APP_LANGUAGE, value.lowercase()).apply()

    var mtu: Int
        get() = sp.getInt(KEY_MTU, 1280).coerceIn(1280, 1500)
        set(value) = sp.edit().putInt(KEY_MTU, value.coerceIn(1280, 1500)).apply()

    fun resetTuningToDefault() {
        sp.edit()
            .putInt(KEY_MTU, ConnectionTuner.DEFAULT_MTU)
            .putBoolean(KEY_TURBO_FAST_MODE, false)
            .putBoolean(KEY_AUTO_FAILOVER, true)
            .apply()
    }

    var geoVersion: String
        get() = sp.getString(KEY_GEO_VERSION, "") ?: ""
        set(value) = sp.edit().putString(KEY_GEO_VERSION, value).apply()

    var widgetActionToken: String
        get() {
            val existing = readSecret(KEY_WIDGET_TOKEN)
            if (existing.length >= 32) return existing
            val bytes = ByteArray(16)
            java.security.SecureRandom().nextBytes(bytes)
            val fresh = bytes.joinToString("") { "%02x".format(it) }
            writeSecret(KEY_WIDGET_TOKEN, fresh)
            return fresh
        }
        set(value) = writeSecret(KEY_WIDGET_TOKEN, value)

    var excludedPackages: Set<String>
        get() = sp.getStringSet(KEY_EXCLUDED_PKGS, emptySet())?.toSet() ?: emptySet()
        set(value) = sp.edit().putStringSet(KEY_EXCLUDED_PKGS, value.toSet()).apply()

    fun saveSubscription(info: SubscriptionInfo) {
        writeSecret(KEY_SUB_INFO_JSON, gson.toJson(info))
    }

    fun loadSubscription(): SubscriptionInfo? {
        val json = readSecret(KEY_SUB_INFO_JSON)
        if (json.isBlank()) return null
        return runCatching { gson.fromJson(json, SubscriptionInfo::class.java) }.getOrNull()
    }

    fun saveExtraSubscriptions(list: List<SubscriptionInfo>) {
        writeSecret(KEY_EXTRA_SUBS_JSON, gson.toJson(list))
    }

    fun loadExtraSubscriptions(): List<SubscriptionInfo> {
        val json = readSecret(KEY_EXTRA_SUBS_JSON)
        if (json.isBlank()) return emptyList()
        val type = object : TypeToken<List<SubscriptionInfo>>() {}.type
        return runCatching { gson.fromJson<List<SubscriptionInfo>>(json, type) }.getOrNull() ?: emptyList()
    }

    fun saveCustomNodes(list: List<ServerNode>) {
        writeSecret(KEY_CUSTOM_NODES_JSON, gson.toJson(list))
    }

    fun loadCustomNodes(): List<ServerNode> {
        val json = readSecret(KEY_CUSTOM_NODES_JSON)
        if (json.isBlank()) return emptyList()
        val type = object : TypeToken<List<ServerNode>>() {}.type
        return runCatching { gson.fromJson<List<ServerNode>>(json, type) }.getOrNull() ?: emptyList()
    }

    fun loadMergedNodes(
        primary: SubscriptionInfo? = loadSubscription(),
        extras: List<SubscriptionInfo> = loadExtraSubscriptions(),
        custom: List<ServerNode> = loadCustomNodes()
    ): List<MergedNodeEntry> {
        val seen = HashSet<String>()
        val out = mutableListOf<MergedNodeEntry>()
        primary?.nodes.orEmpty().forEach { n ->
            if (seen.add(n.id)) out.add(MergedNodeEntry(n, "MAIN", false))
        }
        extras.forEach { sub ->
            sub.nodes.forEach { n ->
                if (seen.add(n.id)) out.add(MergedNodeEntry(n, "EXTRA", false))
            }
        }
        custom.forEach { n ->
            if (seen.add(n.id)) out.add(MergedNodeEntry(n, "LINK", true))
        }
        return out
    }

    fun loadAllNodes(
        primary: SubscriptionInfo? = loadSubscription(),
        extras: List<SubscriptionInfo> = loadExtraSubscriptions(),
        custom: List<ServerNode> = loadCustomNodes()
    ): List<ServerNode> = loadMergedNodes(primary, extras, custom).map { it.node }

    fun resolveSelectedNode(sub: SubscriptionInfo? = loadSubscription()): ServerNode? {
        val nodes = loadAllNodes(primary = sub)
        if (nodes.isEmpty()) return null
        val targetId = selectedNodeId
        return nodes.firstOrNull { it.id == targetId } ?: nodes.firstOrNull()
    }

    companion object {
        private const val KEY_SUB_URL = "sub_url"
        private const val KEY_SUB_INFO_JSON = "sub_info_json"
        private const val KEY_EXTRA_SUBS_JSON = "extra_subs_json"
        private const val KEY_CUSTOM_NODES_JSON = "custom_nodes_json"
        private const val KEY_SELECTED_NODE_ID = "selected_node_id"
        private const val KEY_ROUTE_MODE = "route_mode"
        private const val KEY_AUTO_FAILOVER = "auto_failover"
        private const val KEY_TURBO_FAST_MODE = "turbo_fast_mode"
        private const val KEY_APP_LANGUAGE = "app_language"
        private const val KEY_MTU = "vpn_mtu"
        private const val KEY_GEO_VERSION = "geo_version"
        private const val KEY_EXCLUDED_PKGS = "excluded_pkgs"
        private const val KEY_WIDGET_TOKEN = "widget_action_token"

        const val BUNDLED_GEO_VERSION = "chocolate4u-20261229"

        // Explicit curated list avoids QUERY_ALL_PACKAGES (a high-risk Play Protect permission)
        val CURATED_IRAN_APPS: List<Pair<String, String>> = listOf(
            "cab.snapp.passenger" to "Snapp",
            "com.snapp.box" to "SnappBox",
            "com.digikala" to "Digikala",
            "ir.divar" to "Divar",
            "ir.torob" to "Torob",
            "taxi.tap30.passenger" to "Tapsi",
            "com.farsitel.bazaar" to "Cafe Bazaar",
            "ir.mservices.market" to "Myket",
            "app.rbmain.a" to "Rubika",
            "ir.eitaa.messenger" to "Eitaa",
            "ir.nasim" to "Bale",
            "com.aparat" to "Aparat",
            "ir.telewebion" to "Telewebion",
            "com.zhaket.filimo" to "Filimo",
            "ir.namava.app" to "Namava",
            "ir.sheypoor.mobile" to "Sheypoor",
            "ir.alopeyk.customer" to "Alopeyk",
            "com.myirancell" to "MyIrancell",
            "ir.mci.ecareapp" to "Hamrah-e Man"
        )

        val IRAN_APP_PREFIXES = listOf(
            "cab.snapp", "com.snapp", "com.digikala", "ir.divar", "ir.torob", "com.farsitel.bazaar",
            "ir.mservices", "com.rubika", "ir.eitaa", "ir.nasim", "ir.bale", "com.aparat",
            "ir.telewebion", "ir.filimo", "ir.namava", "com.tapsi", "ir.sb24", "com.sadad",
            "ir.blubank", "ir.tejaratbank", "com.mellat", "com.bmi", "ir.sheypoor", "com.alopeyk",
            "ir.iranapps", "ir.myket", "ir.igap", "com.shaparak", "ir.bank", "ir.hamrah"
        )
    }
}
