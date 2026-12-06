#!/usr/bin/env bash
# 审计留存清理（W3-E3）：按天保留 sys_audit_log，分批删除，默认只 dry-run。
#
# 用法：
#   ./audit-retention.sh --days=180 --batch=1000 --dry-run
#   ./audit-retention.sh --days=180 --batch=1000 --apply --yes
#
# 连接参数从环境读取：MYSQL_HOST / MYSQL_PORT / MYSQL_USER / MYSQL_PASSWORD。
# 密码只通过 MYSQL_PWD 传给客户端，不出现在命令行与日志中。
# 默认通过 docker exec 进入 MYSQL_CONTAINER（默认 deploy-mysql-1）执行；
# 如需直连，显式设置 MYSQL_HOST 即可（需本机有 mysql 客户端）。

set -euo pipefail

DAYS=180
BATCH=1000
MODE="dry-run"
CONFIRMED="no"

MYSQL_HOST="${MYSQL_HOST:-}"
MYSQL_PORT="${MYSQL_PORT:-3306}"
MYSQL_USER="${MYSQL_USER:-root}"
MYSQL_PASSWORD="${MYSQL_PASSWORD:-}"
MYSQL_CONTAINER="${MYSQL_CONTAINER:-deploy-mysql-1}"
DATABASE="inloe"

usage() {
  cat <<'EOF'
用法: audit-retention.sh [--days=180] [--batch=1000] [--dry-run|--apply] [--yes]

  --days=N    保留天数，默认 180（1-3650）
  --batch=N   单批删除行数，默认 1000（1-100000）
  --dry-run   只打印 cutoff 与待删计数，默认模式
  --apply     实际删除，必须同时给 --yes
  --yes       确认执行删除（不可回滚）

环境变量：MYSQL_HOST / MYSQL_PORT / MYSQL_USER / MYSQL_PASSWORD / MYSQL_CONTAINER
EOF
}

die() {
  echo "[audit-retention] ERROR: $*" >&2
  exit 1
}

for arg in "$@"; do
  case "$arg" in
    --days=*) DAYS="${arg#*=}" ;;
    --batch=*) BATCH="${arg#*=}" ;;
    --dry-run) MODE="dry-run" ;;
    --apply) MODE="apply" ;;
    --yes) CONFIRMED="yes" ;;
    -h|--help) usage; exit 0 ;;
    *) die "未知参数: $arg（--help 查看用法）" ;;
  esac
done

[[ "$DAYS" =~ ^[1-9][0-9]{0,3}$ ]] && (( DAYS <= 3650 )) || die "--days 必须是 1-3650 的整数"
[[ "$BATCH" =~ ^[1-9][0-9]{0,5}$ ]] && (( BATCH <= 100000 )) || die "--batch 必须是 1-100000 的整数"

if [[ "$MODE" == "apply" && "$CONFIRMED" != "yes" ]]; then
  die "实际删除必须显式加 --yes（建议先 --dry-run 确认）"
fi

if [[ -n "$MYSQL_PASSWORD" ]]; then
  export MYSQL_PWD="$MYSQL_PASSWORD"
fi

use_container="no"
if [[ -z "$MYSQL_HOST" ]]; then
  command -v docker >/dev/null 2>&1 || die "未找到 docker，且未设置 MYSQL_HOST"
  docker inspect "$MYSQL_CONTAINER" >/dev/null 2>&1 \
    || die "找不到容器 $MYSQL_CONTAINER，可设置 MYSQL_HOST 直连"
  use_container="yes"
fi

run_sql() {
  local sql="$1"
  if [[ "$use_container" == "yes" ]]; then
    docker exec -e MYSQL_PWD "$MYSQL_CONTAINER" \
      mysql -u"$MYSQL_USER" -N -B "$DATABASE" -e "$sql"
  else
    command -v mysql >/dev/null 2>&1 || die "未找到 mysql 客户端"
    mysql -h"$MYSQL_HOST" -P"$MYSQL_PORT" -u"$MYSQL_USER" -N -B "$DATABASE" -e "$sql"
  fi
}

echo "[audit-retention] 库=$DATABASE 模式=$MODE 保留天数=$DAYS 批量=$BATCH"
run_sql "SELECT 1" >/dev/null || die "数据库连通性检查失败"

cutoff="$(run_sql "SELECT DATE_FORMAT(NOW() - INTERVAL ${DAYS} DAY, '%Y-%m-%d %H:%i:%s')")"
expired="$(run_sql "SELECT COUNT(*) FROM sys_audit_log WHERE at < '${cutoff}'")"
echo "[audit-retention] cutoff=$cutoff（at 早于该时间的记录视为超期）"
echo "[audit-retention] 待删除行数=$expired"

if [[ "$MODE" == "dry-run" ]]; then
  echo "[audit-retention] dry-run 结束，未删除任何数据；确认后使用 --apply --yes"
  exit 0
fi

total=0
while :; do
  deleted="$(run_sql "DELETE FROM sys_audit_log WHERE at < '${cutoff}' ORDER BY at LIMIT ${BATCH}; SELECT ROW_COUNT();" | tail -n 1)"
  [[ "$deleted" =~ ^[0-9]+$ ]] || die "无法解析删除行数: $deleted"
  total=$(( total + deleted ))
  echo "[audit-retention] 本批删除=$deleted 累计=$total"
  (( deleted < BATCH )) && break
done

echo "[audit-retention] 完成，共删除 $total 行（cutoff=$cutoff）"
