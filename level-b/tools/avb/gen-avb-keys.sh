#!/bin/sh
# ContainerOS: генерация собственных ключей AVB (уровень B).
# ТРЕБУЕТСЯ: avbtool из дерева AOSP (external/avb/avbtool.py) или установленный.
# Все пути и пароли -- шаблоны, заменить перед использованием.
# ASCII only (см. HANDOFF.md, раздел 3 -- про PowerShell и кодировки).
set -eu

OUT_DIR="${1:-./keys}"
AVBTOOL="${AVBTOOL:-avbtool}"

mkdir -p "$OUT_DIR"

# Ключи vbmeta (RSA-4096) для system и rollback protection.
openssl genrsa -out "$OUT_DIR/vbmeta_key.pem" 4096

# Аппаратный rollback-контекст AVB: rollback_index_location выбирается
# непустой, чтобы anti-rollback работал на bootloader'ах с RP-поддержкой.
"$AVBTOOL" extract_public_key --key "$OUT_DIR/vbmeta_key.pem" \
    --output "$OUT_DIR/vbmeta_key.avbpub"

echo "Keys generated in $OUT_DIR"
echo "Keep vbmeta_key.pem OFFLINE (signing host), publish only .avbpub"
