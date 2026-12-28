package com.securevault.app.util

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.view.View
import android.view.animation.OvershootInterpolator
import androidx.recyclerview.widget.RecyclerView

/**
 * Небольшие анимации интерфейса: появление списков и «встряска»
 * при неверном PIN. Без сторонних библиотек.
 */
object Animations {

    /** Мягкое всплытие элементов списка с задержкой (каскад). */
    fun staggerEntrance(recyclerView: RecyclerView, stepMs: Long = 45L) {
        recyclerView.post {
            val density = recyclerView.resources.displayMetrics.density
            for (i in 0 until recyclerView.childCount.coerceAtMost(12)) {
                val child = recyclerView.getChildAt(i)
                child.alpha = 0f
                child.translationY = 16f * density
                child.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(stepMs * i)
                    .setDuration(220L)
                    .setInterpolator(OvershootInterpolator(0.9f))
                    .start()
            }
        }
    }

    /** «Встряска» поля — классическая обратная связь при неверном вводе. */
    fun shake(view: View) {
        val amplitude = 10f * view.resources.displayMetrics.density
        ObjectAnimator.ofPropertyValuesHolder(
            view,
            PropertyValuesHolder.ofFloat(
                View.TRANSLATION_X,
                0f, amplitude, -amplitude, amplitude * 0.6f, -amplitude * 0.6f, 0f
            )
        ).apply {
            duration = 420L
            start()
        }
    }
}
