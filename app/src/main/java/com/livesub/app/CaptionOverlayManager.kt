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
import android.view.WindowManager
import android.widget.TextView

class CaptionOverlayManager(
    private val context: Context,
    private val prefs: Prefs,
    private val onCloseRequested: () -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var rootView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var tvStatus: TextView? = null
    private var tvOriginal: TextView? = null
    private var tvTranslated: TextView? = null

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    fun show() {
        mainHandler.post {
            if (rootView != null) {
                applyAppearance()
                return@post
            }

            val view = LayoutInflater.from(context).inflate(R.layout.overlay_caption, null)
            tvStatus = view.findViewById(R.id.tvOverlayStatus)
            tvOriginal = view.findViewById(R.id.tvOriginalText)
            tvTranslated = view.findViewById(R.id.tvTranslatedText)
            val btnToggleOrig = view.findViewById<TextView>(R.id.btnOverlayToggleOrig)
            val btnClose = view.findViewById<TextView>(R.id.btnOverlayClose)

            val screenWidth = context.resources.displayMetrics.widthPixels
            val overlayWidth = (screenWidth * 0.90f).toInt().coerceAtMost(980)

            val params = WindowManager.LayoutParams(
                overlayWidth,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = prefs.overlayX.coerceIn(0, (screenWidth - overlayWidth).coerceAtLeast(0))
                y = prefs.overlayY.coerceAtLeast(40)
            }

            var initialX = 0
            var initialY = 0
            var initialTouchX = 0f
            var initialTouchY = 0f

            view.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = initialX + (event.rawX - initialTouchX).toInt()
                        params.y = (initialY + (event.rawY - initialTouchY).toInt()).coerceAtLeast(0)
                        try {
                            windowManager.updateViewLayout(view, params)
                        } catch (_: Exception) {}
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        prefs.overlayX = params.x
                        prefs.overlayY = params.y
                        true
                    }
                    else -> false
                }
            }

            btnToggleOrig.setOnClickListener {
                prefs.showOriginal = !prefs.showOriginal
                applyAppearance()
            }

            btnClose.setOnClickListener {
                onCloseRequested()
            }

            rootView = view
            layoutParams = params
            applyAppearance()
            try {
                windowManager.addView(view, params)
            } catch (_: Exception) {
                rootView = null
                layoutParams = null
            }
        }
    }

    fun applyAppearance() {
        mainHandler.post {
            val view = rootView ?: return@post
            val alphaInt = ((prefs.bgAlphaPct.coerceIn(20, 95) / 100f) * 255).toInt()
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_DIP, 14f, context.resources.displayMetrics
                )
                setColor(Color.argb(alphaInt, 15, 23, 42))
                setStroke(1, Color.argb(65, 255, 255, 255))
            }
            view.background = bg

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

    fun updateStatus(statusText: String) {
        mainHandler.post {
            tvStatus?.text = "⋮⋮ $statusText"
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
            }
        }
    }

    fun dismiss() {
        mainHandler.post {
            val view = rootView ?: return@post
            try {
                windowManager.removeView(view)
            } catch (_: Exception) {}
            rootView = null
            layoutParams = null
            tvStatus = null
            tvOriginal = null
            tvTranslated = null
        }
    }
}
