package com.example.zer0

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Custom animated Apple Siri-style glowing orb view that reacts smoothly
 * to real-time microphone audio amplitude and assistant state without
 * per-frame allocations in onDraw.
 */
class SiriOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class State {
        IDLE,
        LISTENING,
        SPEAKING
    }

    private var state: State = State.LISTENING
    private var targetLevel = 0.15f
    private var currentLevel = 0.15f
    private var phase = 0f

    private val outerGlowShader = RadialGradient(
        0f, 0f, 1f,
        intArrayOf(
            Color.argb(130, 108, 92, 231),
            Color.argb(70, 0, 210, 255),
            Color.TRANSPARENT
        ),
        floatArrayOf(0.2f, 0.65f, 1f),
        Shader.TileMode.CLAMP
    )

    private val coreShader = RadialGradient(
        0f, 0f, 1f,
        intArrayOf(
            Color.argb(245, 255, 255, 255),
            Color.argb(190, 165, 243, 252),
            Color.TRANSPARENT
        ),
        floatArrayOf(0f, 0.55f, 1f),
        Shader.TileMode.CLAMP
    )

    private val outerMatrix = Matrix()
    private val coreMatrix = Matrix()

    private val outerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = outerGlowShader
        maskFilter = BlurMaskFilter(28f, BlurMaskFilter.Blur.NORMAL)
    }

    private val blobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        maskFilter = BlurMaskFilter(12f, BlurMaskFilter.Blur.NORMAL)
    }

    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = coreShader
    }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.argb(110, 255, 255, 255)
    }

    private val blobColors = intArrayOf(
        Color.argb(190, 0, 210, 255),   // Cyan
        Color.argb(180, 142, 45, 226),  // Violet
        Color.argb(175, 255, 42, 133),  // Magenta
        Color.argb(170, 0, 245, 160)    // Mint
    )

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    fun setAudioLevel(level: Float) {
        targetLevel = level.coerceIn(0.05f, 1.0f)
    }

    fun setOrbState(newState: State) {
        state = newState
        if (newState == State.IDLE) {
            targetLevel = 0.1f
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val maxR = min(cx, cy) * 0.85f
        if (maxR <= 0f) return

        currentLevel += (targetLevel - currentLevel) * 0.22f
        val speed = when (state) {
            State.IDLE -> 0.03f
            State.LISTENING -> 0.06f + currentLevel * 0.12f
            State.SPEAKING -> 0.10f + currentLevel * 0.10f
        }
        phase += speed
        if (phase > (PI * 200).toFloat()) phase = 0f

        val pulseScale = when (state) {
            State.IDLE -> 0.58f + 0.04f * sin(phase)
            State.LISTENING -> 0.65f + currentLevel * 0.30f
            State.SPEAKING -> 0.72f + 0.15f * sin(phase * 1.5f) + currentLevel * 0.15f
        }
        val baseR = maxR * pulseScale

        // 1. Ambient outer halo
        val outerR = baseR * 1.35f
        outerMatrix.setScale(outerR, outerR)
        outerMatrix.postTranslate(cx, cy)
        outerGlowShader.setLocalMatrix(outerMatrix)
        canvas.drawCircle(cx, cy, outerR, outerGlowPaint)

        // 2. Rotating overlapping color lobes (Siri liquid effect)
        for (i in blobColors.indices) {
            val angle = phase + (i * (PI.toFloat() / 2f))
            val orbit = baseR * (0.16f + currentLevel * 0.14f)
            val bx = cx + cos(angle) * orbit
            val by = cy + sin(angle * 1.15f) * orbit
            val br = baseR * (0.68f + 0.10f * sin(phase * 1.7f + i))

            blobPaint.color = blobColors[i]
            canvas.drawCircle(bx, by, br, blobPaint)
        }

        // 3. Bright luminous inner core
        val coreR = baseR * 0.6f
        coreMatrix.setScale(coreR, coreR)
        coreMatrix.postTranslate(cx, cy)
        coreShader.setLocalMatrix(coreMatrix)
        canvas.drawCircle(cx, cy, coreR, corePaint)

        // 4. Subtle crisp Siri edge ring
        canvas.drawCircle(cx, cy, baseR * 0.92f, ringPaint)

        postInvalidateOnAnimation()
    }
}
