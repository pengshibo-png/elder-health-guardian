#!/usr/bin/env bash
# Stop Hook —— 收工闸门（默认关闭）
# 开启方式：创建 .codebuddy/state/enforce-stop 文件。默认不拦，避免打扰日常纯问答。
# 语义：任务板仍有「进行中」的任务时，阻止主 Agent 收工，并给出原因让它继续。

set -u

ROOT="${CODEBUDDY_PROJECT_DIR:-$(pwd)}"
STATE_DIR="$ROOT/.codebuddy/state"
STATE_FILE="$ROOT/STATE.md"

# 默认关闭
[ -f "$STATE_DIR/enforce-stop" ] || exit 0
[ -f "$STATE_FILE" ] || exit 0

inflight="$(sed -n '/^## 进行中/,/^## /p' "$STATE_FILE" 2>/dev/null | grep -c '^| T-' 2>/dev/null)"
[ "${inflight:-0}" -eq 0 ] && exit 0

# 死循环兜底：最多拦 2 次
count="$(cat "$STATE_DIR/stop.count" 2>/dev/null || echo 0)"
case "$count" in ''|*[!0-9]*) count=0 ;; esac
if [ "$count" -ge 2 ]; then
  rm -f "$STATE_DIR/stop.count" 2>/dev/null
  exit 0
fi
printf '%s' "$((count + 1))" > "$STATE_DIR/stop.count" 2>/dev/null

open_tasks="$(sed -n '/^## 进行中/,/^## /p' "$STATE_FILE" 2>/dev/null | grep '^| T-' | cut -c1-300)"

printf '{"continue":false,"reason":"任务板仍有 %s 条进行中任务未收口（%s）。请派 worker 推进，或明确标记为阻塞并把阻塞原因写进 STATE.md，然后才允许收工。"}\n' \
  "$inflight" "$(printf '%s' "$open_tasks" | tr '\n' ' ' | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g')"
exit 0
