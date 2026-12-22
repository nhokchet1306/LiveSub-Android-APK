package com.livesub.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView
import kotlin.math.abs

class CaptionOverlayManager(
    private val context: Context,
    private val prefs: Prefs,
    private val onCloseRequested: () -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var rootView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var overlayHeader: View? = null
    private var btnResize: View? = null
    private var tvStatus: TextView? = null
    private var tvOriginal: TextView? = null
    private var tvTranslated: TextView? = null

    private var controlsVisible = false
    private var hasErrorStatus = false
    private val hideControlsRunnable = Runnable { setControlsVisible(false) }

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    fun show() {
        mainHandler.post {
            if (rootView != null) {
                applyAppearance()
                return@post
            }

            val view = LayoutInflater.from(context).inflate(R.layout.overlay_caption, null)
            overlayHeader = view.findViewById(R.id.overlayHeader)
            btnResize = view.findViewById(R.id.btnOverlayResize)
            tvStatus = view.findViewById(R.id.tvOverlayStatus)
            tvOriginal = view.findViewById(R.id.tvOriginalText)
            tvTranslated = view.findViewById(R.id.tvTranslatedText)
            val btnFontDown = view.findViewById<TextView>(R.id.btnOverlayFontDown)
            val btnFontUp = view.findViewById<TextView>(R.id.btnOverlayFontUp)
            val btnToggleOrig = view.findViewById<TextView>(R.id.btnOverlayToggleOrig)
            val btnClose = view.findViewById<TextView>(R.id.btnOverlayClose)

            val screenWidth = context.resources.displayMetrics.widthPixels
            val overlayWidth = computeWidthPx(screenWidth)
            val overlayHeight = computeHeightPx()

            val params = WindowManager.LayoutParams(
                overlayWidth,
                overlayHeight,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = prefs.overlayX.coerceIn(0, (screenWidth - overlayWidth).coerceAtLeast(0))
                y = prefs.overlayY.coerceAtLeast(40)
            }

            val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
            var initialX = 0
            var initialY = 0
            var initialTouchX = 0f
            var initialTouchY = 0f
            var moved = false

            view.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        moved = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - initialTouchX
                        val dy = event.rawY - initialTouchY
                        if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                            moved = true
                        }
                        if (moved) {
                            val curScreenW = context.resources.displayMetrics.widthPixels
                            val maxX = (curScreenW - params.width).coerceAtLeast(0)
                            params.x = (initialX + dx.toInt()).coerceIn(0, maxX)
                            params.y = (initialY + dy.toInt()).coerceAtLeast(0)
                            try {
                                windowManager.updateViewLayout(view, params)
                            } catch (_: Exception) {}
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (moved) {
                            prefs.overlayX = params.x
                            prefs.overlayY = params.y
                        } else {
                            setControlsVisible(!controlsVisible)
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        if (moved) {
                            prefs.overlayX = params.x
                            prefs.overlayY = params.y
                        }
                        true
                    }
                    else -> false
                }
            }

            btnFontDown.setOnClickListener {
                prefs.fontSizeSp = (prefs.fontSizeSp - 2).coerceIn(12, 28)
                applyAppearance()
                scheduleAutoHide()
            }

            btnFontUp.setOnClickListener {
                prefs.fontSizeSp = (prefs.fontSizeSp + 2).coerceIn(12, 28)
                applyAppearance()
                scheduleAutoHide()
            }

            btnToggleOrig.setOnClickListener {
                prefs.showOriginal = !prefs.showOriginal
                applyAppearance()
                scheduleAutoHide()
            }

            btnClose.setOnClickListener {
                onCloseRequested()
            }

            var startWidth = 0
            var startHeight = 0
            var startRawX = 0f
            var startRawY = 0f
            var resized = false

            btnResize?.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        mainHandler.removeCallbacks(hideControlsRunnable)
                        startWidth = view.width.takeIf { it > 0 } ?: params.width
                        startHeight = view.height.takeIf { it > 0 } ?: dpToPx(100)
                        startRawX = event.rawX
                        startRawY = event.rawY
                        resized = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - startRawX
                        val dy = event.rawY - startRawY
                        if (abs(dx) > 6f || abs(dy) > 6f) {
                            resized = true
                        }
                        if (resized) {
                            val curScreenW = context.resources.displayMetrics.widthPixels
                            val minW = (curScreenW * 0.50f).toInt()
                            val newW = (startWidth + dx.toInt()).coerceIn(minW, curScreenW)
                            val newH = (startHeight + dy.toInt()).coerceIn(dpToPx(80), dpToPx(320))
                            params.width = newW
                            params.height = newH
                            params.x = params.x.coerceIn(0, (curScreenW - newW).coerceAtLeast(0))
                            tvTranslated?.maxLines = 10
                            tvOriginal?.maxLines = 4
                            try {
                                windowManager.updateViewLayout(view, params)
                            } catch (_: Exception) {}
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (!resized) {
                            prefs.overlayHeightDp = 0
                            applyAppearance()
                        } else {
                            val curScreenW = context.resources.displayMetrics.widthPixels.coerceAtLeast(1)
                            prefs.overlayWidthPct = ((params.width * 100f) / curScreenW).toInt().coerceIn(50, 100)
                            prefs.overlayHeightDp = pxToDp(params.height).coerceIn(80, 320)
                            prefs.overlayX = params.x
                        }
                        scheduleAutoHide()
                        true
                    }
                    else -> false
                }
            }

            rootView = view
            layoutParams = params
            controlsVisible = false
            hasErrorStatus = false
            overlayHeader?.visibility = View.GONE
            btnResize?.visibility = View.GONE
            applyAppearance()
            try {
                windowManager.addView(view, params)
            } catch (_: Exception) {
                rootView = null
                layoutParams = null
            }
        }
    }

    private fun setControlsVisible(visible: Boolean) {
        controlsVisible = visible
        mainHandler.removeCallbacks(hideControlsRunnable)
        if (visible) {
            overlayHeader?.visibility = View.VISIBLE
            btnResize?.visibility = View.VISIBLE
            scheduleAutoHide()
        } else {
            btnResize?.visibility = View.GONE
            if (hasErrorStatus) {
                overlayHeader?.visibility = View.VISIBLE
            } else {
                overlayHeader?.visibility = View.GONE
            }
        }
    }

    private fun scheduleAutoHide() {
        mainHandler.removeCallbacks(hideControlsRunnable)
        mainHandler.postDelayed(hideControlsRunnable, 4000L)
    }

    fun applyAppearance() {
        mainHandler.post {
            val view = rootView ?: return@post
            val params = layoutParams

            if (params != null) {
                val screenWidth = context.resources.displayMetrics.widthPixels
                val targetWidth = computeWidthPx(screenWidth)
                val targetHeight = computeHeightPx()
                params.width = targetWidth
                params.height = targetHeight
                params.x = params.x.coerceIn(0, (screenWidth - targetWidth).coerceAtLeast(0))
                if (prefs.overlayHeightDp <= 0) {
                    tvTranslated?.maxLines = 3
                    tvOriginal?.maxLines = 2
                } else {
                    tvTranslated?.maxLines = 10
                    tvOriginal?.maxLines = 4
                }
                try {
                    if (view.windowToken != null) {
                        windowManager.updateViewLayout(view, params)
                    }
                } catch (_: Exception) {}
            }

            val noBg = prefs.bgColorHex == Prefs.BG_NONE || prefs.bgAlphaPct <= 0
            if (noBg) {
                view.background = null
                val shadowColor = Color.argb(235, 0, 0, 0)
                tvTranslated?.setShadowLayer(6f, 0f, 2f, shadowColor)
                tvOriginal?.setShadowLayer(5f, 0f, 1.5f, shadowColor)
                tvStatus?.setShadowLayer(4f, 0f, 1f, shadowColor)
            } else {
                val baseBg = parseColorSafe(prefs.bgColorHex, Color.rgb(15, 23, 42))
                val alphaInt = ((prefs.bgAlphaPct.coerceIn(0, 100) / 100f) * 255).toInt()
                val isLightBg = isColorLight(baseBg)
                val bg = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_DIP, 14f, context.resources.displayMetrics
                    )
                    setColor(Color.argb(alphaInt, Color.red(baseBg), Color.green(baseBg), Color.blue(baseBg)))
                    val strokeColor = if (isLightBg) {
                        Color.argb(55, 0, 0, 0)
                    } else {
                        Color.argb(65, 255, 255, 255)
                    }
                    setStroke(1, strokeColor)
                }
                view.background = bg
                if (isLightBg) {
                    tvTranslated?.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
                    tvOriginal?.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
                    tvStatus?.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
                } else {
                    val lightShadow = Color.argb(120, 0, 0, 0)
                    tvTranslated?.setShadowLayer(2f, 0f, 1f, lightShadow)
                    tvOriginal?.setShadowLayer(2f, 0f, 1f, lightShadow)
                    tvStatus?.setShadowLayer(2f, 0f, 1f, lightShadow)
                }
            }

            val textColor = parseColorSafe(prefs.textColorHex, Color.WHITE)
            val origColor = Color.argb(205, Color.red(textColor), Color.green(textColor), Color.blue(textColor))
            tvTranslated?.setTextColor(textColor)
            tvOriginal?.setTextColor(origColor)

            val translatedSp = prefs.fontSizeSp.toFloat()
            val originalSp = (translatedSp - 3f).coerceAtLeast(11f)
            tvTranslated?.setTextSize(TypedValue.COMPLEX_UNIT_SP, translatedSp)
            tvOriginal?.setTextSize(TypedValue.COMPLEX_UNIT_SP, originalSp)
            tvOriginal?.visibility = if (prefs.showOriginal && !tvOriginal?.text.isNullOrBlank()) {
                View.VISIBLE
            } else {
                View.GONE
            }
        }
    }

    fun updateStatus(statusText: String, isError: Boolean = false) {
        mainHandler.post {
            if (isError && statusText.isNotBlank()) {
                hasErrorStatus = true
                tvStatus?.text = statusText
                overlayHeader?.visibility = View.VISIBLE
            } else {
                hasErrorStatus = false
                tvStatus?.text = ""
                if (!controlsVisible) {
                    overlayHeader?.visibility = View.GONE
                    btnResize?.visibility = View.GONE
                }
            }
        }
    }

    fun updateCaption(original: String, translated: String) {
        mainHandler.post {
            val origClean = original.trim()
            val transClean = translated.trim()
            tvOriginal?.text = origClean
            tvOriginal?.visibility = if (prefs.showOriginal && origClean.isNotEmpty()) {
                View.VISIBLE
            } else {
                View.GONE
            }
            if (transClean.isNotEmpty()) {
                tvTranslated?.text = transClean
                if (hasErrorStatus) {
                    hasErrorStatus = false
                    tvStatus?.text = ""
                    if (!controlsVisible) {
                        overlayHeader?.visibility = View.GONE
                        btnResize?.visibility = View.GONE
                    }
                }
            }
        }
    }

    fun dismiss() {
        mainHandler.post {
            mainHandler.removeCallbacks(hideControlsRunnable)
            val view = rootView ?: return@post
            try {
                windowManager.removeView(view)
            } catch (_: Exception) {}
            rootView = null
            layoutParams = null
            overlayHeader = null
            btnResize = null
            tvStatus = null
            tvOriginal = null
            tvTranslated = null
            controlsVisible = false
            hasErrorStatus = false
        }
    }

    private fun computeWidthPx(screenWidth: Int): Int {
        return (screenWidth * (prefs.overlayWidthPct.coerceIn(50, 100) / 100f))
            .toInt()
            .coerceAtLeast(dpToPx(180))
    }

    private fun computeHeightPx(): Int {
        return if (prefs.overlayHeightDp <= 0) {
            WindowManager.LayoutParams.WRAP_CONTENT
        } else {
            dpToPx(prefs.overlayHeightDp.coerceIn(80, 320))
        }
    }

    private fun dpToPx(dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, dp.toFloat(), context.resources.displayMetrics
        ).toInt()
    }

    private fun pxToDp(px: Int): Int {
        val density = context.resources.displayMetrics.density.coerceAtLeast(0.5f)
        return (px / density).toInt()
    }

    private fun parseColorSafe(hex: String, fallback: Int): Int {
        return try {
            Color.parseColor(hex)
        } catch (_: Exception) {
            fallback
        }
    }

    private fun isColorLight(color: Int): Boolean {
        val luminance = (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) / 255.0
        return luminance > 0.65
    }
}
