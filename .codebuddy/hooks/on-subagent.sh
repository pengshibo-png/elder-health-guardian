#!/usr/bin/env bash
# SubagentStart / SubagentStop Hook —— 把 Worker 生命周期事件写进流水账
# 用途：给 watchdog 与 Router 提供"可回放的事实"，而不是靠模型自己回忆。

set -u

ROOT="${CODEBUDDY_PROJECT_DIR:-$(pwd)}"
STATE_DIR="$ROOT/.codebuddy/state"
mkdir -p "$STATE_DIR" 2>/dev/null

EVENT="${CODEBUDDY_HOOK_EVENT:-subagent}"
INPUT="$(cat 2>/dev/null)"

# 单行化 + 转义，保证 jsonl 每行都合法
line="$(printf '%s' "${INPUT:-{}}" | tr -d '\r\n' | cut -c1-1500 | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g')"
[ -z "$line" ] && line='{}'

printf '{"ts":"%s","event":"%s","payload":"%s"}\n' \
  "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$EVENT" "$line" >> "$STATE_DIR/events.jsonl" 2>/dev/null

exit 0
