package com.cyber6.client

import org.json.JSONObject

/**
 * Cyber6 v1.3.6 — the runtime rewrite XrayVpnService applies to
 * the generated connect config between reading
 * `active-config-xray.json` and handing the JSON to `runXray`.
 *
 * Extracted from the service (where it was two inline steps —
 * rewriteSocksPort + a conditional metrics put) into ONE pure
 * function so the v1.3.6 audit could test the REWRITTEN
 * artifact, not just the builder's output: the suites assert on
 * [XrayConfigBuilder.buildConnect] with a fixed metrics port,
 * but the phone runs THIS string — MainActivity writes the
 * config with metricsPort = 0 (no metrics block, placeholder
 * SOCKS port), and the metrics listener + real SOCKS port only
 * exist after this rewrite. The audit's verdict (core/XRAY.md
 * §14): the rewritten artifact carries the same stats / policy
 * / metrics wiring as the test artifact — the config path was
 * never the break; the poll that READS the metrics endpoint
 * was (Android's cleartext policy refuses
 * `http://127.0.0.1:…` under targetSdk 34 with no opt-in — the
 * desktop rig has no such policy, so it could not see it).
 *
 * Behaviour is byte-for-byte the v1.3.0–v1.3.5 service steps:
 * parse, point the "socks-in" inbound at the session's SOCKS
 * port, add `"metrics": {"listen": "127.0.0.1:<port>"}` when a
 * metrics port was allocated, re-serialise. A malformed input
 * throws (org.json), exactly as the service's old inline parse
 * did — the start worker turns that into the connect error.
 */
object XrayRuntimeConfig {

    fun rewrite(configJson: String, socksPort: Int, metricsPort: Int): String {
        val root = JSONObject(configJson)
        val inbounds = root.optJSONArray("inbounds")
        if (inbounds != null) {
            for (i in 0 until inbounds.length()) {
                val inbound = inbounds.optJSONObject(i) ?: continue
                if (inbound.optString("tag") == XrayConfigBuilder.SOCKS_TAG) {
                    inbound.put("port", socksPort)
                }
            }
        }
        if (metricsPort > 0) {
            root.put("metrics", JSONObject().put("listen", "127.0.0.1:$metricsPort"))
        }
        return root.toString()
    }
}
