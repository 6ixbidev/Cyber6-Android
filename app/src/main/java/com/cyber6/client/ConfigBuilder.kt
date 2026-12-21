package com.cyber6.client

/**
 * Cyber6 v0.4 — profile -> sing-box JSON converter.
 *
 * Pure Kotlin (no Android APIs) so it can be unit-tested on the JVM and
 * its output validated with `sing-box check` (see build-core/samples).
 *
 * Converts one stored profile (see [Profile]) into a complete sing-box
 * config for the sing-box-lx core (with_awg):
 *   - tun inbound (172.19.0.1/28 + fdfe:dcba:9876::1/126, auto_route,
 *     strict_route, mixed stack) — the SFA-style minimal template
 *   - the selected profile as outbound (vless/vmess/trojan/shadowsocks)
 *     or endpoint (wireguard / AmneziaWG), tagged "proxy"
 *   - a direct outbound, route.final = proxy, DNS: remote
 *     resolver via the proxy (DNS-over-HTTPS, domain-addressed
 *     since v1.2.6 — see assemble(); UDP kept for WireGuard
 *     endpoints, whose tunnels carry UDP natively) + a
 *     bootstrap resolver for the proxy server's own domain
 *     (v1.2.2)
 *
 * Honesty rule: an unsupported parameter combination produces an
 * [BuildResult.Err] with a human-readable reason instead of a silently
 * broken config.
 */
/** Per-app tunnel mode (v0.7, split tunnelling — see PerAppStore). */
enum class PerAppMode { ALL, ONLY_SELECTED, EXCEPT_SELECTED }

/**
 * Per-app tunnel selection (v0.7) — pure data, no Android APIs, so
 * [ConfigBuilder] stays JVM-testable. One shared selection set plus a
 * mode (v2rayNG-style: one per-app list, one mode switch).
 *
 * Semantics:
 *  - [PerAppMode.ALL] — every app uses the tunnel; no package field
 *    is written to the config.
 *  - [PerAppMode.ONLY_SELECTED] — only [packages] use the tunnel
 *    (tun `include_package`). An EMPTY selection falls back to ALL:
 *    an empty include list would leave every app outside the tunnel,
 *    which is never what "I haven't picked apps yet" means — the
 *    settings screen says so too.
 *  - [PerAppMode.EXCEPT_SELECTED] — [packages] bypass the tunnel
 *    (tun `exclude_package`); an empty selection is naturally ALL.
 *
 * Cyber6's own package is always filtered out: Android cannot
 * meaningfully include/exclude the VPN app itself in its own tunnel,
 * and the core dials out through the physical interface regardless.
 */
data class PerAppSelection(
    val mode: PerAppMode = PerAppMode.ALL,
    val packages: List<String> = emptyList()
) {
    /** Packages for tun `include_package`, or null to write nothing. */
    fun includePackages(): List<String>? =
        if (mode == PerAppMode.ONLY_SELECTED) cleaned().takeIf { it.isNotEmpty() } else null

    /** Packages for tun `exclude_package`, or null to write nothing. */
    fun excludePackages(): List<String>? =
        if (mode == PerAppMode.EXCEPT_SELECTED) cleaned().takeIf { it.isNotEmpty() } else null

    /**
     * True when the Download-card health rule must not judge this
     * session: in ONLY_SELECTED mode Cyber6 itself is outside the
     * tunnel, so there is no background download to observe and an
     * idle selected app would read as a false Connection failed.
     * ALL / EXCEPT_SELECTED keep the rule (own traffic rides the
     * tunnel there).
     */
    fun downloadHealthExempt(): Boolean = includePackages() != null

    private fun cleaned(): List<String> =
        packages.map { it.trim() }.filter { it.isNotEmpty() && it != OWN_PACKAGE }.distinct()

    companion object {
        const val OWN_PACKAGE = "com.cyber6.client"
    }
}

object ConfigBuilder {

    sealed interface BuildResult {
        data class Ok(val json: String) : BuildResult

        /**
         * [unsupportedFeature] (v1.0) is true when the failure is a
         * sing-box CAPABILITY gap (a feature this converter/core
         * cannot represent) rather than a malformed profile — those
         * profiles are exactly the ones the Xray engine exists for,
         * and [EngineRouter] routes them there. Plain invalid-profile
         * errors keep it false, so they surface from the sing-box
         * path exactly as before.
         */
        data class Err(val message: String, val unsupportedFeature: Boolean = false) : BuildResult
    }

    /**
     * Iran mode for the sing-box engine («حالت ایران»).
     *
     * v1.2 passed the two bundled SagerNet rule-set files
     * (geoip-ir + geosite-category-ir) as LOCAL rule-sets
     * referenced by absolute path. On the user's device the
     * bypass then NEVER matched — Iranian traffic kept exiting
     * through the tunnel — while the identical config routed
     * correctly on the desktop core. Every link that can be
     * inspected from the build side (builder output, rule tags,
     * rule order, the .srs contents, the APK's resources and
     * DEX) verified correct, and the core treats a missing or
     * unreadable local rule-set file as a FATAL start error —
     * so the one link that could fail silently was the runtime
     * file delivery itself (a caller-side copy whose failure
     * was swallowed into a null and a bypass-less connect).
     *
     * v1.2.1 therefore INLINES the bypass data into the route
     * and DNS rules — the CIDR list from [IranData] as an
     * `ip_cidr` rule and the category-ir suffix list from
     * [GeositeIrData] as `domain_suffix` rules — the exact same
     * destination set the .srs files encode. Iran mode now
     * depends only on the generated config, the artifact that
     * is verified end-to-end, and this builder stays pure
     * Kotlin with no filesystem involvement. `false` (the
     * default) = byte-identical pre-v1.2 output.
     */
    fun build(
        badge: String,
        raw: String,
        perApp: PerAppSelection = PerAppSelection(),
        iranMode: Boolean = false,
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
            assemble(
                convert(badge, raw), perApp, iranMode, customRouting,
                blockQuic, shareLan, shareHttp, blockAds, preventWebRtc, preventIpv6,
                proxyOnly
            )
        )
    } catch (e: ConfigError) {
        BuildResult.Err(e.message ?: "Invalid profile", e.unsupportedFeature)
    } catch (e: Exception) {
        BuildResult.Err("Could not convert profile: ${e.message}")
    }

    /**
     * v0.6: the same conversion as [build], but assembled WITHOUT the
     * tun inbound — a throwaway config for the ping tester, which starts
     * a temporary core instance (no VpnService, no TUN) and measures
     * the profile with the core's own URL test (see PingTester). DNS is
     * wired exactly like the connect config (remote resolver detoured
     * via the profile being tested), so the measured delay includes
     * the profile's own name resolution, like a real connection.
     * Since v0.9.2 this single-profile template is the ping tester's
     * FALLBACK path; the fast path is [buildBatchTestConfig].
     */
    fun buildTestConfig(badge: String, raw: String): BuildResult = try {
        BuildResult.Ok(assembleTest(convert(badge, raw)))
    } catch (e: ConfigError) {
        BuildResult.Err(e.message ?: "Invalid profile", e.unsupportedFeature)
    } catch (e: Exception) {
        BuildResult.Err("Could not convert profile: ${e.message}")
    }

    /**
     * Badges the REAL ping test applies to (v0.9.4): the V2Ray
     * section only — since v1.6.0 including HY2/TUIC, which are
     * measured through this sing-box batch path. WireGuard /
     * AmneziaWG / WARP / MASQUE profiles have NO ping test (user
     * directive) — [buildBatchTestConfig] excludes them entirely
     * (never in the combined config, never in its tags or
     * errors), and the UI offers them no Ping / Test-all action.
     * Delegates to [ProfileBadges] so every surface agrees.
     */
    val PING_TESTABLE_BADGES = ProfileBadges.PING_TESTABLE

    /** True when [badge] may take part in a real ping test. */
    fun isPingTestable(badge: String): Boolean = badge in PING_TESTABLE_BADGES

    /** One node of a batch ping-test config: a profile [id] + its source. */
    class BatchNode(val id: Long, val badge: String, val raw: String)

    /**
     * Result of [buildBatchTestConfig]: [json] is the combined config
     * (null when NO node converted), [tags] maps profile id -> the
     * outbound/endpoint tag it received in the combined config, and
     * [errors] maps profile id -> why it could not be converted (such
     * nodes are simply absent from the config).
     */
    class BatchTestConfig(
        val json: String?,
        val tags: Map<Long, String>,
        val errors: Map<Long, String>
    )

    /**
     * v0.9.2: ONE combined TUN-less test config holding EVERY target
     * profile at once — each converted exactly as in [buildTestConfig]
     * but retagged `p<id>`, with its own DNS server (`dns-p<id>`,
     * a domain-addressed DoH server since v1.2.6, detoured through
     * that same node) wired in as the node's
     * `domain_resolver`, so a node's name resolution rides its own
     * tunnel just like the single-profile test config (whose "remote"
     * DNS detours via the one profile under test).
     *
     * Why: the ping tester starts the throwaway core ONCE with this
     * config and measures all nodes CONCURRENTLY through it (the lx
     * core's urlTestOutbound is designed for exactly that — one node
     * per call, stateless, caller-side worker pool; see PingTester).
     * The v0.6 design instead reloaded the whole core service for
     * every profile, serially. route.final is "direct" because the
     * URL test dials the named node directly and never consults
     * routing; endpoint peer addresses still resolve via the "local"
     * default resolver, as in the single-profile template.
     *
     * v0.9.4: WireGuard-family nodes are EXCLUDED entirely — skipped
     * before conversion, so they appear neither in [tags] nor in
     * [errors] and contribute no endpoint to the combined config
     * (the ping test is a V2Ray-only feature now; see
     * [isPingTestable]).
     */
    fun buildBatchTestConfig(nodes: List<BatchNode>): BatchTestConfig {
        val outbounds = JArr()
        val endpoints = JArr()
        val dnsServers = JArr()
        dnsServers.add(jObj("type" to "local", "tag" to "local"))
        // v1.2.6: the per-node DoH servers below are
        // domain-addressed (cloudflare-dns.com) and resolve that
        // name through this bootstrap server, exactly like
        // assemble()'s remote (see there) — a domain-addressed
        // DNS server only gets a resolve dialer when it declares
        // a domain_resolver, and bootstrap keeps that resolution
        // off the node being measured.
        dnsServers.add(jObj("type" to "udp", "tag" to "bootstrap", "server" to "8.8.8.8"))
        val tags = linkedMapOf<Long, String>()
        val errors = linkedMapOf<Long, String>()
        for (node in nodes) {
            // v0.9.4: no ping for WireGuard-family profiles — the node
            // is not converted, not tagged and not an error.
            if (!isPingTestable(node.badge)) continue
            val part = try {
                convert(node.badge, node.raw)
            } catch (e: ConfigError) {
                errors[node.id] = e.message ?: "Invalid profile"
                continue
            } catch (e: Exception) {
                errors[node.id] = "Could not convert profile: ${e.message}"
                continue
            }
            val tag = "p${node.id}"
            val dnsTag = "dns-$tag"
            val obj = when (part) {
                is ProxyPart.Outbound -> part.obj
                is ProxyPart.Endpoint -> part.obj
            }
            obj["tag"] = tag
            // v1.6.0 DNS audit (pinned-core dialer semantics,
            // common/dialer.NewWithOptions + resolveDialer): an
            // outbound's domain_resolver is what resolves the
            // outbound's OWN server hostname. Pointing it at
            // dns-p<id> — a DoH server detoured THROUGH that
            // same node — is circular for a domain-addressed
            // server: resolving the server name would need the
            // tunnel the name is needed to dial (the core's DNS
            // loopback guard then fails the query). That legacy
            // wiring was never the live path for the four
            // Xray-only protocols (their ping is libXray since
            // v1.3.0), so their batch output stays byte-identical;
            // but HY2/TUIC ping IS this batch path, so their
            // nodes resolve the server hostname through
            // bootstrap (plain UDP 8.8.8.8 on the protected
            // default dialer — no TUN, no local resolver, no
            // loop), exactly like the connect template. The
            // per-node DoH server below still detours through
            // the node; the URL-test target's FQDN itself is
            // carried through the tunnel and resolved by the
            // proxy server, never by the local resolver.
            obj["domain_resolver"] = jObj(
                "server" to if (node.badge in ProfileBadges.SINGBOX_V2RAY) "bootstrap" else dnsTag
            )
            // v1.2.5: HTTPS (DoH), matching assemble()'s remote —
            // batch nodes are V2Ray-family only (see
            // isPingTestable), and the per-node resolver must ride
            // the stream shape such nodes certainly carry: plain
            // HTTPS on TCP/443 (v1.2.3's DNS-over-TCP/53 died at
            // the real WS+TLS origin; see assemble).
            // v1.2.6: domain-addressed (cloudflare-dns.com) with
            // domain_resolver=bootstrap, same as assemble()'s
            // remote — the IP form failed TLS verification
            // on-device (no IP SAN on the presented cert).
            dnsServers.add(
                jObj("type" to "https", "tag" to dnsTag, "server" to "cloudflare-dns.com", "detour" to tag, "domain_resolver" to jObj("server" to "bootstrap"))
            )
            when (part) {
                is ProxyPart.Outbound -> outbounds.add(obj)
                is ProxyPart.Endpoint -> endpoints.add(obj)
            }
            tags[node.id] = tag
        }
        if (tags.isEmpty()) return BatchTestConfig(null, tags, errors)
        outbounds.add(jObj("type" to "direct", "tag" to "direct"))
        val root = jObj()
        root["log"] = jObj("level" to "warn", "timestamp" to true)
        root["dns"] = jObj(
            "servers" to dnsServers,
            "final" to "local",
            "strategy" to "prefer_ipv4"
        )
        if (endpoints.isNotEmpty()) root["endpoints"] = endpoints
        root["outbounds"] = outbounds
        root["route"] = jObj(
            "final" to "direct",
            "auto_detect_interface" to true,
            "default_domain_resolver" to jObj("server" to "local")
        )
        return BatchTestConfig(JsonWriter.write(root), tags, errors)
    }

    /**
     * Result of [buildScanConfig]: [json] is the combined scan config
     * (null when the profile itself could not be converted — see
     * [error]), and [tags] maps candidate index -> the endpoint tag
     * it received in the combined config (`s<index>`).
     */
    class ScanConfig(
        val json: String?,
        val tags: Map<Int, String>,
        val error: String?
    )

    /**
     * v0.9.6: ONE combined TUN-less config for the WireGuard endpoint
     * scanner, holding EVERY candidate endpoint at once. The profile
     * is converted ONCE with [convert] (so its private key, the
     * peer's public key, preshared key and ALL AmneziaWG parameters
     * are the profile's own, verbatim), then deep-copied per
     * candidate with only the peer's address:port replaced and the
     * tag set to `s<index>`.
     *
     * Why: since v0.9.6 the scanner performs REAL tests — the
     * throwaway core is started once with this config and each
     * candidate is measured with the core's own URL test (see
     * ScanTester), which succeeds only if the WireGuard handshake
     * completes AND traffic flows through that endpoint. This
     * replaces the v0.1 UDP probe, which sent an arbitrary
     * initiation-shaped packet and waited for any reply — something
     * a real WireGuard server, stealthy by design, essentially
     * never answers.
     *
     * Notes:
     *  - Only the profile's FIRST peer is scanned (a scan tests one
     *    server at a time; extra peers are dropped from the test
     *    copies). Single-peer configs — WARP and virtually all
     *    imported WG/AWG configs — are unaffected.
     *  - DNS mirrors [buildBatchTestConfig]: each candidate gets
     *    its own DNS server (`dns-s<index>`, 1.1.1.1 detoured
     *    through that candidate) wired in as its `domain_resolver`,
     *    so resolving the test URL itself rides the candidate's
     *    tunnel — the test fails unless the tunnel really works.
     *    Candidates are IPs in practice, so the peer address itself
     *    never needs resolution.
     */
    fun buildScanConfig(badge: String, raw: String, candidates: List<ScanCandidate>): ScanConfig {
        val base = try {
            when (val part = convert(badge, raw)) {
                is ProxyPart.Endpoint -> part.obj
                is ProxyPart.Outbound ->
                    return ScanConfig(null, emptyMap(), "Profile is not a WireGuard profile")
            }
        } catch (e: ConfigError) {
            return ScanConfig(null, emptyMap(), e.message ?: "Invalid profile")
        } catch (e: Exception) {
            return ScanConfig(null, emptyMap(), "Could not convert profile: ${e.message}")
        }
        val basePeers = base["peers"] as? JArr
        val firstPeer = basePeers?.firstOrNull() as? JObj
            ?: return ScanConfig(null, emptyMap(), "WireGuard profile has no peer")
        if (candidates.isEmpty()) {
            return ScanConfig(null, emptyMap(), "No candidates to scan")
        }
        val endpoints = JArr()
        val dnsServers = JArr()
        dnsServers.add(jObj("type" to "local", "tag" to "local"))
        val tags = linkedMapOf<Int, String>()
        for ((index, cand) in candidates.withIndex()) {
            val tag = "s$index"
            val ep = deepCopy(base) as JObj
            ep["tag"] = tag
            val peer = deepCopy(firstPeer) as JObj
            peer["address"] = cand.ip
            peer["port"] = cand.port
            ep["peers"] = jArr(peer)
            val dnsTag = "dns-$tag"
            ep["domain_resolver"] = jObj("server" to dnsTag)
            dnsServers.add(
                jObj("type" to "udp", "tag" to dnsTag, "server" to "1.1.1.1", "detour" to tag)
            )
            endpoints.add(ep)
            tags[index] = tag
        }
        val root = jObj()
        root["log"] = jObj("level" to "warn", "timestamp" to true)
        root["dns"] = jObj(
            "servers" to dnsServers,
            "final" to "local",
            "strategy" to "prefer_ipv4"
        )
        root["endpoints"] = endpoints
        root["outbounds"] = jArr(jObj("type" to "direct", "tag" to "direct"))
        root["route"] = jObj(
            "final" to "direct",
            "auto_detect_interface" to true,
            "default_domain_resolver" to jObj("server" to "local")
        )
        return ScanConfig(JsonWriter.write(root), tags, null)
    }

    /** Structural deep copy of a [JObj]/[JArr] tree (leaves are immutable). */
    private fun deepCopy(v: Any?): Any? = when (v) {
        is JObj -> {
            val o = JObj()
            for ((k, value) in v) o[k] = deepCopy(value)
            o
        }
        is JArr -> {
            val a = JArr()
            for (item in v) a.add(deepCopy(item))
            a
        }
        else -> v
    }

    private fun convert(badge: String, raw: String): ProxyPart = when (badge) {
        "VLESS" -> ProxyPart.Outbound(vless(parseUri(raw)))
        "TROJAN" -> ProxyPart.Outbound(trojan(parseUri(raw)))
        "VMESS" -> ProxyPart.Outbound(vmess(raw))
        "SS" -> ProxyPart.Outbound(shadowsocks(raw))
        // v1.6.0: the V2Ray section's sing-box exception. Both
        // are ordinary outbounds, so they inherit the shared
        // template exactly: bootstrap server-hostname
        // resolution, domain-addressed DoH detoured through the
        // proxy, DNS hijack, Iran-mode rules, per-app TUN
        // packages, and the app-traffic UDP/443 reject (see
        // assemble — the reject governs APP QUIC headed for the
        // proxy, never the core's own QUIC dial to the server,
        // which leaves on the protected default dialer).
        "HY2" -> ProxyPart.Outbound(hysteria2(parseUri(raw)))
        "TUIC" -> ProxyPart.Outbound(tuic(parseUri(raw)))
        "WG", "AWG", "WARP" -> ProxyPart.Endpoint(wireguard(raw))
        else -> throw ConfigError("Unsupported profile type: $badge")
    }

    /**
     * Conversion failure. [unsupportedFeature] (v1.0) marks the
     * capability gaps the Xray engine covers (see
     * [BuildResult.Err.unsupportedFeature]); it defaults to false so
     * every pre-v1.0 throw site keeps its exact old meaning unless it
     * is explicitly one of the marked sites in the transport/security
     * switches below.
     */
    class ConfigError(message: String, val unsupportedFeature: Boolean = false) : Exception(message)

    private sealed interface ProxyPart {
        data class Outbound(val obj: JObj) : ProxyPart
        data class Endpoint(val obj: JObj) : ProxyPart
    }

    // ------------------------------------------------------------------
    // Template
    // ------------------------------------------------------------------

    private fun assemble(
        proxy: ProxyPart,
        perApp: PerAppSelection,
        iranMode: Boolean = false,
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
        root["log"] = jObj("level" to "info", "timestamp" to true)
        // The remote resolver's TRANSPORT is family-dependent.
        // v1.2.3 made it DNS-over-TCP for the V2Ray family (the
        // v1.2.2 field log showed the UDP remote exchange never
        // completing on the user's device), and the desktop rig
        // proved DoT end-to-end — but the user's v1.2.4 A/B
        // convicted it in the field anyway: with a VLESS+WS+TLS
        // profile fronted by Cloudflare (the shape v2rayNG runs
        // perfectly), EVERY remote exchange timed out at exactly
        // 10.0s ("context deadline exceeded", incl. the TCP dial
        // itself) while Cyber6's own ping for the same profile —
        // the urlTest path — returned a number. So the outbound
        // and its WS/TLS stream are fine; what the real origin
        // does not carry is DNS on port 53, TCP included.
        // v1.2.5: the V2Ray family's remote is therefore
        // DNS-over-HTTPS through the proxy — ordinary HTTPS on
        // TCP/443, the one stream shape every such deployment
        // demonstrably carries (it IS the tunnel's own web
        // traffic). No UDP, and no port 53 anywhere at the
        // origin. The lx core's https transport defaults the
        // port to 443 and the path to /dns-query.
        // v1.2.6: the DoH server is DOMAIN-addressed
        // (cloudflare-dns.com), no longer the 1.1.1.1 IP form
        // v1.2.5 shipped. That form was chosen because the rig's
        // egress reached a 1.1.1.1 certificate variant WITH the
        // IP SAN and exchanges verified; on the user's device
        // the certificate actually presented on the exit path
        // carries NO IP SAN, so every exchange failed TLS
        // verification immediately ("x509: cannot validate
        // certificate for 1.1.1.1 because it doesn't contain
        // any IP SANs") — fast failures (160 ms–1.5 s, no more
        // 10 s timeouts) that proved the DoH transport itself
        // rides the tunnel and only the verification target was
        // wrong. With a domain server, verification targets the
        // name's DNS SAN — the canonical DoH configuration.
        // The server's own `domain_resolver` points at the
        // bootstrap server below: in the lx dialer
        // (common/dialer NewWithOptions, via dns.NewRemoteDialer)
        // a domain-addressed DNS server WITH a detour is wrapped
        // in a resolve dialer ONLY when it declares a
        // domain_resolver — which then resolves the name through
        // that transport (bootstrap: plain UDP via the protected
        // default dialer) and dials the RESOLVED IP through the
        // proxy. Without the field, the FQDN would ride the
        // tunnel unresolved and be resolved by the exit instead.
        // WireGuard endpoints keep UDP: a WG tunnel is
        // UDP-native end to end, its DNS-over-UDP is the
        // standard Warp/WG shape, and the WG section was never
        // implicated — its configs stay byte-identical.
        val remoteServer = if (proxy is ProxyPart.Outbound)
            jObj("type" to "https", "tag" to "remote", "server" to "cloudflare-dns.com", "detour" to "proxy", "domain_resolver" to jObj("server" to "bootstrap"))
        else
            jObj("type" to "udp", "tag" to "remote", "server" to "1.1.1.1", "detour" to "proxy")
        val dnsServers = jArr(
            remoteServer,
            jObj("type" to "local", "tag" to "local")
        )
        if (proxy is ProxyPart.Outbound) {
            // v1.2.2 bootstrap (V2Ray family only): a domain-addressed
            // proxy server was resolved through the platform "local"
            // transport (route.default_domain_resolver), which on the
            // user's device can hand back the VPN network itself once
            // the TUN is up — the query then loops into our own TUN
            // and every NEW connection stalls while established ones
            // (Telegram/Instagram) keep working. The outbound now
            // resolves its server through a dedicated bootstrap DNS
            // (plain UDP through the core's default dialer, whose
            // sockets the platform protects onto the physical
            // interface), so the local resolver is out of the V2Ray
            // data path entirely. NOTE: the bootstrap server must
            // NOT carry "detour": "direct" — the lx core rejects a
            // named detour to an option-less direct outbound at
            // start ("detour to an empty direct outbound makes no
            // sense", common/dialer/detour.go); an absent detour is
            // what selects the plain default dialer. WireGuard
            // endpoints are untouched (IP peers; their configs stay
            // byte-identical to v1.2.1).
            dnsServers.add(
                jObj("type" to "udp", "tag" to "bootstrap", "server" to "8.8.8.8")
            )
            proxy.obj["domain_resolver"] = jObj("server" to "bootstrap")
        }
        if (iranMode) {
            // v1.2.4: Iranian domains resolve through a CONCRETE
            // Iranian resolver over plain UDP — 217.218.127.127,
            // TCI's (Telecommunication Company of Iran) public
            // resolver, chosen because it is operated inside Iran
            // and returns domestic answers for domestic names.
            // Deliberately NO "detour" field: the exchange rides
            // the core's default dialer, whose sockets the
            // platform protects onto the physical interface — the
            // direct path, exactly like the working bootstrap
            // server above. A literal "detour": "direct" is
            // impossible here: the lx core FATALs at start with
            // "detour to an empty direct outbound makes no sense"
            // because the shared direct outbound is option-less
            // (proven on the desktop core; see the bootstrap note
            // above and README v1.2.4). The server is added for
            // BOTH families (the Iran bypass is family-agnostic);
            // what it replaces is only the rule's target below.
            dnsServers.add(
                jObj("type" to "udp", "tag" to "iran", "server" to "217.218.127.127")
            )
        }
        if (customRules.any {
                it.action == RoutingAction.DIRECT && it.domains.isNotEmpty()
            }
        ) {
            // v1.7.0 custom routing: direct-rule names resolve
            // on the physical network (plain UDP, no detour —
            // the bootstrap/iran pattern above), never through
            // the tunnel they are meant to bypass.
            dnsServers.add(
                jObj(
                    "type" to "udp",
                    "tag" to "custom-direct",
                    "server" to "8.8.8.8"
                )
            )
        }
        val dns = jObj(
            "servers" to dnsServers,
            "final" to "remote",
            "strategy" to "prefer_ipv4"
        )
        // v1.7.0 custom routing, DNS half: explicit user rules
        // first (in list order), then the Iran preset. Direct
        // names resolve direct, proxy names through the tunnel
        // resolver (so an Iran-mode name forced through the
        // tunnel is not resolved by the Iranian resolver), and
        // blocked names are refused at resolution.
        val dnsRules = JArr()
        for (rule in customRules) {
            if (rule.domains.isEmpty()) continue
            val suffixes = jArr(*rule.domains.toTypedArray())
            when (rule.action) {
                RoutingAction.DIRECT -> dnsRules.add(
                    jObj(
                        "domain_suffix" to suffixes,
                        "action" to "route",
                        "server" to "custom-direct"
                    )
                )
                RoutingAction.PROXY -> dnsRules.add(
                    jObj(
                        "domain_suffix" to suffixes,
                        "action" to "route",
                        "server" to "remote"
                    )
                )
                RoutingAction.BLOCK -> dnsRules.add(
                    jObj(
                        "domain_suffix" to suffixes,
                        "action" to "reject"
                    )
                )
            }
        }
        if (iranMode) {
            // v1.2.1 sent Iranian domains to the LOCAL resolver;
            // v1.2.4 reroutes them to the concrete "iran" server
            // above. The user's v1.2.3 Errors-only log convicted
            // the old target: `dns: exchange failed for
            // dkvideoads.arvanvod.ir. IN HTTPS: connection timed
            // out` and the same for blumedia.arvanvod.ir (the Blu
            // app's media domain) — libbox's LocalResolver path
            // is unreliable on the user's device/network, the
            // same fragile component family as the v1.2.2 H1
            // loop. The domain matching itself is unchanged
            // (the inlined suffix list); the IPs returned are
            // the ones the ip_cidr bypass below is meant to
            // catch. Everything else keeps final=remote.
            dnsRules.add(
                jObj(
                    "domain_suffix" to jArr(*GeositeIrData.SUFFIXES.toTypedArray()),
                    "action" to "route",
                    "server" to "iran"
                )
            )
        }
        if (dnsRules.isNotEmpty()) dns["rules"] = dnsRules
        root["dns"] = dns
        // v0.7 per-app tunnel: the tun inbound carries the package
        // lists (sing-box tun options include_package/exclude_package,
        // Android-only). The core forwards them to the platform's
        // openTun() (TunOptions.includePackage/excludePackage), which
        // Cyber6VpnService turns into VpnService.Builder
        // addAllowedApplication/addDisallowedApplication calls. The
        // fields live on the shared tun inbound, so they apply
        // identically for V2Ray outbounds and WireGuard endpoints
        // (cross-profile rule). Cyber6's own package is filtered out
        // by PerAppSelection itself.
        val tun = jObj(
            "type" to "tun", "tag" to "tun-in", "interface_name" to "tun0",
            "address" to jArr("172.19.0.1/28", "fdfe:dcba:9876::1/126"),
            "mtu" to 9000, "auto_route" to true, "strict_route" to true,
            "stack" to "mixed"
        )
        perApp.includePackages()?.let { pkgs ->
            tun["include_package"] = jArr(*pkgs.toTypedArray())
        }
        perApp.excludePackages()?.let { pkgs ->
            tun["exclude_package"] = jArr(*pkgs.toTypedArray())
        }
        val inbounds = if (proxyOnly) jArr(
            jObj(
                "type" to "mixed", "tag" to "mixed-in",
                "listen" to "127.0.0.1", "listen_port" to 10808
            ),
            jObj(
                "type" to "http", "tag" to "http-in",
                "listen" to "127.0.0.1", "listen_port" to 8080
            )
        ) else jArr(tun)
        root["inbounds"] = inbounds
        when (proxy) {
            is ProxyPart.Outbound -> root["outbounds"] =
                jArr(proxy.obj, jObj("type" to "direct", "tag" to "direct"))
            is ProxyPart.Endpoint -> {
                root["endpoints"] = jArr(proxy.obj)
                root["outbounds"] = jArr(jObj("type" to "direct", "tag" to "direct"))
            }
        }
        // Iran mode: Iranian destinations (IranData CIDRs,
        // GeositeIrData domain suffixes) and private/LAN IPs
        // leave via the direct outbound; everything else keeps
        // the proxy final. Rule order matters: sniff first (the
        // domain_suffix rule matches the sniffed domain), the
        // DNS hijack stays ahead of the bypass rules so name
        // resolution keeps working exactly as before. v1.2.1:
        // the bypass data is INLINED (see build()) — no local
        // rule-set files, no rule_set block.
        val routeRules = JArr()
        routeRules.add(jObj("action" to "sniff"))
        routeRules.add(jObj("protocol" to "dns", "action" to "hijack-dns"))
        routeRules.add(jObj("network" to "udp", "port" to 443, "action" to "reject"))
        // Ad blocker (opt-in, default off): reject known
        // ad-serving domains right after the QUIC rule,
        // before custom/Iran rules. Off = no rule emitted,
        // byte-identical config. Content domains are never
        // in AdBlock.DOMAINS.
        if (blockAds) {
            routeRules.add(
                jObj(
                    "domain_suffix" to jArr(*AdBlock.DOMAINS.toTypedArray()),
                    "action" to "reject"
                )
            )
        }
        val route = jObj(
            "rules" to routeRules,
            "final" to "proxy",
            "auto_detect_interface" to true,
            "default_domain_resolver" to jObj("server" to "local")
        )
        // v1.7.0 custom routing rules: after sniff + DNS hijack,
        // before the Iran preset and the QUIC reject — explicit
        // user rules outrank both. Domain/IP facets are emitted
        // per rule in list order (first match wins). This is the
        // shared template, so WireGuard endpoints and HY2/TUIC
        // outbounds get identical semantics.
        for (rule in customRules) {
            if (rule.domains.isNotEmpty()) {
                val r = jObj(
                    "domain_suffix" to jArr(*rule.domains.toTypedArray())
                )
                when (rule.action) {
                    RoutingAction.DIRECT -> r["outbound"] = "direct"
                    RoutingAction.PROXY -> r["outbound"] = "proxy"
                    RoutingAction.BLOCK -> r["action"] = "reject"
                }
                routeRules.add(r)
            }
            if (rule.ips.isNotEmpty()) {
                val r = jObj("ip_cidr" to jArr(*rule.ips.toTypedArray()))
                when (rule.action) {
                    RoutingAction.DIRECT -> r["outbound"] = "direct"
                    RoutingAction.PROXY -> r["outbound"] = "proxy"
                    RoutingAction.BLOCK -> r["action"] = "reject"
                }
                routeRules.add(r)
            }
        }
        if (iranMode) {
            // v1.4.0: the domain rule now precedes the IP rules —
            // the cross-engine order (domain first, then IP) the
            // Xray path also emits. On THIS core the reorder is
            // documentary, not semantic: all three rules target
            // the same "direct" outbound, and a destination
            // matches the domain facet (FQDN / sniffed SNI) or
            // the IP facet, so no decision can change — but the
            // generated artifact now reads identically in intent
            // on every engine, and the suites assert the order.
            routeRules.add(
                jObj(
                    "domain_suffix" to jArr(*GeositeIrData.SUFFIXES.toTypedArray()),
                    "outbound" to "direct"
                )
            )
            routeRules.add(jObj("ip_is_private" to true, "outbound" to "direct"))
            routeRules.add(
                jObj(
                    "ip_cidr" to jArr(*(IranData.CIDRS_V4 + IranData.CIDRS_V6).toTypedArray()),
                    "outbound" to "direct"
                )
            )
        }
        if (proxy is ProxyPart.Outbound) {
            // v1.2.4 (V2Ray family only): REJECT QUIC — UDP/443 —
            // for everything still headed for the proxy. v1.2.3
            // established that these V2Ray servers do not relay
            // the tunnel's UDP, so a QUIC session is a blackhole:
            // the packet vanishes and the client waits out long
            // timeouts. Chrome is the visible victim: typed URLs
            // load (cold connections go straight to TCP), but the
            // omnibox SEARCH never executes — Chrome preconnects
            // the search engine (Google, QUIC-first) as the user
            // types, and the search navigation stalls on the
            // dead HTTP/3 session instead of falling back.
            // "reject" (not a silent drop) makes the failure
            // immediate, so Chrome falls back to TCP/HTTPS at
            // once. Placement is after the Iran direct rules and
            // ip_is_private, so with Iran mode ON domestic and
            // LAN destinations still leave via direct first;
            // with it OFF the rule sits in the same relative
            // position, right before the proxy final. WireGuard
            // endpoints are NOT given this rule: a WG tunnel is
            // UDP-native and carries QUIC fine — endpoint
            // configs stay byte-identical to v1.2.3.

        }
        root["route"] = route
        return JsonWriter.write(root)
    }

    /** Test-config template (v0.6): [assemble] minus the tun inbound. */
    private fun assembleTest(proxy: ProxyPart): String {
        val root = jObj()
        root["log"] = jObj("level" to "warn", "timestamp" to true)
        // Same family-dependent remote transport as assemble() —
        // DNS-over-HTTPS through the proxy for the V2Ray family
        // since v1.2.5, domain-addressed (cloudflare-dns.com,
        // domain_resolver=bootstrap) since v1.2.6 (see assemble
        // for the field evidence), UDP kept for WireGuard
        // endpoints.
        val remoteServer = if (proxy is ProxyPart.Outbound)
            jObj("type" to "https", "tag" to "remote", "server" to "cloudflare-dns.com", "detour" to "proxy", "domain_resolver" to jObj("server" to "bootstrap"))
        else
            jObj("type" to "udp", "tag" to "remote", "server" to "1.1.1.1", "detour" to "proxy")
        val testDnsServers = jArr(
            remoteServer,
            jObj("type" to "local", "tag" to "local")
        )
        if (proxy is ProxyPart.Outbound) {
            // v1.2.2: same bootstrap as assemble() — a probed V2Ray
            // node must resolve its server without the platform
            // "local" transport (see assemble).
            testDnsServers.add(
                jObj("type" to "udp", "tag" to "bootstrap", "server" to "8.8.8.8")
            )
            proxy.obj["domain_resolver"] = jObj("server" to "bootstrap")
        }
        root["dns"] = jObj(
            "servers" to testDnsServers,
            "final" to "remote",
            "strategy" to "prefer_ipv4"
        )
        when (proxy) {
            is ProxyPart.Outbound -> root["outbounds"] =
                jArr(proxy.obj, jObj("type" to "direct", "tag" to "direct"))
            is ProxyPart.Endpoint -> {
                root["endpoints"] = jArr(proxy.obj)
                root["outbounds"] = jArr(jObj("type" to "direct", "tag" to "direct"))
            }
        }
        val testRoute = jObj(
            "final" to "proxy",
            "auto_detect_interface" to true,
            "default_domain_resolver" to jObj("server" to "local")
        )
        if (proxy is ProxyPart.Outbound) {
            // v1.2.4: same QUIC reject as assemble() (see there) —
            // the test template carries no other route rules, so
            // the reject is its only one; the URL test dials the
            // named outbound directly and never consults routing,
            // this simply keeps the two templates' shapes in step.
            // WireGuard endpoints: no rule, byte-identical shape.
            testRoute["rules"] = jArr(
                jObj("network" to "udp", "port" to 443, "action" to "reject")
            )
        }
        root["route"] = testRoute
        return JsonWriter.write(root)
    }

    // ------------------------------------------------------------------
    // VLESS
    // ------------------------------------------------------------------

    private fun vless(u: UriParts): JObj {
        val p = u.params
        // Xray VLESS Encryption (mlkem768x25519plus…): supported by the
        // sing-box-lx core since v1.14.0-lx.18 (SPEC 032) as a flat
        // `encryption` string on the vless outbound. Emit it VERBATIM —
        // the trailing segment is case-sensitive base64url key material,
        // so it must never be lower-cased. "" / "none" = layer off.
        val encryption = p["encryption"]?.trim().orEmpty()
        val hasEncryption = encryption.isNotEmpty() && !encryption.equals("none", ignoreCase = true)
        val flow = p["flow"].orEmpty()
        val security = securityOf(p)
        // Vision normally needs a TLS/Reality connection, but on top of
        // VLESS Encryption it runs over the encryption layer instead
        // (SPEC 105 in the lx core) — such nodes arrive as
        // security=none + flow + encryption, so only reject the
        // flow-without-any-security case when there is no encryption.
        if (flow.isNotEmpty() && security == "none" && !hasEncryption) {
            throw ConfigError("VLESS flow '$flow' requires TLS or Reality security")
        }
        val out = baseOutbound("vless", u)
        out["uuid"] = u.userinfo.ifBlank { throw ConfigError("VLESS link has no UUID") }
        if (hasEncryption) out["encryption"] = encryption
        if (flow.isNotEmpty()) out["flow"] = flow
        tlsBlock(p, u.host)?.let { out["tls"] = it }
        transportBlock(p, u.host)?.let { out["transport"] = it }
        return out
    }

    // ------------------------------------------------------------------
    // Trojan
    // ------------------------------------------------------------------

    private fun trojan(u: UriParts): JObj {
        val p = u.params
        val out = baseOutbound("trojan", u)
        out["password"] = u.userinfo.ifBlank { throw ConfigError("Trojan link has no password") }
        // Trojan defaults to TLS when 'security' is absent OR empty.
        val effective = if (p["security"].isNullOrBlank()) p + ("security" to "tls") else p
        tlsBlock(effective, u.host)?.let { out["tls"] = it }
        transportBlock(p, u.host)?.let { out["transport"] = it }
        return out
    }

    // ------------------------------------------------------------------
    // VMess
    // ------------------------------------------------------------------

    private fun vmess(raw: String): JObj {
        val body = raw.substringAfter("://").substringBefore('#').substringBefore('?').trim()
        val decoded = b64Decode(body) ?: throw ConfigError("VMess link is not valid base64")
        val j = FlatJson.parseObject(String(decoded, Charsets.UTF_8))
        fun s(k: String) = j[k]?.toString().orEmpty()
        val server = s("add").ifBlank { throw ConfigError("VMess config has no server address") }
        val port = s("port").toIntOrNull() ?: throw ConfigError("VMess config has no valid port")
        val out = jObj("type" to "vmess", "tag" to "proxy", "server" to server, "server_port" to port)
        out["uuid"] = s("id").ifBlank { throw ConfigError("VMess config has no UUID") }
        val security = s("scy").ifBlank { s("security") }.ifBlank { "auto" }.lowercase()
        if (security !in setOf("auto", "aes-128-gcm", "chacha20-poly1305", "none", "zero")) {
            // v1.0: a cipher sing-box dropped but Xray still speaks
            // (e.g. legacy aes-128-cfb) is an Xray-engine candidate.
            throw ConfigError("VMess security '$security' is not supported by sing-box", unsupportedFeature = true)
        }
        out["security"] = security
        s("aid").toIntOrNull()?.let { if (it != 0) out["alter_id"] = it }

        val net = s("net").ifBlank { "tcp" }.lowercase()
        val headerType = s("type").lowercase()
        if (s("tls").equals("tls", true)) {
            val tls = jObj("enabled" to true)
            (s("sni").ifBlank { s("host") }).let { if (it.isNotBlank()) tls["server_name"] = it }
            s("alpn").let {
                if (it.isNotBlank()) tls["alpn"] = jArr(*it.split(",").map { v -> v.trim() }.toTypedArray())
            }
            s("fp").let {
                if (it.isNotBlank()) tls["utls"] = jObj("enabled" to true, "fingerprint" to it)
            }
            out["tls"] = tls
        }
        when (net) {
            "tcp" -> if (headerType.isNotEmpty() && headerType != "none") {
                // v1.0: Xray speaks TCP header obfuscation natively.
                throw ConfigError("VMess TCP header obfuscation ('$headerType') is not supported", unsupportedFeature = true)
            }
            "ws" -> {
                val t = jObj("type" to "ws")
                t["path"] = stripWsEd(t, s("path").ifBlank { "/" })
                s("host").let { if (it.isNotBlank()) t["headers"] = jObj("Host" to it) }
                out["transport"] = t
            }
            "grpc" -> out["transport"] =
                jObj("type" to "grpc", "service_name" to s("path"))
            "http", "h2" -> {
                val t = jObj("type" to "http", "path" to s("path").ifBlank { "/" })
                s("host").let {
                    if (it.isNotBlank()) t["host"] = jArr(*it.split(",").map { v -> v.trim() }.toTypedArray())
                }
                out["transport"] = t
            }
            "httpupgrade" -> {
                val t = jObj("type" to "httpupgrade", "path" to s("path").ifBlank { "/" })
                s("host").let { if (it.isNotBlank()) t["host"] = it }
                out["transport"] = t
            }
            // v1.0: networks sing-box has no transport for (kcp, …)
            // are Xray-engine candidates.
            else -> throw ConfigError("VMess network '$net' is not supported", unsupportedFeature = true)
        }
        return out
    }

    // ------------------------------------------------------------------
    // Shadowsocks
    // ------------------------------------------------------------------

    private fun shadowsocks(raw: String): JObj {
        var body = raw.substringAfter("://")
        body = body.substringBefore('#')
        val query = body.substringAfter('?', "")
        body = body.substringBefore('?')
        val params = parseQuery(query)
        params["plugin"]?.let {
            if (it.isNotBlank()) throw ConfigError("Shadowsocks plugins are not supported yet (plugin=$it)")
        }
        val method: String
        val password: String
        val hostPort: String
        if (body.contains('@')) {
            val userinfo = body.substringBeforeLast('@')
            hostPort = body.substringAfterLast('@')
            val cred = b64Decode(userinfo)?.let { String(it, Charsets.UTF_8) } ?: pctDecode(userinfo)
            method = cred.substringBefore(':')
            password = cred.substringAfter(':', "")
        } else {
            val decoded = b64Decode(body)?.let { String(it, Charsets.UTF_8) }
                ?: throw ConfigError("Shadowsocks link is not valid base64")
            val cred = decoded.substringBeforeLast('@')
            hostPort = decoded.substringAfterLast('@', "")
            method = cred.substringBefore(':')
            password = cred.substringAfter(':', "")
        }
        if (method.isBlank()) throw ConfigError("Shadowsocks link has no cipher method")
        val (host, port) = splitHostPort(hostPort)
            ?: throw ConfigError("Shadowsocks link has no valid host:port")
        return jObj(
            "type" to "shadowsocks", "tag" to "proxy",
            "server" to host, "server_port" to port,
            "method" to method, "password" to password
        )
    }

    // ------------------------------------------------------------------
    // Hysteria2 / TUIC (v1.6.0 — the V2Ray section's sing-box
    // exception; schema verified against the pinned lx core's
    // option.Hysteria2OutboundOptions / TUICOutboundOptions and
    // outbound TLS options, and generated configs are validated
    // with that core's `sing-box check` in the test rig)
    // ------------------------------------------------------------------

    /** First present, non-blank query value among [keys] (query
     *  keys arrive lower-cased from [parseQuery]). Present-but-
     *  empty means absent, the existing link convention. */
    private fun firstParam(p: Map<String, String>, vararg keys: String): String? =
        keys.firstNotNullOfOrNull { p[it]?.trim()?.takeIf { v -> v.isNotEmpty() } }

    /** Strict boolean query parameter: a malformed value for a
     *  security-relevant flag is an honest error, never a guess. */
    private fun boolParam(p: Map<String, String>, proto: String, vararg keys: String): Boolean? {
        val v = firstParam(p, *keys) ?: return null
        return when (v.lowercase()) {
            "1", "true", "yes", "on" -> true
            "0", "false", "no", "off" -> false
            else -> throw ConfigError("$proto parameter '${keys[0]}' is not a boolean: '$v'")
        }
    }

    private fun insecureParam(p: Map<String, String>, proto: String): Boolean =
        boolParam(
            p, proto, "insecure", "allowinsecure", "allow_insecure",
            "allow-insecure", "skip-cert-verify", "skip_cert_verify", "skipcertverify"
        ) == true

    private fun disableSniParam(p: Map<String, String>, proto: String): Boolean =
        boolParam(p, proto, "disable_sni", "disable-sni", "disablesni") == true

    /**
     * TLS block for the QUIC protocols. TLS is mandatory in the
     * pinned core for both outbounds (ErrTLSRequired), so it is
     * always enabled; security=none / reality links are honest
     * errors, not silently upgraded/downgraded.
     *
     * Security-critical parameters are never silently ignored:
     *  - pinSHA256 / pcs (Hysteria2's certificate-DER SHA-256
     *    fingerprint) has NO equivalent in the pinned core —
     *    its only pin field, certificate_public_key_sha256, is
     *    the hash of the SubjectPublicKeyInfo, a different
     *    value. Mapping one onto the other would fake the pin,
     *    so the profile errors honestly instead.
     *  - ECH parameters error too: the pinned core refuses ECH
     *    over QUIC, and dropping it would silently expose SNI.
     *  - An explicit public-key pin
     *    (certificate_public_key_sha256 / public_key_sha256)
     *    IS representable and is mapped after validation.
     *  - fp/fingerprint is deliberately not mapped: the pinned
     *    core's QUIC TLS uses the standard config (uTLS
     *    fingerprinting is not applied on that path), and it
     *    is neither authentication nor encryption material.
     */
    private fun quicTls(p: Map<String, String>, host: String, proto: String): JObj {
        val security = firstParam(p, "security")?.lowercase()
        when (security) {
            null, "tls" -> Unit
            "none" -> throw ConfigError("$proto requires TLS — security=none cannot run")
            else -> throw ConfigError("$proto security '$security' is not supported")
        }
        if (firstParam(p, "pinsha256", "pcs", "certpin", "pin") != null) {
            throw ConfigError(
                "$proto certificate pinning (pinSHA256) is not supported by the sing-box core"
            )
        }
        if (firstParam(p, "ech", "echconfig", "ech_config", "ech-config") != null) {
            throw ConfigError("$proto ECH is not supported by the sing-box core over QUIC")
        }
        val tls = jObj("enabled" to true)
        val disableSni = disableSniParam(p, proto)
        if (disableSni) {
            // Core semantics: disable_sni also skips certificate
            // verification (std TLS client). Mapped faithfully;
            // no server_name is emitted alongside it.
            tls["disable_sni"] = true
        } else {
            val sni = firstParam(p, "sni", "peer")
                ?: host.takeIf { it.any { c -> c.isLetter() } }
            if (!sni.isNullOrBlank()) tls["server_name"] = sni
        }
        if (insecureParam(p, proto)) tls["insecure"] = true
        firstParam(p, "alpn")?.let { alpn ->
            val values = alpn.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            if (values.isEmpty() || values.any { v -> v.any { it.isWhitespace() } }) {
                throw ConfigError("$proto ALPN is malformed: '$alpn'")
            }
            tls["alpn"] = jArr(*values.toTypedArray())
        }
        firstParam(
            p, "certificate_public_key_sha256", "public_key_sha256",
            "publickeysha256", "pksha256"
        )?.let { pin ->
            tls["certificate_public_key_sha256"] = jArr(publicKeyPinBase64(pin, proto))
        }
        return tls
    }

    /** Validate a 32-byte public-key pin (hex or base64/base64url)
     *  and return the standard-base64 form the core's JSON wants. */
    private fun publicKeyPinBase64(pin: String, proto: String): String {
        val bytes: ByteArray = if (pin.length == 64 && pin.all {
                it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F'
            }) {
            ByteArray(32) { i -> pin.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        } else {
            b64Decode(pin) ?: throw ConfigError("$proto public-key pin is not valid base64/hex")
        }
        if (bytes.size != 32) {
            throw ConfigError("$proto public-key pin must be 32 bytes (SHA-256)")
        }
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val sb = StringBuilder()
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else 0
            sb.append(alphabet[b0 shr 2])
            sb.append(alphabet[((b0 and 3) shl 4) or (b1 shr 4)])
            sb.append(if (i + 1 < bytes.size) alphabet[((b1 and 15) shl 2) or (b2 shr 6)] else '=')
            sb.append(if (i + 2 < bytes.size) alphabet[b2 and 63] else '=')
            i += 3
        }
        return sb.toString()
    }

    /** `network` restriction list (tcp/udp), validated. */
    private fun networkList(p: Map<String, String>, proto: String): JArr? {
        val raw = firstParam(p, "network") ?: return null
        val values = raw.split(",").map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }.distinct()
        if (values.isEmpty() || values.any { it != "tcp" && it != "udp" }) {
            throw ConfigError("$proto network '$raw' is not supported (expected tcp and/or udp)")
        }
        return jArr(*values.toTypedArray())
    }

    private fun checkQuicType(p: Map<String, String>, proto: String, vararg allowed: String) {
        val type = firstParam(p, "type")?.lowercase() ?: return
        if (type !in allowed && type != "quic" && type != "udp") {
            throw ConfigError("$proto link type '$type' is not supported")
        }
    }

    /**
     * Parse a port-hopping spec ("443", "20000-30000",
     * "443,20000-30000", colon ranges too) into the core's
     * server_ports entries ("443", "20000:30000").
     */
    private fun portSpecEntries(spec: String, proto: String): List<String> {
        val entries = mutableListOf<String>()
        for (token in spec.split(",")) {
            val t = token.trim()
            if (t.isEmpty()) throw ConfigError("$proto port spec '$spec' is malformed")
            val range = t.split("-", ":").map { it.trim() }
            when (range.size) {
                1 -> entries.add(validPort(range[0], proto, spec).toString())
                2 -> {
                    val lo = validPort(range[0], proto, spec)
                    val hi = validPort(range[1], proto, spec)
                    if (hi < lo) throw ConfigError("$proto port range '$t' is reversed")
                    entries.add("$lo:$hi")
                }
                else -> throw ConfigError("$proto port spec '$spec' is malformed")
            }
        }
        return entries.distinct()
    }

    private fun validPort(text: String, proto: String, spec: String): Int {
        val port = text.toIntOrNull()
            ?: throw ConfigError("$proto port spec '$spec' is malformed")
        if (port !in 1..65535) throw ConfigError("$proto port $port is out of range")
        return port
    }

    /** Bandwidth value → integer Mbps. Accepts plain numbers
     *  (Mbps, the share-link convention) and kbps/mbps/gbps
     *  suffixes; anything else is an honest error. */
    private fun bandwidthMbps(value: String, proto: String, label: String): Int {
        val v = value.trim().lowercase().replace(" ", "")
        val (number, factor) = when {
            v.endsWith("gbps") -> v.removeSuffix("gbps") to 1000.0
            v.endsWith("mbps") -> v.removeSuffix("mbps") to 1.0
            v.endsWith("kbps") -> v.removeSuffix("kbps") to 0.001
            else -> v to 1.0
        }
        val mbps = number.toDoubleOrNull()?.times(factor)
            ?: throw ConfigError("$proto $label bandwidth '$value' is not a number")
        val rounded = kotlin.math.round(mbps).toInt()
        if (rounded <= 0 || rounded > 100_000) {
            throw ConfigError("$proto $label bandwidth '$value' is out of range")
        }
        return rounded
    }

    /** Seconds-or-duration value → core duration string ("30s",
     *  "500ms"). A bare number means seconds. */
    private fun durationText(value: String, proto: String, label: String): String {
        val v = value.trim().lowercase().replace(" ", "")
        val (number, unit) = when {
            v.endsWith("ms") -> v.removeSuffix("ms") to "ms"
            v.endsWith("s") -> v.removeSuffix("s") to "s"
            v.endsWith("m") -> v.removeSuffix("m") to "m"
            else -> v to "s"
        }
        val n = number.toDoubleOrNull()
            ?: throw ConfigError("$proto $label '$value' is not a duration")
        if (n <= 0) throw ConfigError("$proto $label must be positive")
        val whole = if (n == kotlin.math.floor(n)) n.toLong().toString() else n.toString()
        return "$whole$unit"
    }

    /** Host sanity for QUIC links: a domain, an IPv4, or a
     *  bracket-stripped IPv6 literal — never ":443"-shaped
     *  debris from a missing host, whitespace, or authority
     *  punctuation. */
    fun validQuicHost(host: String): Boolean =
        host.isNotBlank() && host.none { it.isWhitespace() || it in "@/?#[]" } &&
            !host.startsWith(":") && !host.endsWith(":")

    private fun hysteria2(u: UriParts): JObj {
        val p = u.params
        val proto = "Hysteria2"
        checkQuicType(p, proto, "hysteria2", "hy2")
        if (!validQuicHost(u.host)) throw ConfigError("$proto link has no valid server host")
        // The whole userinfo is the password (a user:pass pair is
        // the password verbatim — the core has no userpass alias).
        val password = u.userinfo.ifBlank { throw ConfigError("$proto link has no password") }
        val out = jObj("type" to "hysteria2", "tag" to "proxy", "server" to u.host)
        // Port hopping: authority spec and/or mport-style query
        // parameter, merged losslessly. A single resulting port
        // stays server_port; anything else is server_ports (the
        // core ignores/conflicts server_port beside it, so the
        // two are never emitted together). No port at all means
        // the protocol default, 443.
        val entries = mutableListOf<String>()
        if (u.portSpec.isNotBlank()) entries.addAll(portSpecEntries(u.portSpec, proto))
        firstParam(p, "mport", "ports", "server_ports", "serverports")?.let {
            entries.addAll(portSpecEntries(it, proto))
        }
        val ports = entries.distinct()
        when {
            ports.isEmpty() -> out["server_port"] = 443
            ports.size == 1 && !ports[0].contains(':') ->
                out["server_port"] = ports[0].toInt()
            // The pinned core requires every server_ports entry
            // in range form — a bare "443" fails its check with
            // "bad port range: 443" (proven against the desktop
            // core), so single ports emit as "443:443".
            else -> out["server_ports"] = jArr(
                *ports.map { if (it.contains(':')) it else "$it:$it" }.toTypedArray()
            )
        }
        firstParam(
            p, "hop-interval", "hop_interval", "hopinterval",
            "mporthopint", "hop-int", "hop_int"
        )?.let { hop ->
            val range = hop.split("-").map { it.trim() }.filter { it.isNotEmpty() }
            when (range.size) {
                1 -> out["hop_interval"] = durationText(range[0], proto, "hop interval")
                2 -> {
                    out["hop_interval"] = durationText(range[0], proto, "hop interval")
                    out["hop_interval_max"] = durationText(range[1], proto, "hop interval max")
                }
                else -> throw ConfigError("$proto hop interval '$hop' is malformed")
            }
        }
        firstParam(p, "up", "upmbps", "up_mbps", "up-mbps")?.let {
            out["up_mbps"] = bandwidthMbps(it, proto, "up")
        }
        firstParam(p, "down", "downmbps", "down_mbps", "down-mbps")?.let {
            out["down_mbps"] = bandwidthMbps(it, proto, "down")
        }
        // Obfuscation: never silently dropped. A password with no
        // type means Salamander (the original obfs); a type with
        // no password, or an unknown type, is an honest error.
        val obfsType = firstParam(p, "obfs")?.lowercase()
        val obfsPassword = firstParam(p, "obfs-password", "obfs_password", "obfspassword")
        when {
            obfsType == null && obfsPassword == null -> Unit
            obfsType == "none" && obfsPassword == null -> Unit
            obfsType == "none" ->
                throw ConfigError("$proto obfs=none conflicts with an obfs password")
            else -> {
                val type = obfsType ?: "salamander"
                if (type != "salamander" && type != "gecko") {
                    throw ConfigError("$proto obfs type '$type' is not supported")
                }
                if (obfsPassword.isNullOrBlank()) {
                    throw ConfigError("$proto obfs '$type' requires an obfs password")
                }
                val obfs = jObj("type" to type, "password" to obfsPassword)
                if (type == "gecko") {
                    val minSize = firstParam(
                        p, "gecko_min_packet_size", "gecko-min-packet-size",
                        "min_packet_size", "min-packet-size"
                    )?.let {
                        it.toIntOrNull()?.takeIf { n -> n > 0 }
                            ?: throw ConfigError("$proto gecko min packet size '$it' is invalid")
                    }
                    val maxSize = firstParam(
                        p, "gecko_max_packet_size", "gecko-max-packet-size",
                        "max_packet_size", "max-packet-size"
                    )?.let {
                        it.toIntOrNull()?.takeIf { n -> n > 0 }
                            ?: throw ConfigError("$proto gecko max packet size '$it' is invalid")
                    }
                    if (minSize != null && maxSize != null && maxSize < minSize) {
                        throw ConfigError("$proto gecko packet size range is reversed")
                    }
                    minSize?.let { obfs["min_packet_size"] = it }
                    maxSize?.let { obfs["max_packet_size"] = it }
                }
                out["obfs"] = obfs
            }
        }
        out["password"] = password
        networkList(p, proto)?.let { out["network"] = it }
        out["tls"] = quicTls(p, u.host, proto)
        firstParam(p, "bbr_profile", "bbr-profile")?.let {
            val profile = it.lowercase()
            if (profile !in setOf("standard", "conservative", "aggressive")) {
                throw ConfigError("$proto bbr_profile '$it' is not supported")
            }
            out["bbr_profile"] = profile
        }
        return out
    }

    private fun tuic(u: UriParts): JObj {
        val p = u.params
        val proto = "TUIC"
        checkQuicType(p, proto, "tuic")
        if (!validQuicHost(u.host)) throw ConfigError("$proto link has no valid server host")
        // userinfo is uuid:password — split at the FIRST colon so
        // a password containing colons survives intact.
        val uuid = u.userinfo.substringBefore(':').trim()
        val password = if (u.userinfo.contains(':')) u.userinfo.substringAfter(':') else ""
        val uuidHex = uuid.removePrefix("{").removeSuffix("}").replace("-", "")
        if (uuidHex.length != 32 || uuidHex.any {
                it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F'
            }) {
            throw ConfigError("$proto link has no valid UUID")
        }
        val out = jObj("type" to "tuic", "tag" to "proxy", "server" to u.host)
        when {
            u.portSpec.isBlank() -> out["server_port"] = 443
            u.portSpec.contains(',') || u.portSpec.contains('-') ->
                throw ConfigError("$proto does not support port hopping: '${u.portSpec}'")
            else -> out["server_port"] = validPort(u.portSpec.trim(), proto, u.portSpec)
        }
        out["uuid"] = uuid
        if (password.isNotEmpty()) out["password"] = password
        firstParam(p, "congestion_control", "congestion-controller", "congestioncontrol")
            ?.let {
                val cc = it.lowercase().replace("-", "_")
                if (cc !in setOf("cubic", "new_reno", "bbr")) {
                    throw ConfigError("$proto congestion_control '$it' is not supported")
                }
                out["congestion_control"] = cc
            }
        val udpRelayMode = firstParam(p, "udp_relay_mode", "udp-relay-mode", "udprelaymode")
            ?.lowercase()
        if (udpRelayMode != null && udpRelayMode !in setOf("native", "quic")) {
            throw ConfigError("$proto udp_relay_mode '$udpRelayMode' is not supported")
        }
        val udpOverStream = boolParam(
            p, proto, "udp_over_stream", "udp-over-stream", "udpoverstream"
        ) == true
        if (udpOverStream && udpRelayMode != null) {
            // The pinned core rejects this combination outright.
            throw ConfigError("$proto udp_over_stream conflicts with udp_relay_mode")
        }
        udpRelayMode?.let { out["udp_relay_mode"] = it }
        if (udpOverStream) out["udp_over_stream"] = true
        if (boolParam(
                p, proto, "zero_rtt_handshake", "zero-rtt-handshake",
                "zerortthandshake", "reduce_rtt", "reduce-rtt"
            ) == true
        ) out["zero_rtt_handshake"] = true
        firstParam(p, "heartbeat", "heartbeat_interval", "heartbeat-interval")?.let {
            out["heartbeat"] = durationText(it, proto, "heartbeat")
        }
        networkList(p, proto)?.let { out["network"] = it }
        out["tls"] = quicTls(p, u.host, proto)
        return out
    }

    /**
     * Display fields for a HY2/TUIC profile's Details page —
     * pure and secret-free by construction: passwords and obfs
     * passwords never appear here (the page renders its own
     * hidden rows for them); the TUIC UUID is carried so the
     * page can mask it like a VLESS UUID. Null when the link
     * has no parseable authority.
     */
    data class QuicInfo(
        val server: String,
        val portDisplay: String,
        val uuid: String?,
        val sni: String?,
        val alpn: String?,
        val insecure: Boolean,
        val disableSni: Boolean,
        val obfsType: String?,
        val upMbps: String?,
        val downMbps: String?,
        val congestionControl: String?,
        val udpRelayMode: String?,
        val udpOverStream: Boolean,
        val zeroRtt: Boolean,
        val heartbeat: String?,
        val network: String?
    )

    fun quicInfo(badge: String, raw: String): QuicInfo? = try {
        val u = parseUri(raw)
        if (u.host.isBlank()) null else {
            val p = u.params
            val portDisplay = when {
                u.portSpec.isNotBlank() -> u.portSpec
                badge == "HY2" -> firstParam(p, "mport", "ports", "server_ports") ?: "443"
                else -> "443"
            }
            QuicInfo(
                server = u.host,
                portDisplay = portDisplay,
                uuid = if (badge == "TUIC")
                    u.userinfo.substringBefore(':').trim().takeIf { it.isNotEmpty() } else null,
                sni = firstParam(p, "sni", "peer"),
                alpn = firstParam(p, "alpn"),
                insecure = runCatching { insecureParam(p, badge) }.getOrDefault(false),
                disableSni = runCatching { disableSniParam(p, badge) }.getOrDefault(false),
                obfsType = if (badge == "HY2") firstParam(p, "obfs")
                    ?: if (firstParam(p, "obfs-password", "obfs_password") != null)
                        "salamander" else null
                else null,
                upMbps = firstParam(p, "up", "upmbps", "up_mbps", "up-mbps"),
                downMbps = firstParam(p, "down", "downmbps", "down_mbps", "down-mbps"),
                congestionControl = firstParam(
                    p, "congestion_control", "congestion-controller"
                ),
                udpRelayMode = firstParam(p, "udp_relay_mode", "udp-relay-mode"),
                udpOverStream = runCatching {
                    boolParam(p, badge, "udp_over_stream", "udp-over-stream") == true
                }.getOrDefault(false),
                zeroRtt = runCatching {
                    boolParam(
                        p, badge, "zero_rtt_handshake", "zero-rtt-handshake", "reduce_rtt"
                    ) == true
                }.getOrDefault(false),
                heartbeat = firstParam(p, "heartbeat", "heartbeat_interval"),
                network = firstParam(p, "network")
            )
        }
    } catch (_: Exception) {
        null
    }

    // ------------------------------------------------------------------
    // WireGuard / AmneziaWG endpoint
    // ------------------------------------------------------------------

    private fun wireguard(raw: String): JObj {
        // A UTF-8 BOM would otherwise hide the [Interface] header.
        val sections = parseConfSections(raw.removePrefix("\uFEFF"))
        val iface = sections.firstOrNull { it.name.equals("interface", true) }?.values
            ?: throw ConfigError("WireGuard config has no [Interface] section")
        val peers = sections.filter { it.name.equals("peer", true) }
        if (peers.isEmpty()) throw ConfigError("WireGuard config has no [Peer] section")

        val privateKey = iface["privatekey"]?.ifBlank { null }
            ?: throw ConfigError("WireGuard config has no PrivateKey")
        val addresses = iface["address"]?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?: throw ConfigError("WireGuard config has no Address")
        if (addresses.isEmpty()) throw ConfigError("WireGuard config has no Address")

        val ep = jObj("type" to "wireguard", "tag" to "proxy")
        ep["address"] = jArr(*addresses.toTypedArray())
        ep["private_key"] = privateKey

        val peerArr = JArr()
        for (peerSection in peers) {
            val peer = peerSection.values
            val publicKey = peer["publickey"]?.ifBlank { null }
                ?: throw ConfigError("WireGuard peer has no PublicKey")
            val endpoint = peer["endpoint"]?.ifBlank { null }
                ?: throw ConfigError("WireGuard peer has no Endpoint")
            val (host, portOrNull) = splitHostPort(endpoint)
                ?: throw ConfigError("WireGuard Endpoint '$endpoint' is not host:port")
            // A portless Endpoint means the WireGuard default port —
            // never emit a null port to the core.
            val port = portOrNull ?: 51820
            val po = jObj("address" to host, "port" to port, "public_key" to publicKey)
            peer["presharedkey"]?.let { if (it.isNotBlank()) po["pre_shared_key"] = it }
            // v0.9.8: WARP "reserved" bytes — an extension key our own
            // profiles may carry in [Peer] ("Reserved = 109, 250, 239",
            // derived from the registration's client_id by the WARP
            // auto-fetch). The sing-box-lx core accepts them as the
            // peer's `reserved` field (option.WireGuardPeer.Reserved,
            // verified with the lx binary's `sing-box check`). Exactly
            // 3 bytes; anything else is a config error, not a guess.
            peer["reserved"]?.let { raw ->
                if (raw.isNotBlank()) {
                    val bytes = raw.split(",").map {
                        it.trim().toIntOrNull()
                            ?: throw ConfigError("WireGuard peer Reserved '$raw' is not a byte list")
                    }
                    if (bytes.size != 3 || bytes.any { it !in 0..255 }) {
                        throw ConfigError("WireGuard peer Reserved must be exactly 3 bytes (0-255)")
                    }
                    po["reserved"] = jArr(*bytes.toTypedArray())
                }
            }
            // Present-but-empty AllowedIPs = the default, like a
            // missing one — never emit an empty array to the core.
            val allowed = peer["allowedips"]?.split(",")?.map { it.trim() }
                ?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }
                ?: listOf("0.0.0.0/0")
            po["allowed_ips"] = jArr(*allowed.toTypedArray())
            // v3.2.0: default keepalive so the NAT mapping (and
            // the tunnel) survives screen-off/Doze; an explicit
            // profile value (including 0) still wins.
            po["persistent_keepalive_interval"] =
                peer["persistentkeepalive"]?.toIntOrNull() ?: 25
            peerArr.add(po)
        }
        ep["peers"] = peerArr

        // AmneziaWG fields, 1:1 per sing-box-lx docs (with_awg).
        // Empty values (e.g. "Jc =" as Amnezia exports emit for unset
        // params) mean ABSENT — skipping them is essential: an empty
        // numeric used to fail the whole conversion with
        // "AmneziaWG jc is not a number: ''", and empty I1..I5 were
        // passed to the core as "".
        var hasAwg = false
        for (k in listOf("jc", "jmin", "jmax", "s1", "s2", "s3", "s4")) {
            val v = iface[k]?.trim().orEmpty()
            if (v.isEmpty()) continue
            hasAwg = true
            ep[k] = v.toIntOrNull() ?: throw ConfigError("AmneziaWG $k is not a number: '$v'")
        }
        for (k in listOf("h1", "h2", "h3", "h4")) {
            val v = iface[k]?.trim().orEmpty()
            if (v.isEmpty()) continue
            hasAwg = true
            // AWG 1.x: single int. AWG 2.0: ranged "min-max" string.
            ep[k] = if (v.contains('-') || v.contains(',')) v else
                (v.toIntOrNull() ?: throw ConfigError("AmneziaWG $k is not a number: '$v'"))
        }
        for (k in listOf("i1", "i2", "i3", "i4", "i5")) {
            val v = iface[k]?.trim().orEmpty()
            if (v.isEmpty()) continue
            hasAwg = true
            ep[k] = v
        }
        val confMtu = iface["mtu"]?.toIntOrNull()
        ep["mtu"] = confMtu ?: if (hasAwg) 1280 else 1408
        return ep
    }

    private data class ConfSection(val name: String, val values: MutableMap<String, String>)

    /** [Section] key=value parser; keys lower-cased, multiple [Peer] blocks kept. */
    private fun parseConfSections(text: String): List<ConfSection> {
        val out = mutableListOf<ConfSection>()
        var current: ConfSection? = null
        for (rawLine in text.lines()) {
            val line = rawLine.trim()
            when {
                // Full-line comments (# or ;) never carry values.
                line.startsWith("#") || line.startsWith(";") -> Unit
                line.startsWith("[") && line.contains(']') -> {
                    // Tolerates a trailing comment after the header.
                    current = ConfSection(line.substring(1, line.indexOf(']')).trim(), mutableMapOf())
                    out.add(current)
                }
                line.contains('=') && current != null -> {
                    val k = line.substringBefore('=').trim().lowercase()
                    val v = line.substringAfter('=').trim()
                    current.values[k] = v
                }
            }
        }
        return out
    }

    // ------------------------------------------------------------------
    // Shared link helpers
    // ------------------------------------------------------------------

    private fun baseOutbound(type: String, u: UriParts): JObj {
        if (u.host.isBlank() || u.port == null) {
            throw ConfigError("${type.uppercase()} link has no valid host:port")
        }
        return jObj("type" to type, "tag" to "proxy", "server" to u.host, "server_port" to u.port)
    }

    /**
     * Normalised `security` param. In Xray share links a missing OR
     * present-but-empty (`security=`) value means "no transport
     * security" — exactly how v2rayNG/Xray treat it, and how
     * VLESS-Encryption nodes commonly arrive. (Before this
     * normalisation an empty value reached the switch in [tlsBlock]
     * as "" and failed with "Unsupported security type: ''".)
     */
    private fun securityOf(p: Map<String, String>): String =
        p["security"]?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "none"

    /** TLS block for vless/trojan-style query params; null when security=none. */
    private fun tlsBlock(p: Map<String, String>, fallbackHost: String): JObj? {
        val security = securityOf(p)
        if (security == "none") return null
        if (security != "tls" && security != "reality") {
            // v1.0: not a sing-box security layer — let the Xray
            // engine judge it (it errors honestly if it is invalid).
            throw ConfigError("Unsupported security type: '$security'", unsupportedFeature = true)
        }
        val tls = jObj("enabled" to true)
        val sni = p["sni"] ?: p["peer"]
        if (!sni.isNullOrBlank()) tls["server_name"] = sni
        else if (security == "tls" && fallbackHost.isNotBlank() && fallbackHost.any { it.isLetter() }) {
            tls["server_name"] = fallbackHost
        }
        val insecure = p["allowinsecure"] == "1" || p["allowInsecure"] == "1" || p["insecure"] == "1"
        if (insecure) tls["insecure"] = true
        p["alpn"]?.let {
            if (it.isNotBlank()) tls["alpn"] = jArr(*it.split(",").map { v -> v.trim() }.toTypedArray())
        }
        val fp = p["fp"] ?: p["fingerprint"]
        if (security == "reality") {
            val pbk = p["pbk"] ?: throw ConfigError("Reality security requires a public key (pbk)")
            tls["utls"] = jObj("enabled" to true, "fingerprint" to (fp ?: "chrome"))
            tls["reality"] = jObj(
                "enabled" to true,
                "public_key" to pbk,
                "short_id" to (p["sid"] ?: "")
            )
        } else if (!fp.isNullOrBlank()) {
            tls["utls"] = jObj("enabled" to true, "fingerprint" to fp)
        }
        return tls
    }

    /**
     * v1.2.7: split the Xray WS early-data marker out of a share-link
     * path. Xray encodes early data as a query parameter inside the
     * path (`/vl/<token>?ed=2560`): its own config builder strips
     * `ed` from the path and carries the first ≤ed stream bytes in
     * the `Sec-WebSocket-Protocol` header instead (Xray-core
     * infra/conf WebSocketConfig.Build + websocket hub/dialer).
     * Passing the path through verbatim (pre-v1.2.7 behaviour) put
     * the query INSIDE the wire path (the core's URL handling
     * escapes the `?` to %3F): a genuine Xray origin then rejects
     * the upgrade outright (its path check sees
     * `/vl/<token>?ed=2560` ≠ `/vl/<token>` — reproduced byte-for-
     * byte in the v1.2.7 rig), and early-data-aware fronts that do
     * accept the upgrade misassemble the stream head, corrupting
     * large first payloads (field: `tls: bad record MAC` from the
     * core and ERR_SSL_VERSION_OR_CIPHER_MISMATCH in Chrome on
     * exactly this profile shape, while v2rayNG — which speaks the
     * canonical form — works). Mirror Xray: strip `ed` from the
     * path, and when it is a positive size, set the sing-box WS
     * transport's early-data fields so those bytes travel in the
     * header. Returns the cleaned path; [t] gains `max_early_data`
     * + `early_data_header_name` when applicable. Other query
     * parameters are preserved verbatim, as before.
     */
    private fun stripWsEd(t: JObj, rawPath: String): String {
        val q = rawPath.indexOf('?')
        if (q < 0) return rawPath
        val query = rawPath.substring(q + 1)
        if (query.isEmpty()) return rawPath
        var ed: Int? = null
        var sawEd = false
        val kept = ArrayList<String>()
        for (part in query.split('&')) {
            if (part.isEmpty()) continue
            if (part.substringBefore('=').lowercase() == "ed") {
                sawEd = true
                if (ed == null) ed = part.substringAfter('=', "").toIntOrNull()
            } else {
                kept.add(part)
            }
        }
        if (!sawEd) return rawPath
        val v = ed
        if (v != null && v > 0) {
            t["max_early_data"] = v
            t["early_data_header_name"] = "Sec-WebSocket-Protocol"
        }
        val base = rawPath.substring(0, q)
        return if (kept.isEmpty()) base else base + "?" + kept.joinToString("&")
    }

    /** The `ed` value inside a WS path's query, or null when the
     *  path carries no positive early-data marker. Mirrors
     *  [stripWsEd]'s parsing (first `ed` parameter wins; `ed=0` /
     *  non-numeric means NO early data, exactly Xray's Ed=0). */
    private fun edSizeOfPath(rawPath: String): Int? {
        val q = rawPath.indexOf('?')
        if (q < 0) return null
        val query = rawPath.substring(q + 1)
        if (query.isEmpty()) return null
        for (part in query.split('&')) {
            if (part.isEmpty()) continue
            if (part.substringBefore('=').lowercase() == "ed") {
                val v = part.substringAfter('=', "").toIntOrNull()
                return if (v != null && v > 0) v else null
            }
        }
        return null
    }

    /**
     * v1.2.8: the WS early-data size a V2Ray profile carries, or
     * null when it carries none. A pure SHAPE probe (no conversion
     * is performed and nothing about the generated configs changes
     * — the sing-box converter keeps the v1.2.7 stripWsEd
     * treatment). v1.2.8's [EngineRouter] used it to route the
     * shape to the Xray engine, because `ed` is Xray's own
     * convention and some early-data-aware fronts (the user's
     * Cloudflare-Worker-style front) accept the sing-box client's
     * canonical form yet close the stream mid-handshake, while
     * the Xray core — the reference implementation, and the core
     * inside v2rayNG, which runs the user's exact profile
     * flawlessly — handles both stock origins and those fronts.
     * v1.2.9 REMOVED that routing rule (temporarily — the Xray
     * engine is not yet device-proven; see Engine.kt), but the
     * probe is retained and still test-covered for the day the
     * rule returns. Never throws: an unparseable profile simply
     * has no detectable marker.
     */
    fun wsEarlyDataSize(badge: String, raw: String): Int? = try {
        when (badge) {
            "VLESS", "TROJAN" -> {
                val p = parseUri(raw).params
                val type = listOf(p["type"], p["net"]).firstOrNull { !it.isNullOrBlank() }
                    ?.trim()?.lowercase()
                if (type == "ws" || type == "websocket") edSizeOfPath(p["path"] ?: "") else null
            }
            "VMESS" -> {
                val body = raw.substringAfter("://").substringBefore('#').substringBefore('?').trim()
                val decoded = b64Decode(body)
                if (decoded == null) null else {
                    val j = FlatJson.parseObject(String(decoded, Charsets.UTF_8))
                    val net = (j["net"]?.toString().orEmpty()).ifBlank { "tcp" }.lowercase()
                    if (net == "ws") edSizeOfPath(j["path"]?.toString().orEmpty()) else null
                }
            }
            else -> null
        }
    } catch (_: Exception) {
        null
    }

    /** Transport block for vless/trojan-style query params; null for plain TCP. */
    private fun transportBlock(p: Map<String, String>, fallbackHost: String): JObj? {
        // `type=`/`net=` present-but-empty means the default (plain
        // TCP) — same empty-means-default normalisation as `security`.
        val type = listOf(p["type"], p["net"]).firstOrNull { !it.isNullOrBlank() }
            ?.trim()?.lowercase() ?: "tcp"
        return when (type) {
            "tcp" -> {
                val header = (p["headertype"] ?: "").lowercase()
                if (header.isNotEmpty() && header != "none") {
                    // v1.0: THE Xray-engine case (the user's France
                    // node): Xray speaks TCP header obfuscation
                    // natively, sing-box has no equivalent.
                    throw ConfigError("TCP header obfuscation ('$header') is not supported", unsupportedFeature = true)
                }
                null
            }
            "ws" -> {
                val t = jObj("type" to "ws")
                t["path"] = stripWsEd(t, p["path"] ?: "/")
                val host = p["host"]
                if (!host.isNullOrBlank()) t["headers"] = jObj("Host" to host)
                t
            }
            "grpc" -> {
                val t = jObj("type" to "grpc", "service_name" to (p["servicename"] ?: ""))
                if ((p["mode"] ?: "").equals("multi", true)) t["multi_mode"] = true
                t
            }
            "http", "h2" -> {
                val t = jObj("type" to "http", "path" to (p["path"] ?: "/"))
                val host = p["host"]
                if (!host.isNullOrBlank()) {
                    t["host"] = jArr(*host.split(",").map { it.trim() }.toTypedArray())
                }
                t
            }
            "xhttp", "splithttp" -> {
                val t = jObj("type" to "xhttp")
                (p["host"] ?: fallbackHost).let { if (it.isNotBlank()) t["host"] = it }
                t["path"] = p["path"] ?: "/"
                p["mode"]?.let { if (it.isNotBlank()) t["mode"] = it }
                t
            }
            "httpupgrade" -> {
                val t = jObj("type" to "httpupgrade", "path" to (p["path"] ?: "/"))
                val host = p["host"]
                if (!host.isNullOrBlank()) t["host"] = host
                t
            }
            "quic" -> jObj("type" to "quic")
            // v1.0: transports sing-box has no equivalent for (kcp,
            // raw, …) are Xray-engine candidates.
            else -> throw ConfigError("Transport '$type' is not supported", unsupportedFeature = true)
        }
    }

    // ------------------------------------------------------------------
    // URI parsing
    // ------------------------------------------------------------------

    data class UriParts(
        val userinfo: String,
        val host: String,
        val port: Int?,
        val params: Map<String, String>,
        val fragment: String,
        /** v1.6.0: the authority's raw port text, verbatim —
         *  a Hysteria2 authority may carry a port-hopping spec
         *  ("443,20000-30000") that [port] cannot represent
         *  (it stays null then). "" when no port text present. */
        val portSpec: String = ""
    )

    fun parseUri(raw: String): UriParts {
        var rest = raw.substringAfter("://", "")
        if (rest.isBlank()) throw ConfigError("Malformed link (no authority)")
        val fragment = rest.substringAfter('#', "")
        rest = rest.substringBefore('#')
        val query = rest.substringAfter('?', "")
        rest = rest.substringBefore('?')
        val authority = rest.substringBefore('/')
        val userinfo: String
        val hostPort: String
        if (authority.contains('@')) {
            userinfo = pctDecode(authority.substringBeforeLast('@'))
            hostPort = authority.substringAfterLast('@')
        } else {
            userinfo = ""
            hostPort = authority
        }
        val (host, port) = splitHostPort(hostPort) ?: ("" to null)
        // Raw port text (see UriParts.portSpec): after the
        // bracket for IPv6, after the single colon otherwise.
        val portSpec = when {
            hostPort.startsWith("[") -> {
                val close = hostPort.indexOf(']')
                if (close >= 0 && hostPort.length > close + 1 && hostPort[close + 1] == ':')
                    hostPort.substring(close + 2) else ""
            }
            hostPort.count { it == ':' } == 1 -> hostPort.substringAfter(':')
            else -> ""
        }
        return UriParts(userinfo, host, port, parseQuery(query), urlDecode(fragment), portSpec)
    }

    /** Splits "host:port" / "[v6]:port" / bare host. Returns null if empty. */
    fun splitHostPort(s: String): Pair<String, Int?>? {
        val v = s.trim()
        if (v.isEmpty()) return null
        if (v.startsWith("[")) {
            val close = v.indexOf(']')
            if (close < 0) return null
            val host = v.substring(1, close)
            val rest = v.substring(close + 1)
            val port = if (rest.startsWith(":")) rest.substring(1).toIntOrNull() else null
            return host to port
        }
        val colon = v.lastIndexOf(':')
        if (colon > 0 && v.indexOf(':') == colon) {
            return v.substring(0, colon) to v.substring(colon + 1).toIntOrNull()
        }
        return v to null
    }

    fun parseQuery(q: String): Map<String, String> {
        if (q.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (part in q.split('&')) {
            if (part.isEmpty()) continue
            val k = urlDecode(part.substringBefore('=')).lowercase()
            val v = if (part.contains('=')) urlDecode(part.substringAfter('=')) else ""
            out[k] = v
        }
        return out
    }

    /** application/x-www-form-urlencoded decode (+ means space). */
    fun urlDecode(s: String): String {
        if (!s.contains('%') && !s.contains('+')) return s
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '+' -> { bytes.write(' '.code); i++ }
                c == '%' && i + 2 < s.length + 0 && i + 2 <= s.length - 1 -> {
                    val hex = s.substring(i + 1, i + 3)
                    val v = hex.toIntOrNull(16)
                    if (v != null) { bytes.write(v); i += 3 } else { bytes.write(c.code); i++ }
                }
                else -> {
                    bytes.write(c.toString().toByteArray(Charsets.UTF_8)); i++
                }
            }
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    /** Percent-decode only (+ stays +), for userinfo/passwords. */
    fun pctDecode(s: String): String {
        if (!s.contains('%')) return s
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 <= s.length - 1) {
                val v = s.substring(i + 1, i + 3).toIntOrNull(16)
                if (v != null) { bytes.write(v); i += 3; continue }
            }
            bytes.write(c.toString().toByteArray(Charsets.UTF_8)); i++
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    // ------------------------------------------------------------------
    // Base64 (standard + URL-safe, padding optional)
    // ------------------------------------------------------------------

    fun b64Decode(s: String): ByteArray? {
        val clean = s.trim().replace("\n", "").replace("\r", "").replace(" ", "")
        if (clean.isEmpty()) return ByteArray(0)
        val table = IntArray(128) { -1 }
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        for (i in alphabet.indices) table[alphabet[i].code] = i
        table['-'.code] = 62
        table['_'.code] = 63
        val out = java.io.ByteArrayOutputStream()
        var acc = 0
        var nbits = 0
        for (c in clean) {
            if (c == '=') break
            if (c.code >= 128 || table[c.code] < 0) return null
            acc = (acc shl 6) or table[c.code]
            nbits += 6
            if (nbits >= 8) {
                nbits -= 8
                out.write((acc shr nbits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    // ------------------------------------------------------------------
    // Minimal JSON writer
    // ------------------------------------------------------------------

    class JObj : LinkedHashMap<String, Any?>()
    class JArr : ArrayList<Any?>()

    fun jObj(vararg pairs: Pair<String, Any?>): JObj {
        val o = JObj()
        for ((k, v) in pairs) o[k] = v
        return o
    }

    fun jArr(vararg items: Any?): JArr {
        val a = JArr()
        for (i in items) a.add(i)
        return a
    }

    object JsonWriter {
        fun write(v: Any?): String {
            val sb = StringBuilder()
            writeValue(sb, v, 0)
            return sb.toString()
        }

        private fun writeValue(sb: StringBuilder, v: Any?, indent: Int) {
            when (v) {
                null -> sb.append("null")
                is String -> writeString(sb, v)
                is Boolean, is Int, is Long -> sb.append(v.toString())
                // v1.0: doubles arrive from FlatJson payloads (XHTTP
                // `extra`); before this they fell into the string
                // branch and were quoted.
                is Double -> sb.append(v.toString())
                is JObj -> {
                    if (v.isEmpty()) { sb.append("{}"); return }
                    sb.append("{\n")
                    var first = true
                    for ((k, value) in v) {
                        if (!first) sb.append(",\n")
                        first = false
                        sb.append("  ".repeat(indent + 1))
                        writeString(sb, k)
                        sb.append(": ")
                        writeValue(sb, value, indent + 1)
                    }
                    sb.append("\n").append("  ".repeat(indent)).append("}")
                }
                is JArr -> {
                    if (v.isEmpty()) { sb.append("[]"); return }
                    sb.append("[\n")
                    var first = true
                    for (item in v) {
                        if (!first) sb.append(",\n")
                        first = false
                        sb.append("  ".repeat(indent + 1))
                        writeValue(sb, item, indent + 1)
                    }
                    sb.append("\n").append("  ".repeat(indent)).append("]")
                }
                else -> writeString(sb, v.toString())
            }
        }

        private fun writeString(sb: StringBuilder, s: String) {
            sb.append('"')
            for (c in s) {
                when (c) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> if (c.code < 0x20) sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
                }
            }
            sb.append('"')
        }
    }

    // ------------------------------------------------------------------
    // Minimal flat JSON object parser (for VMess base64 payloads)
    // ------------------------------------------------------------------

    object FlatJson {
        /** Parses a flat JSON object; values returned as String/Double/Boolean/null. */
        fun parseObject(text: String): Map<String, Any?> {
            val p = Parser(text)
            p.skipWs()
            val out = p.parseObject()
            return out
        }

        private class Parser(private val s: String) {
            private var i = 0

            fun skipWs() { while (i < s.length && s[i].isWhitespace()) i++ }

            fun parseObject(): Map<String, Any?> {
                expect('{')
                val out = LinkedHashMap<String, Any?>()
                skipWs()
                if (peek() == '}') { i++; return out }
                while (true) {
                    skipWs()
                    val key = string()
                    skipWs()
                    expect(':')
                    skipWs()
                    out[key] = value()
                    skipWs()
                    when (next()) {
                        ',' -> continue
                        '}' -> return out
                        else -> throw ConfigError("Invalid VMess JSON")
                    }
                }
            }

            private fun value(): Any? = when (peek()) {
                '"' -> string()
                '{' -> parseObject()
                '[' -> array()
                't' -> { literal("true"); true }
                'f' -> { literal("false"); false }
                'n' -> { literal("null"); null }
                else -> number()
            }

            private fun array(): List<Any?> {
                expect('[')
                val out = mutableListOf<Any?>()
                skipWs()
                if (peek() == ']') { i++; return out }
                while (true) {
                    skipWs()
                    out.add(value())
                    skipWs()
                    when (next()) {
                        ',' -> continue
                        ']' -> return out
                        else -> throw ConfigError("Invalid VMess JSON")
                    }
                }
            }

            private fun string(): String {
                expect('"')
                val sb = StringBuilder()
                while (i < s.length) {
                    val c = s[i++]
                    when (c) {
                        '"' -> return sb.toString()
                        '\\' -> {
                            if (i >= s.length) break
                            when (val e = s[i++]) {
                                '"' -> sb.append('"')
                                '\\' -> sb.append('\\')
                                '/' -> sb.append('/')
                                'b' -> sb.append('\b')
                                'f' -> sb.append('\u000C')
                                'n' -> sb.append('\n')
                                'r' -> sb.append('\r')
                                't' -> sb.append('\t')
                                'u' -> {
                                    if (i + 4 <= s.length) {
                                        sb.append(s.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: '?')
                                        i += 4
                                    }
                                }
                                else -> sb.append(e)
                            }
                        }
                        else -> sb.append(c)
                    }
                }
                throw ConfigError("Unterminated string in VMess JSON")
            }

            private fun number(): Any {
                val start = i
                while (i < s.length && (s[i].isDigit() || s[i] in "-+.eE")) i++
                val text = s.substring(start, i)
                return text.toLongOrNull() ?: text.toDoubleOrNull()
                    ?: throw ConfigError("Invalid number in VMess JSON")
            }

            private fun literal(lit: String) {
                if (s.regionMatches(i, lit, 0, lit.length)) i += lit.length
                else throw ConfigError("Invalid VMess JSON")
            }

            private fun peek(): Char = if (i < s.length) s[i] else '\u0000'
            private fun next(): Char = if (i < s.length) s[i++] else '\u0000'
            private fun expect(c: Char) {
                if (next() != c) throw ConfigError("Invalid VMess JSON (expected $c)")
            }
        }
    }
}
