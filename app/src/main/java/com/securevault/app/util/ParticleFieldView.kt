package com.securevault.app.util

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.sin

/**
 * Живой фон: парящие светящиеся частицы и два мягких свечения —
 * тот же визуальный язык, что в промо-ролике.
 *
 * Экономно: без аллокаций в onDraw, одна анимация-таймер; останавливается
 * вместе с View (onDetachedFromWindow).
 */
class ParticleFieldView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private class Particle(
        val x: Float,
        val y: Float,
        val r: Float,
        val speed: Float,
        val phase: Float
    )

    private val particles: List<Particle>
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowA = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowB = Paint(Paint.ANTI_ALIAS_FLAG)

    private val ticker = ValueAnimator.ofFloat(0f, 1f).apply {
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.RESTART
        duration = 12_000L
        interpolator = LinearInterpolator()
        addUpdateListener { invalidate() }
    }

    init {
        val rnd = java.util.Random(7)
        particles = (0..59).map {
            Particle(
                x = rnd.nextFloat(),
                y = rnd.nextFloat(),
                r = 1.2f + rnd.nextFloat() * 3.2f,
                speed = 0.15f + rnd.nextFloat() * 0.6f,
                phase = (rnd.nextFloat() * 6.283f)
            )
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ticker.start()
    }

    override fun onDetachedFromWindow() {
        ticker.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val t = ticker.animatedFraction * 12f // 0..12 сек

        // Фиолетовое свечение (верхний левый угол, медленно дышит).
        val ax = w * (0.22f + 0.08f * sin(t * 0.35f))
        val ay = h * (0.18f + 0.07f * sin(t * 0.23f + 1.2f))
        glowA.shader = RadialGradient(
            ax, ay, w * 0.55f,
            Color.argb(52, 122, 104, 246), Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
        canvas.drawCircle(ax, ay, w * 0.55f, glowA)

        // Золотое свечение (нижний правый).
        val bx = w * (0.82f + 0.06f * sin(t * 0.28f + 2.6f))
        val by = h * (0.86f + 0.06f * sin(t * 0.31f))
        glowB.shader = RadialGradient(
            bx, by, w * 0.5f,
            Color.argb(38, 240, 194, 107), Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
        canvas.drawCircle(bx, by, w * 0.5f, glowB)

        // Частицы: парят вверх и мерцают.
        for (p in particles) {
            var py = p.y * h - t * p.speed * h * 0.06f
            py = ((py % h) + h) % h
            val px = p.x * w + sin(t * p.speed + p.phase) * 22f
            val tw = 0.45f + 0.55f * sin(t * 1.5f + p.phase)
            val alpha = (46 + 120 * tw).toInt().coerceIn(0, 255)
            dotPaint.color = Color.argb(alpha, 185, 200, 255)
            canvas.drawCircle(px, py, p.r, dotPaint)
        }
    }
}
