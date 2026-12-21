package com.cyber6.client

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder

/** One imported profile (V2Ray link or WireGuard-family config). */
data class Profile(
    val id: Long,
    val name: String,
    val badge: String,   // VLESS / VMESS / TROJAN / SS / HY2 / TUIC / WG / AWG / WARP / MASQUE
    val detail: String,  // endpoint / host shown under the name
    val raw: String,     // original text, kept for the future core
    // Subscription this profile came from (Subscription.id); 0 = manual
    // import ("Default group"). Added in v0.5 — profiles stored by
    // older versions have no "group" key and load as 0 (manual).
    val group: Long = 0L,
    // Last REAL ping result (v0.6, measured through the core — see
    // PingTester): >= 0 is a delay in milliseconds, -1 = never tested,
    // -2 = the last test failed (timeout / core error). [pingAt] is
    // the epoch-ms of that test (0 = never). Added in v0.6 — profiles
    // stored by older versions have neither key and load as untested.
    // v0.9.4: ping is a V2Ray-family concept only — WireGuard-family
    // profiles NEVER carry a result (ProfileStore.load clears any
    // value stored by older versions, and nothing writes one).
    val lastPingMs: Int = -1,
    val pingAt: Long = 0L,
    // v1.2.8: the manual per-profile engine override (Details
    // page, V2Ray family only), stored as an EngineOverride
    // string: "" = Auto (the routing rules decide), "singbox" /
    // "xray" force that engine for connect AND ping. Added in
    // v1.2.8 — profiles stored by older versions have no
    // "engine" key and load as "" (Auto). WireGuard / MASQUE
    // profiles ignore the value (their engine is fixed).
    val engine: String = "",
    // v1.7.0: optional per-profile TLS ClientHello
    // fragmentation (ROADMAP item 6), stored as a
    // TlsFragmentMode string: "" = Off, "mild", "strong".
    // Only meaningful for Xray profiles with an outer TCP
    // TLS/REALITY handshake (see TlsFragment.supports); every
    // other profile ignores it. Added in v1.7.0 — older stored
    // profiles have no "tlsFragment" key and load as Off.
    val tlsFragment: String = "",
    // v3.0.8: user-pinned config (pin icon on the card).
    // Pinned configs sort above the rest, right after the
    // selected config (which always stays first). Older
    // stored profiles have no "pinned" key and load unpinned.
    val pinned: Boolean = false
)

/**
 * The profile <-> JSON element mapping, pure (no Context),
 * shared by [ProfileStore] and the v1.5.0 backup so the two can
 * never drift apart. The key set and the migrations are exactly
 * the store's (see [fromJson]).
 */
object ProfileJson {
    fun toJson(p: Profile): JSONObject = JSONObject()
        .put("id", p.id).put("name", p.name).put("badge", p.badge)
        .put("detail", p.detail).put("raw", p.raw).put("group", p.group)
        .put("lastPingMs", p.lastPingMs).put("pingAt", p.pingAt)
        .put("engine", p.engine)
        .put("tlsFragment", p.tlsFragment)
        .put("pinned", p.pinned)

    fun fromJson(o: JSONObject): Profile {
        val badge = o.getString("badge")
        // v0.9.4: WireGuard-family profiles have no ping test.
        // Clear any result an older version stored for them, so no
        // stale ms value (and no stale "-1"/red state) can surface
        // anywhere; the next save persists the cleared values.
        // v1.1: MASQUE profiles are the same (their delay test is
        // the endpoint scanner's real handshake probe, not the
        // V2Ray ping batch).
        val isWg = badge in MainActivity.WG_BADGES || badge == MasqueProfile.BADGE
        return Profile(o.getLong("id"), o.getString("name"), badge,
            o.optString("detail"), o.getString("raw"),
            // Migration: pre-v0.5 entries have no "group" key.
            o.optLong("group", 0L),
            // Migration: pre-v0.6 entries have no ping keys.
            if (isWg) -1 else o.optInt("lastPingMs", -1),
            if (isWg) 0L else o.optLong("pingAt", 0L),
            // Migration: pre-v1.2.8 entries have no "engine" key
            // and load as Auto ("").
            o.optString("engine", ""),
            // Migration: pre-v1.7.0 entries have no
            // "tlsFragment" key and load as Off ("").
            TlsFragmentMode.fromStored(o.optString("tlsFragment", "")).stored,
            // Migration: pre-v3.0.8 entries have no "pinned" key.
            o.optBoolean("pinned", false))
    }

    fun encodeList(list: List<Profile>): String {
        val arr = JSONArray()
        for (p in list) arr.put(toJson(p))
        return arr.toString()
    }

    /** Parse a stored list; a malformed tail keeps what parsed. */
    fun decodeList(text: String): MutableList<Profile> {
        val out = mutableListOf<Profile>()
        try {
            val arr = JSONArray(text)
            for (i in 0 until arr.length()) out.add(fromJson(arr.getJSONObject(i)))
        } catch (_: Exception) { }
        return out
    }
}

/** Persistence: profiles as a JSON array in SharedPreferences. */
object ProfileStore {
    private const val PREFS = "profiles"
    private const val KEY = "list"

    fun load(ctx: Context): MutableList<Profile> {
        val s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            ?: return mutableListOf()
        return ProfileJson.decodeList(s)
    }

    fun save(ctx: Context, list: List<Profile>) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, ProfileJson.encodeList(list)).apply()
    }
}


/**
 * Duplicate detection for imported configs.
 *
 * Identity is the config itself, not its display name: link
 * fragments, VMess `ps`, WireGuard comments/spacing and MASQUE
 * export names are ignored. This is used both to reject a manual
 * import that already exists and by the per-section duplicate
 * cleanup.
 */
object ProfileDuplicates {

    fun key(profile: Profile): String {
        val raw = profile.raw.trim()
        val family = when {
            profile.badge == MasqueProfile.BADGE -> "masque"
            profile.badge in ProfileBadges.WG -> "wg"
            else -> profile.badge.lowercase()
        }
        return family + "\n" + canonical(raw)
    }

    /** Splits [found] into genuinely new profiles and duplicates. */
    fun partitionNew(
        existing: List<Profile>,
        found: List<Profile>
    ): Pair<List<Profile>, List<Profile>> {
        val seen = existing.mapTo(mutableSetOf()) { key(it) }
        val fresh = mutableListOf<Profile>()
        val duplicates = mutableListOf<Profile>()
        for (profile in found) {
            if (seen.add(key(profile))) fresh.add(profile)
            else duplicates.add(profile)
        }
        return fresh to duplicates
    }

    /**
     * IDs to remove so one copy of each config remains. A profile
     * in [keepIds] (live first, then selected, as supplied by the
     * caller) wins over the first stored copy.
     */
    fun duplicateIds(
        profiles: List<Profile>,
        keepIds: List<Long> = emptyList()
    ): Set<Long> {
        val groups = profiles.groupBy { key(it) }
        val remove = mutableSetOf<Long>()
        for (group in groups.values) {
            if (group.size < 2) continue
            val keep = keepIds.firstNotNullOfOrNull { id ->
                group.firstOrNull { it.id == id }
            } ?: group.first()
            remove.addAll(group.filter { it.id != keep.id }.map { it.id })
        }
        return remove
    }

    private fun canonical(raw: String): String {
        val text = raw.trim()
        if (text.contains("[interface]", ignoreCase = true) &&
            text.contains("[peer]", ignoreCase = true)
        ) {
            return text.lines().mapNotNull { line ->
                val trimmed = line.trim()
                when {
                    trimmed.isEmpty() || trimmed.startsWith("#") ||
                        trimmed.startsWith(";") -> null
                    trimmed.startsWith("[") ->
                        trimmed.substringBefore(']').lowercase() + "]"
                    '=' in trimmed -> {
                        val key = trimmed.substringBefore('=').trim().lowercase()
                        val value = trimmed.substringAfter('=').trim()
                            .replace(Regex("\\s*,\\s*"), ",")
                        "$key=$value"
                    }
                    else -> trimmed
                }
            }.joinToString("\n")
        }

        if (text.startsWith("vmess://", ignoreCase = true)) {
            val payload = text.substringAfter("://").substringBefore('#').trim()
            val decoded = runCatching {
                String(
                    java.util.Base64.getUrlDecoder().decode(payload),
                    Charsets.UTF_8
                )
            }.recoverCatching {
                String(
                    java.util.Base64.getDecoder().decode(payload),
                    Charsets.UTF_8
                )
            }.getOrNull()
            if (decoded != null) {
                runCatching { JSONObject(decoded) }.getOrNull()?.let {
                    return canonicalJson(it)
                }
            }
        }

        if (text.startsWith("{")) {
            runCatching { JSONObject(text) }.getOrNull()?.let {
                return canonicalJson(it)
            }
        }

        val withoutName = text.substringBefore('#').trim()
        val scheme = withoutName.substringBefore("://", "")
        if (scheme.isNotEmpty() && scheme != withoutName) {
            val rest = withoutName.substringAfter("://")
            val base = rest.substringBefore('?')
            val query = rest.substringAfter('?', "")
            val sortedQuery = if (query.isEmpty()) "" else "?" + query
                .split('&').filter { it.isNotEmpty() }.sorted().joinToString("&")
            return scheme.lowercase() + "://" + base + sortedQuery
        }
        return withoutName.replace(Regex("\\s+"), " ")
    }

    private fun canonicalJson(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> {
            val keys = mutableListOf<String>()
            val iterator = value.keys()
            while (iterator.hasNext()) keys.add(iterator.next())
            keys.filterNot {
                it.lowercase() in setOf("name", "ps", "profilename", "profile_name")
            }.sorted().joinToString(",", "{", "}") { key ->
                JSONObject.quote(key) + ":" + canonicalJson(value.opt(key))
            }
        }
        is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") {
            canonicalJson(value.opt(it))
        }
        is String -> JSONObject.quote(value.trim())
        else -> value.toString()
    }
}

/**
 * Import parsing:
 *  - WireGuard / AmneziaWG .conf text ([Interface] + [Peer])
 *  - vless:// vmess:// trojan:// ss:// hysteria2:// hy2:// tuic://
 *    links (one per line, or a block of them)
 *  - v1.7.0: a Cyber6 MASQUE export (or bare MASQUE
 *    registration JSON), so MASQUE copy/QR/file exports can be
 *    imported again.
 * Returns the profiles found in [text]; [suggestedName] is used for a
 * .conf imported from a file (its file name).
 */
object ProfileParser {

    fun parse(text: String, suggestedName: String? = null): List<Profile> {
        // Strip a UTF-8 BOM (it would hide the first section header)
        // and match section headers case-insensitively, like the
        // section parser itself does.
        var t = text.removePrefix("\uFEFF").trim()
        if (t.isEmpty()) return emptyList()
        // v3.2.0: one-tap Cyber6 share link (also inside QR).
        ShareLink.decode(t)?.let { t = it.trim() }
        ConfigExport.parseMasqueExport(t)?.let { imported ->
            val info = MasqueProfile.parse(imported.raw) ?: return emptyList()
            return listOf(
                Profile(
                    nextId(), imported.name, MasqueProfile.BADGE,
                    MasqueProfile.detailLine(info), imported.raw
                )
            )
        }
        if (t.contains("[interface]", ignoreCase = true) && t.contains("[peer]", ignoreCase = true)) {
            parseConf(t, suggestedName)?.let { return listOf(it) }
        }
        val out = mutableListOf<Profile>()
        for (line in t.lines()) {
            val l = line.trim()
            parseLink(l)?.let { out.add(it) }
        }
        return out
    }

    private fun nextId() = System.nanoTime()

    // ---------- WireGuard / AmneziaWG .conf ----------

    private fun parseConf(text: String, suggestedName: String?): Profile? {
        // Split into [Interface] / [Peer] key=value maps (case-insensitive keys).
        val sections = mutableMapOf<String, MutableMap<String, String>>()
        var current: MutableMap<String, String>? = null
        for (rawLine in text.lines()) {
            val line = rawLine.trim()
            when {
                // Full-line comments (# or ;) never carry values.
                line.startsWith("#") || line.startsWith(";") -> Unit
                line.startsWith("[") && line.contains(']') -> {
                    // Tolerates case variants and a trailing comment.
                    current = when (line.substring(1, line.indexOf(']')).trim().lowercase()) {
                        "interface" -> sections.getOrPut("interface") { mutableMapOf() }
                        "peer" -> sections.getOrPut("peer") { mutableMapOf() }
                        else -> null
                    }
                }
                line.contains('=') && current != null -> {
                    val k = line.substringBefore('=').trim().lowercase()
                    val v = line.substringAfter('=').trim()
                    current[k] = v
                }
            }
        }
        val iface = sections["interface"] ?: return null
        val peer = sections["peer"] ?: return null
        val endpoint = peer["endpoint"] ?: ""

        // AmneziaWG params live in [Interface]: Jc Jmin Jmax S1..S4 H1..H4
        // and (AWG 2.0) the CPS decoy packets I1..I5. S3/S4 + I1-I5 were
        // added in v0.4 so AWG 2.0 configs are detected/lossless.
        val awgKeys = listOf(
            "jc", "jmin", "jmax", "s1", "s2", "s3", "s4",
            "h1", "h2", "h3", "h4", "i1", "i2", "i3", "i4", "i5"
        )
        // A key present with an EMPTY value (unset Amnezia params are
        // often exported as "Jc =") does not make a config AmneziaWG.
        val hasAwg = awgKeys.any { !iface[it].isNullOrBlank() }

        // WARP detection: explicit markers, Cloudflare's engage host, or the
        // well-known WARP endpoint ranges 162.159.192/193.x.
        val lower = text.lowercase()
        val isWarp = lower.contains("warp") || lower.contains("cloudflare") ||
            endpoint.startsWith("162.159.192.") || endpoint.startsWith("162.159.193.")

        val badge = when {
            isWarp -> "WARP"
            hasAwg -> "AWG"
            else -> "WG"
        }
        // v1.7.0: Cyber6 .conf exports carry the profile name in
        // one leading comment (ignored by other WG clients), so
        // copy/QR imports keep the renamed name too. The marker
        // wins over a document-provider file name, which is often
        // an opaque document id rather than the chosen file name.
        val exportedName = Regex("""(?im)^\s*#\s*Cyber6 profile:\s*(.+?)\s*$""")
            .find(text)?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.isNotBlank() }
        val name = exportedName
            ?: suggestedName?.removeSuffix(".conf")?.removeSuffix(".txt")
                ?.takeIf { it.isNotBlank() }
            ?: if (isWarp) "WARP profile" else "WireGuard profile"
        val detail = buildString {
            if (endpoint.isNotEmpty()) append(endpoint)
            if (hasAwg) {
                val parts = awgKeys.filter { !iface[it].isNullOrBlank() }
                    .map { "${it.uppercase()}=${iface[it]}" }
                if (parts.isNotEmpty()) append("  ·  ").append(parts.joinToString(" "))
            }
        }
        return Profile(nextId(), name, badge, detail, text)
    }

    // ---------- V2Ray share links ----------

    private fun parseLink(line: String): Profile? {
        val lower = line.lowercase()
        return when {
            lower.startsWith("vmess://") -> parseVmess(line)
            lower.startsWith("vless://") -> parseSimpleLink(line, "VLESS")
            lower.startsWith("trojan://") -> parseSimpleLink(line, "TROJAN")
            lower.startsWith("ss://") -> parseSimpleLink(line, "SS")
            // v1.6.0: Hysteria2 + TUIC join the V2Ray section.
            lower.startsWith("hysteria2://") || lower.startsWith("hy2://") ->
                parseQuicLink(line, "HY2")
            lower.startsWith("tuic://") -> parseQuicLink(line, "TUIC")
            else -> null
        }
    }

    /**
     * HY2/TUIC import with minimal validation: a line with no
     * host or no credentials is skipped (null) so one malformed
     * line can never poison a mixed subscription import; deeper
     * problems (bad obfs, unsupported pin, …) import and surface
     * as the converter's honest per-profile error at connect /
     * ping time, like every other protocol here.
     */
    private fun parseQuicLink(line: String, badge: String): Profile? {
        val u = try {
            ConfigBuilder.parseUri(line)
        } catch (_: Exception) {
            return null
        }
        if (!ConfigBuilder.validQuicHost(u.host) || u.userinfo.isBlank()) return null
        if (badge == "TUIC" && u.userinfo.substringBefore(':').isBlank()) return null
        val info = ConfigBuilder.quicInfo(badge, line)
        val hostDisplay = if (u.host.contains(':')) "[${u.host}]" else u.host
        val detail = "$hostDisplay:${info?.portDisplay ?: "443"}"
        val name = fragmentName(line)?.takeIf { it.isNotBlank() } ?: u.host
        return Profile(nextId(), name, badge, detail, line)
    }

    private fun fragmentName(line: String): String? {
        val i = line.indexOf('#')
        if (i < 0 || i == line.length - 1) return null
        return try { URLDecoder.decode(line.substring(i + 1), "UTF-8") } catch (_: Exception) { line.substring(i + 1) }
    }

    private fun hostOf(line: String): String {
        // scheme://[userinfo@]host:port... -> host, best effort for display.
        // Bracketed IPv6 hosts keep their full address (v1.6.0:
        // the old substringBefore(':') truncated them).
        return try {
            val afterScheme = line.substringAfter("://")
            val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
                .substringAfterLast('@')
            if (authority.startsWith("[")) {
                val close = authority.indexOf(']')
                if (close > 0) authority.substring(1, close) else ""
            } else {
                authority.substringBefore(':')
            }
        } catch (_: Exception) { "" }
    }

    /** host:port for display (port included when present in the link). */
    private fun hostPortOf(line: String): String {
        return try {
            val afterScheme = line.substringAfter("://")
            val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
                .substringAfterLast('@')
            if (authority.startsWith("[")) {
                val close = authority.indexOf(']')
                if (close <= 0) return hostOf(line)
                val host = authority.substring(1, close)
                val rest = authority.substring(close + 1)
                val port = if (rest.startsWith(":")) rest.substring(1) else ""
                if (port.isNotBlank()) "[$host]:$port" else "[$host]"
            } else {
                val host = authority.substringBefore(':')
                val port = authority.substringAfter(':', "")
                if (host.isBlank()) "" else if (port.isNotBlank()) "$host:$port" else host
            }
        } catch (_: Exception) { hostOf(line) }
    }

    private fun parseSimpleLink(line: String, badge: String): Profile {
        val host = hostOf(line)
        val name = fragmentName(line)?.takeIf { it.isNotBlank() } ?: host.ifBlank { badge }
        return Profile(nextId(), name, badge, hostPortOf(line), line)
    }

    private fun parseVmess(line: String): Profile? {
        return try {
            var b64 = line.substringAfter("://").substringBefore('#').substringBefore('?').trim()
            while (b64.length % 4 != 0) b64 += "="
            val json = JSONObject(String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8))
            val name = json.optString("ps").ifBlank { json.optString("add") }
            val add = json.optString("add")
            val port = json.optString("port")
            val detail = if (add.isNotBlank() && port.isNotBlank()) "$add:$port" else add
            Profile(nextId(), name.ifBlank { "VMess" }, "VMESS", detail, line)
        } catch (_: Exception) {
            parseSimpleLink(line, "VMESS")
        }
    }
}

/**
 * v1.3.5: list ordering for the profiles pages — the section's
 * currently SELECTED profile is pinned to the TOP of the
 * visible list; every other row keeps the order it already had
 * (the active sort). Pure and stable: the input list is
 * returned unchanged when the selection is absent (e.g.
 * filtered out by the search query or the group filter — the
 * pin never pulls a hidden row into view), already first, or
 * the list has fewer than two rows. Selection changes re-pin
 * on the next applyFilter, which every selection change
 * already triggers.
 */
object ProfileOrdering {
    /**
     * v3.0.8 order: selected first (fixed rule, every state),
     * then user-pinned configs, then the rest — each group
     * keeping the active sort order (stable).
     */
    fun pinnedFirst(items: List<Profile>, selectedId: Long): List<Profile> {
        if (items.size < 2) return items
        val selected = items.firstOrNull { it.id == selectedId }
        val rest = items.filter { it.id != selectedId }
        val out = ArrayList<Profile>(items.size)
        if (selected != null) out.add(selected)
        out.addAll(rest.filter { it.pinned })
        out.addAll(rest.filter { !it.pinned })
        return out
    }
}
