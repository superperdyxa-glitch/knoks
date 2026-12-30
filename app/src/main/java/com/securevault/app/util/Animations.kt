package com.securevault.app.util

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.recyclerview.widget.RecyclerView

/**
 * Анимации интерфейса: каскадные появления, отклик на нажатие,
 * «встряска» при ошибке. Без сторонних библиотек.
 */
object Animations {

    /** Каскадное появление элементов списка: всплытие с масштабом. */
    fun staggerEntrance(recyclerView: RecyclerView, stepMs: Long = 45L) {
        recyclerView.post {
            val density = recyclerView.resources.displayMetrics.density
            for (i in 0 until recyclerView.childCount.coerceAtMost(12)) {
                val child = recyclerView.getChildAt(i)
                child.alpha = 0f
                child.translationY = 22f * density
                child.scaleX = 0.92f
                child.scaleY = 0.92f
                child.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setStartDelay(stepMs * i)
                    .setDuration(300L)
                    .setInterpolator(OvershootInterpolator(0.9f))
                    .start()
            }
        }
    }

    /** Каскадное появление детей обычного контейнера (карточки хаба, настройки). */
    fun staggerChildren(container: ViewGroup, stepMs: Long = 60L) {
        container.post {
            val density = container.resources.displayMetrics.density
            for (i in 0 until container.childCount.coerceAtMost(12)) {
                val child = container.getChildAt(i)
                child.alpha = 0f
                child.translationY = 26f * density
                child.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(stepMs * i)
                    .setDuration(320L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
        }
    }

    /** Мягкое сжатие при касании: кнопки и карточки «откликаются». */
    @SuppressLint("ClickableViewAccessibility")
    fun pressFeedback(vararg views: View) {
        views.forEach { v ->
            v.setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN ->
                        view.animate().scaleX(0.95f).scaleY(0.95f).setDuration(90).start()
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        view.animate().scaleX(1f).scaleY(1f).setDuration(150).start()
                }
                false // событие не съедается: клики работают как обычно
            }
        }
    }

    /** «Встряска» поля — обратная связь при неверном вводе. */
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

    /** Импульс «успех»: золотая кнопка коротко пульсирует перед закрытием. */
    fun successPulse(view: View, endAction: () -> Unit = {}) {
        ValueAnimator.ofFloat(1f, 1.08f, 1f).apply {
            duration = 320L
            addUpdateListener { anim ->
                val s = anim.animatedValue as Float
                view.scaleX = s
                view.scaleY = s
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) = endAction()
            })
            start()
        }
    }
}
