#!/usr/bin/env bash
# W2-D2 对象存储冒烟：预签名直传 → HEAD → 下载 → SHA-256 校验 → 异常路径清理。
#
# 用法：
#   ./scripts/object-storage-smoke.sh              # 复用已运行的对象存储（需先导出凭据）
#   ./scripts/object-storage-smoke.sh --compose    # 临时起 MinIO 容器，跑完自动清理
#
# 必需环境变量（--compose 模式会自动生成）：
#   INLOE_OBJECT_STORAGE_ENDPOINT / _ACCESS_KEY / _SECRET_KEY
# 可选：INLOE_OBJECT_STORAGE_BUCKET（默认 inloe-staging）、INLOE_TEST_MINIO_BYTES（默认 2MB）
set -euo pipefail

cd "$(dirname "$0")/.."
MVN="${MVN:-$HOME/tools/apache-maven-3.9.16/bin/mvn}"
[ -x "$MVN" ] || MVN="mvn"
COMPOSE_FILE="../deploy/docker-compose.object-storage.yml"

started_container=""
cleanup() {
  if [ -n "$started_container" ]; then
    docker rm -f "$started_container" >/dev/null 2>&1 || true
  fi
}
trap cleanup EXIT

if [ "${1:-}" = "--compose" ]; then
  : "${MINIO_ROOT_USER:=inloe$(openssl rand -hex 4)}"
  : "${MINIO_ROOT_PASSWORD:=$(openssl rand -base64 24 | tr -d '/+=' | cut -c1-24)}"
  export MINIO_ROOT_USER MINIO_ROOT_PASSWORD
  export MINIO_API_PORT="${MINIO_API_PORT:-9100}"
  export INLOE_OBJECT_STORAGE_ENDPOINT="http://127.0.0.1:${MINIO_API_PORT}"
  export INLOE_OBJECT_STORAGE_ACCESS_KEY="$MINIO_ROOT_USER"
  export INLOE_OBJECT_STORAGE_SECRET_KEY="$MINIO_ROOT_PASSWORD"
  export INLOE_OBJECT_STORAGE_BUCKET="${INLOE_OBJECT_STORAGE_BUCKET:-inloe-staging-smoke}"
  docker compose -f "$COMPOSE_FILE" up -d
  started_container="$(docker compose -f "$COMPOSE_FILE" ps -q minio)"
  echo "[smoke] 等待 MinIO 就绪 ${INLOE_OBJECT_STORAGE_ENDPOINT}"
  for _ in $(seq 1 60); do
    if curl -fsS "${INLOE_OBJECT_STORAGE_ENDPOINT}/minio/health/live" >/dev/null 2>&1; then
      break
    fi
    sleep 1
  done
  curl -fsS "${INLOE_OBJECT_STORAGE_ENDPOINT}/minio/health/live" >/dev/null
fi

: "${INLOE_OBJECT_STORAGE_ENDPOINT:?请设置 INLOE_OBJECT_STORAGE_ENDPOINT 或使用 --compose}"
: "${INLOE_OBJECT_STORAGE_ACCESS_KEY:?请设置 INLOE_OBJECT_STORAGE_ACCESS_KEY 或使用 --compose}"
: "${INLOE_OBJECT_STORAGE_SECRET_KEY:?请设置 INLOE_OBJECT_STORAGE_SECRET_KEY 或使用 --compose}"

export INLOE_TEST_MINIO=1
echo "[smoke] endpoint=${INLOE_OBJECT_STORAGE_ENDPOINT} bucket=${INLOE_OBJECT_STORAGE_BUCKET:-inloe-staging}"
"$MVN" -o -q -Dtest=ObjectStorageMinioSmokeTest ${MVN_ARGS:-} test
echo "[smoke] PASS"
