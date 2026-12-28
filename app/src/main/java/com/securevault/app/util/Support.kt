package com.securevault.app.util

/**
 * Реквизиты поддержки разработчика.
 *
 * Заполняются перед релизом: пустые строки означают «реквизитов ещё нет»,
 * и экран поддержки показывает честную заглушку. Все значения — только здесь.
 */
object Support {

    /** Номер карты для перевода (в любом формате, показывается как есть). */
    const val CARD_NUMBER = ""

    /** Имя держателя карты (латиницей, как на карте). */
    const val CARD_HOLDER = ""

    /** Страница поддержки (DonationAlerts, Boosty и т.п.). */
    const val DONATION_URL = ""

    val hasCard: Boolean get() = CARD_NUMBER.isNotBlank()
    val hasLink: Boolean get() = DONATION_URL.isNotBlank()
    val hasAny: Boolean get() = hasCard || hasLink
}
