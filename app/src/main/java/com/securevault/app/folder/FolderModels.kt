package com.securevault.app.folder

import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Drawable
import android.os.UserHandle

/**
 * Приложение внутри защищённой папки.
 * Живёт в отдельном пользовательском пространстве, поэтому у него свои
 * аккаунт, данные и переписка — никакой связи с копией снаружи.
 */
data class FolderApp(
    val label: String,
    val packageName: String,
    val icon: Drawable?,
    val componentName: ComponentName,
    val user: UserHandle
)

/** Отображаемое состояние папки — то, что видит пользователь. */
enum class FolderState {
    /** Контейнер ещё не создан: одна кнопка «Создать папку». */
    NEEDS_CONTAINER,

    /** Нет разрешения на установку: одна кнопка «Разрешить». */
    NEEDS_INSTALL_PERMISSION,

    /**
     * Папку приостановила система, и приложение само её разбудить не может —
     * на части прошивок это разрешение выдаётся только системным настройкам.
     */
    NEEDS_START,

    /** Всё готово: сетка приложений и «+». */
    READY
}
