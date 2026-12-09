#!/bin/sh
# ContainerOS: подпись образов собственным AVB-ключом (уровень B).
# Пример для system.img; остальные разделы -- аналогично chained vbmeta.
# ЗАМЕНИТЬ пути на свои. См. docs/ARCHITECTURE.md, раздел 2.1.
set -eu

AVBTOOL="${AVBTOOL:-avbtool}"
KEY="${1:?usage: sign-vbmeta.sh <vbmeta_key.pem> <system.img> <out vbmeta.img>}"
IMG="${2:?system image required}"
OUT="${3:?output vbmeta image required}"

# Подпись system.img как chained partition с rollback-индексом 1.
"$AVBTOOL" add_hash_footer \
    --image "$IMG" \
    --partition_size $((4 * 1024 * 1024 * 1024)) \
    --partition_name system \
    --rollback_index 1 \
    --key "$KEY" \
    --algorithm SHA256_RSA4096

# Сборка корневого vbmeta.
"$AVBTOOL" make_vbmeta_image \
    --output "$OUT" \
    --key "$KEY" \
    --algorithm SHA256_RSA4096 \
    --rollback_index 1 \
    --include_descriptors_from_image "$IMG"

echo "Signed: $IMG -> $OUT"
echo "Flash:  fastboot flash vbmeta $OUT (bootloader unlocked)"
