#!/usr/bin/env bash
# ============================================================================
# MinIO 初始化：桶、CORS、tmp/ 生命周期（上传链路 tmp/ 转正的兜底）
# ----------------------------------------------------------------------------
# 用法（需要 mc 客户端，或 docker run --rm 的 minio/mc）：
#   MINIO_ALIAS=weave MINIO_ENDPOINT=http://127.0.0.1:9000 \
#   MINIO_ACCESS_KEY=... MINIO_SECRET_KEY=... MINIO_BUCKET=weave \
#   CORS_ORIGIN=http://localhost:5173 ./minio-init.sh
#
# 每次执行都是幂等的：已有桶/规则/配置会覆盖为脚本里的值。
# ============================================================================
set -euo pipefail

ALIAS="${MINIO_ALIAS:-weave}"
ENDPOINT="${MINIO_ENDPOINT:-http://127.0.0.1:9000}"
ACCESS_KEY="${MINIO_ACCESS_KEY:?需要 MINIO_ACCESS_KEY}"
SECRET_KEY="${MINIO_SECRET_KEY:?需要 MINIO_SECRET_KEY}"
BUCKET="${MINIO_BUCKET:-weave}"
CORS_ORIGIN="${CORS_ORIGIN:-http://localhost:5173}"
# tmp/ 下未转正对象的保留天数。MinIO 的 ILM 到期参数是天级，写不出"N 小时"。
TMP_EXPIRE_DAYS="${TMP_EXPIRE_DAYS:-1}"

echo "==> 配置 mc alias: ${ALIAS} -> ${ENDPOINT}"
mc alias set "${ALIAS}" "${ENDPOINT}" "${ACCESS_KEY}" "${SECRET_KEY}" >/dev/null

echo "==> 确保桶存在: ${BUCKET}"
mc mb --ignore-existing "${ALIAS}/${BUCKET}" >/dev/null

echo "==> 设置匿名读（与现有部署一致：读 URL 走预签名，桶本身不公开）"
mc anonymous set none "${ALIAS}/${BUCKET}" >/dev/null || true

echo "==> CORS：允许浏览器直传（PUT/GET/HEAD）并暴露 ETag（分片上传需要）"
cat > /tmp/weave-cors.json <<EOF
{
  "CORSRules": [
    {
      "AllowedOrigins": ["${CORS_ORIGIN}"],
      "AllowedMethods": ["GET", "PUT", "POST", "HEAD"],
      "AllowedHeaders": ["*"],
      "ExposeHeaders": ["ETag"],
      "MaxAgeSeconds": 3000
    }
  ]
}
EOF
mc cors set "${ALIAS}/${BUCKET}" /tmp/weave-cors.json >/dev/null

echo "==> 生命周期：tmp/ 下超过 ${TMP_EXPIRE_DAYS} 天未转正的对象自动删除"
# 先移除可能存在的同名规则，再新增，保证幂等
mc ilm rule rm --id "tmp-cleanup" "${ALIAS}/${BUCKET}" >/dev/null 2>&1 || true
mc ilm rule add --id "tmp-cleanup" --prefix "tmp/" \
    --expire-days "${TMP_EXPIRE_DAYS}" "${ALIAS}/${BUCKET}" >/dev/null

echo "==> 当前生命周期规则"
mc ilm rule ls "${ALIAS}/${BUCKET}"

echo
echo "完成。注意："
echo "  1) 未完成的【分片上传】不会命中 tmp/ 对象过期规则，需另配未完成分片清理（见 docs/upload-tmp-promotion.md）。"
echo "  2) 桶生命周期是异步扫描，到期后不会立刻删除，保留期只用于兜底，不是精确 TTL。"
