package com.cyber6.client

import com.cyber6.client.ConfigBuilder.ConfigError
import com.cyber6.client.ConfigBuilder.FlatJson
import com.cyber6.client.ConfigBuilder.JArr
import com.cyber6.client.ConfigBuilder.JObj
import com.cyber6.client.ConfigBuilder.JsonWriter
import com.cyber6.client.ConfigBuilder.jArr
import com.cyber6.client.ConfigBuilder.jObj

/**
 * Cyber6 v1.0 — profile -> Xray-core JSON converter for the SECOND
 * engine (XTLS Xray-core via libXray; see core/XRAY.md).
 *
 * Pure Kotlin (no Android APIs), like [ConfigBuilder], so it is
 * JVM-tested (build-core/XrayTestMain.kt) and its output validated
 * against the real core through libXray's `testXray` before it ever
 * reaches a phone.
 *
 * It converts the SAME parsed profile sources as [ConfigBuilder]
 * (share links for VLESS/VMess/Trojan/SS — the parser is not forked;
 * the link-level helpers are ConfigBuilder's own) into:
 *  - [buildConnect]: a complete client config for `runXray` — the
 *    profile as outbound "proxy", a loopback SOCKS inbound fed by
 *    the in-process tun2socks layer (v1.3.0 — the v2rayNG recipe:
 *    VpnService TUN → hev-socks5-tunnel → this SOCKS inbound; the
 *    core never touches the TUN fd, and the old `xray.tun.fd` env
 *    leg is retired), the core's own DNS module configured the
 *    v2rayNG way (see [assembleConnect]), and the stats/policy/
 *    metrics wiring the hero's traffic cards read. The SOCKS and
 *    metrics ports are runtime values the service rewrites/picks
 *    at start — see XrayVpnService.
 *  - [buildPingConfig]: an outbounds-only config for libXray's
 *    `pingBatch` (which reads only the `outbounds` array).
 *
 * Field shapes were verified against the pinned core's own
 * infra/conf sources (Xray-core v26.11.9): streamSettings network
 * names (tcp/raw, ws, grpc, httpupgrade, xhttp/splithttp, kcp/mkcp),
 * tlsSettings / realitySettings client fields, and the TCP `http`
 * header request block. Two transports the sing-box converter knows
 * are REMOVED in this Xray: the HTTP (h2) transport and QUIC —
 * profiles using them stay on sing-box (which handles them), and
 * this converter errors honestly if one is ever routed here.
 *
 * Honesty rule (same as ConfigBuilder): an unsupported combination
 * produces [BuildResult.Err] with a human-readable reason.
 */
object XrayConfigBuilder {

    sealed interface BuildResult {
        data class Ok(val json: String) : BuildResult
        data class Err(val message: String) : BuildResult
    }

    /** TUN addressing — identical to the sing-box template's.
     *  Since v1.3.0 these describe the ANDROID tunnel the service
     *  builds (and the addresses the tun2socks layer's netif is
     *  configured with); the core itself only sees SOCKS. */
    const val TUN_ADDRESS_V4 = "172.19.0.1/28"
    const val TUN_ADDRESS_V6 = "fdfe:dcba:9876::1/126"
    const val TUN_DNS = "172.19.0.2"
    const val TUN_MTU = 9000
    const val PROXY_TAG = "proxy"

    /**
     * v1.3.0: the placeholder port of the loopback SOCKS inbound
     * the tun2socks layer feeds. MainActivity writes the config
     * with this value; XrayVpnService picks a free port at start
     * and rewrites the inbound's `port` (and points the tun2socks
     * config at the same port) before runXray. Tests pass an
     * explicit port to assert the shape.
     */
    const val SOCKS_PORT = 10808
    const val SOCKS_TAG = "socks-in"

    /** v1.3.0: the DNS module's routing tag + DoH endpoint — the
     *  module's own upstream traffic carries this tag as its
     *  inboundTag, which is how the routing table sends it through
     *  the proxy (v2rayNG's "dns-module" pattern). */
    const val DNS_TAG = "dns-module"
    const val DOH_URL = "https://cloudflare-dns.com/dns-query"
    const val DOH_HOST = "cloudflare-dns.com"

    /** v1.3.0: tag of the plain-DNS bootstrap server entry (the
     *  profile server's own domain only), routed to freedom —
     *  v2rayNG's tagged-domestic-server pattern. */
    const val BOOTSTRAP_TAG = "dns-bootstrap"
    const val BOOTSTRAP_DNS = "8.8.8.8"

    /** v1.4.0: tag + address of the Iran-mode DNS server entry —
     *  the same Iranian resolver the sing-box path uses
     *  (217.218.127.127, TCI), scoped by `domains` to the
     *  Iranian suffix set and tagged so a routing rule sends
     *  its queries to freedom, exactly like the bootstrap
     *  entry's pattern. */
    const val IRAN_DNS_TAG = "dns-iran"
    const val IRAN_DNS = "217.218.127.127"

    /** v1.7.0: custom-routing DNS entries are tagged per rule
     *  ("dns-custom-<index>") so overlapping rules keep list
     *  precedence on the DNS side too; direct rules resolve via
     *  plain DNS on the physical network, proxy rules via the
     *  same DoH endpoint as the module default but scoped with
     *  finalQuery so an Iran-mode name the user forced through
     *  the tunnel cannot fall back to the Iranian resolver. */
    const val CUSTOM_DNS_TAG_PREFIX = "dns-custom-"
    const val CUSTOM_DIRECT_DNS = "8.8.8.8"

    /**
     * Complete connect config. [metricsPort] > 0 adds the metrics
     * listener the traffic monitor polls (the service picks a free
     * port at start and rewrites this block; tests pass a fixed one
     * to assert the shape). [socksPort] is the loopback SOCKS
     * inbound's port (see [SOCKS_PORT] — the service rewrites it
     * to its chosen free port at start).
     *
     * v1.2.9: [logDir] (the app's filesDir, passed by MainActivity)
     * turns the session log into FILES — the config's `log` block
     * points `access`/`error` at [XrayLog]'s files under that
     * directory with loglevel `info`, so an Xray session's log can
     * be read back and copied from the device (the hero LOG card)
     * instead of the v1.0–v1.2.8 "—". Field spellings are
     * infra/conf LogConfig's own (`access`, `error`, `logLevel` —
     * the pre-v1.2.9 `"loglevel": "warning"` only landed on the
     * field through Go's case-insensitive key matching). Blank
     * [logDir] (tests, tooling) keeps a plain warning-level
     * console log block.
     */
    fun buildConnect(
        badge: String,
        raw: String,
        metricsPort: Int = 0,
        iranMode: Boolean = false,
        logDir: String = "",
        socksPort: Int = SOCKS_PORT,
        tlsFragment: String = "",
        customRouting: CustomRoutingSettings = CustomRoutingSettings(),
        blockQuic: Boolean = true,
        shareLan: Boolean = false,
        shareHttp: Boolean = false,
        blockAds: Boolean = false,
        preventWebRtc: Boolean = false,
        preventIpv6: Boolean = false,
        proxyOnly: Boolean = false
    ): BuildResult = try {
        BuildResult.Ok(
            assembleConnect(
                convertOutbound(
                    badge, raw, TlsFragmentMode.fromStored(tlsFragment)
                ),
                metricsPort, iranMode, logDir,
                socksPort, serverDomainOf(badge, raw), customRouting,
                blockQuic, shareLan, shareHttp, blockAds, preventWebRtc, preventIpv6,
                proxyOnly
            )
        )
    } catch (e: ConfigError) {
        BuildResult.Err(e.message ?: "Invalid profile")
    } catch (e: Exception) {
        BuildResult.Err("Could not convert profile for Xray: ${e.message}")
    }

    /**
     * Outbounds-only config for libXray pingBatch (tag "proxy").
     * The profile's TLS-fragment setting rides along (v1.7.0):
     * a config that only connects fragmented must ping the same
     * way it connects.
     */
    fun buildPingConfig(
        badge: String,
        raw: String,
        tlsFragment: String = ""
    ): BuildResult = try {
        val root = jObj(
            "outbounds" to jArr(
                convertOutbound(
                    badge, raw, TlsFragmentMode.fromStored(tlsFragment)
                )
            )
        )
        BuildResult.Ok(JsonWriter.write(root))
    } catch (e: ConfigError) {
        BuildResult.Err(e.message ?: "Invalid profile")
    } catch (e: Exception) {
        BuildResult.Err("Could not convert profile for Xray: ${e.message}")
    }

    // ------------------------------------------------------------------
    // Assembly
    // ------------------------------------------------------------------

    private fun assembleConnect(
        proxy: JObj,
        metricsPort: Int,
        iranMode: Boolean = false,
        logDir: String = "",
        socksPort: Int = SOCKS_PORT,
        serverDomain: String? = null,
        customRouting: CustomRoutingSettings = CustomRoutingSettings(),
        blockQuic: Boolean = true,
        shareLan: Boolean = false,
        shareHttp: Boolean = false,
        blockAds: Boolean = false,
        preventWebRtc: Boolean = false,
        preventIpv6: Boolean = false,
        proxyOnly: Boolean = false
    ): String {
        val customRules = customRouting.activeRules
        val root = jObj()
        // v1.2.9: file logs for real sessions (see buildConnect) —
        // the core appends to both files; XrayVpnService rotates
        // them away at each start and XrayLog reads them back.
        root["log"] = if (logDir.isNotBlank()) {
            jObj(
                "access" to "$logDir/${XrayLog.ACCESS_LOG_FILE}",
                "error" to "$logDir/${XrayLog.ERROR_LOG_FILE}",
                "logLevel" to "info"
            )
        } else {
            jObj("logLevel" to "warning")
        }
        // v1.3.0 DNS — the v2rayNG recipe (their CoreConfigManager,
        // read as the reference implementation):
        //  - the module is TAGGED ("dns-module"): the module's own
        //    upstream connections carry that tag as their
        //    inboundTag, and routing rule 1 below sends them
        //    through the proxy outbound. That tag is the ONLY
        //    thing distinguishing module traffic from app traffic.
        //  - remote resolution is DoH (cloudflare-dns.com) through
        //    the proxy; a static `hosts` entry pins the DoH host
        //    to Cloudflare's anycast IPs so the module can never
        //    be asked to resolve its own server ("tries to
        //    resolve itself" in app/dns) and the dial target is
        //    known before any lookup exists.
        //  - when the profile's server is a DOMAIN, a plain-DNS
        //    bootstrap entry (8.8.8.8, tagged "dns-bootstrap",
        //    `domains` scoped to exactly that domain,
        //    skipFallback) is routed DIRECT by rule 2 — the
        //    server-domain bootstrap: the proxy outbound's own
        //    address resolves over plain DNS on the direct path,
        //    never through the tunnel it has to create first.
        //    IP-addressed profiles need no bootstrap entry.
        // App DNS arrives as SOCKS traffic to port 53 and is
        // captured into the "dns-out" outbound by rule 3, exactly
        // like the old tun-in capture.
        val dnsServers = JArr()
        dnsServers.add(DOH_URL)
        // v1.7.0 custom routing, DNS half: one scoped server
        // entry per direct/proxy rule that carries domains, in
        // rule order and ahead of the Iran entry, so explicit
        // user rules win over the preset for resolution too.
        // BLOCK rules get no DNS entry: the name resolves via
        // the default path and the connection itself is refused
        // by the routing rule below.
        customRules.forEachIndexed { index, rule ->
            if (rule.domains.isEmpty() ||
                rule.action == RoutingAction.BLOCK
            ) return@forEachIndexed
            val domains = jArr(
                *rule.domains.map { "domain:$it" }.toTypedArray()
            )
            if (rule.action == RoutingAction.DIRECT) {
                dnsServers.add(
                    jObj(
                        "address" to CUSTOM_DIRECT_DNS,
                        "port" to 53,
                        "domains" to domains,
                        "skipFallback" to true,
                        "finalQuery" to true,
                        "tag" to CUSTOM_DNS_TAG_PREFIX + index
                    )
                )
            } else {
                dnsServers.add(
                    jObj(
                        "address" to DOH_URL,
                        "domains" to domains,
                        "skipFallback" to true,
                        "finalQuery" to true,
                        "tag" to CUSTOM_DNS_TAG_PREFIX + index
                    )
                )
            }
        }
        if (iranMode) {
            // v1.4.0: Iranian names resolve through the Iranian
            // resolver DIRECT — never through the tunnel. The
            // entry is scoped by `domains` to the Iranian suffix
            // set ([GeositeIrData.XRAY_RULES]); the core's
            // sortClients prioritises a domain-matching server
            // over the untagged DoH entry regardless of array
            // position (app/dns in the pinned core). Two flags
            // pin the semantics to the sing-box path's:
            // `skipFallback` keeps this server OUT of the
            // fallback pool for foreign names, and `finalQuery`
            // makes a matched name resolve through THIS server
            // only — no DoH fallback — so an Iranian name can
            // never come back with a foreign answer and then
            // route by that foreign IP. The `tag` makes the
            // server's own queries carry inboundTag "dns-iran",
            // which routing rule 2b below sends to freedom
            // (the bootstrap entry's mechanism, verbatim).
            dnsServers.add(
                jObj(
                    "address" to IRAN_DNS,
                    "port" to 53,
                    "domains" to jArr(*GeositeIrData.XRAY_RULES.toTypedArray()),
                    "skipFallback" to true,
                    "finalQuery" to true,
                    "tag" to IRAN_DNS_TAG
                )
            )
        }
        if (serverDomain != null) {
            dnsServers.add(
                jObj(
                    "address" to BOOTSTRAP_DNS,
                    "port" to 53,
                    "domains" to jArr("full:$serverDomain"),
                    "skipFallback" to true,
                    "tag" to BOOTSTRAP_TAG
                )
            )
        }
        root["dns"] = jObj(
            "tag" to DNS_TAG,
            "hosts" to jObj(DOH_HOST to jArr("1.1.1.1", "1.0.0.1")),
            "servers" to dnsServers,
            "queryStrategy" to "UseIP"
        )
        // v1.3.0: the core's only inbound is the loopback SOCKS
        // the tun2socks layer feeds (hev-socks5-tunnel dials it
        // per session; UDP associate carries app UDP — DNS and
        // everything else). Sniffing mirrors the retired tun
        // inbound's: sniffed domains drive routing (and, in Iran
        // mode, the IP rule via IPIfNonMatch).
        val inbounds = jArr(
            jObj(
                "tag" to SOCKS_TAG,
                "listen" to "127.0.0.1",
                "port" to socksPort,
                "protocol" to "socks",
                "settings" to jObj(
                    "auth" to "noauth",
                    "udp" to true,
                    "ip" to "127.0.0.1",
                    "userLevel" to 0
                ),
                "sniffing" to jObj(
                    "enabled" to true,
                    "destOverride" to jArr("http", "tls", "quic"),
                    "routeOnly" to false
                )
            )
        )
        if (proxyOnly) {
            inbounds.add(jObj(
                "tag" to "http-in", "listen" to "127.0.0.1",
                "port" to 8080, "protocol" to "http",
                "settings" to jObj("allowTransparent" to false)
            ))
        }
        root["inbounds"] = inbounds
        root["outbounds"] = jArr(
            proxy,
            jObj("tag" to "direct", "protocol" to "freedom"),
            jObj("tag" to "dns-out", "protocol" to "dns"),
            jObj("tag" to "block", "protocol" to "blackhole")
        )
        // Iran mode: the bundled libXray ships NO geo data
        // files (the AAR contains none, and libXray reads
        // geoip.dat/geosite.dat from an external asset dir — see
        // core/XRAY.md), so "geoip:ir"/"geosite:ir" rules cannot
        // load. v1.2 therefore inlined the same destination set
        // the sing-box rule-sets encode (geoip-ir + private
        // ranges, [IranRoutes.CIDR_BYPASS_ALL]) as one big raw-
        // CIDR ip rule → freedom ("direct"), with domainStrategy
        // AsIs → IPIfNonMatch so a sniffed domain destination is
        // resolved and can match the IP rule.
        // v1.4.0 closes the DOMAIN gap that left: Xray field
        // rules also accept domain rules, and `domain:` entries
        // need no data files — so the Iranian suffix set
        // ([GeositeIrData.XRAY_RULES], the category-ir list in
        // Xray syntax) is inlined as a domain rule → direct,
        // placed BEFORE the ip rule (domain first, then IP —
        // the cross-engine order). An Iranian domain now goes
        // direct by NAME, even when its IPs are foreign-hosted;
        // the ip rule still catches Iranian IPs reached by
        // foreign names or by address. The matching DNS half
        // (Iranian names → the Iranian resolver, direct) is the
        // tagged server entry above + rule 2b below.
        // v1.3.0: the Iran rules keep their position relative
        // to the DNS capture and stay AHEAD of the QUIC rule,
        // so Iranian-destination UDP/443 still goes direct
        // while foreign QUIC is blocked.
        val routingRules = JArr()
        // 1) the DNS module's own upstream (DoH) rides the proxy.
        routingRules.add(
            jObj(
                "type" to "field",
                "inboundTag" to jArr(DNS_TAG),
                "outboundTag" to PROXY_TAG
            )
        )
        // 2) the bootstrap server's queries ride direct.
        if (serverDomain != null) {
            routingRules.add(
                jObj(
                    "type" to "field",
                    "inboundTag" to jArr(BOOTSTRAP_TAG),
                    "outboundTag" to "direct"
                )
            )
        }
        // 2a) v1.7.0: custom-routing DNS entries ride their
        // rule's action (direct entries to freedom, proxy
        // entries through the tunnel), ahead of the Iran DNS
        // rule so user precedence holds for resolution.
        customRules.forEachIndexed { index, rule ->
            if (rule.domains.isEmpty() ||
                rule.action == RoutingAction.BLOCK
            ) return@forEachIndexed
            routingRules.add(
                jObj(
                    "type" to "field",
                    "inboundTag" to jArr(CUSTOM_DNS_TAG_PREFIX + index),
                    "outboundTag" to if (rule.action == RoutingAction.DIRECT) {
                        "direct"
                    } else {
                        PROXY_TAG
                    }
                )
            )
        }
        // 2b) v1.4.0: the Iran DNS server's queries ride direct
        // (its tag is its inboundTag — see the DNS block above).
        if (iranMode) {
            routingRules.add(
                jObj(
                    "type" to "field",
                    "inboundTag" to jArr(IRAN_DNS_TAG),
                    "outboundTag" to "direct"
                )
            )
        }
        // 3) app DNS (SOCKS traffic to port 53) → the DNS module.
        routingRules.add(
            jObj(
                "type" to "field",
                "inboundTag" to jArr(SOCKS_TAG),
                "port" to "53",
                "outboundTag" to "dns-out"
            )
        )
        run {
            routingRules.add(
                jObj(
                    "type" to "field",
                    "network" to "udp",
                    "port" to "443",
                    "outboundTag" to "block"
                )
            )
        }
        // Ad blocker (opt-in, default off): block known
        // ad-serving domains right after the QUIC rule,
        // before custom/Iran rules. Off = no rule emitted,
        // byte-identical config.
        if (blockAds) {
            routingRules.add(
                jObj(
                    "type" to "field",
                    "domain" to jArr(*AdBlock.XRAY_RULES.toTypedArray()),
                    "outboundTag" to "block"
                )
            )
        }
        // v1.7.0 custom routing rules: after the DNS capture
        // (name resolution must keep working), before the Iran
        // preset and the QUIC block — an explicit user rule
        // outranks both, including a proxy rule for UDP/443.
        // Domain and IP facets are emitted per rule in list
        // order, so the first matching rule wins across facets.
        for (rule in customRules) {
            val outbound = when (rule.action) {
                RoutingAction.DIRECT -> "direct"
                RoutingAction.PROXY -> PROXY_TAG
                RoutingAction.BLOCK -> "block"
            }
            if (rule.domains.isNotEmpty()) {
                routingRules.add(
                    jObj(
                        "type" to "field",
                        "domain" to jArr(
                            *rule.domains.map { "domain:$it" }.toTypedArray()
                        ),
                        "outboundTag" to outbound
                    )
                )
            }
            if (rule.ips.isNotEmpty()) {
                routingRules.add(
                    jObj(
                        "type" to "field",
                        "ip" to jArr(*rule.ips.toTypedArray()),
                        "outboundTag" to outbound
                    )
                )
            }
        }
        if (iranMode) {
            // 4) Iranian DOMAINS → direct (v1.4.0; by name,
            // ahead of the IP rule).
            routingRules.add(
                jObj(
                    "type" to "field",
                    "domain" to jArr(*GeositeIrData.XRAY_RULES.toTypedArray()),
                    "outboundTag" to "direct"
                )
            )
            // 5) Iranian + private IPs → direct (the v1.2 rule).
            routingRules.add(
                jObj(
                    "type" to "field",
                    "ip" to jArr(*IranRoutes.CIDR_BYPASS_ALL.toTypedArray()),
                    "outboundTag" to "direct"
                )
            )
        }
        // v1.3.0 QUIC parity with the sing-box template (v1.2.4):
        // UDP/443 → blackhole, so Chrome's QUIC fails fast and
        // falls back to TCP on servers that cannot relay UDP.
        // (A blackhole DROP, Xray's idiom — v2rayNG's block rule
        // is the same shape; the sing-box path REJECTs, which is
        // that core's idiom.)
        root["routing"] = jObj(
            // IPIfNonMatch whenever an IP rule must be able to
            // catch a sniffed domain: Iran mode, or any active
            // custom IP rule (v1.7.0).
            "domainStrategy" to if (
                iranMode || customRules.any { it.ips.isNotEmpty() }
            ) "IPIfNonMatch" else "AsIs",
            "rules" to routingRules
        )
        // Traffic counters for the hero (read via the metrics HTTP
        // endpoint — libXray's documented metrics pattern).
        root["stats"] = jObj()
        root["policy"] = jObj(
            "system" to jObj(
                "statsInboundUplink" to true,
                "statsInboundDownlink" to true,
                "statsOutboundUplink" to true,
                "statsOutboundDownlink" to true
            )
        )
        if (metricsPort > 0) {
            root["metrics"] = jObj("listen" to "127.0.0.1:$metricsPort")
        }
        return JsonWriter.write(root)
    }

    /**
     * v1.3.0: the profile server's address IF it is a domain
     * (null for IP literals and unparseable profiles — the
     * converter itself reports those errors). Drives the DNS
     * bootstrap entry: only a domain-addressed server needs its
     * name resolved before the tunnel exists.
     */
    private fun serverDomainOf(badge: String, raw: String): String? {
        val host = try {
            when (badge) {
                "VLESS", "TROJAN" -> ConfigBuilder.parseUri(raw).host
                "VMESS" -> {
                    val body = raw.substringAfter("://").substringBefore('#')
                        .substringBefore('?').trim()
                    val decoded = ConfigBuilder.b64Decode(body) ?: return null
                    FlatJson.parseObject(String(decoded, Charsets.UTF_8))["add"]
                        ?.toString().orEmpty()
                }
                "SS" -> {
                    var body = raw.substringAfter("://").substringBefore('#')
                    body = body.substringBefore('?')
                    val hostPort = if (body.contains('@')) {
                        body.substringAfterLast('@')
                    } else {
                        val decoded = ConfigBuilder.b64Decode(body)
                            ?.let { String(it, Charsets.UTF_8) } ?: return null
                        decoded.substringAfterLast('@', "")
                    }
                    ConfigBuilder.splitHostPort(hostPort)?.first.orEmpty()
                }
                else -> return null
            }
        } catch (e: Exception) {
            return null
        }
        val h = host.trim().trim('[', ']')
        if (h.isBlank()) return null
        // IPv4 literal: digits and dots only. IPv6 literal: has a
        // colon. Anything else is a domain name.
        if (h.contains(':')) return null
        if (h.all { it.isDigit() || it == '.' }) return null
        return h
    }

    // ------------------------------------------------------------------
    // Outbound conversion (tag "proxy")
    // ------------------------------------------------------------------

    private fun convertOutbound(
        badge: String,
        raw: String,
        tlsFragment: TlsFragmentMode = TlsFragmentMode.OFF
    ): JObj = when (badge) {
        "VLESS" -> vless(ConfigBuilder.parseUri(raw), tlsFragment)
        "TROJAN" -> trojan(ConfigBuilder.parseUri(raw), tlsFragment)
        "VMESS" -> vmess(raw, tlsFragment)
        "SS" -> shadowsocks(raw)
        else -> throw ConfigError("Profile type $badge does not run on the Xray engine")
    }

    private fun vless(
        u: ConfigBuilder.UriParts,
        tlsFragment: TlsFragmentMode = TlsFragmentMode.OFF
    ): JObj {
        val p = u.params
        if (u.host.isBlank() || u.port == null) throw ConfigError("VLESS link has no valid host:port")
        val user = jObj("id" to u.userinfo.ifBlank { throw ConfigError("VLESS link has no UUID") })
        // Xray-core speaks VLESS Encryption (mlkem768x25519plus…)
        // natively; the string is key material — emit verbatim.
        val encryption = p["encryption"]?.trim().orEmpty()
        user["encryption"] = encryption.ifBlank { "none" }
        val flow = p["flow"].orEmpty()
        if (flow.isNotEmpty()) user["flow"] = flow
        val out = jObj(
            "tag" to PROXY_TAG,
            "protocol" to "vless",
            "settings" to jObj(
                "vnext" to jArr(
                    jObj(
                        "address" to u.host,
                        "port" to u.port,
                        "users" to jArr(user)
                    )
                )
            )
        )
        streamSettings(p, u.host, tlsFragment)?.let { out["streamSettings"] = it }
        return out
    }

    private fun trojan(
        u: ConfigBuilder.UriParts,
        tlsFragment: TlsFragmentMode = TlsFragmentMode.OFF
    ): JObj {
        val p = u.params
        if (u.host.isBlank() || u.port == null) throw ConfigError("Trojan link has no valid host:port")
        val out = jObj(
            "tag" to PROXY_TAG,
            "protocol" to "trojan",
            "settings" to jObj(
                "servers" to jArr(
                    jObj(
                        "address" to u.host,
                        "port" to u.port,
                        "password" to u.userinfo.ifBlank {
                            throw ConfigError("Trojan link has no password")
                        }
                    )
                )
            )
        )
        // Trojan defaults to TLS when 'security' is absent OR empty
        // (same normalisation as the sing-box converter).
        val effective = if (p["security"].isNullOrBlank()) p + ("security" to "tls") else p
        streamSettings(effective, u.host, tlsFragment)?.let { out["streamSettings"] = it }
        return out
    }

    private fun vmess(
        raw: String,
        tlsFragment: TlsFragmentMode = TlsFragmentMode.OFF
    ): JObj {
        val body = raw.substringAfter("://").substringBefore('#').substringBefore('?').trim()
        val decoded = ConfigBuilder.b64Decode(body)
            ?: throw ConfigError("VMess link is not valid base64")
        val j = FlatJson.parseObject(String(decoded, Charsets.UTF_8))
        fun s(k: String) = j[k]?.toString().orEmpty()
        val server = s("add").ifBlank { throw ConfigError("VMess config has no server address") }
        val port = s("port").toIntOrNull() ?: throw ConfigError("VMess config has no valid port")
        val user = jObj("id" to s("id").ifBlank { throw ConfigError("VMess config has no UUID") })
        user["alterId"] = s("aid").toIntOrNull() ?: 0
        user["security"] = s("scy").ifBlank { s("security") }.ifBlank { "auto" }
        val out = jObj(
            "tag" to PROXY_TAG,
            "protocol" to "vmess",
            "settings" to jObj(
                "vnext" to jArr(
                    jObj(
                        "address" to server,
                        "port" to port,
                        "users" to jArr(user)
                    )
                )
            )
        )
        // Translate the VMess fields into the shared query-param
        // shape so ONE stream builder serves both link styles.
        val net = s("net").ifBlank { "tcp" }.lowercase()
        val params = linkedMapOf<String, String>()
        params["type"] = net
        params["headertype"] = s("type")
        params["host"] = s("host")
        params["path"] = s("path")
        if (net == "grpc") params["servicename"] = s("path")
        params["security"] = if (s("tls").equals("tls", true)) "tls" else "none"
        params["sni"] = s("sni").ifBlank { s("host") }
        params["alpn"] = s("alpn")
        params["fp"] = s("fp")
        streamSettings(params, server, tlsFragment)?.let { out["streamSettings"] = it }
        return out
    }

    private fun shadowsocks(raw: String): JObj {
        // Same link grammar as the sing-box converter (SIP002 +
        // legacy whole-link base64), parsed with the shared helpers.
        var body = raw.substringAfter("://")
        body = body.substringBefore('#')
        val query = body.substringAfter('?', "")
        body = body.substringBefore('?')
        val params = ConfigBuilder.parseQuery(query)
        params["plugin"]?.let {
            if (it.isNotBlank()) {
                throw ConfigError("Shadowsocks plugins are not supported (plugin=$it)")
            }
        }
        val method: String
        val password: String
        val hostPort: String
        if (body.contains('@')) {
            val userinfo = body.substringBeforeLast('@')
            hostPort = body.substringAfterLast('@')
            val cred = ConfigBuilder.b64Decode(userinfo)
                ?.let { String(it, Charsets.UTF_8) } ?: ConfigBuilder.pctDecode(userinfo)
            method = cred.substringBefore(':')
            password = cred.substringAfter(':', "")
        } else {
            val decoded = ConfigBuilder.b64Decode(body)
                ?.let { String(it, Charsets.UTF_8) }
                ?: throw ConfigError("Shadowsocks link is not valid base64")
            val cred = decoded.substringBeforeLast('@')
            hostPort = decoded.substringAfterLast('@', "")
            method = cred.substringBefore(':')
            password = cred.substringAfter(':', "")
        }
        if (method.isBlank()) throw ConfigError("Shadowsocks link has no cipher method")
        val (host, port) = ConfigBuilder.splitHostPort(hostPort)
            ?: throw ConfigError("Shadowsocks link has no valid host:port")
        if (port == null) throw ConfigError("Shadowsocks link has no valid host:port")
        return jObj(
            "tag" to PROXY_TAG,
            "protocol" to "shadowsocks",
            "settings" to jObj(
                "servers" to jArr(
                    jObj(
                        "address" to host,
                        "port" to port,
                        "method" to method,
                        "password" to password
                    )
                )
            )
        )
    }

    // ------------------------------------------------------------------
    // streamSettings (shared by the query-param link styles + VMess)
    // ------------------------------------------------------------------

    /**
     * Builds the streamSettings object, or null for plain TCP with
     * no security and no header (Xray's defaults need no block).
     * Field names verified against Xray-core v26.11.9 infra/conf.
     */
    private fun streamSettings(
        p: Map<String, String>,
        fallbackHost: String,
        tlsFragment: TlsFragmentMode = TlsFragmentMode.OFF
    ): JObj? {
        val type = listOf(p["type"], p["net"]).firstOrNull { !it.isNullOrBlank() }
            ?.trim()?.lowercase() ?: "tcp"
        val security = p["security"]?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "none"
        val headerType = (p["headertype"] ?: "").trim().lowercase()
        val ss = jObj()
        var any = false

        // --- transport ---
        when (type) {
            "tcp", "raw" -> {
                ss["network"] = "tcp"
                if (headerType.isNotEmpty() && headerType != "none") {
                    if (headerType != "http") {
                        throw ConfigError("TCP header type '$headerType' is not supported by Xray (only 'http')")
                    }
                    ss["tcpSettings"] = jObj(
                        "header" to jObj(
                            "type" to "http",
                            "request" to httpHeaderRequest(p)
                        )
                    )
                    any = true
                }
            }
            "ws", "websocket" -> {
                ss["network"] = "ws"
                val ws = jObj("path" to (p["path"] ?: "/"))
                val host = p["host"]
                if (!host.isNullOrBlank()) ws["host"] = host
                ss["wsSettings"] = ws
                any = true
            }
            "grpc" -> {
                ss["network"] = "grpc"
                val g = jObj("serviceName" to (p["servicename"] ?: ""))
                val authority = p["host"]
                if (!authority.isNullOrBlank()) g["authority"] = authority
                if ((p["mode"] ?: "").equals("multi", true)) g["multiMode"] = true
                ss["grpcSettings"] = g
                any = true
            }
            "httpupgrade" -> {
                ss["network"] = "httpupgrade"
                val h = jObj("path" to (p["path"] ?: "/"))
                val host = p["host"]
                if (!host.isNullOrBlank()) h["host"] = host
                ss["httpupgradeSettings"] = h
                any = true
            }
            "xhttp", "splithttp" -> {
                ss["network"] = "xhttp"
                val x = jObj("path" to (p["path"] ?: "/"))
                val host = p["host"] ?: fallbackHost
                if (host.isNotBlank()) x["host"] = host
                p["mode"]?.let { if (it.isNotBlank()) x["mode"] = it }
                // XHTTP's opaque `extra` JSON rides along verbatim
                // (libXray keeps it unchanged too).
                p["extra"]?.let { extra ->
                    if (extra.isNotBlank()) {
                        try {
                            x["extra"] = toJ(FlatJson.parseObject(extra))
                        } catch (e: Exception) {
                            throw ConfigError("XHTTP 'extra' is not valid JSON: ${e.message}")
                        }
                    }
                }
                ss["xhttpSettings"] = x
                any = true
            }
            "kcp", "mkcp" -> {
                ss["network"] = "kcp"
                val k = jObj("header" to jObj("type" to headerType.ifBlank { "none" }))
                p["seed"]?.let { if (it.isNotBlank()) k["seed"] = it }
                ss["kcpSettings"] = k
                any = true
            }
            "http", "h2" -> throw ConfigError(
                "The HTTP (h2) transport was removed from Xray-core; this profile stays on the sing-box engine"
            )
            "quic" -> throw ConfigError(
                "The QUIC transport was removed from Xray-core; this profile stays on the sing-box engine"
            )
            else -> throw ConfigError("Transport '$type' is not supported by Xray")
        }

        // --- security layer ---
        when (security) {
            "none" -> Unit
            "tls" -> {
                ss["security"] = "tls"
                val tls = jObj()
                val sni = p["sni"] ?: p["peer"]
                if (!sni.isNullOrBlank()) tls["serverName"] = sni
                else if (fallbackHost.isNotBlank() && fallbackHost.any { it.isLetter() }) {
                    tls["serverName"] = fallbackHost
                }
                val insecure = p["allowinsecure"] == "1" || p["allowInsecure"] == "1" ||
                    p["insecure"] == "1"
                if (insecure) tls["allowInsecure"] = true
                p["alpn"]?.let {
                    if (it.isNotBlank()) {
                        tls["alpn"] = jArr(*it.split(",").map { v -> v.trim() }.toTypedArray())
                    }
                }
                val fp = p["fp"] ?: p["fingerprint"]
                if (!fp.isNullOrBlank()) tls["fingerprint"] = fp
                p["ech"]?.let { if (it.isNotBlank()) tls["echConfigList"] = it }
                ss["tlsSettings"] = tls
                any = true
            }
            "reality" -> {
                ss["security"] = "reality"
                val r = jObj()
                val sni = p["sni"] ?: p["peer"]
                if (!sni.isNullOrBlank()) r["serverName"] = sni
                r["fingerprint"] = (p["fp"] ?: p["fingerprint"]) ?: "chrome"
                r["publicKey"] = p["pbk"]
                    ?: throw ConfigError("Reality security requires a public key (pbk)")
                r["shortId"] = p["sid"] ?: ""
                val spx = p["spx"]
                if (!spx.isNullOrBlank()) r["spiderX"] = spx
                val pqv = p["pqv"]
                if (!pqv.isNullOrBlank()) r["mldsa65Verify"] = pqv
                ss["realitySettings"] = r
                any = true
            }
            else -> throw ConfigError("Unsupported security type: '$security'")
        }
        // v1.7.0 TLS fragmentation (ROADMAP item 6): the pinned
        // core's finalmask TCP fragment mask, splitting only the
        // TLS ClientHello. Applied only where an outer TCP
        // TLS/REALITY handshake exists; a stale stored setting
        // on any other shape is ignored rather than breaking the
        // profile. Off (the default) emits nothing, keeping the
        // generated config byte-identical to pre-v1.7.0.
        val preset = TlsFragment.preset(tlsFragment)
        if (preset != null && security in setOf("tls", "reality") &&
            type in setOf(
                "tcp", "raw", "ws", "websocket", "grpc",
                "httpupgrade", "xhttp", "splithttp"
            )
        ) {
            ss["finalmask"] = jObj(
                "tcp" to jArr(
                    jObj(
                        "type" to "fragment",
                        "settings" to jObj(
                            "packets" to "tlshello",
                            "lengths" to jArr(*preset.lengths.toTypedArray()),
                            "delays" to jArr(*preset.delays.toTypedArray()),
                            "maxSplit" to preset.maxSplit
                        )
                    )
                )
            )
            any = true
        }
        return if (any) ss else null
    }

    /** The TCP `http` header camouflage request block. */
    private fun httpHeaderRequest(p: Map<String, String>): JObj {
        val req = jObj("version" to "1.1", "method" to "GET")
        val paths = (p["path"] ?: "/").split(",").map { it.trim() }.filter { it.isNotEmpty() }
        req["path"] = jArr(*paths.ifEmpty { listOf("/") }.toTypedArray())
        val headers = jObj()
        val hosts = (p["host"] ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (hosts.isNotEmpty()) headers["Host"] = jArr(*hosts.toTypedArray())
        // A browser-ish User-Agent is part of the camouflage (the
        // header exists to look like plain HTTP); v2rayNG emits one
        // too. A link-provided UA wins when present.
        val ua = p["ua"] ?: p["user-agent"]
        headers["User-Agent"] = jArr(ua?.takeIf { it.isNotBlank() } ?: DEFAULT_UA)
        headers["Accept-Encoding"] = jArr("gzip, deflate")
        headers["Connection"] = jArr("keep-alive")
        req["headers"] = headers
        return req
    }

    /** FlatJson value tree -> JsonWriter tree (for XHTTP `extra`). */
    private fun toJ(v: Any?): Any? = when (v) {
        is Map<*, *> -> {
            val o = JObj()
            for ((k, value) in v) o[k.toString()] = toJ(value)
            o
        }
        is List<*> -> {
            val a = JArr()
            for (item in v) a.add(toJ(item))
            a
        }
        is Double -> if (v == v.toLong().toDouble()) v.toLong() else v
        else -> v
    }

    private const val DEFAULT_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
}
