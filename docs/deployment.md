# 倒映TV 部署指南

Web 和 Hono API 一起部署。可选择 [Vercel](#vercel) 或 [Docker Compose](#docker-compose)，两种方式各自独立。

## Vercel

<a href="https://vercel.com/new/clone?repository-url=https%3A%2F%2Fgithub.com%2Fconsistent-k%2FDaoYingTV&amp;project-name=daoyingtv&amp;repository-name=DaoYingTV"><img src="https://vercel.com/button" alt="部署到 Vercel"></a>

登录 Vercel 并按提示创建项目。默认用仓库根目录，选 Vite、Node.js 24；根目录的 [`vercel.json`](../vercel.json) 会构建 Web 和 Hono API，同一个 Vercel 项目、同一个域名，不需要另配后端地址。部署时不必填写环境变量。按需配置站点密码、TMDB 或 AI，并重新部署使配置生效。

> 不配置站点密码时，用户无需登录，CMS 搜索、播放源匹配和已配置的 TMDB、AI 总结照常使用。公开部署时访客也能使用你配置的 API 额度；如果只想自己用，建议开启站点密码。HTTPS 由 Vercel 提供。

## Docker Compose

<a href="../docker-compose.prod.yml"><img src="https://img.shields.io/badge/Docker-Compose-2496ED?style=for-the-badge&amp;logo=docker&amp;logoColor=white" alt="Docker Compose 部署"></a>

在服务器的一个新目录执行。不用克隆项目，也不用构建镜像：

```bash
curl -fsSLo docker-compose.prod.yml https://raw.githubusercontent.com/consistent-k/DaoYingTV/main/docker-compose.prod.yml
docker compose -f docker-compose.prod.yml pull
docker compose -f docker-compose.prod.yml up -d --no-build
```

默认从 Docker Hub 拉取 [Web](https://hub.docker.com/r/consistentlab/daoyingtv-web/tags) 和 [API](https://hub.docker.com/r/consistentlab/daoyingtv-api/tags) 镜像，并启动 Redis。Web 默认只监听服务器本机的 [http://127.0.0.1:3000](http://127.0.0.1:3000)，远程访问需配置反向代理。升级时在同一目录重跑后两条命令。

## 后端配置

本地开发将变量写入 `apps/backend/.env`；Vercel 将变量填到项目的 Environment Variables。Docker 在 Compose 同目录的 `.env` 中读取站点鉴权和 TMDB 变量；AI 变量需通过 Compose 覆盖文件或 `backend.environment` 显式传入容器。不要提交密钥。

| 环境变量 | 用途 |
| --- | --- |
| `DAOYINGTV_SITE_PASSWORD` | 由部署者设置的站点密码，长度为 12–256 个 UTF-16 代码单元（有些字符，如部分表情，会占两个代码单元）。Web 和 TV 使用同一密码。 |
| `DAOYINGTV_AUTH_SECRET` | 独立的令牌签名密钥，至少 32 个字符；可用 `openssl rand -hex 32` 生成，不要与站点密码相同。 |
| `TMDB_ENABLED` | 设为 `true` 启用 TMDB。还需要提供下面的 Token。 |
| `TMDB_API_TOKEN` | TMDB API 访问令牌。 |
| `TMDB_BASE_URL` | 可选，默认 `https://api.themoviedb.org/3`。可换成同样以 `/3` 结尾的代理地址。 |
| `LLM_API_KEY`、`LLM_MODEL` | 可选，分别为 AI 总结的模型服务密钥和模型名，二者都要配置。 |
| `LLM_BASE_URL` | 可选，OpenAI 兼容接口的基础地址；不填则使用 `https://api.openai.com/v1`。 |
| `REDIS_URL`、`CACHE_TTL` | 可选，Redis 连接地址及缓存有效期（秒，默认 60）。 |
| `BANNED_KEYWORDS` | 可选，覆盖后端默认过滤词，多个词用英文逗号分隔。 |

使用 [Cloudflare Worker 示例](../cloudflare/tmdb-proxy.js)时，把 `TMDB_BASE_URL` 设置成 `https://你的Worker域名/3`。Token 仍由后端传入；该 Worker 只代理 API，海报和背景图仍由浏览器访问 `image.tmdb.org`。

- **站点验证**：Vercel、Docker 和本机开发使用同一套规则：同时配置站点密码与签名密钥即要求登录，两项都不填则免登录；只填一项或配置不合规时，受保护接口不会放行。HTTP 也能使用站点鉴权，但密码和会话不会加密，公网请使用 HTTPS。登录尝试有单实例限制；公开生产服务建议再设置平台侧分布式限流。密码变更后如需让所有会话立即失效，同时更换签名密钥。
- **Docker**：两种 Compose 部署都将后端日志保存到 Compose 文件同级的 `./logs`，控制台日志仍可用 `docker logs` 查看。API 默认仅监听 `127.0.0.1:8888`。绑定到公网前，请在外部反向代理配置访问保护。如果要从本地源码构建，在仓库根目录运行 `docker compose up -d --build`（基础配置不启动 Redis）。
- **Vercel**：如需跨实例共享缓存，配置外部 Redis；未配置时使用实例内存。日志输出到控制台；若关闭 Vercel 系统环境变量，显式设置 `DAOYINGTV_LOG_TO_FILE=false`。
- **验证**：刷新一个详情页，确认 `/api/daoyingtv/config` 返回 JSON，再实测搜索和匹配。启用 AI 时再测流式输出。封面和播放流仍由客户端直连。
