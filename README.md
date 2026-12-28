<div align="center">
    <h1>🎬 倒映TV · DaoYingTV</h1>
    <p>自托管的 CMS 视频源聚合与 TMDB 片库浏览</p>
</div>

倒映TV 把你自行配置的 CMS 视频源和可选的 TMDB 片库放在同一个观影界面里。项目本身不内置视频源；TMDB 提供的是影片资料，不提供播放地址。

## ✨ 功能

- 🎬 **发现影片**：浏览自选 CMS 源；启用 TMDB 后，可按热门和分类找片，再匹配播放源。
- 🔍 **统一搜索**：跨源搜索并合并同片结果，也可只搜当前来源或查 TMDB 片库。
- ⚙️ **视频源管理**：添加、检测、排序、批量导入导出，支持远程订阅。
- ▶️ **播放和个人片库**：倍速、续播、收藏、观看记录和本地备份，不自动跨设备同步。
- 🎨 **浅色和深色**：可在设置切换，Android TV 默认深色。
- 🤖 **可选 AI 总结**：在有简介的 CMS 详情页手动触发，不会自动调用模型。

## 🚀 安装与使用

- 📺 **Android TV**：按 [TV 指南](./apps/tv/README.md) 安装，包括 [用 Agent 安装](#用-agent-安装到-android-tv)。配置 CMS 源即可使用；TMDB 和 AI 总结可通过倒映TV 服务开启。

在「设置 → 视频源」添加你有权访问的 CMS 源。想开启 TMDB 或 AI 总结，见 [后端配置](./docs/deployment.md#后端配置)。

### 用 Agent 安装到 Android TV

使用 Claude Code、Codex、WorkBuddy、豆包工作等 Agent，复制下面的提示词，并将设备地址替换成自己的电视或投影仪地址。

```text
请克隆 https://github.com/consistent-k/DaoYingTV 到本地，按照 apps/tv/README.md
准备构建环境并生成 Android TV 调试 APK，使用 ADB 安装到我的设备：<IP:端口或 ADB 序列号>。
只操作这台设备。

已有同包名、同签名应用时直接覆盖安装，保留原有数据。需要设备授权、
卸载应用或清除数据时先询问我。不要修改现有视频源和服务设置。
安装完成后确认应用版本并验证能正常启动。
```

### 用 Agent 查找视频源

可以让 Agent 在 GitHub 上检索 CMS 接口，自动检测、整理并生成倒映TV 可直接导入的视频源文件。

```text
请在 GitHub 上查找兼容倒映TV（https://github.com/consistent-k/DaoYingTV）
的 CMS 视频源，按以下步骤完成：

1. 搜索 CMS API、CMS JSON、视频源配置等关键词，查看公开仓库中的 README、
   JSON 配置及接口说明，提取实际 HTTP(S) 接口地址，不使用影片网页地址。
2. 逐个检测接口：使用 ac=list 查询分类，使用 ac=detail&pg=1 查询列表。
   响应应为 JSON，code=1，分类包含 class 数组及 type_id、type_name，
   列表包含 list 数组及 vod_id、vod_name。剔除无法访问或格式不兼容的源。
3. 对有效地址去重，按接口响应速度排序，不做视频下载或播放测试。
4. 生成 video-sources.json，内容为标准 JSON 数组，每项包含 name（名称）、
   url（CMS 接口地址）、description（备注）、enabled（默认 true）。
   最多 250 条，文件不超过 1 MB，不包含账号、密码或 Token。

另行汇总来源仓库、检测结果及有效源数量，不把说明文字混入 JSON。
```

在「设置 → 视频源」导入生成的 JSON 文件；Android TV 也可以通过手机扫码设置导入。

## 🌐 部署

Web 和 Hono API 支持整站部署到 Vercel，也支持使用 Docker Compose 部署。部署入口、更新命令和可选后端配置见 [部署指南](./docs/deployment.md)。

## 📸 界面展示

**发现首页 · 深色**

![倒映TV 深色发现首页：精选推荐与热门影片](./apps/frontend/docs/images/home.png)

**搜索中心 · 浅色 · 查片库（TMDB）**

![在 TMDB 片库中搜索《秒速五厘米》，对比 2007 年动画版和 2025 年真人版](./apps/frontend/docs/images/search.png)

**影片详情 · 《秒速五厘米》（2007）**

![《秒速五厘米》（2007）的影片详情、评分和作品资料](./apps/frontend/docs/images/play.png)

候选来源取决于已配置的视频源；同名影片可能有不同版本，选择前请核对年份。

## 💻 参与开发

本地启动、项目结构、API 示例和桌面打包见 [贡献指南](./CONTRIBUTING.md)，代码约定见 [AGENTS.md](./AGENTS.md)。

## 🚨 使用说明与免责声明

倒映TV 不内置视频源、不托管影片，也不提供播放授权。请仅配置有权访问的来源。项目代码采用 [MIT 许可证](./LICENSE)，该许可不授予使用第三方影片及其资料的权利。

[完整声明](./packages/shared/assets/legal/disclaimer.zh-CN.json)与 Web、桌面端和 Android TV 内展示的文案相同。
