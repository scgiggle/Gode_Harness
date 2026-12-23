# 力扣收藏同步

工作台的「我的收藏」对应力扣默认收藏夹。自定义题单独立保留在力扣，不合并进这一列表。

- 未登录：沿用原有本地收藏 `gode.workbench.bookmarks`。
- 登录后：完整分页读取默认收藏夹，以题目 `titleSlug` 匹配题库。仅在完整读取或云端确认写入后更新界面。
- 原本的本地收藏不会自动上传；登录和退出均不覆盖它。
- 云端收藏缓存按账号存入 `gode.workbench.bookmarks.leetcode:<userSlug>`，仍属于 Electron 本机数据目录内的 localStorage。
- 登录、打开收藏列表时刷新；应用重新获得焦点且距上次成功同步超过 30 秒时刷新。收藏视图右上角同步按钮可手动刷新。
- 写入失败保留原显示；响应丢失时不自动重试 mutation，需刷新核对云端状态。

## 文件职责

- `electron/leetcode-favorites.cjs`：固定 GraphQL 查询和 mutation、完整分页、账号核验、限流、写入去重。
- `electron/leetcode-account.cjs`：提供账号分区和生命周期，Cookie 留在主进程。
- `electron/main.cjs` / `preload.cjs`：校验主窗口来源，通过 `leetcode:favorites` 提供 `list` 和 `set`。
- `src/lib/useLeetcodeFavorites.ts`：账号缓存、同步状态、处理迟到响应。
- `App.tsx`：按题目 slug 映射界面收藏标记；`ProblemDescription` 显示操作状态，`CatalogExplorer` 提供刷新入口。

接口来自力扣官网使用的 `myCreatedFavoriteList`、`favoriteQuestionList(version:"v2")`、`addQuestionToDefaultFavoriteV2` 和 `removeQuestionFromFavoriteV2`。新增的主进程 IPC 需要完全重启桌面开发进程，不需要重启 Java 后端或打包。
