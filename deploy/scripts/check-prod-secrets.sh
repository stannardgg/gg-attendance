#!/usr/bin/env bash
# =====================================================================
# 生产环境密钥与危险开关巡检（CR-031）
# =====================================================================
# 用法：
#   ./scripts/check-prod-secrets.sh           # 输出检查清单（仅提示不阻断）
#   ./scripts/check-prod-secrets.sh --strict  # 发现任意风险项即退出码 1（CI/发布门禁）
#
# 注意：绝不回显任何密钥值本身，只报告键名与原因。
# =====================================================================
set -euo pipefail

cd "$(dirname "$0")/.."
ENV_FILE="${ENV_FILE:-.env}"
STRICT=0
if [ "${1:-}" = "--strict" ]; then
  STRICT=1
fi

if [ ! -f "$ENV_FILE" ]; then
  echo "[FAIL] 找不到 $ENV_FILE（请先 cp .env.example .env 并填写真实密钥）" >&2
  exit 1
fi

set -a
# shellcheck disable=SC1090
. "$ENV_FILE"
set +a

fail=0
ok()   { printf '  [OK]   %s\n' "$*"; }
warn() { printf '  [WARN] %s\n' "$*"; fail=1; }

is_placeholder() {
  local v="${1:-}"
  [ -z "$v" ] && return 0
  case "$v" in
    *change-me*|*please-change*|*local-dev-only-secret*) return 0 ;;
  esac
  return 1
}

echo "=== 生产安全基线检查 (${ENV_FILE}) ==="

if [ -n "${FA_VECTOR_AES_KEY:-}" ]; then
  ok "FA_VECTOR_AES_KEY 已配置（人脸向量加密落库）"
else
  warn "FA_VECTOR_AES_KEY 为空：face_vector 将明文落库（CR-012）"
fi

if [ -n "${BACKUP_AES_KEY:-}" ]; then
  if [ "${BACKUP_AES_KEY}" = "${FA_VECTOR_AES_KEY:-}" ]; then
    warn "BACKUP_AES_KEY 与 FA_VECTOR_AES_KEY 相同，应分开轮换"
  else
    ok "BACKUP_AES_KEY 已配置且独立"
  fi
else
  warn "BACKUP_AES_KEY 为空：数据库备份文件将不加密"
fi

if ! is_placeholder "${JWT_SECRET:-}" && [ "${#JWT_SECRET}" -ge 32 ]; then
  ok "JWT_SECRET 非默认占位且长度 >= 32"
else
  warn "JWT_SECRET 为默认值或长度不足 32 字节"
fi

if ! is_placeholder "${INTERNAL_TOKEN:-}" && [ "${INTERNAL_TOKEN:-}" != "dev-internal-token" ]; then
  ok "INTERNAL_TOKEN 已替换为生产随机值"
else
  warn "INTERNAL_TOKEN 仍为默认开发值或占位符"
fi

if ! is_placeholder "${BOOTSTRAP_ADMIN_PASSWORD:-}" && [ "${BOOTSTRAP_ADMIN_PASSWORD:-}" != "Admin@12345" ]; then
  ok "BOOTSTRAP_ADMIN_PASSWORD 已脱离默认口令"
else
  warn "BOOTSTRAP_ADMIN_PASSWORD 仍为默认 Admin@12345 或占位符"
fi

for dbk in MYSQL_ROOT_PASSWORD MYSQL_PASSWORD MYSQL_FACE_RO_PASSWORD REDIS_PASSWORD; do
  val="${!dbk:-}"
  if ! is_placeholder "$val"; then
    ok "$dbk 非默认占位"
  else
    warn "$dbk 为空或仍为占位符"
  fi
done

if [ "${ALLOW_ACTION_HINT:-0}" = "0" ]; then
  ok "ALLOW_ACTION_HINT=0（禁止客户端指定挑战动作）"
else
  warn "ALLOW_ACTION_HINT=${ALLOW_ACTION_HINT:-}（生产必须为 0，否则可预录指定动作）"
fi

echo ""
if [ "$fail" -eq 0 ]; then
  echo "结论：全部通过"
  exit 0
fi

if [ "$STRICT" -eq 1 ]; then
  echo "结论：存在安全基线风险项（--strict 阻断）" >&2
  exit 1
fi
echo "结论：存在安全基线提醒项（生产发布前请补齐；可用 --strict 做发布门禁）"
exit 0
