package com.securevault.app.profile

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.BroadcastReceiver
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.UserManager
import android.util.Log

/**
 * Родительская часть клонирования приложений в контейнер.
 *
 * Межпрофильная доставка работает через штатный механизм Android Enterprise:
 * Profile Owner (см. [AdminReceiver]) регистрирует cross-profile intent filter,
 * после чего неявный intent из основного профиля разрешается в рабочий профиль.
 */
object AppCloner {

    /** Приложения основного профиля, доступные для клонирования. */
    fun listInstalledApps(context: Context): List<InstalledApp> {
        val pm = context.packageManager
        val launchIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

        return pm.queryIntentActivities(launchIntent, 0)
            .asSequence()
            .mapNotNull { it.activityInfo?.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != context.packageName }
            .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
            .mapNotNull { info ->
                val paths = buildList {
                    info.publicSourceDir?.let { add(it) }
                    info.splitSourceDirs?.forEach { split -> add(split) }
                }
                if (paths.isEmpty()) return@mapNotNull null

                InstalledApp(
                    label = pm.getApplicationLabel(info).toString(),
                    packageName = info.packageName,
                    icon = runCatching { pm.getApplicationIcon(info) }.getOrNull(),
                    apkPaths = paths.toTypedArray()
                )
            }
            .sortedBy { it.label.lowercase() }
            .toList()
    }

    /** Отправляет приложение в контейнер. */
    fun sendToContainer(context: Context, app: InstalledApp): Boolean {
        val intent = Intent(ProfileInstallActivity.ACTION).apply {
            putExtra(ProfileInstallActivity.EXTRA_APK_PATHS, app.apkPaths)
            putExtra(ProfileInstallActivity.EXTRA_LABEL, app.label)
            putExtra(ProfileInstallActivity.EXTRA_PACKAGE_NAME, app.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        Log.i(TAG, "sendToContainer: pkg=${app.packageName} action=${intent.action} apkPaths=${app.apkPaths.size}")

        // Диагностика разрешения intent. В СВОЁМ профиле приёмник отключён
        // (см. SecureVaultApp), поэтому локальных совпадений быть не должно:
        // разрешение должно прийти ТОЛЬКО через cross-profile фильтр.
        // localMatches>0 — отключение приёмника не сработало и intent
        // уйдёт в свой профиль, а не в папку.
        val pm = context.packageManager
        val local = runCatching {
            pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        }.getOrDefault(emptyList())
        Log.i(
            TAG,
            "sendToContainer: localMatches=${local.size}" +
                (local.firstOrNull()?.activityInfo?.name?.let { " first=$it" } ?: "")
        )

        // 0=default, 1=enabled, 2=disabled. В основном профиле ожидается 2.
        val enabledState = runCatching {
            pm.getComponentEnabledSetting(ComponentName(context, ProfileInstallActivity::class.java))
        }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        Log.i(TAG, "sendToContainer: receiverEnabledState=$enabledState (0=default 1=enabled 2=disabled)")

        return runCatching {
            context.startActivity(intent)
            Log.i(TAG, "sendToContainer: startActivity ok for ${app.packageName}")
            true
        }.getOrElse {
            // Раньше исключение глоталось без вывода — точная причина отказа
            // была неизвестна. ActivityNotFoundException — intent не разрешён
            // ни локально, ни через cross-profile фильтр. SecurityException —
            // профиль/фильтр есть, но доступ запрещён.
            Log.w(TAG, "sendToContainer: startActivity FAILED for ${app.packageName}", it)
            false
        }
    }

    /**
     * Удаляет приложение из контейнера (копию в рабочем профиле).
     *
     * Идёт тем же маршрутом, что и установка: неявный intent через
     * cross-profile фильтр, обработчик внутри папки. Данные копии стираются
     * системой при удалении пакета.
     */
    fun sendRemovalToContainer(context: Context, packageName: String, label: String): Boolean {
        val intent = Intent(ProfileInstallActivity.ACTION_REMOVE).apply {
            putExtra(ProfileInstallActivity.EXTRA_REMOVE_PACKAGE, packageName)
            putExtra(ProfileInstallActivity.EXTRA_LABEL, label)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        Log.i(TAG, "sendRemovalToContainer: pkg=$packageName")
        return runCatching {
            context.startActivity(intent)
            Log.i(TAG, "sendRemovalToContainer: startActivity ok for $packageName")
            true
        }.getOrElse {
            Log.w(TAG, "sendRemovalToContainer: startActivity FAILED for $packageName", it)
            false
        }
    }

    /**
     * Посылает контейнеру операцию (заморозка/разморозка) — работает только
     * если intent разрешается межпрофильно (см. registerCrossProfileFilters).
     */
    fun sendContainerOp(context: Context, action: String): Boolean {
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        Log.i(TAG, "sendContainerOp: action=$action")
        return runCatching {
            context.startActivity(intent)
            Log.i(TAG, "sendContainerOp: startActivity ok for $action")
            true
        }.getOrElse {
            Log.w(TAG, "sendContainerOp FAILED for $action", it)
            false
        }
    }

    /**
     * Запуск приложения контейнера: разморозка + запуск внутри профиля.
     * Иконка приложения не появляется в лаунчере — системная папка
     * рабочего профиля не создаётся.
     */
    fun sendContainerLaunch(context: Context, packageName: String, label: String): Boolean {
        val intent = Intent(FreezeActivity.ACTION_LAUNCH_APP).apply {
            putExtra(FreezeActivity.EXTRA_LAUNCH_PACKAGE, packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        Log.i(TAG, "sendContainerLaunch: pkg=$packageName ($label)")
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrElse {
            Log.w(TAG, "sendContainerLaunch FAILED for $packageName", it)
            false
        }
    }

    /**
     * Передаёт расшифрованный файл в контейнер: URI из FileProvider с грантом
     * чтения уходит межпрофильным intent'ом, приёмник в контейнере сохраняет
     * файл в «Загрузки» рабочего профиля — там его видно файловым менеджерам.
     */
    fun sendUriToContainer(context: Context, uri: Uri, name: String): Boolean {
        val intent = Intent(FreezeActivity.ACTION_SAVE_URI).apply {
            setDataAndType(uri, context.contentResolver.getType(uri) ?: "application/octet-stream")
            putExtra(FreezeActivity.EXTRA_SAVE_NAME, name)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        Log.i(TAG, "sendUriToContainer: name=$name")
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrElse {
            Log.w(TAG, "sendUriToContainer FAILED for $name", it)
            false
        }
    }

    /**
     * Регистрирует межпрофильные фильтры. Вызывается из [AdminReceiver]
     * при создании контейнера и из MainActivity при запуске внутри контейнера —
     * второе нужно для профилей, созданных до появления этой функции.
     */
    fun registerCrossProfileFilters(context: Context) {
        val dpm = context.getSystemService(android.app.admin.DevicePolicyManager::class.java)
        val admin = ComponentName(context, AdminReceiver::class.java)

        val okFilter = runCatching {
            // Очистка перед добавлением: addCrossProfileIntentFilter только
            // добавляет, и копии копились при каждом обновлении APK.
            dpm.clearCrossProfileIntentFilters(admin)

            // Эксперимент: фильтр в ОБЕ стороны (семантика направления
            // FLAG_*_CAN_ACCESS_* проверялась на TECNO) + CATEGORY_DEFAULT.
            // Оба действия (установка и удаление) — в одном фильтре.
            val installFilter = IntentFilter().apply {
                addAction(ProfileInstallActivity.ACTION)
                addAction(ProfileInstallActivity.ACTION_REMOVE)
                addAction(FreezeActivity.ACTION_FREEZE)
                addAction(FreezeActivity.ACTION_UNFREEZE)
                addAction(FreezeActivity.ACTION_LAUNCH_APP)
                addCategory(Intent.CATEGORY_DEFAULT)
            }
            dpm.addCrossProfileIntentFilter(
                admin,
                installFilter,
                android.app.admin.DevicePolicyManager.FLAG_PARENT_CAN_ACCESS_MANAGED or
                    android.app.admin.DevicePolicyManager.FLAG_MANAGED_CAN_ACCESS_PARENT
            )

            // Передача файла: отдельный фильтр с типами данных — intent с
            // data-URI не матчится с фильтром без <data>/<dataType>.
            val fileFilter = IntentFilter(FreezeActivity.ACTION_SAVE_URI).apply {
                addDataType("*/*")
                addCategory(Intent.CATEGORY_DEFAULT)
            }
            dpm.addCrossProfileIntentFilter(
                admin,
                fileFilter,
                android.app.admin.DevicePolicyManager.FLAG_PARENT_CAN_ACCESS_MANAGED or
                    android.app.admin.DevicePolicyManager.FLAG_MANAGED_CAN_ACCESS_PARENT
            )
            true
        }.getOrElse {
            Log.w(TAG, "addCrossProfileIntentFilter(INSTALL) failed: ${it.message}", it)
            false
        }

        runCatching {
            val sendFilter = IntentFilter(Intent.ACTION_SEND).apply {
                addDataType("*/*")
                addCategory(Intent.CATEGORY_DEFAULT)
            }
            dpm.addCrossProfileIntentFilter(
                admin,
                sendFilter,
                android.app.admin.DevicePolicyManager.FLAG_PARENT_CAN_ACCESS_MANAGED or
                    android.app.admin.DevicePolicyManager.FLAG_MANAGED_CAN_ACCESS_PARENT
            )
        }

        val okPackages = runCatching {
            dpm.setCrossProfilePackages(admin, setOf(context.packageName))
            true
        }.getOrElse {
            Log.w(TAG, "setCrossProfilePackages failed: ${it.message}")
            false
        }

        // Снятие запрета на установку. На части прошивок на папку по умолчанию
        // вешается no_install_unknown_sources, и Android отвечает
        // «Заблокировано правилами организации» на любую установку.
        // Снять его вправе только администратор папки — то есть мы.
        val okRestriction = runCatching {
            dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)
            val stillBlocked = runCatching {
                userManager(context).hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)
            }.getOrDefault(false)
            !stillBlocked
        }.getOrElse {
            Log.w(TAG, "clearUserRestriction failed: ${it.message}")
            false
        }

        Log.i(TAG, "cross-profile filters: intent=$okFilter packages=$okPackages installAllowed=$okRestriction")
    }

    private fun userManager(context: Context): UserManager =
        context.getSystemService(UserManager::class.java)

    /** true, если код выполняется внутри контейнера. */
    fun isInsideContainer(context: Context): Boolean {
        val um = context.getSystemService(UserManager::class.java)
        return runCatching { um.isManagedProfile }.getOrDefault(false)
    }
}

/**
 * Самовосстановление межпрофильных фильтров.
 *
 * Android рассылает ACTION_MY_PACKAGE_REPLACED каждому пользователю, где
 * установлено приложение. Значит, при обновлении APK этот код запускается
 * и внутри контейнера, и регистрирует фильтры без каких-либо действий
 * пользователя — в том числе для профилей, созданных раньше появления
 * функции клонирования.
 */
class PackageReplacedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        Log.i(TAG, "MY_PACKAGE_REPLACED, insideContainer=${AppCloner.isInsideContainer(context)}")
        if (!AppCloner.isInsideContainer(context)) return

        runCatching { AppCloner.registerCrossProfileFilters(context) }
            .onFailure { Log.w(TAG, "registerCrossProfileFilters (self-heal) failed", it) }
    }
}

private const val TAG = "SecureVaultClone"
