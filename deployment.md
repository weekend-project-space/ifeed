# iFeed 部署指南

本文档详细说明如何部署 iFeed 应用。支持 Docker Compose 一键部署（推荐）和手动构建部署。

## 前置要求

-   **Docker & Docker Compose**: 推荐使用最新版本。
-   **Java 21**: 如果需要手动构建后端。
-   **Node.js 20+**: 如果需要手动构建前端。

## 架构概览

iFeed 由以下组件组成：
-   **Frontend**: Vue 3 + Vite 单页应用。
-   **Backend**: Spring Boot 3.5 应用。
-   **Database**: PostgreSQL 16 (启用 pgvector 插件) 用于存储业务数据和向量数据。

## 使用 .env 配置后端

后端会显式加载**当前工作目录**下的 `.env`，YAML 中只保留变量引用和普通默认值。
`application-rel.yml` 使用同一组变量，启用 `rel` 时也会读取 `.env` 中的配置。

首次配置时，在项目根目录执行：

```bash
cp -n .env.example .env
chmod 600 .env
openssl rand -hex 32
```

`cp -n` 保留已有 `.env`。将生成的随机字符串填入 `APP_JWT_SECRET`，并填写数据库及模型服务参数。
JWT 密钥至少需要 32 个 UTF-8 字节；生产环境各实例使用相同密钥，修改它会使已有 JWT 失效。
完整变量清单见 [`.env.example`](./.env.example)。

`.env`、`.env.local` 等本地配置已加入 Git 忽略规则，也不会进入 Docker 构建上下文；仓库只提交示例文件。

### 文件格式和加载规则

- 使用不带外层引号的单行 `KEY=value`，支持以 `#` 开头的注释，不写 `export`。
- 后端通过 `spring.config.import` 按 Java properties 格式读取；反斜杠写成 `\\`，值中的空格可写成 `\ `。
- RSSHub 列表、内网主机白名单使用英文逗号分隔，留空表示空列表。
- 进程环境变量、JVM 系统属性和命令行参数可以覆盖 `.env`，方便容器和部署平台注入配置。
- 修改 `.env` 后需要重启后端，文件不会自动热更新。
- `.env` 仅供后端使用；前端仍使用 `frontend/.env.development` 等 Vite 配置。

从 IDE 或其他目录启动时，将工作目录设置为项目根目录，或通过**进程环境变量**指定路径：

```bash
IFEED_ENV_FILE=/absolute/path/to/.env java -jar ifeed-app/target/ifeed-app-0.0.1-SNAPSHOT.jar
```

`IFEED_ENV_FILE` 必须在进程启动前指定，不能依靠目标 `.env` 文件配置它自身的加载路径。

### 主要变量

| 变量名 | 说明 |
|:---|:---|
| `SPRING_PROFILES_ACTIVE` | 默认 `rel` |
| `SERVER_PORT` | HTTP 端口，默认 `8080` |
| `PG`、`PG_PORT`、`PG_DATABASE` | 数据库主机、端口、数据库名 |
| `PG_USERNAME`、`PG_PASSWORD` | 数据库用户名、密码 |
| `DB_POOL_SIZE`、`DB_CONNECTION_TIMEOUT` | 连接池大小、连接等待超时（毫秒） |
| `APP_JWT_SECRET` | JWT 密钥，必须填写，没有仓库默认密钥 |
| `APP_JWT_WEB_TTL`、`APP_JWT_MCP_TTL` | 网页和 MCP 凭证有效期 |
| `RSS_FETCH_THREADS`、`RSS_FETCH_DELAY` | 抓取线程数、定时间隔 |
| `RSSHUB_URLS` | RSSHub 备用实例地址列表 |
| `RSS_ALLOWED_PRIVATE_HOSTS` | 明确信任的内网 RSS/RSSHub 主机名或 IP，默认空 |
| `AI_ENABLED`、`AI_BASE_URL`、`AI_API_KEY`、`AI_MODEL` | 自定义 AI 服务配置 |
| `EMBEDDING_*`、`EMBEDDING_MINI_*` | 向量服务配置 |
| `SPRING_AI_OPENAI_*`、`SPRING_AI_CHAT_MODEL`、`SPRING_AI_EMBEDDING_*` | Spring AI 使用的聊天、向量服务配置 |
| `VECTOR_DIMENSIONS` | 向量表维度，必须与现有数据库及模型输出一致 |
| `SYSTEMONE_*` | SystemOne 地址、模型与超时 |
| `OAUTH_LINUX_DO_*` | Linux.do 客户端和回调配置，使用第三方登录时填写 |

`app.ai.provider` 和 `spring.ai.openai` 是现有代码中两组独立的配置入口，示例分别保留了变量；
填写时对应实际使用的服务。无鉴权的本地模型服务可以使用示例中的 `unused` API Key，需要鉴权的服务填写真实值。

## Docker Compose 部署 (推荐)

### 1. 准备初始化脚本

在项目根目录下创建 `init/postgres` 目录，并放置 PostgreSQL 初始化脚本。

**PostgreSQL 初始化脚本** (`init/postgres/init.sql`):

```sql
CREATE DATABASE i_feed;

CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE article_embeddings (
    id BIGSERIAL PRIMARY KEY,
    content TEXT,
    metadata JSONB,
    embedding vector(1024)
);
CREATE INDEX ON article_embeddings USING ivfflat (embedding vector_cosine_ops);
```

### 2. 创建 docker-compose.yml

在项目根目录下创建一个 `docker-compose.yml` 文件：

```yaml
services:
  ifeed-app:
    image: ifeed/ifeed:latest 
    ports:
      - "${SERVER_PORT:-8080}:${SERVER_PORT:-8080}"
    env_file:
      - .env
    environment:
      - PG=postgres
    depends_on:
      - postgres
    restart: always

  postgres:
    image: pgvector/pgvector:pg17
    ports:
      - "5432:5432"
    environment:
      - POSTGRES_DB=postgres # 默认连接库，init.sql 中会创建 i_feed
      - POSTGRES_USER=${PG_USERNAME:-i_feed}
      - POSTGRES_PASSWORD=${PG_PASSWORD:?Set PG_PASSWORD in .env}
    volumes:
      - ./data/postgres:/var/lib/postgresql/data
      - ./init/postgres:/docker-entrypoint-initdb.d # 挂载初始化脚本
    restart: always

```

### 启动服务

```bash
docker-compose up -d
```

### 或 docker run

```
docker run -d \
    --name ifeed-app \
    -p 8080:8080 \
    --mount type=bind,src="$(pwd)/.env",dst=/app/.env,readonly \
    --restart always \
    ifeed/ifeed:latest
```

此方式由后端直接读取挂载的文件，格式与本地启动一致。Docker Compose 的 `env_file` 由 Compose 解析，
如果配置值含有需要 properties 转义的字符，也可改为同样的只读文件挂载。
数据库地址 `PG` 必须能从容器访问；上面的 Compose 示例会覆盖为服务名 `postgres`。
如修改了 `PG_DATABASE`，还需同步下面初始化 SQL 中的数据库名。

访问 `http://localhost:8080` 即可使用。

## 手动构建与部署

### 1. 构建前端

```bash
cd frontend
npm install
npm run build
```
构建产物位于 `frontend/dist` 目录。Spring Boot 配置会自动将 `classpath:/static` 映射到前端资源，因此需要将 `dist` 内容复制到后端的资源目录（如果不是打包在同一个 Jar 中，通常需要 Nginx 反代）。

**注意**: 当前项目的构建流程中，后端 Jar 包通常不包含前端资源，建议使用 Nginx 部署前端，反向代理 API 请求到后端。

### 2. 构建后端

```bash
# 在项目根目录
./mvnw clean package -DskipTests
```
构建产物位于 `ifeed-app/target/ifeed-app-0.0.1-SNAPSHOT.jar`。

### 3. 运行

确保 PostgreSQL 已启动并配置正确。

**注意**: 对于手动安装的 PostgreSQL，必须安装并启用 `pgvector` 扩展，并初始化向量表：

1.  安装 `pgvector` (参考 [官方文档](https://github.com/pgvector/pgvector)).
2.  在数据库中执行以下 SQL 初始化语句:

```sql
CREATE DATABASE i_feed;

CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE article_embeddings (
    id BIGSERIAL PRIMARY KEY,
    content TEXT,
    metadata JSONB,
    embedding vector(1024)
);
CREATE INDEX ON article_embeddings USING ivfflat (embedding vector_cosine_ops);
```

```bash
# 从项目根目录运行，自动读取这里的 .env
java -jar ifeed-app/target/ifeed-app-0.0.1-SNAPSHOT.jar
```

## Nginx 配置示例 (前后端分离部署)

```nginx
server {
    listen 80;
    server_name your-domain.com;

    # 前端静态资源
    location / {
        root /path/to/frontend/dist;
        index index.html;
        try_files $uri $uri/ /index.html;
    }

    # 后端 API 代理
    location /api {
        proxy_pass http://localhost:8080;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
    }
}
```
