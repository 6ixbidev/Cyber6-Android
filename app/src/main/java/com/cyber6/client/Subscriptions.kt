package com.cyber6.client

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * v0.5 — real subscriptions (V2Ray page), V2RayNG-style.
 *
 * A [Subscription] is a named URL whose body is a (usually base64)
 * list of vless/vmess/trojan/ss share links. Its profiles live in the
 * shared profile store with `Profile.group == Subscription.id`;
 * group 0 is the manual "Default group".
 */

/**
 * One subscription. [lastUpdated] is epoch ms, 0 = never updated.
 *
 * v1.5.0: [autoUpdate] is the per-subscription «آپدیت خودکار»
 * toggle (set in the subscription's own menu). When ON, the
 * background updater refreshes this subscription every hour —
 * see SubAutoUpdate.kt. Default OFF; subscriptions stored by
 * older versions have no "autoUpdate" key and load as OFF.
 */
data class Subscription(
    val id: Long,
    val name: String,
    val url: String,
    val lastUpdated: Long = 0L,
    val profileCount: Int = 0,
    val autoUpdate: Boolean = false,
    val locked: Boolean = false
)

/** Built-in Cyber6 subscription: visible group, hidden URL. */
object BuiltInSubscription {
    const val ID = 6006L
    const val NAME = "Cyber6"
    fun isBuiltIn(sub: Subscription): Boolean = sub.locked || sub.id == ID
    /** Profiles fetched from the built-in subscription. */
    fun isBuiltInProfile(p: Profile): Boolean = p.group == ID

    /**
     * Group a MANUAL import lands in, given the group filter the
     * user is viewing. Only a name-only group (blank URL) receives
     * manual imports; the built-in Cyber6 group never does — its
     * contents come solely from its own update — so importing
     * while it is selected falls back to the manual group (0),
     * exactly like importing while a real subscription or the
     * all/manual filters are selected.
     */
    fun manualImportGroup(
        selectedGroup: Long,
        subscriptions: List<Subscription>
    ): Long = subscriptions.firstOrNull {
        it.id == selectedGroup && it.url.isBlank() && !isBuiltIn(it)
    }?.id ?: 0L

    /**
     * Defence in depth for manual-import paths that do not go
     * through a group selection (Config Maker): a manually
     * imported profile must never carry the built-in group, so
     * any such profile is moved to the manual group. Subscription
     * updates do not pass through here and keep assigning [ID].
     */
    fun sanitizeManualImport(profiles: List<Profile>): List<Profile> =
        profiles.map { if (isBuiltInProfile(it)) it.copy(group = 0L) else it }
    fun urlFor(sub: Subscription): String = if (isBuiltIn(sub)) {
        // Injected at packaging time from a local, git-ignored release
        // config (see .gitignore: release/). Empty in public source,
        // so the built-in subscription simply has nothing to fetch.
        BuildConfig.BUILTIN_SUB_URL
    } else sub.url
    fun normalize(sub: Subscription): Subscription =
        if (isBuiltIn(sub)) sub.copy(id = ID, name = NAME, url = "", locked = true)
        else sub
    fun ensure(list: List<Subscription>): MutableList<Subscription> {
        val existing = list.firstOrNull { isBuiltIn(it) }
        val builtIn = normalize(existing ?: Subscription(ID, NAME, "", locked = true))
        return (listOf(builtIn) + list.filterNot { isBuiltIn(it) }).toMutableList()
    }
}

/**
 * The subscription <-> JSON element mapping, pure (no Context),
 * shared by [SubscriptionStore] and the v1.5.0 backup so the two
 * can never drift apart. Key set is exactly the store's: entries
 * written by older versions (no "autoUpdate") load with defaults.
 */
object SubscriptionJson {
    fun toJson(s: Subscription): JSONObject = JSONObject()
        .put("id", s.id).put("name", s.name)
        .put("url", if (BuiltInSubscription.isBuiltIn(s)) "" else s.url)
        .put("lastUpdated", s.lastUpdated).put("profileCount", s.profileCount)
        .put("autoUpdate", s.autoUpdate)
        .put("locked", BuiltInSubscription.isBuiltIn(s))

    fun fromJson(o: JSONObject): Subscription = BuiltInSubscription.normalize(Subscription(
        o.getLong("id"), o.getString("name"), o.optString("url", ""),
        o.optLong("lastUpdated", 0L), o.optInt("profileCount", 0),
        o.optBoolean("autoUpdate", false), o.optBoolean("locked", false)
    ))

    fun encodeList(list: List<Subscription>): String {
        val arr = JSONArray()
        for (s in list) arr.put(toJson(s))
        return arr.toString()
    }

    /** Parse a stored list; a malformed tail keeps what parsed. */
    fun decodeList(text: String): MutableList<Subscription> {
        val out = mutableListOf<Subscription>()
        try {
            val arr = JSONArray(text)
            for (i in 0 until arr.length()) out.add(fromJson(arr.getJSONObject(i)))
        } catch (_: Exception) { }
        return out
    }
}

/** Persistence: subscriptions as a JSON array in SharedPreferences. */
object SubscriptionStore {
    private const val PREFS = "subscriptions"
    private const val KEY = "list"

    fun load(ctx: Context): MutableList<Subscription> {
        val s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        return BuiltInSubscription.ensure(
            if (s == null) emptyList() else SubscriptionJson.decodeList(s)
        )
    }

    fun save(ctx: Context, list: List<Subscription>) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, SubscriptionJson.encodeList(BuiltInSubscription.ensure(list))).apply()
    }
}

/**
 * Subscription body parsing — pure Kotlin (no Android APIs except the
 * shared [ProfileParser]), so the whole fetch+parse pipeline can be
 * exercised on the JVM with a local fake payload.
 */
object SubscriptionParser {

    data class ParseResult(
        val profiles: List<Profile>,  // parsed, de-duplicated, group = 0 (caller assigns)
        val skipped: Int,             // non-blank lines that did not parse
        val candidates: Int           // non-blank lines considered
    )

    // v1.6.0: HY2/TUIC included so a subscription carrying only
    // those protocols is still recognised (plain or base64).
    private val SCHEMES = listOf(
        "vless://", "vmess://", "trojan://", "ss://",
        "hysteria2://", "hy2://", "tuic://"
    )

    /**
     * Normalise a subscription body to plain link text. Bodies are
     * usually one base64 blob (standard or URL-safe alphabet, padding
     * and newlines optional); some servers answer with the plain-text
     * link list, or with a single link. If the body already contains
     * share links it is used as-is; otherwise a base64 decode is
     * attempted and used only if it yields links.
     */
    fun decodeBody(body: String): String {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return ""
        if (containsLink(trimmed)) return trimmed
        val decoded = tryDecodeBase64(trimmed)
        if (decoded != null && containsLink(decoded)) return decoded
        return trimmed
    }

    private fun containsLink(s: String): Boolean {
        val lower = s.lowercase()
        return SCHEMES.any { lower.contains(it) }
    }

    /**
     * Parse the (already normalised) link text. Identical raw links
     * are de-duplicated; unparseable non-blank lines are counted in
     * [ParseResult.skipped] and otherwise ignored.
     */
    fun parseLinks(text: String): ParseResult {
        val seen = LinkedHashSet<String>()
        val profiles = mutableListOf<Profile>()
        var skipped = 0
        var candidates = 0
        for (rawLine in text.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            candidates++
            if (!seen.add(line)) continue // exact duplicate — not skipped, just dropped
            val parsed = ProfileParser.parse(line)
            if (parsed.isEmpty()) skipped++ else profiles.addAll(parsed)
        }
        return ParseResult(profiles, skipped, candidates)
    }

    /** Full pipeline: raw HTTP body -> parsed profiles. */
    fun parseBody(body: String): ParseResult = parseLinks(decodeBody(body))

    /**
     * Replace [subId]'s profiles inside [existing] with [fresh]
     * (assigning the group), leaving every other group — including
     * manual (group 0) profiles — untouched. Pure; used by both the
     * add and the update flows, and by the JVM tests.
     */
    fun applyImport(existing: List<Profile>, subId: Long, fresh: List<Profile>): List<Profile> {
        // v1.7.0: per-profile local settings (engine override,
        // TLS fragmentation) survive a subscription refresh when
        // the exact same config comes back — otherwise the
        // hourly auto-update would silently undo a fragmentation
        // rescue the user enabled on a subscription profile.
        val localByRaw = existing
            .filter { it.group == subId }
            .associateBy { it.badge + "\n" + it.raw }
        return existing.filter { it.group != subId } + fresh.map { p ->
            val local = localByRaw[p.badge + "\n" + p.raw]
            p.copy(
                group = subId,
                engine = local?.engine ?: p.engine,
                tlsFragment = local?.tlsFragment ?: p.tlsFragment,
                // v3.0.8: a user pin survives a subscription
                // refresh of the exact same config.
                pinned = local?.pinned ?: p.pinned
            )
        }
    }

    // ---------- base64 (standard + URL-safe, padding optional) ----------

    private fun tryDecodeBase64(s: String): String? {
        // Keep only alphabet characters (drops whitespace/newlines and
        // any stray padding), translate the URL-safe alphabet, then
        // decode with a small built-in decoder so this works the same
        // on the JVM (tests) and on every Android version.
        val cleaned = buildString {
            for (c in s) when (c) {
                in 'A'..'Z', in 'a'..'z', in '0'..'9', '+', '/' -> append(c)
                '-' -> append('+')
                '_' -> append('/')
                else -> Unit // '=', whitespace, BOM, …
            }
        }
        if (cleaned.length < 4) return null
        return try {
            String(decodeBase64(cleaned), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeBase64(s: String): ByteArray {
        val table = IntArray(128) { -1 }
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        for (i in alphabet.indices) table[alphabet[i].code] = i
        val out = ArrayList<Byte>(s.length * 3 / 4 + 3)
        var acc = 0
        var accBits = 0
        for (c in s) {
            val v = if (c.code < 128) table[c.code] else -1
            require(v >= 0) { "invalid base64 char" }
            acc = (acc shl 6) or v
            accBits += 6
            if (accBits >= 8) {
                accBits -= 8
                out.add(((acc shr accBits) and 0xFF).toByte())
            }
        }
        return out.toByteArray()
    }
}

/** HTTP fetch for subscription bodies. Blocking — call off the UI thread. */
object SubscriptionFetcher {

    sealed class FetchResult {
        data class Ok(val body: String) : FetchResult()
        data class Err(val message: String) : FetchResult()
    }

    private const val MAX_BYTES = 4 * 1024 * 1024

    fun fetchSync(urlText: String): FetchResult {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(urlText)
            if (url.protocol != "http" && url.protocol != "https") {
                return FetchResult.Err("Subscription URL must start with http:// or https://")
            }
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 15_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Cyber6/0.5 Android")
                setRequestProperty("Accept", "text/plain, */*")
            }
            val code = conn.responseCode
            if (code !in 200..299) return FetchResult.Err("HTTP $code from server")
            val bytes = conn.inputStream.use { input ->
                val buf = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    total += n
                    if (total > MAX_BYTES) return FetchResult.Err("Subscription body too large")
                    buf.write(chunk, 0, n)
                }
                buf.toByteArray()
            }
            FetchResult.Ok(String(bytes, Charsets.UTF_8))
        } catch (e: Exception) {
            FetchResult.Err(e.message ?: e.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
    }

    /** Fetch + parse on a background thread; [callback] runs on that same thread. */
    fun fetchAndParse(urlText: String, callback: (FetchResult, SubscriptionParser.ParseResult?) -> Unit) {
        Thread {
            when (val r = fetchSync(urlText)) {
                is FetchResult.Err -> callback(r, null)
                is FetchResult.Ok -> callback(r, SubscriptionParser.parseBody(r.body))
            }
        }.start()
    }
}
