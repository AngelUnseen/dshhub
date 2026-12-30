# DSH 会话审计 · 阶段二与阶段三实施交接

适用于 `feature/dsh-session-audit`。阶段二、三已实施，验证范围见文末。正式要求见 [会话审计规范](../specs/dsh-session-audit/spec.md) 和 [设计决策](../design.md)。这里的阶段编号沿用本次源码对齐计划，与 [OpenSpec 任务清单](../tasks.md) 的阶段编号独立。

## 接手前先确认

- 本轮起点为 `9b5ee8984`，已包含阶段一和用量计算。
- 阶段一已处理无回复失败请求、工具中断、Token 统计、重试首 Token 耗时、输出截断和错误详情、子调用 ID 隔离。21 项定向测试、类型检查、局部 ESLint 和差异检查通过。阶段一之后尚未做全量测试和浏览器验收。
- 已解析会话一次请求 `GET /api/v1/admin/dsh-sessions/{id}/event-stream`，对话、轨迹和检查器共享同一份脱敏事件。保留列表和附件分页。切换页签不重复获取归档或重复写详情审计。本期保持全量加载，分页优化后续单独处理。
- 仅做只读审计。命令、代码和补丁只能查看或复制，不执行、不打开作者机器上的路径、不请求消息内的远程资源。保留角色限制、脱敏、审计和登录身份隔离。缺少数据时显示未记录，不推测原文。

## 源码与项目入口

参考本机 DeepSeek Harness 安装目录的 `resources/app.asar`，上次核查的 chat 与 trajectory 包均为 `0.2.2-rc.5`。先核对安装版本。包内可直接读取 TSX、TS 和 CSS，无需根据截图反推。以下路径以包内 `dsh/node_modules/@deepseek-ai/` 为根。

| 目标 | DSH 参考 | DSHHub 现状 |
|---|---|---|
| 事件和节点 | `dsh-client-ui-chat/src/client/conversation-nodes/` | [时间线](../../../../web/src/pages/dashboard/dsh-audit/conversation-timeline.ts)、[快照构建](../../../../web/src/pages/dashboard/dsh-audit/trajectory-snapshot-builder.ts) |
| 对话视图 | `dsh-client-ui-chat/src/client/chat/` | [过程分组](../../../../web/src/pages/dashboard/dsh-audit/conversation-flow.ts)、[消息流](../../../../web/src/pages/dashboard/dsh-audit/chat-flow.tsx)、[导航](../../../../web/src/pages/dashboard/dsh-audit/conversation.tsx) |
| 轨迹视图 | `dsh-client-ui-trajectory/src/client/` | [轨迹](../../../../web/src/pages/dashboard/dsh-audit/trajectory.tsx)、[表格](../../../../web/src/pages/dashboard/dsh-audit/trajectory-table.tsx)、[检查器](../../../../web/src/pages/dashboard/dsh-audit/inspector.tsx) |
| 用量 | `dsh-token-meter/src/turn-usage.ts` | [阶段一用量逻辑](../../../../web/src/pages/dashboard/dsh-audit/turn-usage.ts) |

目录下文简称为 `chat` 和 `trajectory`。参考原版的组件职责、名称、事件语义和操作行为，复用项目已有 React、TanStack Query、共享 UI、翻译和生成类型。

## 阶段二 · 整理事件模型和组件职责

**目标**　让同一份事件产生可追溯的对话和轨迹。当前 `projectTurn()` 同时承担请求、消息、工具、命令和统计处理，`contentOf()` 将同类文本拼接，块间顺序会丢失。先稳定数据，再拆组件。

### 2.1 保留事件位置和内容块

- [x] 以 `buildTimeline` 为入口，保留原始 seq、时间、turn、step、surfaceOp 和来源帧。轮次外命令不占用真实轮次编号。区分迟到事件、缺失边界和未知事件。
- [x] 参考 `chat/conversation-nodes/assistant.ts`、`message.ts`、`event-projection.ts`，保留有序 blocks，包括 reasoning、text、tool-call、image、attachment 和未知块。预览、纯文本和搜索文本从块派生。
- [x] 区分用户输入、上下文注入和中途追加。核对 `agent/inbox/spliced`、追加与替换语义。压缩检查点不能重复显示为用户消息。

### 2.2 按事件职责拆分投影

- [x] 将助手请求、工具调用、命令与压缩、轮次结束及统计拆成独立纯函数。对照 `trajectory-assistant-definition.ts`、`trajectory-tool-definition.ts`、`trajectory-compaction-definition.ts` 和 `chat/conversation-nodes/command.ts`。
- [x] 请求与回复保留各自身份。无回复也能从请求定位到开始、重试、失败和结束帧。工具按根调用和父子关系定位，防止相同子 ID 串联。跳转逻辑也使用相同的关联键。
- [x] 对话按回复边界组合过程组，轨迹保留逐条记录。普通命令匹配 `command/run` 与 `command/done`。手动 `/compact` 在对话合为一张卡，轨迹可分别查看命令和压缩事务。
- [x] 共享事件和索引，分别构建 ChatSnapshot 与 TrajectorySnapshot 所需的视图。避免两次解析归档或为每行反复扫描全部事件。保留阶段一的精确用量和中断规则。

### 2.3 拆分渲染组件

- [x] 对照 ChatFlow、ChatNodeSeat、ChatGroupSeat、AssistantNodeView、TurnProcessNodeView、TurnTailNodeView，分离消息渲染、分组控制和轮尾信息。沿用已有组件，避免只改文件名。
- [x] 对照 TrajectoryView、TrajectoryToolbar、TrajectoryTimeline、TrajectoryTable、TrajectoryTurn、TrajectoryCell，分离行模型、选中状态和检查器。折叠、筛选、虚拟滚动后仍按稳定记录 ID 定位。

**阶段二验收**　用同一组脱敏样例验证两个页签。混排内容块顺序不变，追加输入不丢失，手动压缩不重复，重试和失败请求可追溯，同名子调用能跳回正确父节点。原有阶段一用例保持通过。完成后再开展阶段三。

## 阶段三 · 补齐轨迹检查器和搜索

**目标**　从一条轨迹记录查明当次模型请求使用的配置、实际输入、执行结果及变化。先核对真实事件里有哪些字段，避免把缺失数据当成空值或成功。

| 顺序 | 已实施内容 | 验收方式 |
|---|---|---|
| 3.1 | 对照 `trajectory-request-header-definition.ts` 和 `trajectory-snapshot-builder.ts`，关联 system/message 与 request/header。记录当前及上次有效 Prompt、模型、工具定义、请求选项和变更来源。 | 连续三次请求分别覆盖首次声明、继承和局部更新。查看旧请求时不会读到新配置，显式清空与缺失可区分。 |
| 3.2 | 对照 `TrajectoryTable.tsx` 的请求、助手、工具和压缩记录检查器，展示重试次数、等待时间、错误码、计时、用量、思考、附件元信息、参数、结果、Schema 和关联帧。 | 从助手跳到请求和工具，再从子调用返回父调用。无回复失败请求仍能查看原因。缺失字段显示未记录。 |
| 3.3 | 对照 `code-program.ts` 和表格中的代码、补丁渲染。支持代码与原始 JSON 切换、换行、复制，以及已有补丁的文件名、增删行和上下文展示。 | 有补丁时正确区分新增、删除、上下文。只有命令、摘要或截断内容时不生成虚构 Diff。复制使用脱敏值。 |
| 3.4 | 对照 `trajectory-search-index.ts`，为当前会话的轨迹记录建立本地索引。覆盖轮次、类型、工具名、调用 ID、完整参数和结果、思考、Schema、附件名、来源及前后 Prompt。 | 忽略大小写，空格分词，所有词均须命中，允许跨字段。能找到参数第 512 字符后的内容。清空筛选恢复记录，选择命中项可定位。 |
| 3.5 | 核对时间线、搜索、折叠、虚拟表格与检查器联动。参考 `trajectory-virtual-rows.ts`、`timeline.ts` 和 `TrajectoryView.tsx`。 | 长会话定位到屏幕外记录时先展开祖先再滚动。并行工具耗时重叠正确，键盘能操作折叠、关闭和宽度调整。 |

搜索限于当前已授权、已加载的脱敏轨迹，不增加跨会话全文检索。若现有 `event-stream` 缺少必要字段，先记录具体事件和缺失字段，核对服务器脱敏边界，再决定是否扩展 DTO。涉及接口变更须重新生成 OpenAPI 类型。

## 建议验证和交付

1. 先读根目录 AGENTS.md 和对应前端、测试规范。按需读取上述 DSH 文件，避免一次输出整个安装包或超长组件。
2. 在 `web/` 先运行 `npm test -- src/pages/dashboard/dsh-audit`。重点扩展 `conversation-flow.test.ts` 与 `audit.test.tsx`。只输出失败摘要，按需展开日志。
3. 按改动范围运行类型检查、ESLint、构建和前端回归。浏览器检查桌面、窄屏、亮暗主题及长会话。确认切换页签、打开检查器均不重新请求事件流。区分模拟数据验收与真实 ZIP 联调。
4. 分阶段报告完成项、偏差和未验证项。阶段四的显示偏好、阶段五的视觉动效与性能专项另行处理。未经授权不提交、不推送。

## 本轮实施与验证

- 本机对照版本为 DeepSeek Harness 0.2.2-rc.5。事件流保持一次全量读取，列表和附件独立分页。未新增接口或改变 OpenAPI 字段类型。
- 原先服务端对对象形式的 `surfaceOp` 调用 `asText()` 会丢失替换范围。现在仅在原字符串字段中编码 `startSeq` 和 `endSeq`，其余属性不出站。前端据此更新系统提示词，历史请求保留当时配置。
- 对话和轨迹共用会话快照。检查器仅展示归档中记录的请求输入，不根据对话倒推模型收到的完整消息。未记录的字段不能用于还原模型请求。
- 后端控制器、归档与投影测试共 14 项通过，前端审计模块 26 项通过。使用模拟事件对轨迹组件做了 Chrome 检查，涵盖 300 轮、1440 和 390 像素宽度、亮暗主题横向溢出、搜索、折叠、定位、关闭及桌面键盘调整宽度。尚未使用真实会话 ZIP 端到端联调。
