package com.cyber6.client

import android.app.Activity
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.hardware.Camera
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.EnumMap

/**
 * Cyber6 v0.8 — QR import scanner.
 *
 * ZXing **core jar only** (com.google.zxing:core 3.5.3, ~594 KB,
 * in app/libs) — no Play Services, no ML Kit, no CameraX. The
 * camera is the (deprecated but universally available)
 * android.hardware.Camera API: NV21 preview frames are fed to a
 * [MultiFormatReader] restricted to QR codes, throttled and off
 * the UI thread. A neon viewfinder overlay (corner brackets + an
 * animated scan line) is drawn on top of the preview.
 *
 * The decoded text is returned to MainActivity
 * ([EXTRA_TEXT] result), which decides what it is — a share link,
 * a WireGuard .conf, or a subscription URL.
 */
@Suppress("DEPRECATION")
class QrScanActivity : Activity(), SurfaceHolder.Callback {

    private var camera: Camera? = null
    private var previewing = false
    private var surfaceHolder: SurfaceHolder? = null
    private var imageButton: TextView? = null
    @Volatile private var decodingImage = false
    @Volatile private var done = false
    @Volatile private var decoding = false
    private val reader = MultiFormatReader().apply {
        val hints = EnumMap<DecodeHintType, Any>(DecodeHintType::class.java)
        hints[DecodeHintType.POSSIBLE_FORMATS] =
            listOf(com.google.zxing.BarcodeFormat.QR_CODE)
        hints[DecodeHintType.TRY_HARDER] = true
        setHints(hints)
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppSettings.applyTo(this)
        buildUi()
    }

    private fun dp(v: Int) = Ui.dp(this, v)

    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        val surface = SurfaceView(this)
        surface.holder.addCallback(this)
        root.addView(surface, FrameLayout.LayoutParams(-1, -1))

        root.addView(ViewfinderView(this), FrameLayout.LayoutParams(-1, -1))

        // Top bar: back arrow + title (over the preview).
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(10), dp(16), dp(10))
        }
        val back = GlyphView(this, GlyphView.BACK).apply {
            color = Color.WHITE
            isClickable = true
            background = Ui.pressBg()
            setOnClickListener { finish() }
        }
        bar.addView(back, LinearLayout.LayoutParams(dp(40), dp(40)))
        bar.addView(TextView(this).apply {
            text = S.qrTitle
            textSize = 18f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(8), 0, 0, 0)
        })
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // Bottom hints (over the preview, below the viewfinder).
        val hints = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), 0, dp(28), dp(30))
        }
        imageButton = TextView(this).apply {
            text = S.qrImportImage
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            isClickable = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.argb(150, 0, 0, 0))
                setStroke(dp(1), Ui.NEON)
            }
            setPadding(dp(22), dp(12), dp(22), dp(12))
            setOnClickListener { importFromImage() }
        }
        hints.addView(
            imageButton,
            LinearLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setMargins(0, 0, 0, dp(18))
            }
        )
        hints.addView(TextView(this).apply {
            text = S.qrHint
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        })
        hints.addView(TextView(this).apply {
            text = S.qrSizeNote
            textSize = 12f
            setTextColor(Color.parseColor("#C7D3DD"))
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        })
        root.addView(hints, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        setContentView(root)
        AppSettings.styleWindow(this, root)
    }

    // ---------- camera lifecycle ----------

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceHolder = holder
        startCamera(holder)
    }

    override fun onResume() {
        super.onResume()
        val holder = surfaceHolder
        if (camera == null && holder?.surface?.isValid == true) {
            startCamera(holder)
        }
    }

    private fun startCamera(holder: SurfaceHolder) {
        if (camera != null) return
        try {
            val cam = Camera.open()
            camera = cam
            cam.setPreviewDisplay(holder)
            cam.setDisplayOrientation(90)
            val params = cam.parameters
            // Pick the largest preview size that stays reasonable.
            val size = params.supportedPreviewSizes
                ?.filter { it.width <= 1920 && it.height <= 1920 }
                ?.maxByOrNull { it.width * it.height }
            if (size != null) {
                params.setPreviewSize(size.width, size.height)
            }
            if (params.supportedFocusModes?.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE) == true) {
                params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            }
            cam.parameters = params
            cam.setPreviewCallback { data, c -> onPreviewFrame(data, c) }
            cam.startPreview()
            previewing = true
        } catch (e: Exception) {
            Toast.makeText(this, "Camera unavailable: ${e.message}", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (surfaceHolder === holder) surfaceHolder = null
        releaseCamera()
    }

    private fun importFromImage() {
        if (decodingImage) return
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_IMAGE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_IMAGE || resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        decodingImage = true
        imageButton?.isEnabled = false
        Thread {
            val result = runCatching { QrImageDecoder.decode(this, uri) }
            mainHandler.post {
                decodingImage = false
                imageButton?.isEnabled = true
                if (isFinishing || isDestroyed) return@post
                result.onSuccess { text ->
                    if (text.isNullOrBlank()) {
                        Toast.makeText(
                            this, S.qrImageNotFound, Toast.LENGTH_LONG
                        ).show()
                    } else if (!done) {
                        done = true
                        setResult(RESULT_OK, Intent().putExtra(EXTRA_TEXT, text))
                        finish()
                    }
                }.onFailure { error ->
                    Toast.makeText(
                        this, S.couldNotReadFile(error.message), Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    override fun onPause() {
        releaseCamera()
        super.onPause()
    }

    private fun releaseCamera() {
        try {
            camera?.setPreviewCallback(null)
            if (previewing) camera?.stopPreview()
            camera?.release()
        } catch (_: Exception) {
        }
        camera = null
        previewing = false
    }

    // ---------- decoding ----------

    private fun onPreviewFrame(data: ByteArray?, cam: Camera) {
        if (data == null || done || decoding) return
        val size = try { cam.parameters.previewSize } catch (_: Exception) { null } ?: return
        decoding = true
        val bytes = data.copyOf()
        Thread {
            var text: String? = null
            try {
                val source = PlanarYUVLuminanceSource(
                    bytes, size.width, size.height, 0, 0, size.width, size.height, false
                )
                val bitmap = BinaryBitmap(HybridBinarizer(source))
                text = reader.decodeWithState(bitmap).text
            } catch (_: Exception) {
                // NotFound / checksum / format — just try the next frame.
            } finally {
                reader.reset()
                decoding = false
            }
            if (text != null && !done) {
                done = true
                val result = text
                mainHandler.post {
                    setResult(RESULT_OK, Intent().putExtra(EXTRA_TEXT, result))
                    finish()
                }
            }
        }.start()
    }

    /** Neon viewfinder: dimmed surround, corner brackets, animated scan line. */
    private inner class ViewfinderView(ctx: android.content.Context) : View(ctx) {
        private val dimPaint = Paint().apply {
            style = Paint.Style.FILL
            color = Color.argb(120, 0, 0, 0)
        }
        private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = Ui.NEON
        }
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Ui.NEON
        }
        private var lineAnimator: android.animation.ValueAnimator? = null
        private var lineY = 0f

        init {
            isClickable = false
            isFocusable = false
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            lineAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1900
                repeatCount = android.animation.ValueAnimator.INFINITE
                repeatMode = android.animation.ValueAnimator.REVERSE
                addUpdateListener { lineY = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        override fun onDetachedFromWindow() {
            lineAnimator?.cancel()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val d = resources.displayMetrics.density
            val side = minOf(width, height) * 0.68f
            val left = (width - side) / 2f
            val top = (height - side) / 2f - 30f * d
            val right = left + side
            val bottom = top + side
            // Dim everything outside the square.
            canvas.drawRect(0f, 0f, width.toFloat(), top, dimPaint)
            canvas.drawRect(0f, bottom, width.toFloat(), height.toFloat(), dimPaint)
            canvas.drawRect(0f, top, left, bottom, dimPaint)
            canvas.drawRect(right, top, width.toFloat(), bottom, dimPaint)
            // Corner brackets.
            bracketPaint.strokeWidth = 3.5f * d
            val arm = side * 0.16f
            val r = 10f * d
            fun corner(cx: Float, cy: Float, dx: Float, dy: Float) {
                canvas.drawLine(cx, cy + dy * arm, cx, cy + dy * r, bracketPaint)
                val rect = RectF(
                    if (dx > 0) cx else cx - 2 * r,
                    if (dy > 0) cy else cy - 2 * r,
                    if (dx > 0) cx + 2 * r else cx,
                    if (dy > 0) cy + 2 * r else cy
                )
                canvas.drawArc(
                    rect,
                    if (dx > 0 && dy > 0) 180f else if (dx < 0 && dy > 0) 270f
                    else if (dx < 0) 0f else 90f,
                    90f, false, bracketPaint
                )
                canvas.drawLine(cx + dx * r, cy, cx + dx * arm, cy, bracketPaint)
            }
            corner(left, top, 1f, 1f)
            corner(right, top, -1f, 1f)
            corner(left, bottom, 1f, -1f)
            corner(right, bottom, -1f, -1f)
            // Scan line sweeping inside the square.
            val y = top + 14f * d + lineY * (side - 28f * d)
            linePaint.alpha = 200
            canvas.drawRoundRect(
                RectF(left + 12f * d, y - 1.2f * d, right - 12f * d, y + 1.2f * d),
                2f * d, 2f * d, linePaint
            )
        }
    }

    companion object {
        const val EXTRA_TEXT = "qr_text"
        private const val REQ_IMAGE = 2001
    }
}
