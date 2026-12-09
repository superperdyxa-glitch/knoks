package com.securevault.app.util

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt

/**
 * Настройки биометрического диалога.
 *
 * Сочетание BIOMETRIC_STRONG | DEVICE_CREDENTIAL поддержано не на всех
 * прошивках вместе с CryptoObject, поэтому есть запасной вариант
 * только с биометрией.
 */
object Biometrics {

    private fun primaryAuthenticators(): Int =
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL

    fun canAuthenticate(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(primaryAuthenticators()) ==
            BiometricManager.BIOMETRIC_SUCCESS

    fun promptInfo(context: Context, title: Int, subtitle: Int): BiometricPrompt.PromptInfo =
        BiometricPrompt.PromptInfo.Builder()
            .setTitle(context.getString(title))
            .setSubtitle(context.getString(subtitle))
            .setAllowedAuthenticators(primaryAuthenticators())
            .build()

    fun fallbackPromptInfo(context: Context, title: Int, subtitle: Int): BiometricPrompt.PromptInfo =
        BiometricPrompt.PromptInfo.Builder()
            .setTitle(context.getString(title))
            .setSubtitle(context.getString(subtitle))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setConfirmationRequired(false)
            .build()
}
