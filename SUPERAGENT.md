# Super-agent A 档（CodeBuddy 内实现）

按《Exploring Super-agent Design》思路搭的**单会话驱动的多 Agent 编队**。不是常驻进程，Router 的生命周期 = 当前会话。

## 结构

```
.codebuddy/
  agents/
    router.md      Router 层：只澄清/拆分/派发/验收，无 Bash
    repro.md       Worker：复现与根因定位（只读）
    impl.md        Worker：写代码实现
    review.md      Worker：只读审查，无 Write/Edit
    watchdog.md    Worker：巡检空转与偏离
  hooks/
    on-prompt.sh   UserPromptSubmit：快路径过滤 + 注入 STATE.md 与最近事件
    on-subagent.sh SubagentStart/Stop：Worker 生命周期写进 events.jsonl
    on-stop.sh     Stop：收工闸门（默认关闭）
  settings.json    Hook 注册
  state/
    handoff/       Worker 交付物（<任务ID>-<角色>.md）
    events.jsonl   Hook 事件流水
    enforce-stop   存在即开启收工闸门（最多拦 2 次）
STATE.md           任务板 = 系统唯一事实来源
```

## 与原文五模块的对应

| 原文 | 这里的实现 | 差距 |
|---|---|---|
| Router / Worker 两层 | `router` 主 Agent + 4 个具名 subagent，上下文隔离 | Router 随会话结束而结束 |
| 事件驱动 Triggers | Hook 27+ 事件 + 脚本 Fast Path | 事件源只有会话/工具/文件，接不了 IM webhook |
| 异步多渠道 | teammate 异步 + `send_message` | 本质仍是回合制，无双工循环 |
| 存算分离 | 状态全落 `STATE.md` + `state/` | 无弹性容器 |
| 外部 Watchdog | `watchdog` Worker + `on-stop.sh` 闸门 | 靠人工触发巡检 |

## 用法

1. **在 `/hooks` 面板审核并启用** `settings.json` 里的 4 个 Hook（外部改文件不会自动生效）。
2. 会话里说「走 router 流程」或直接用 `--agent router` 起会话，Router 会接管拆分与派发。
3. 每个 Worker 必须产出 `state/handoff/<任务ID>-<角色>.md`，缺文件视为未完成。
4. 想强制"任务没做完不许收工"：创建空文件 `.codebuddy/state/enforce-stop`。

## 环境要求

- Hook 在 Windows 下**强制走 Git Bash**（已确认本机 `D:\software\Git\bin\bash.exe`），cmd / PowerShell 不生效。
- 脚本必须是 LF 换行，CRLF 会导致 `bad interpreter`。

## 已验证 / 未验证

- 已验证：脚本在 Git Bash 下可执行并输出合法 JSON（见交付说明）。
- 未验证：`tools` 里的工具名（`Read`/`Write`/`Edit`/`Grep`/`Glob`/`Bash`/`Task`）是否与本机 CodeBuddy 版本的内部名完全一致；若有偏差，子 Agent 会拿不到对应工具，用 `codebuddy agents --json` 或实际派发一次即可确认。

## 已知边界（别指望它做到）

1. 不能常驻：关掉会话就停，无 daemon。
2. 没有 Router 批处理红利（那是模型服务端 prefill 并行）。
3. Token 消耗明显高于单 Agent（原文自身数据 23.2M vs 6.1–10.8M），建议给任务单设上限。
