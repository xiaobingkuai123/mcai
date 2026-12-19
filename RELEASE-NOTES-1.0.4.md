# McAI 1.0.4

## 自 1.0.3 正式发行以来 / Changes since the 1.0.3 release

- 配置拆分为 `config.yml`、`groups.yml`、`permissions.yml`、`gui/java.yml`、`gui/bedrock.yml`，分别管理连接、AI 选项、玩家方案和界面。
- 可配置 AI 组、模型、每次请求积分和厂商原生参数；私人对话命令改为 `/ai chat <group> <option> [message]`。移除内置模型能力白名单与思考强度转换，保留原生控制字段及类型校验。
- 玩家方案支持唯一优先级、单父继承、组/选项访问限制、每日额度、购买设置、上下文和会话操作权限。
- Java 与 Bedrock 菜单支持样式、导航、分页及操作配置，改进旧菜单和重复确认处理。
- 重载先校验候选配置，失败保留原配置；进行中的请求保留接收时的配置。修复上下文限制、标题预算和输出资源一致性。
- SQLite 增加与消息同事务保存的请求审计；不记录密钥、认证头或任意扩展参数。已有消息保留，旧轮次不补造审计记录。
- 不透明厂商元数据按连接端点、协议和实际模型隔离回放。
- 包含 1.0.3 标签后 main 上的 DeepSeek 原生标题、流式展示与构建脚本改进，以及请求处理修复。

Configuration is now split across five files. Configurable AI groups/options replace fixed private modes, native protocol parameters replace built-in model capability mappings, and player plans gain priority/inheritance and explicit access rules. Java/Bedrock menus are configurable. Reloads validate complete candidates and preserve accepted request settings. SQLite adds transactional round audits and endpoint-scoped opaque replay. This release also includes the native DeepSeek titles, streaming, build, and request fixes previously available on main after v1.0.3.

## 本次 1.0.4 更新 / Updated 1.0.4 build

- 已通过真实服务器测试，更新中英文插件、源码及 Javadoc 附件。
- 完善配置重载、请求与标题任务的资源生命周期，并修复公共会话切换/禁用时的取消处理。
- 普通会话命令使用本人展示编号（数字或 `#数字`）；需要稳定内部 ID 时，在数字前加 `--id`。旧脚本使用数据库 ID 时需更新，例如 `/ai session open --id 105`。
- 新增 `/ai admin session view --id <ID> [page]` 跨范围只读审查，权限为 `mcai.admin.session.view`（默认 op）。
- 改进菜单展示缓存、命令补全、所属范围校验与过期操作处理；保留现有数据库和会话编号。

This build has passed real-server testing. It improves configuration/request resource lifetimes, public-session cancellation, menu presentation, and session addressing. Plain session numbers now select the caller's display number; scripts using internal IDs must add `--id`. Administrators can review sessions through `/ai admin session view --id <ID> [page]` without activating or modifying them.

## 下载 / Downloads

- `mcai-1.0.4-paper-zh_CN.jar`：中文配置注释版本。
- `mcai-1.0.4-paper-en_US.jar`：英文配置注释版本。
- `mcai-1.0.4-sources.jar`：源码 / Java sources。
- `mcai-1.0.4-javadoc.jar`：API 文档 / Generated API documentation。

请选择一个插件 JAR。两个插件版本都包含中英文消息，由 Paper/Folia 在启动时加载 Gson 和 SQLite JDBC；首次缺少依赖时需要可用的下载网络。

Choose one plugin JAR. Both include Chinese and English messages and rely on Paper/Folia to download/load Gson and SQLite JDBC.

**如需自包含依赖版本，请下载源码并运行编译脚本，选择 bundled 自行编译。** Windows：`build.bat zh_CN bundled` 或 `build.bat en_US bundled`；Linux/macOS：`bash build.sh zh_CN bundled` 或 `bash build.sh en_US bundled`。需要 Java 21+ 和 Maven，输出为 `target/mcai-1.0.4.jar`。

**For a self-contained dependency build, download the source and run the build script with bundled.** Use the commands above to include Gson and SQLite JDBC locally. Each build cleans target; copy artifacts before building another variant.

## 升级 / Upgrade

停服并备份整个 `plugins/McAI/`，特别是 `sessions.db` 与 `dayuse.yml`。按 README 手动准备五份新格式配置并转移旧设置，再替换插件并启动。没有旧配置自动迁移；已有管理员文件不会被覆盖，非空目录缺少必需文件时会拒绝加载。保留数据库及积分数据。

Stop the server and back up the entire plugin directory. Manually prepare all five current configuration files and transfer old settings following the README. There is no automatic old-schema migration. Preserve the database and point data. This version has passed real-server testing.

[README](https://github.com/xiaobingkuai123/mcai/blob/v1.0.4/README.md) · [Full comparison: v1.0.3...v1.0.4](https://github.com/xiaobingkuai123/mcai/compare/v1.0.3...v1.0.4)
