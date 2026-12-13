package com.cyber6.client

/**
 * Cyber6 v1.2.1 — the Iranian domain-suffix list behind
 * «حالت ایران» (Iran mode) on the sing-box engine, generated
 * from the SagerNet sing-geosite "category-ir" rule-set (the
 * same source the bundled res/raw/geosite_category_ir.srs is
 * built from — decompiled with the lx core's own
 * `sing-box rule-set decompile`, 2026-12-04): the set's single
 * headless rule is one domain_suffix list of 190
 * entries (".ir", its punycode form, and curated Iranian
 * domains such as aparat.com), reproduced VERBATIM — including
 * the leading dots, which are part of the suffix semantics the
 * core compiled into the .srs.
 *
 * v1.2 shipped this data as a local .srs rule-set referenced by
 * file path; on the user's device the bypass then never matched
 * (see README v1.2.1). v1.2.1 inlines the list into the route
 * and DNS rules instead, so Iran mode on sing-box depends only
 * on the generated config — the exact artifact the desktop core
 * verifies end-to-end. Regenerate on app updates from the
 * current rule-set.
 */
object GeositeIrData {
    private val SUFFIX_PARTS = arrayOf(
        ".ir .xn--mgba3a4f16a 7sobh.com abanbroker.com abantether.com abrarnews.com abrha.net adivery.com",
        "afranet.com agri-bank.com agrieng.org ansarbank.com aparat.com aparatkids.com aparatsport.com",
        "arman-ati.com arvancloud.com arzex.io asanpardakht.com asanpardakht.net asriran.com bahmanbroker.com",
        "bale.ai behpardakht.com beytoote.com bimeh.com bimehasia.com bimeonline.com bit24.cash bitbarg.me",
        "bkisecurities.com blogfa.com blogsky.com blubank.com bmibourse.com bourseiness.com bt-broker.com",
        "cafebazaar.org cdnsnapptrip.com cinematicket.org dana-insurance.com danabroker.com datisnetwork.com",
        "dayins.com dekapost.com digi-kala.com digikala.com digikalabusiness.com digikalajet.com",
        "digistyle.com divar.cloud divarcdn.com donya-e-eqtesad.com ebtekarnews.com eghtesadnews.com",
        "eitaa.com emofid.com etminansahm.com ettelaat.com exir.io faradars.org fararu.com",
        "farhad-exchange.com farsroid.com filimo.com filimo.school financialtribune.com flightio.com gap.im",
        "gaplication.com hafezbourse.com hawzahnews.com hibank24.com ipnumberia.com iran-newspaper.com",
        "iraneconomist.com iranlms.org iranmobile.org iranserver.com irfarabi.com janebi.com jibitex.com",
        "jobinja.com jobinjacdn.com kaprila.com karnameh.com khabarvarzeshi.com khodro45.com khorasannews.com",
        "loxblog.com mahex.com maktabkhooneh.org maskanbourse.com mehrnews.com mellatbroker.com",
        "mellatinsurance.com melodify.app melodify.pw melotar.com mihanwebhost.com mofidonline.com",
        "mrbilit.com mydigipay.com najva.com neshan.org newdars.com niniban.com ninisite.com niniweblog.com",
        "novinbourse.com novininsurance.com oibroker.com ok-ex.io omidsahm.com ompfinex.com p30download.com",
        "parsian-bank.com parsine.com parsonline.com parspack.com pazhnetwork.com picofile.com pishgaman.net",
        "podro.com qodsna.com quera.org ramzinex.com resalat-news.com rozblog.com saat24.com sabavision.com",
        "saderatbourse.com sahandbroker.com saipacorp.com samanbourse.com sanjesh.org sarmayex.com",
        "sarzamindownload.com sb24.com sdbhouse.com sepahbourse.com setare.com sharif.edu sheypoor.com",
        "signalpardazgroup.com sinainsurance.com skyroom.online smshooshmand.com snapp-box.com snapp.cab",
        "snapp.doctor snapp.express snapp.ninja snapp.site snapp.supply snapp.taxi snapp.tech snappcloud.io",
        "snappfood.dev snapproom.com snapptrip.com sobhanehonline.com softgozar.com srttu.edu tabdeal.org",
        "tadbirgar.com talarebourse.com tap30.services tap33.me tapsi.cab tasnimnews.com tebyan.net",
        "tehrantimes.com tejaratnews.com telewebion.net tetherland.com tgju.org tipaxco.com toplearn.com",
        "torob.com vandar.app vandar.io varzesh3.com virasty.com webinarplus.online weswap.digital yasdl.com",
        "yektanet.com zarinpal.com zhaket.com",
    )
    val SUFFIXES: List<String> by lazy { SUFFIX_PARTS.flatMap { it.split(' ') } }

    /**
     * v1.4.0: the same suffix set in Xray-core's domain-rule
     * syntax — `domain:<suffix>` is Xray's Domain matcher (the
     * name itself plus every subdomain), which is exactly
     * sing-box's `domain_suffix` semantics; the two leading-dot
     * entries (".ir", ".xn--mgba3a4f16a") lose their dot, since
     * Xray values are bare domains. Derived from [SUFFIXES]
     * mechanically so the engines can never drift apart — one
     * source of truth, two syntaxes. Consumed by
     * [XrayConfigBuilder] for BOTH the routing domain rule and
     * the Iran DNS server's `domains` list.
     */
    val XRAY_RULES: List<String> by lazy {
        SUFFIXES.map { "domain:" + it.removePrefix(".") }
    }
}
