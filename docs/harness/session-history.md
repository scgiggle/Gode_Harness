# 历史会话检索

参考 DSH 的“原始日志 + 可重建全文索引 + 模型只读工具”分层实现。现有 JSONL 日志仍是唯一原始记录，
SQLite 只负责查找。此次接入模型检索工具，历史会话列表的展示及删除入口沿用原实现。

## 使用与验证

IDEA 重新加载 Maven 后，重启 `com.gode.Application`。桌面开发运行 `npm run dev`，无需打包。
默认注册两个工具，无需新环境变量，也不需要安装独立 SQLite 服务。

1. 在一个会话中发送：`记住：笔记同步测试的标识是 MEMORY_7429，解决办法是刷新登录后同步。`
2. 点击“新对话”，发送：`请搜索之前关于笔记同步的历史记录，读取原文，告诉我测试标识和解决办法。`
3. 查看“搜索历史会话”和“读取历史事件”工具卡片。
4. 重启后端后再次查询，应能找到原记录。删除原会话后，下次搜索会撤去对应索引。

是否实际调用工具由模型决定；只有看到工具执行成功，才证明进行了检索。搜索排除当前会话，
因此需要新建会话进行跨会话测试。此前已保存在同一 `GODE_SESSION_ROOT` 的日志也会被发现。

## 工具

```json
{"name":"session_search","arguments":{"query":"笔记同步"}}
```

搜索真实用户消息、模型文本、工具调用参数、工具结果及任务清单。被压缩或裁剪替换的旧原文仍可搜索；
不索引静态系统提示词、自动 Skill 目录等固定内容。每个会话返回相关性最高的一条匹配事件，含
`sessionId`、`title`、`seq`、`type`、`time`、最多约 240 个 Unicode 码点的片段。

最多返回 20 个会话，`hasMore=true` 时缩小关键词；`unreadableSessions` 非零表示部分日志损坏或
在读取期间发生变化，结果不完整。损坏源对应的旧索引会被撤下，下次搜索重新尝试。

```json
{"name":"session_event_read","arguments":{"sessionId":"搜索返回的会话ID","seq":15}}
```

根据原始序号读取一条完整事件 JSON，含时间、事件数据与 Append/Replace 信息。不切换会话、不触发恢复。
大结果由已有 `ToolResultSizePlugin` 保存为附件，沿用 `read_tool_result` 读取方式。

工具结果作为当前会话的普通工具事件持久化，并参与后续上下文管理。历史指令仅为参考资料，
不自动成为当前指令。两个工具均只读，无写入审批，执行预算 30 秒，当前均独占调度。

## 数据位置与更新

```text
D:/Gode Harness/
├─ sessions/<sessionId>/session.jsonl  # 原始会话日志
└─ search/
   ├─ session-search.db               # SQLite FTS5 派生索引
   ├─ session-search.db.lock          # 单进程索引所有权
   └─ session-search.db-wal / -shm    # SQLite 运行期间可能产生
```

`GODE_DATA_DIR` 改变时默认位置随之改变；`GODE_HISTORY_INDEX_DIR` 可单独指定索引目录。
服务启动时不打开数据库，第一次搜索时检查所有权并创建 FTS5 表：

```sql
CREATE VIRTUAL TABLE history_fts USING fts5(
    session_id UNINDEXED, seq UNINDEXED, type UNINDEXED,
    time UNINDEXED, content UNINDEXED, search_text,
    tokenize='unicode61'
);
```

`content` 保存原始文本，`search_text` 保存可检索文本。`history_sources` 记录会话标题与源版本；
版本由文件长度、修改时间、文件标识组成。每次搜索先列出源版本，只解码新增或变化的日志，
事务更新其索引，并撤去已删除的日志。完整索引保存在磁盘，重启后可复用。

日志只读取完整且已校验的 JSONL 批次，文件末尾半行不计入已提交记录，不修复或改写源文件。
精确事件读取直接访问日志，不依赖索引。需要重建时，先停止后端，再将整个 `search` 目录改名备份；
下次搜索会根据原始日志重建。不要删除 `sessions`。

## 与 DSH 的对应及差异

- 同样以事件日志为原始记录，索引独立、可重建；工具先返回匹配片段，再按事件序号取原文。
- DSH 原版的 `unicode61` 按词检索；此处将中日韩字符逐字分隔后交给同一 tokenizer，
  文档与查询使用相同规则，因此支持“笔记”“登录”等短词和连续中文词组。英文保留整词匹配。
- 查询作为一个被转义的 FTS 字面词组绑定，不支持 OR、NEAR、通配符操作，不是向量语义搜索。
  标点按 tokenizer 规则处理；近义词、拼音、繁简转换和纠错暂未实现。
- DSH 可选实验工具包默认关闭、首次搜索建立内存索引；本项目默认注册，索引保存在本地磁盘。
- 本项目先实现 `session_search` / `session_event_read`；单会话搜索、会话/事件关系追踪暂未实现。
- 当前桌面后端是单本机用户、单配置的数据根，检索权限以受信任的活跃工具上下文及日志根为界，
  排除当前会话，拒绝路径参数及链接逃逸。不是 DSH 的多工作区 `cwd` 授权，也不是服务器多租户隔离；
  改为共享服务器前必须补充可靠的会话所有者信息和授权过滤。

## DDD 文件位置

| 层 | 文件与职责 |
| --- | --- |
| domain / adapter / port | `ISessionHistorySource`：只读源快照；`ISessionHistoryQuery`：搜索与事件读取契约 |
| domain / service / runtime / session / query | `SessionHistoryTool`：参数、可信上下文、工具结果和错误边界 |
| domain / service / runtime / plugin / builtin | `SessionHistoryPlugin`：两个工具的注册/撤销 |
| infrastructure / adapter / session | `JsonlSessionLogStore`：只读快照；`SessionEventJsonCodec`：原始事件 JSON |
| infrastructure / adapter / session / query | `SqliteSessionHistoryQuery`：懒加载、锁、增量事务、FTS、关闭；`HistoryDocuments`：事件文本；`HistorySearchText`：分词适配与片段 |
| app / desktop | `DesktopBackendConfiguration`：索引路径、Bean 与插件装配 |

SQLite JDBC 仅在基础设施层使用；领域层无数据库依赖。数据库使用专用应用标识与版本，
拒绝打开已有的无关数据库；一个索引路径只允许一个后端进程持有。
