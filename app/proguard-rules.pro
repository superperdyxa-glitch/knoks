# Правила R8 для SecureVault.
# Стандартные правила AGP уже добавляются автоматически.

-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses

# DeviceAdminReceiver обязан быть видимым для системы
-keep class com.securevault.app.profile.AdminReceiver { *; }

# Используем reflection-free код, поэтому ничего больше не требуется.
