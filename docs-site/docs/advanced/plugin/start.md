# 入门与交付：安装、打包与排错

## 包结构与安装限制

一个插件就是一个目录，根目录放 `plugin.json`：

```text
demo-kit/
├── plugin.json          # 唯一入口声明
├── dist/main.js         # runtime 入口（有 tools / hooks / sessionSources / 动作入口时）
├── schemas/echo.input.json
├── pages/panel.html     # 页面入口
├── skills/hello/SKILL.md
├── agents/reviewer.md
└── mcp/context.json
```

目录名随意，但**安装目录名取清单 `id`**，引用路径一律相对包根。

### 路径约束

清单里所有指向包内文件的值（`runtime.entry`、`dependencies.file`、`inputSchema`、`file`、`page`、`pageFile`、`icon` 图片路径、`configPage`、overlay 的 `page`）都必须满足：

- 非空，长度 ≤ 200，以 `/` 分割后层级 ≤ 8；
- 不以 `/` 开头，不含 `\`、控制字符；
- 每一段都不能为空、不能是 `.` 或 `..`。

此外按类型限定后缀：页面 `.html` / `.htm`，技能与子代理 `.md`，工具 schema 与 MCP `.json`，JavaScript 入口 `.js` / `.mjs` / `.cjs`，Python 入口 `.py`，npm 依赖文件 `.json`，pip 依赖文件 `.txt`。安装时还会检查文件真实存在、且位于包内（不越界）。

### 压缩包限制

安装时逐条校验，任意一项超出即拒绝整个包：

| 项 | 上限 |
| --- | --- |
| 压缩包 | 16 MiB |
| 条目数 | 512 |
| 单个条目 | 4 MiB |
| 解压后总大小 | 32 MiB |
| 条目名 | 不得重复（含仅大小写不同）；不得越界 |

ZIP 里的符号链接与权限位被忽略，所有条目以普通文件写出。按内容类型的单文件上限：

| 内容 | 上限 |
| --- | --- |
| `plugin.json` | 256 KiB |
| 运行时入口 | 512 KiB |
| 页面 HTML（含 overlay 页面） | 512 KiB |
| 技能 / 子代理 Markdown | 512 KiB |
| 工具 JSON Schema | 256 KiB |
| MCP 配置 | 256 KiB |
| 清单图标位图 | 256 KiB |

## 打包、安装、侧载与依赖

### 打包

```bash
cd demo-kit
zip -r ../demo-kit-1.0.0.zip .          # 注意末尾的 .
python3 -c "import shutil; shutil.make_archive('../demo-kit-1.0.0', 'zip', '.')"
```

压缩包根目录必须直接有 `plugin.json`；若打开后看到的是 `demo-kit/plugin.json`，说明多嵌套一层。建议排除 `node_modules`、`.git`、`.venv`、构建缓存与本地测试数据。

### 安装

「设置 → 插件 → 右上角 +」导入 `.zip`：解压校验 → 安装预览（列出全部贡献与授权项）→ 确认 → 写入 `plugins/<id>/`。同一 `id` 的新版本覆盖安装；停用只关闭能力、不删数据；卸载删除插件目录与 `plugins/data/<id>/`（即 `data://`）。

### 开发者侧载

1. 「设置 → 插件 → 右上角设置」开启「开发者侧载」；
2. 把项目目录放进容器的 `~/.aiverse/plugin-dev/<项目目录>/`（宿主侧为 `filesDir/aiverse/plugin-dev/`，始终在本机），每个目录须含 `plugin.json`。本地模式下可以直接让 AI 在这个目录里创建项目；
3. 回到插件页「开发中」标签，点「安装」或「重载」；装好后在列表右侧开关里启用。保存文件自动重载，下拉可重新扫描。

侧载打包会跳过 `.git`、`node_modules`、`.venv`、`__pycache__`、`.idea`，只接受普通文件；打包上限 2000 个文件、64 MiB，但安装时仍受上面的安装限制约束。侧载不参与在线更新。远程 SSH 模式下该目录位于远端服务器。

### 准备依赖

声明了 `runtime.dependencies` 时，插件详情出现「准备依赖」。宿主在本地容器、插件安装目录里执行固定命令（不接受插件传入）：

| tool | 命令 |
| --- | --- |
| `npm` | 有 `package-lock.json` 则 `npm ci`，否则 `npm install --no-audit --no-fund` |
| `pip` | `python3 -m venv .venv && .venv/bin/pip install --disable-pip-version-check -r <file>` |

依赖文件变化（按摘要判断）后需重新准备；容器缺少 node / npm 或 python3 / venv 时会提示去终端「环境安装」。`node_modules` 与 `.venv` 留在插件目录内，进程可直接引用。

## 商店、索引与更新

### 索引来源

商店索引地址可在插件设置里添加（支持多个来源），默认指向 `https://raw.githubusercontent.com/yhdmgf/aiverserules/main/index.json`。索引直连拉取，不套镜像；`index.json` ≤ 2 MiB，`schema_version` 必须为 1，条目 ≤ 5000，`id` 全表唯一且符合插件 ID 规则。

| 条目字段 | 约束 |
| --- | --- |
| `id` | 合法插件 ID |
| `name` / `description` | 本地化文本，≤ 120 / 2000 |
| `author` | 正则 `^[\p{L}][\p{L}\p{N}_-]{0,31}$`，允许中文；**必须等于 `id` 第一段** |
| `repository` | `https` 且主机为 `github.com` |
| `version` | 合法语义化版本，不带 `v` 前缀 |
| `min_app_version` | 合法语义化版本；高于当前 App 版本时商店标记为「不兼容」、不可安装 |
| `logo` / `homepage` | 必须 `https` |
| `icon` | 可选，内置图标名 |
| `license` | 可选 |
| `tags` | ≤ 4 个且不重复，取值 `provider` / `tool` / `skill` / `agent` / `mcp` / `ui` / `integration` / `other` |
| `package_url` | 可选，插件包直链 |

「官方」标记按 `author` 是否在官方白名单判定，不是 tag。

### 下载与安装

有条目 `package_url` 时直接下载；否则依次尝试两层：先通过 GitHub Releases API 在该插件仓库的 release asset 里找 `{id}_{version}.zip`（兼容 AiCode 插件生态的发布方式，tag 格式不限），找不到再通过 GitHub Contents API 在 **main 分支 `packages/` 目录**找同名文件（条目无 `version` 时取 `{id}_*.zip` 中最高版本）。包下载按插件商店设置的镜像前缀加速，默认 CDN 节点，失败依次回退备用节点与直连；镜像地址留空则直连，压缩包 ≤ 16 MiB。安装前校验清单 `publisher` 必须等于条目 `author`，清单 `repository` 必须与条目一致，否则拒绝。

### 上传到商店

App 商店页的上传按钮：选择 `.zip` → 首次上传时弹窗填写「作者名」（必填，之后固定复用）→ 以 `multipart/form-data`（`file` + `uploader`）匿名 POST 到 `https://api.aivapp.cn/upload` 进入待审。后续流程在商店服务端完成：人工审核 → 写入仓库 `packages/{id}_{version}.zip` 与 `index.json`（main 分支）。文件名中的 `id` 第一段须为作者名、不能以 `aiverse` 开头。

### 通过 PR 提交到商店仓库

除了在 App 内上传，也可以直接向商店仓库 [yhdmgf/aiverseRules](https://github.com/yhdmgf/aiverserules) 提 Pull Request，把源码、插件包和索引条目一起提交。这种方式适合希望源码公开可审阅、后续持续维护的插件。

**仓库结构**

```text
aiverseRules/
├── index.json          # 插件索引（plugins 数组，含 id / version / package_url 等）
├── packages/           # 插件包，文件名 {id}_{version}.zip
├── sources/            # 审核通过后展开的源码，目录名与插件 id 同名
└── icons/              # 插件图标，文件名 {id}.png
```

**提交流程**

1. Fork 仓库并克隆到本地：

   ```bash
   git clone https://github.com/<你的用户名>/aiverseRules.git
   cd aiverseRules
   ```

2. 在 `sources/` 下新建与插件 id 同名的目录，放入清单与源码：

   ```text
   sources/<作者名>.<插件名>/
   ├── plugin.json       # 清单（必需）
   ├── dist/main.js      # 入口脚本（按 runtime.entry）
   ├── assets/           # 静态资源（可选）
   └── README.md         # 插件说明（建议）
   ```

3. 按 `plugin.json` 的 `runtime.entry` 打包，把插件目录打成 `{id}_{version}.zip`（zip 根目录直接是 `plugin.json`，不要多套一层目录），放到 `packages/`。
4. 在 `index.json` 的 `plugins` 数组里加一条（字段约束见[索引来源](#索引来源)），`package_url` 指向 `packages/` 下的包。
5. 建分支提交并推送，然后在 GitHub 向 `main` 发起 PR，说明插件用途与所需权限：

   ```bash
   git checkout -b feat/add-<插件id>
   git add sources/ packages/ index.json
   git commit -m "feat(plugin): 新增 <插件id> v1.0.0"
   git push origin feat/add-<插件id>
   ```

**CI 自动检查**

PR 改动涉及 `sources/**`、`packages/**` 或 `index.json` 时，仓库工作流会依次跑三段校验，检查变绿后再请人 review：

| 校验脚本 | 检查内容 |
| --- | --- |
| `validate_index.py` | `schema_version` 为 1；`id` 形如 `作者名.插件名`；`author` 与 `id` 首段一致；版本为合法 semver；`tags` 取值合法；`name` / `description` 非空（字符串或语言映射） |
| `validate_packages.py` | zip 可解压；无路径穿越、绝对路径、反斜杠；根目录含 `plugin.json`；清单 `id` 合法、`publisher` 与 `id` 首段一致、`manifestVersion` 为 1、`version` 合法、`runtime.entry` 在包内存在；单文件 ≤ 2 MB、整包 ≤ 16 MB、文件数 ≤ 2000；不含禁止的可执行文件 |
| `validate_sources.py` | 源码目录名等于插件 `id`；含合法 `plugin.json`；`publisher` 与 `id` 首段一致；`manifestVersion` 为 1；`version` 为合法 semver |

**审核标准**

- 包内必须含 `plugin.json`，`manifestVersion` 为 1，`publisher` 与 `id` 首段一致。
- 不得包含 `.php` / `.exe` / `.sh` / `.so` / `.dex` / `.apk` / `.jar` / `.wasm` / `.class` / `.py` 等可执行或脚本文件。
- 不得有路径穿越（`..`、绝对路径、反斜杠）。
- 单文件 ≤ 2 MB，整包解压后 ≤ 16 MB。
- 只声明插件实际需要的能力，不申请与功能无关的权限。

> 不想走 PR 也可在 App 插件管理页打包上传进入待审队列，管理员人工检查通过后同样发布到本仓库，并把源码展开到 `sources/`。

### 更新

App 启动后静默检查所有已安装插件（逐来源，单个来源失败只跳过）；检测到可升级版本时聊天页底部出现「检测到 N 个插件可更新」提示条；插件管理页「已安装」标签提供「全部更新」，串行完成下载 → 预览 → 校验 → 安装，单个失败不阻断其余。在线更新依赖 `version` 变化，发布新版本务必递增。商店列表变更后需下拉刷新。

## 排错对照表

| 现象 | 常见原因 |
| --- | --- |
| 压缩包根目录里没有 `plugin.json` | 打包多嵌套了一层目录 |
| `UNSUPPORTED_FIELD` / `UNSUPPORTED_CONTRIBUTION` | 清单里有不存在的键；宿主不忽略未知字段 |
| `FIELD_MISSING: runtime` | 有 tools / hooks / sessionSources，或 uiEntries 带 handler，却没声明 `runtime` |
| `FIELD_INVALID: contributes` | 写了 `contributes` 但 16 项全空 |
| `FIELD_INVALID: *.mode` | hook 的 `mode` 与事件模式不一致 |
| `FIELD_MISSING: contributes.backup` | 声明了 `backup.*` 事件或 `backup.data` 槽位却没声明 `backup` |
| `FIELD_MISSING: contributes.hooks` | 声明了 `backup.data` 却没有 `backup.export.before` hook |
| `FIELD_INVALID: uiEntries[i]` | `page` 与 `handler` 不是恰好一个；`settings.*` 写了 handler；动作槽写了 page；`backup.data` 带了 page / handler / confirm |
| `FIELD_INVALID: uiEntries[i].slot` | 同一槽位超过 2 条（`backup.data` 超过 1 条） |
| `API_INCOMPATIBLE` | `pluginApi` 范围不包含 `1.0.0` |
| `FILE_MISSING` | 清单引用的文件不存在或不在包内，注意大小写 |
| `CONTENT_INVALID` | 技能 / 子代理正文为空；子代理声明了 `provider` / `model`；schema 根不是 `type: object`；MCP 文件无 server；文件超过类型上限 |
| `PLUGIN_RUNTIME_UNAVAILABLE` | 容器未安装 / 未初始化，先用「终端」初始化 |
| `METHOD_UNKNOWN` | 调用了不存在的 `host.*`；用 `npm run check:host-methods` 对账 |
| `MODEL_ACCESS_NOT_DECLARED` / `SHIZUKU_NOT_DECLARED` / `SSH_NOT_DECLARED` / `OVERLAY_NOT_DECLARED` | 未声明对应授权型贡献 |
| `SHIZUKU_NOT_READY` / `SHIZUKU_NOT_AUTHORIZED` / `SSH_NOT_AUTHORIZED` / `OVERLAY_DENIED` / `OVERLAY_SYSTEM_PERMISSION_MISSING` | 使用者未在插件详情开启授权，或系统条件不满足（Shizuku 未运行、App 无悬浮窗权限） |
| `TOO_LARGE` / `PATH_DENIED` / `PATH_INVALID` | 文件超过读写上限、试图修改根目录、路径含非法段 |
| `TOOL_NOT_ALLOWED` | 经 `tools.execute` 调用了 `plugin__` 工具或需要会话的工具 |
| `REPOSITORY_MISMATCH` / publisher 校验失败 | 商店条目与包内清单的 `repository` / `author` 不一致 |

日志：进程启动、调用失败、hook 超时与熔断、浮层创建失败都写入应用日志，「设置 → 日志」搜索插件 ID 或 `Plugin`。handler 返回 `logs` 可主动写日志。修改 `plugin.json` 后需重载或重新导入，宿主不监听已安装插件的清单变化。
