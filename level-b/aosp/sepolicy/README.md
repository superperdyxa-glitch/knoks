# ContainerOS: SELinux-фрагменты (уровень B)
#
# Файлы здесь — ФРАГМЕНТЫ для слияния с политикой устройства:
#   BOARD_SEPOLICY_DIRS += device/<vendor>/<device>/sepolicy
# Порядок внедрения и проверка denials: source.android.com/docs/security/features/selinux
#
# Открытый вопрос (см. ARCHITECTURE.md, п. 6): селектор usertype в
# seapp_contexts зависит от ветки. Рабочий минимум — MLS-категории
# per-user (levelFrom=user) уже изолируют пользователей; свой домен
# container_app включается после сверки синтаксиса.

# --------------------------------------------------------------- seapp_contexts
# Вариант A (гарантированно работает, изоляция на уровне категорий):
#
#   user=_app domain=untrusted_app type=app_data_file levelFrom=user
#
# Вариант B (свой домен; требует поддержки usertype-селектора в ветке):
#
#   user=_app seinfo=CONTAINER domain=container_app type=container_app_data_file levelFrom=user
#
# где seinfo=CONTAINER привязывается к типу пользователя через
# SELinuxMMAC / seinfo-маппинг PackageManagerService [сверить].

# --------------------------------------------------------------- container_app.te
# См. отдельный файл container_app.te.

# --------------------------------------------------------------- file_contexts
# Пользовательские каталоги получают метки штатно (vold/installd);
# ручные правила нужны только для служебных путей контейнера:
#
#   /data/system/container(/.*)?    u:object_r:container_data_file:s0
