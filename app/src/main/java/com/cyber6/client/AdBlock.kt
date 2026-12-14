package com.cyber6.client

/**
 * Lightweight built-in ad-domain list for the Routing &
 * tunnel "Ad blocker" toggle (user request 2026-12-13:
 * YouTube, SoundCloud, Spotify and other sites — ads only,
 * main traffic untouched).
 *
 * Deliberately a short curated suffix list, not a huge
 * blocklist file. Only ad-serving / ad-tracking domains are
 * listed; content domains are NEVER included:
 *  - YouTube video: googlevideo.com, youtube.com, ytimg.com
 *  - Spotify audio/API: spotifycdn.com, scdn.co,
 *    spclient.wg.spotify.com, audio-ak-*.akamaized.net
 *  - SoundCloud audio: sndcdn.com, soundcloud.com
 * In-stream ads served from the same content domain (some
 * YouTube/Spotify ads) cannot be separated by domain and
 * are not blocked — that is the honest limit of DNS/domain
 * level blocking without breaking playback.
 *
 * Matching is domain-suffix on both cores, so subdomains
 * (pagead2.googlesyndication.com etc.) are covered.
 * MASQUE has no routing layer, so the toggle does not
 * apply there (stated in the settings subtitle).
 */
object AdBlock {
    val DOMAINS: List<String> = listOf(
        // Google / YouTube ads
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "googletagservices.com",
        "adservice.google.com",
        "2mdn.net",
        // v3.0.5: more Google/YouTube ad endpoints (still
        // never googlevideo/youtube/ytimg content domains)
        "googletagmanager.com",
        "google-analytics.com",
        "analytics.google.com",
        "pagead2.googlesyndication.com",
        "tpc.googlesyndication.com",
        "securepubads.g.doubleclick.net",
        "static.doubleclick.net",
        "ad.doubleclick.net",
        "cm.g.doubleclick.net",
        "googleads.g.doubleclick.net",
        "fundingchoicesmessages.google.com",
        "imasdk.googleapis.com",
        "s0.2mdn.net",
        "ade.googlesyndication.com",
        // Spotify ads/tracking (not audio/API)
        "adeventtracker.spotify.com",
        "ads-fa.spotify.com",
        // SoundCloud ads (Adswizz audio ads)
        "adswizz.com",
        // Common ad networks / exchanges
        "adnxs.com",
        "adsrvr.org",
        "amazon-adsystem.com",
        "criteo.com",
        "criteo.net",
        "taboola.com",
        "outbrain.com",
        "pubmatic.com",
        "rubiconproject.com",
        "openx.net",
        "smartadserver.com",
        "casalemedia.com",
        "adform.net",
        "yieldmo.com",
        "sharethrough.com",
        "triplelift.com",
        "bidswitch.net",
        "serving-sys.com",
        "adsafeprotected.com",
        "moatads.com",
        "scorecardresearch.com",
        "quantserve.com",
        // v3.0.5: more common ad/tracker networks
        "adsystem.com",
        "adservice.google.co.uk",
        "amazon-adsystem.com",
        "c.amazon-adsystem.com",
        "media.net",
        "ads.yahoo.com",
        "advertising.com",
        "adtech.de",
        "yieldlab.net",
        "improvedigital.com",
        "33across.com",
        "gumgum.com",
        "teads.tv",
        "spotxchange.com",
        "springserve.com",
        "innovid.com",
        "flashtalking.com",
        "sizmek.com",
        "eyeota.net",
        "lotame.com",
        "bluekai.com",
        "demdex.net",
        "everesttech.net",
        "agkn.com",
        "rlcdn.com",
        "crwdcntrl.net",
        "mathtag.com",
        "turn.com",
        "mxptint.net",
        "adsymptotic.com",
        "tapad.com",
        "w55c.net",
        "contextweb.com",
        "lijit.com",
        "sovrn.com",
        "indexww.com",
        "casalemedia.com",
        "advertising.com"
    ).distinct()

    /** Xray field-rule syntax. */
    val XRAY_RULES: List<String> = DOMAINS.map { "domain:$it" }
}
