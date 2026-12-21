package com.cyber6.client

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.WriterException
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.json.JSONObject
import java.net.URLEncoder
import java.util.EnumMap

/**
 * Cyber6 v1.7.0 — config export/share (ROADMAP item 9).
 *
 * Export is deliberately format-native wherever a standard
 * format exists:
 *  - subscription: the exact subscription URL;
 *  - V2Ray section (including HY2/TUIC): the share link, with
 *    only its display name refreshed from the profile's current
 *    name (fragment for ordinary links, `ps` for VMess);
 *  - WireGuard family: the exact .conf text plus one leading
 *    Cyber6 name comment (ignored by other WireGuard clients),
 *    offered as copy / QR / .conf file;
 *  - MASQUE: there is no standard share link, and the profile
 *    is a registered device identity (private key + access
 *    token), so it exports as a small versioned Cyber6 JSON
 *    wrapper around the exact registration profile. The same
 *    wrapper is recognised by [ProfileParser], making copy,
 *    QR and .json file exports importable again in Cyber6.
 *
 * Nothing here logs or displays the payload except the QR the
 * user explicitly asks to show. The UI warns that every export
 * carries connection secrets.
 */
data class ExportPayload(
    val title: String,
    val text: String,
    val copyLabel: String,
    val fileName: String? = null,
    val mimeType: String? = null,
    val fileLabel: String? = null,
    val warning: String
)

object ConfigExport {
    const val MASQUE_FORMAT_APP = "Cyber6"
    const val MASQUE_FORMAT_KIND = "cyber6-masque-profile"
    const val MASQUE_FORMAT_VERSION = 1

    data class MasqueImport(val name: String, val raw: String)

    /** Null for the built-in subscription: never exportable. */
    fun forSubscription(sub: Subscription): ExportPayload? =
        if (BuiltInSubscription.isBuiltIn(sub)) null else ExportPayload(
            title = sub.name,
            text = sub.url.trim(),
            copyLabel = S.copyLink,
            warning = S.exportWarning
        )

    /** Null for built-in-subscription profiles: never exportable. */
    fun forProfile(p: Profile): ExportPayload? =
        if (BuiltInSubscription.isBuiltInProfile(p)) null else when {
        p.badge == MasqueProfile.BADGE -> ExportPayload(
            title = p.name,
            text = encodeMasque(p),
            copyLabel = S.copyConfig,
            fileName = safeFileName(p.name, "json"),
            mimeType = "application/json",
            fileLabel = S.saveMasqueFile,
            warning = S.masqueExportWarning
        )
        p.badge in ProfileBadges.WG -> ExportPayload(
            title = p.name,
            text = encodeWireGuard(p),
            copyLabel = S.copyConfig,
            fileName = safeFileName(p.name, "conf"),
            // .conf has no registered MIME type; octet-stream
            // keeps document providers from renaming it to .txt.
            mimeType = "application/octet-stream",
            fileLabel = S.saveConfFile,
            warning = S.exportWarning
        )
        else -> ExportPayload(
            title = p.name,
            text = encodeV2RayLink(p),
            copyLabel = S.copyLink,
            warning = S.exportWarning
        )
    }

    /**
     * Recognise a MASQUE export (the Cyber6 wrapper) or a bare
     * masquelib registration JSON. Strict for the wrapper: a
     * wrong app/kind/version or a profile object that is not a
     * usable MASQUE registration is not an import.
     */
    fun parseMasqueExport(text: String): MasqueImport? {
        val t = text.removePrefix("\uFEFF").trim()
        if (!t.startsWith("{")) return null
        val root = try {
            JSONObject(t)
        } catch (_: Exception) {
            return null
        }
        if (root.optString("app") == MASQUE_FORMAT_APP ||
            root.optString("kind") == MASQUE_FORMAT_KIND
        ) {
            if (root.optString("app") != MASQUE_FORMAT_APP) return null
            if (root.optString("kind") != MASQUE_FORMAT_KIND) return null
            if (root.optInt("version", -1) != MASQUE_FORMAT_VERSION) return null
            val profile = root.optJSONObject("profile") ?: return null
            val raw = profile.toString()
            val info = MasqueProfile.parse(raw) ?: return null
            val name = root.optString("name").trim()
                .ifBlank { info.transportLabel }
            return MasqueImport(name, raw)
        }
        val info = MasqueProfile.parse(t) ?: return null
        return MasqueImport(info.transportLabel, t)
    }

    private fun encodeMasque(p: Profile): String {
        val profile = try {
            JSONObject(p.raw)
        } catch (_: Exception) {
            // A broken stored profile still exports verbatim;
            // inventing a wrapper around non-JSON would only
            // disguise that it cannot be imported or connected.
            return p.raw.trim()
        }
        return JSONObject()
            .put("app", MASQUE_FORMAT_APP)
            .put("kind", MASQUE_FORMAT_KIND)
            .put("version", MASQUE_FORMAT_VERSION)
            .put("name", p.name)
            .put("profile", profile)
            .toString(2)
    }

    private fun encodeWireGuard(p: Profile): String {
        val marker = Regex("""(?im)^\s*#\s*Cyber6 profile:.*(?:\r?\n|$)""")
        val body = p.raw.removePrefix("\uFEFF")
            .replace(marker, "")
            .trim()
        val name = p.name.replace(Regex("""[\r\n]+"""), " ").trim()
        return if (name.isBlank()) body else "# Cyber6 profile: $name\n$body"
    }

    private fun encodeV2RayLink(p: Profile): String {
        val raw = p.raw.trim()
        val name = p.name.trim()
        if (name.isBlank()) return raw
        if (p.badge == "VMESS") {
            encodeVmessLink(raw, name)?.let { return it }
        }
        val base = raw.substringBefore('#')
        return "$base#${encodeFragment(name)}"
    }

    private fun encodeVmessLink(raw: String, name: String): String? {
        if (!raw.lowercase().startsWith("vmess://")) return null
        val rest = raw.substringAfter("://")
        val beforeFragment = rest.substringBefore('#')
        val query = beforeFragment.substringAfter('?', "")
        val encoded = beforeFragment.substringBefore('?').trim()
            .replace('-', '+').replace('_', '/')
        return try {
            val json = JSONObject(String(B64.decode(encoded), Charsets.UTF_8))
            json.put("ps", name)
            buildString {
                append("vmess://")
                append(B64.encode(json.toString().toByteArray(Charsets.UTF_8)))
                if (query.isNotBlank()) append('?').append(query)
                append('#').append(encodeFragment(name))
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun encodeFragment(name: String): String =
        URLEncoder.encode(name, "UTF-8")
            .replace("+", "%20")
            .replace("%7E", "~")

    /** A document-provider-safe file name, keeping Persian names. */
    fun safeFileName(name: String, extension: String): String {
        var base = name.trim()
            .replace(Regex("""(?i)\.(conf|json|txt)$"""), "")
            .replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "-")
            .replace(Regex("""\s+"""), " ")
            .trim(' ', '.', '-')
        if (base.isBlank()) base = "Cyber6-profile"
        if (base.length > 80) base = base.take(80).trim(' ', '.', '-')
        if (base.isBlank()) base = "Cyber6-profile"
        return "$base.$extension"
    }
}


/** v3.2.0 one-tap share link: cyber6://import?data=<base64url>.
 *  Payload is the same export text; built-in configs never
 *  reach here because ConfigExport.forProfile returns null. */
object ShareLink {
    const val PREFIX = "cyber6://import?data="
    fun encode(payloadText: String): String =
        PREFIX + java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(payloadText.toByteArray(Charsets.UTF_8))
    fun decode(text: String): String? {
        val t = text.trim()
        if (!t.startsWith(PREFIX)) return null
        val data = t.removePrefix(PREFIX).substringBefore('&').trim()
        if (data.isEmpty() || data.length > 200_000) return null
        return try {
            String(java.util.Base64.getUrlDecoder().decode(data), Charsets.UTF_8)
        } catch (_: Exception) { null }
    }
    fun isShareLink(text: String) = text.trim().startsWith(PREFIX)
}

/** Shared export dialog: copy / QR / optional file creation. */
object ConfigExportUi {

    fun show(
        activity: Activity,
        payload: ExportPayload,
        onSaveFile: ((ExportPayload) -> Unit)? = null
    ) {
        // AlertDialog does not show both setMessage(...) and
        // setItems(...): the warning replaced the action list,
        // leaving only Cancel. Keep warning and actions in one
        // custom view so copy / QR / file are always reachable.
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        box.addView(TextView(activity).apply {
            text = payload.warning
            textSize = 14f
            setTextColor(Ui.TEXT_SECONDARY)
            setPadding(0, 0, 0, dp(10))
        })

        lateinit var dialog: AlertDialog
        fun addAction(label: String, action: () -> Unit) {
            box.addView(TextView(activity).apply {
                text = label
                textSize = 15f
                setTextColor(Ui.NEON)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(13), dp(4), dp(13))
                isClickable = true
                background = Ui.pressBg()
                setOnClickListener {
                    dialog.dismiss()
                    action()
                }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        addAction(payload.copyLabel) { copy(activity, payload) }
        addAction(S.shareLink) {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, payload.title)
                putExtra(Intent.EXTRA_TEXT, ShareLink.encode(payload.text))
            }
            activity.startActivity(Intent.createChooser(send, S.shareLink))
        }
        addAction(S.copyShareLink) {
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(payload.title, ShareLink.encode(payload.text)))
            Toast.makeText(activity, S.exportCopied(S.copyShareLink), Toast.LENGTH_SHORT).show()
        }
        addAction(S.showQr) { showQr(activity, payload) }
        if (payload.fileName != null && payload.fileLabel != null && onSaveFile != null) {
            addAction(payload.fileLabel) { onSaveFile(payload) }
        }

        dialog = CyberDialog.builder(activity)
            .setTitle(payload.title)
            .setView(box)
            .setNegativeButton(S.cancel, null)
            .show()
    }

    private fun copy(activity: Activity, payload: ExportPayload) {
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(payload.title, payload.text))
        Toast.makeText(
            activity,
            S.exportCopied(payload.copyLabel),
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun showQr(activity: Activity, payload: ExportPayload) {
        val bitmap = try {
            qrBitmap(ShareLink.encode(payload.text))
        } catch (_: WriterException) {
            Toast.makeText(
                activity,
                if (payload.fileName != null) S.qrTooLongFile else S.qrTooLong,
                Toast.LENGTH_LONG
            ).show()
            return
        } catch (_: Exception) {
            Toast.makeText(activity, S.qrExportFailed, Toast.LENGTH_LONG).show()
            return
        }

        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val screenWidth = activity.resources.displayMetrics.widthPixels
        val qrSize = minOf(screenWidth - dp(72), dp(360)).coerceAtLeast(dp(220))

        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(14), dp(20), dp(4))
        }
        box.addView(ImageView(activity).apply {
            setImageBitmap(bitmap)
            setBackgroundColor(Color.WHITE)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            adjustViewBounds = true
            contentDescription = payload.title
        }, LinearLayout.LayoutParams(qrSize, qrSize))
        box.addView(TextView(activity).apply {
            text = payload.warning
            textSize = 12.5f
            setTextColor(Ui.WARNING)
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, 0)
        })

        CyberDialog.builder(activity)
            .setTitle(payload.title)
            .setView(box)
            .setPositiveButton(S.close, null)
            .show()
    }

    /**
     * Encode with the ZXing core already shipped for QR import.
     * UTF-8 is explicit so Persian profile names survive; error
     * correction M balances capacity against scan reliability.
     * A payload beyond QR capacity throws [WriterException] and
     * the caller offers copy/file instead of truncating anything.
     */
    private fun qrBitmap(text: String): Bitmap {
        val hints = EnumMap<EncodeHintType, Any>(EncodeHintType::class.java).apply {
            put(EncodeHintType.CHARACTER_SET, "UTF-8")
            put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M)
            put(EncodeHintType.MARGIN, 2)
        }
        val matrix = QRCodeWriter().encode(
            text, BarcodeFormat.QR_CODE, 1024, 1024, hints
        )
        val pixels = IntArray(matrix.width * matrix.height)
        for (y in 0 until matrix.height) {
            val offset = y * matrix.width
            for (x in 0 until matrix.width) {
                pixels[offset + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(
            pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888
        )
    }
}
