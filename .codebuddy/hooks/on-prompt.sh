#!/usr/bin/env bash
# UserPromptSubmit Hook —— 快路径过滤 + 状态注入（Chain of Recall 的落盘版）
# 设计：先程序化判断"有没有在飞的任务"（Fast Path），没有就静默退出，不打扰模型。
#       有则把 STATE.md 摘要与最近事件注入上下文（Slow Path 的材料）。

set -u

ROOT="${CODEBUDDY_PROJECT_DIR:-$(pwd)}"
STATE_DIR="$ROOT/.codebuddy/state"
STATE_FILE="$ROOT/STATE.md"

mkdir -p "$STATE_DIR/handoff" 2>/dev/null

# 新一轮对话：重置 Stop 闸门计数
rm -f "$STATE_DIR/stop.count" 2>/dev/null

[ -f "$STATE_FILE" ] || exit 0

# ---- Fast Path：进行中的任务数为 0 且无待验收，则不注入 ----
inflight="$(sed -n '/^## 进行中/,/^## /p' "$STATE_FILE" 2>/dev/null | grep -c '^| T-' 2>/dev/null)"
pending="$(sed -n '/^## 待验收/,/^## /p' "$STATE_FILE" 2>/dev/null | grep -c '^| T-' 2>/dev/null)"
if [ "${inflight:-0}" -eq 0 ] && [ "${pending:-0}" -eq 0 ]; then
  exit 0
fi

board="$(sed -n '1,60p' "$STATE_FILE" 2>/dev/null)"
events=""
if [ -f "$STATE_DIR/events.jsonl" ]; then
  events="$(tail -n 5 "$STATE_DIR/events.jsonl" 2>/dev/null)"
fi

text="[Super-agent 状态板 · 由 Hook 自动注入，无需向用户复述]
$board

[最近 Hook 事件]
${events:-（暂无）}"

escaped="$(printf '%s' "$text" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g' | awk '{printf "%s\\n", $0}')"

printf '{"hookSpecificOutput":{"hookEventName":"UserPromptSubmit","additionalContext":"%s"}}\n' "$escaped"
exit 0
