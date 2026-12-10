# WeiNews 智能问答

基于 **JDK 17 + Maven + Spring Boot 4.0.10 + Spring AI 2.0.3 + LangChain4j 1.24.1** 的可运行问答机器人。前端为原生 HTML/CSS/JavaScript，由 Spring Boot 同源托管，无需单独构建前端。

当前功能：中文聊天页面、SSE 流式回复、多轮上下文、天气查询工具、静态订单查询工具、Qdrant 文档知识库、四种文档切分、检索来源展示、刷新恢复会话、清空会话、参数校验和友好错误提示。默认连接 DeepSeek，通过 OpenAI 兼容的 Chat Completions 接口接入。

LangChain4j 的 `AiServices` 负责聊天模型请求、流式输出和工具调用循环；`@Tool` / `@P`、`DefaultToolExecutor` 负责天气、订单和技能参考工具的声明、参数 Schema 生成与执行。Spring AI 仍用于文档切分时的 `ChatModel` 接口和 OpenAI 兼容模型配置，不再驱动聊天工具循环。RAG 在聊天前自动检索，通过独立的 OpenAI Java SDK Embedding 客户端和 Qdrant REST 客户端实现，默认向量模型为阿里云百炼 `qwen3.7-text-embedding-flash`。无需额外部署 Python LangChain 服务。通用联网检索和用户登录尚未实现。

## 环境准备

- JDK **17**。Maven 编译目标固定为 Java 17；构建时会检查 Java 版本。
- 已包含 Maven Wrapper，固定 Maven **3.9.11** 并校验下载文件的 SHA-256。首次运行需要网络下载 Maven 和依赖，也可使用本机 Maven 3.9+。
- Node.js **22+** 仅用于前端解析器测试，启动和打包应用不需要 Node.js。

macOS 切换当前终端的 JDK：

```bash
export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
export PATH="$JAVA_HOME/bin:$PATH"
java -version
./mvnw -version
```

其他系统将 `JAVA_HOME` 指向本机 JDK 17。Windows 下使用 `mvnw.cmd` 替代 `./mvnw`。

## 配置与启动

可以先不配置密钥运行，查看聊天页面和待配置提示：

```bash
./mvnw spring-boot:run
```

要进行真实问答，先复制配置示例，编辑 `.env` 中的密钥：

```bash
cp .env.example .env
```

`.env` 已被 Git 忽略。Spring Boot **不会自动加载** `.env`，在同一终端中导出变量后启动：

```bash
set -a
source .env
set +a
./mvnw spring-boot:run
```

打开 **http://127.0.0.1:8888**。Enter 发送，Shift + Enter 换行；点击“开始新对话”会立即清空当前会话。

IDEA 运行 `ChatApplication` 时，可在 Run Configuration 的 Environment variables 中填写以上环境变量。也可复制根目录的 `application-local.properties.example` 为 `application-local.properties` 并填写密钥；此本地文件自动加载、已被 Git 忽略，工作目录需要是项目根目录。不要将真实密钥写入共享的 `application.yml`。

| 环境变量 | 默认值 | 含义 |
| --- | --- | --- |
| `AI_API_KEY` | 未配置 | 模型提供商的 API 密钥，只保存在服务端 |
| `AI_BASE_URL` | `https://api.deepseek.com/v1` | 模型 API 基础地址 |
| `AI_MODEL` | `deepseek-flash` | 保留当前项目配置；须使用账户实际支持、具备 Tool Calling 能力的模型 |
| `SERVER_PORT` | `8888` | HTTP 端口 |
| `SERVER_ADDRESS` | `127.0.0.1` | 默认仅监听本机 |

**Spring AI 2.x 使用 OpenAI SDK，`AI_BASE_URL` 需要包含 `/v1` 或提供商的等效路径前缀。** 客户端追加 `/chat/completions`。例如 DeepSeek 可设置 `AI_BASE_URL=https://api.deepseek.com/v1` 和 `AI_MODEL=deepseek-chat`；实际模型权限由提供商账户决定。

系统提示词和模型超时配置位于 `src/main/resources/application.yml`。密钥变更后需要重启应用。若启动失败，先检查 `JAVA_HOME`；若问答报错，检查密钥、基础地址、模型名称和服务端网络连通性。

## 天气问答

重启应用并开始新会话，可以直接提问：

- “北京市明天天气怎么样？需要带伞吗？”
- “上海未来三天的天气预报。”
- 在明确城市后继续问：“那后天呢？”

天气来自 [Open-Meteo](https://open-meteo.com/)；地名搜索数据来自 GeoNames。默认公共接口不需要额外密钥，应用服务端需要能访问 `geocoding-api.open-meteo.com` 和 `api.open-meteo.com`。公共接口适用于开发和非商业用途；商业部署需按 Open-Meteo 当前条款选用相应服务。

调用过程：用户提问 → 模型选择 `searchWeatherLocations` → LangChain4j 执行城市搜索 → 模型选择 `getWeatherForecast` → 查询城市坐标与预报 → 工具结果传回模型 → 流式输出自然语言回答。工具选择由模型的 Tool Calling 能力驱动，系统提示要求先查工具再回答；没有通过城市关键词硬编码天气答案。

`searchWeatherLocations(city, countryCode)` 支持中文或英文城市名、可选两位国家代码，返回候选地点及 `locationId`；同名城市需结合上下文或请用户确认。`getWeatherForecast(locationId, startDayOffset, days)` 支持目的地当地今天起七天内的天气，今天为偏移0、明天为1、后天为2。超出范围直接拒绝，不查询历史天气。

结果包含实际日期、城市与省份/国家、时区、摄氏温度、风速（km/h）、降水量（mm）、降水概率（%）、来源和 UTC 查询时间。当前天气是模型估算，并非气象站实测；缺失数值保留 `null`，不会当作零。天气工具失败时将失败状态传回模型，提示其明确说明无法查询。单次天气 HTTP 请求超时8秒，每轮问答共享最多8次工具调用，超出会中止本轮，防止模型无限调用工具。

如需接入兼容的自托管 Open-Meteo 服务或测试服务，可设置 `WEATHER_GEOCODING_BASE_URL` 与 `WEATHER_FORECAST_BASE_URL`，默认分别为 `https://geocoding-api.open-meteo.com/v1` 和 `https://api.open-meteo.com/v1`。这两个地址是服务端配置，模型不能指定任意请求地址。其他天气提供商需要实现对应客户端，不能仅替换 URL。

如果普通聊天正常但天气查询失败，先检查模型是否支持工具调用、后端日志以及两个天气域名的网络连通性。模型与天气服务的失败不会提供真实天气，不能当成成功查询。测试使用本地模拟模型与天气服务，不消耗真实 DeepSeek 额度。

## 静态订单查询

订单数据定义在 `src/main/java/cn/weinews/chat/order/StaticOrderRepository.java`，使用不可变 Map 保存，不需要数据库或额外 API Key。以下均为虚构的演示数据：

| 订单号 | 商品 | 数量 | 人民币总金额（元） | 状态 |
| --- | --- | --- | --- | --- |
| `202612020001` | 无线蓝牙耳机 | 1 | 199.00 | 已发货 |
| `202612020002` | 机械键盘 | 1 | 329.00 | 待发货 |
| `202612020003` | 笔记本电脑支架 | 2 | 178.00 | 已完成 |

重新编译并重启 `ChatApplication`，开始新对话后输入“查询订单 202612020001”，也可以直接输入订单号。模型应调用 `queryOrder(orderNo)`，按完整字符串精确查找：命中返回 `SUCCESS` 和订单信息，未命中返回 `NOT_FOUND` 与“没有查到该订单，请核对订单号”。仅去掉首尾空白，不做模糊匹配，也不会去掉前导零。缺少订单号时先询问；工具收到空值或超过64个字符的参数会返回 `INVALID_ARGUMENT`。回答只使用工具返回的字段，并注明静态演示数据，不编造物流、付款或收货人信息。

可用 `999999999999` 测试未命中，用“帮我查询订单”测试补充订单号。订单查找在本地完成，但自然语言聊天仍需要已配置、支持 Tool Calling 的模型。此实现只保存虚构订单，不包含真实客户信息或订单权限系统。

工具由 `tools/LangChainAgentConfiguration.java` 装配进 LangChain4j `AiServices`，天气、订单和技能参考工具共享每轮最多 8 个工具调用轮次。后续新增 Tool 类时，将对应 Bean 加入 `ChatAgentTools`；现有工具类新增公开的 `@Tool` 方法则会自动生成工具定义。所有工具名必须唯一。修改静态订单 Map 或工具代码后需重新编译并重启。

## Qdrant 文档知识库（RAG）

打开 **http://127.0.0.1:8888/knowledge.html**，也可以从聊天页点击“文档知识库”。流程是：上传 → 选择切分方式和参数 → 切分预览 → 确认入库 → 等待“已入库” → 返回聊天提问。预览不会自动入库，刷新页面后可以点击文档名称继续操作。支持查看片段、删除文档、入库失败后重试；后台入库期间可以离开页面。

### 启动 Qdrant 与配置百炼 Embedding

**DeepSeek 聊天模型不能替代 Embedding 模型。** 当前使用阿里云百炼 **`qwen3.7-text-embedding-flash`** 生成向量，采用 OpenAI Java SDK 的 `client.embeddings().create(...)` 写法，聊天仍使用原有 DeepSeek。

先安装 Docker（含 Compose），在项目根目录启动 Qdrant：

```bash
docker compose up -d qdrant
```

在 IDEA 的 `ChatApplication` → Edit Configurations → Environment variables 中添加以下变量，保留已有的 DeepSeek 配置，然后重启应用：

```text
QDRANT_URL=http://127.0.0.1:6333
EMBEDDING_BASE_URL=https://你的业务空间ID.cn-beijing.maas.aliyuncs.com/compatible-mode/v1
EMBEDDING_MODEL=qwen3.7-text-embedding-flash
DASHSCOPE_API_KEY=你的百炼APIKey
```

`EMBEDDING_BASE_URL` 请以百炼控制台中对应业务空间、地域的 **OpenAI 兼容基础地址**为准，上例为北京地域，需替换业务空间 ID。只填写到 `/compatible-mode/v1`，SDK 会追加 `/embeddings`；不要填写 DashScope 原生的 `/api/v1/services/...` 地址。API Key 应属于对应业务空间、地域，并有该模型的调用权限。百炼密钥与 DeepSeek 密钥分开配置；`EMBEDDING_API_KEY` 若设置，会优先于 `DASHSCOPE_API_KEY`，不需要 OpenAI 平台的密钥。

也可将 `application-local.properties.example` 中的 `app.rag.*` 配置追加到已有的本地配置文件；不要覆盖已配置的聊天密钥。终端启动时可导出同名环境变量；`.env.example` 提供完整示例，但 `.env` 仍需手动加载。

Java 调用核心写法如下，实际代码见 `knowledge/EmbeddingClient.java`：

```java
OpenAIClient client = OpenAIOkHttpClient.builder()
    .baseUrl(baseUrl) // 百炼 OpenAI 兼容地址
    .apiKey(apiKey)   // 百炼密钥
    .timeout(Duration.ofSeconds(60))
    .maxRetries(0)
    .build();

EmbeddingCreateParams params = EmbeddingCreateParams.builder()
    .model("qwen3.7-text-embedding-flash")
    .inputOfArrayOfStrings(chunks)
    .encodingFormat(EmbeddingCreateParams.EncodingFormat.FLOAT)
    .build();
var embeddings = client.embeddings().create(params).data();
```

SDK 依赖 `com.openai:openai-java-client-okhttp` 固定为4.101.0，与现有 Spring AI 引入的 OpenAI core 版本一致。客户端复用连接，超时60秒、无自动重试，每批最多16条（低于该模型20条的上限）。使用模型默认1024维，不额外传 `dimensions`；Qdrant 在首次入库时按实际返回维度创建集合。文档、语义切分和问题检索使用同一个向量客户端。

模型和接口依据：[百炼文本向量同步接口官方文档](https://help.aliyun.com/zh/model-studio/text-embedding-synchronous-api)。免费额度及计费以控制台为准。

其他 OpenAI 兼容服务仍可通过配置切换。例如本地 Ollama 启动后执行 `ollama pull bge-m3`，配置 `EMBEDDING_BASE_URL=http://127.0.0.1:11434/v1`、`EMBEDDING_MODEL=bge-m3`、`EMBEDDING_API_KEY=`；空密钥时不发送 Authorization 头。托管 Qdrant 可以另配 `QDRANT_API_KEY`。向量服务必须在入库和检索时使用相同模型及端点。

| 配置 | 默认值 | 含义 |
| --- | --- | --- |
| `RAG_ENABLED` | `true` | 是否启用上传、入库和聊天检索 |
| `QDRANT_URL` | `http://127.0.0.1:6333` | Qdrant REST 地址 |
| `QDRANT_COLLECTION` | `weinews_knowledge_v1` | 集合名称，首次入库按实际向量维度创建，使用 Cosine |
| `QDRANT_API_KEY` | 空 | Qdrant 认证密钥 |
| `EMBEDDING_BASE_URL` | 未配置 | 独立向量服务的基础地址 |
| `EMBEDDING_MODEL` | `qwen3.7-text-embedding-flash` | 向量模型名称 |
| `DASHSCOPE_API_KEY` | 未配置 | 百炼 API Key，作为向量密钥的默认来源 |
| `EMBEDDING_API_KEY` | 使用 `DASHSCOPE_API_KEY` | 显式设置时覆盖百炼默认密钥，本地服务可设空 |
| `RAG_DATA_DIR` | `./data/knowledge` | 文档片段、切分参数和状态的本地持久化目录 |

页面会检查 Qdrant 连通性和向量模型配置是否填写，百炼地址还会检查密钥是否填写；向量服务的真实可用性在语义切分、入库或检索时确认。未配置向量服务时仍可预览固定/递归切分；没有已入库文档时，普通聊天不访问向量服务或 Qdrant。

### 切分与检索规则

| 方式 | 行为 | 预览时外部调用 |
| --- | --- | --- |
| 固定 Token | 按 Token 上限形成窗口，支持相邻片段重叠 | 无 |
| 递归切分 | 按段落、换行、句子、空白逐层拆分并合并，超长文本按 Token 截断 | 无 |
| 语义切分 | 计算相邻句子单元的向量相似度，低于阈值或超长时分段 | 向量模型 |
| LLM 切分 | 聊天模型返回连续原文单元的分组边界，程序校验边界并保留原文，超长组按 Token 再拆分 | 聊天模型 |

支持 UTF-8 TXT/Markdown、文本 PDF、DOCX；单文件最大10MB、PDF最多300页、抽取文字最多16万个字符，每份文档最多30000 tokens、256个片段，最多保存100份文档。扫描 PDF 需先 OCR，不支持旧版 `.doc`。片段上限128–2048 tokens，重叠不超过上限的一半。语义与 LLM 切分重叠必须为0，且最多256个句子单元；LLM 每批最多24个单元。语义切分阈值越高，通常切分越细。

Token 使用 jtokkit 的 `cl100k_base` 计数，不等同于 DeepSeek 或其他模型的原生分词器。语义与 LLM 预览可能产生模型费用，所有入库均调用向量模型。PDFBox/POI 负责提取文档文字，不保留原文件、图片、分页或复杂排版。

只有状态为 `READY` 的文档参与检索；入库失败的部分向量会被过滤，重试使用稳定的 point ID 覆盖写入。服务重启时将未完成的入库标为失败，可手动重试。每次提问先向量化问题，再从 Qdrant 取相关片段；默认前4个、Cosine最低分0.5，可在 `application.yml` 的 `app.rag.top-k` / `score-threshold` 调整。短追问会带上上一条用户问题帮助检索。

检索资料以不可信的原文上下文交给聊天模型；提示词要求根据资料回答、标注文件名和片段编号，内部知识缺少依据时明确告知。天气和订单继续使用原有工具。页面提供可展开的检索片段，它们是候选依据，并不表示模型实际引用了每一个片段。检索服务失败会明确报错，不会静默生成一条伪装为知识库答案的回复。`RAG_ENABLED=false` 可临时关闭检索。

可以上传 `assets/examples/差旅报销政策.md`，使用递归切分并入库，然后问：“根据差旅政策，市内交通费每天最多报销多少？需要什么凭证？”示例资料中的答案为每天100元、需要发票。

### 存储与使用边界

文档元数据及原文片段保存在 `RAG_DATA_DIR`，向量及检索所需片段保存在 Qdrant。备份、迁移时需一起保留本地目录和 Qdrant 数据卷。`docker compose stop` 保留数据；`docker compose down -v` 会删除 Qdrant 卷，请谨慎执行。当前文件目录适用于单个应用进程，不支持多个实例共同写入。

这是所有会话共享的知识库，没有用户鉴权或文档权限隔离。上传文字会在向量化和问答时发送至你配置的模型服务。更换向量模型或端点后需删除旧文档、选择新集合并重新上传入库；系统会检查模型配置指纹和向量维度，不会自动清空或重建已有集合。改变 `QDRANT_URL` / 集合时，也需要迁移数据或重新入库，本地“已入库”状态不会自动证明新服务中存在对应向量。

## 技能装配（Skill）

技能是把一类问题的处理流程写进文件，由服务端按需装配进 system prompt，而不是让用户每次粘贴说明。每个技能是 `skills/<name>/` 下的一个目录：

```text
skills/
  aftersale-triage/
    SKILL.md              # frontmatter + 处理流程正文
    references/           # 大体积资料，模型按需通过工具读取
      exception-codes.md
```

`SKILL.md` 用 `---` 包裹的 frontmatter 声明元数据，之后是正文：

```markdown
---
name: aftersale-triage
description: 当用户反馈订单异常（未收到、金额不符、重复扣款、要求退款）时使用。
triggers: 没收到, 退款, 重复扣款, 改地址
---

排查流程正文，用命令式写清步骤、判据和禁止事项。
```

三层装配规则：

1. **技能清单**：所有技能的 `name`、`description`、`triggers` 进入 system prompt，正文不进入。
2. **命中正文**：仅当问题命中某个技能时，才把该技能正文追加到 prompt；`app.skills.max-body-chars` 限制单次注入长度。
3. **参考资料**：`references/` 下的文件不进 prompt，模型需要时调用 `listSkillReferences` / `readSkillReference` 读取，单次最多返回 6000 字符，且只能读取已装配清单内的文件名。

路由顺序为：请求体显式传入的 `skill` → 触发词命中（命中越多、关键词越长得分越高）→ 不装配技能。命中时 SSE 会先发送一条 `skill` 事件，内容为技能名，便于前端展示或排查。

服务端同时记录路由日志，例如 `本轮技能 refund-policy（来源：自动路由，命中词：退款政策）`，来源为“请求指定”时说明是前端选定的技能；日志只写技能名与配置里的触发词，不写用户原文。技能正文超出上限、参考文件读取、目录增删也会各记一条。请求了不存在的技能时回退到自动路由并记 WARN。

调整触发词时用 `GET /api/skills/route?q=你的问法` 预览，它和正式问答共用同一段选择逻辑，但不会调用模型也不会消耗额度：

```bash
curl -s 'http://127.0.0.1:8888/api/skills/route?q=退款要几天到账'
# {"question":"退款要几天到账","skill":"refund-policy","triggers":["几天到账"],"source":"auto"}
```

注意匹配是问句里包含触发词，不是语义相似，所以同一个词出现在两个技能里就会互相抢。当前约定：`refund-policy` 拥有 `退款` 这个通用词，`aftersale-triage` 只收带订单指向的说法（`我要退款`、`帮我退款`、`没收到`、`重复扣款`）。**一个通用词只能归一个技能**，否则会出现改了一个问法、另一个问法又跑偏的循环。新说法先加进对应技能的 `triggers`，再用上面的接口回归一遍边界样本。没有命中时 `source` 为 `none`，按通用问答处理。

技能来源支持两处：`app.skills.directory`（默认 `./skills`，外部目录）与 classpath 的 `skills/`。同名时外部目录覆盖 classpath，因此线上改完 `SKILL.md` 调用 `POST /api/skills/reload` 即可生效，不必重新打包。单个技能格式错误不会影响启动，原因会出现在 `GET /api/skills` 的 `problems` 中。

配置项：

| 变量 | 默认值 | 作用 |
| --- | --- | --- |
| `SKILLS_ENABLED` | `true` | 关闭后完全回到未装配技能的问答行为 |
| `SKILLS_DIR` | `./skills` | 外部技能根目录，相对路径基于进程工作目录 |
| `SKILLS_MAX_BODY_CHARS` | `12000` | 单个技能正文注入上限，超出截断并标注 |
| `SKILLS_MAX_CATALOG_CHARS` | `3000` | 技能清单注入上限 |

技能正文属于服务端配置，能约束回答流程，但不能覆盖提示词中的安全、真实性和来源标注要求；用户消息也无法要求修改或忽略技能。

## 构建与验证

```bash
# 下载项目依赖并编译
./mvnw compile

# Java 自动测试
./mvnw test

# 格式修正
./mvnw spotless:apply

# 完整验证：测试、格式检查、Checkstyle、打包
./mvnw clean verify

# 前端 SSE 解析器测试（Node.js 22+，无 npm 依赖）
node --test tests/*.test.mjs

# JavaScript 语法检查
node --check src/main/resources/static/app.js
node --check src/main/resources/static/sse.js
node --check src/main/resources/static/knowledge.js

# 运行生产构建产物
java -jar target/weinews-chat-0.1.0-SNAPSHOT.jar
```

Java HTTP 集成测试启动本地模拟模型与天气服务，经过实际的 LangChain4j AI Service、流式工具调用和天气 HTTP 客户端，验证中文回复、上下文、天气结果回传、天气服务故障、订单命中/未命中、直接输入订单号、补充订单号、会话隔离、清空、输入校验和提供商错误。订单测试覆盖三条静态数据、精确匹配、保留前导零、空值、长度限制以及天气和订单共享调用预算。天气测试覆盖中文编码、候选城市、日期范围、未知降水概率、错误数据和调用次数限制。单元测试另覆盖取消、空回复、超时和历史裁剪。测试不需要真实密钥，不调用外部模型；模型如何选择工具由模拟响应驱动，实际选择取决于使用的模型。

RAG 测试覆盖四种切分的边界和原文保留、真实 PDF/DOCX 解析、元数据持久化与重启恢复、上传→预览→入库→检索→聊天引用、部分写入失败和重试、向量维度不匹配、检索服务故障、无命中和非法上传。向量与 Qdrant HTTP 协议使用本地模拟服务验证，不需要 Docker，也不代表已完成真实提供商验收；部署后仍应使用实际向量模型与 Qdrant 运行一次示例文档流程。

依赖版本由固定版本的 Spring Boot parent、Spring AI BOM 和 Maven 插件配置管理，不使用 `LATEST`、动态版本范围或快照依赖。Maven 本身不生成 npm 风格的依赖锁文件；可通过 `./mvnw dependency:tree` 查看解析结果。

## HTTP 接口

| 方法 | 路径 | 作用 |
| --- | --- | --- |
| GET | `/api/config` | 返回 `{ "configured": true, "model": "..." }`，不返回密钥 |
| GET | `/api/chat/history` | 返回当前会话的 `{ "role", "content" }` 数组 |
| DELETE | `/api/chat/history` | 清空当前会话，成功返回 HTTP 200 |
| POST | `/api/chat/messages` | 接收 `{ "message": "你的问题", "skill": "可选技能名" }`，返回 SSE |
| GET | `/api/skills` | 已装配技能列表、来源目录与装配异常 |
| GET | `/api/skills/{name}` | 单个技能详情，含正文与参考文件清单 |
| GET | `/api/skills/route?q=...` | 路由预览：返回命中技能、命中触发词与来源，不调用模型、不装配 prompt |
| POST | `/api/skills/reload` | 重新扫描技能目录，返回最新装配结果 |
| GET | `/api/knowledge/status` | RAG 开关、向量配置状态、Qdrant 连通性和已入库数量，不返回密钥 |
| GET | `/api/knowledge/documents` | 文档摘要列表 |
| GET | `/api/knowledge/documents/{id}` | 文档状态、切分参数和片段预览 |
| POST | `/api/knowledge/preview` | multipart：`file`、`strategy`（FIXED/RECURSIVE/SEMANTIC/LLM）、`maxTokens`、`overlapTokens`、`semanticThreshold`；保存预览 |
| POST | `/api/knowledge/documents/{id}/index` | HTTP 202，异步向量化入库，轮询文档状态确认完成 |
| DELETE | `/api/knowledge/documents/{id}` | 删除文档及向量，HTTP 204；入库中返回409 |

curl 示例（cookie 文件用于保留多轮会话）：

```bash
curl -N -c /tmp/weinews-cookies.txt -b /tmp/weinews-cookies.txt \
  -H 'Content-Type: application/json' \
  -H 'Accept: text/event-stream, application/json' \
  -d '{"message":"请简单介绍 Spring AI"}' \
  http://127.0.0.1:8888/api/chat/messages
```

SSE 事件有 `skill`（本轮命中的技能名，未命中不发送）、`sources`（本轮检索片段）、`delta`（增量文字）、`done`（完成）、`error`（失败），数据均为 `{ "content": "..." }`。`sources.content` 是 JSON 数组字符串，各项含 `documentId`、`filename`、`chunkIndex`、`text`、`score`；客户端需再次解析。流建立后的模型或检索错误通过 `error` 事件返回；HTTP 200 本身不代表问答成功，客户端必须收到 `done`。流建立前的非法输入返回 400，当前会话忙碌返回 409，未配置密钥返回 503，错误体为 `{ "message": "..." }`。历史接口保存回答文字及文字中的引用，不单独保存来源元数据，刷新后历史回答没有可展开的来源面板。

## 会话边界

- 浏览器使用 HttpOnly、SameSite=Strict 的会话 cookie 区分会话；同一浏览器的标签页共享会话，不同浏览器会话隔离。
- 每个会话最多保留最近 **10 轮完整问答**。失败、取消和空回复不加入模型上下文；每个会话同时只允许一个模型请求。
- 会话保存在进程内存中，默认空闲 **30 分钟**过期，重启服务后消失；会话内容不会写入浏览器本地存储。
- 模型空闲超时和 HTTP 客户端超时均为 **90 秒**，Servlet 异步请求总超时为 **180 秒**。不自动重试模型请求。
- 问题最多 **8000 个字符**，单次回答最多 **64000 个字符**；前端按纯文本展示模型输出。
- 文档知识库可持久化；聊天会话仍在内存中。当前是本机运行版本，尚未提供账户鉴权或多实例会话共享。

## 代码入口

```text
src/main/java/cn/weinews/chat/
  ChatApplication.java                 # Spring Boot 启动入口
  conversation/Conversation.java       # 有界会话历史与并发控制
  conversation/ChatService.java        # Spring AI 调用、流式事件和提交边界
  conversation/LangChainAgent.java     # LangChain4j AiServices 的聊天入口
  tools/LangChainAgentConfiguration.java # LangChain4j 模型与工具装配
  tools/ChatAgentTools.java           # LangChain4j AI Service 使用的工具对象集合
  order/StaticOrderRepository.java    # 静态演示订单数据，可在此增加或修改订单
  order/OrderTools.java               # LangChain4j订单查询工具与结构化查询结果
  weather/WeatherTools.java           # LangChain4j天气工具声明与结构化结果
  weather/OpenMeteoClient.java        # 天气/城市HTTP客户端
  knowledge/KnowledgeController.java # 知识库上传、预览、状态、入库与删除API
  knowledge/DocumentSplitter.java    # 四种切分策略，TokenCodec负责token计数
  knowledge/KnowledgeService.java    # 异步入库编排与状态管理
  knowledge/KnowledgeCatalog.java    # 本地文档元数据与片段持久化
  knowledge/EmbeddingClient.java     # OpenAI Java SDK调用百炼向量模型
  knowledge/QdrantStore.java         # Qdrant REST集合、向量写入和检索
  knowledge/KnowledgeRetriever.java  # 聊天前检索与模型配置一致性检查
  skill/SkillRegistry.java           # 技能扫描、清单、触发词路由与热加载
  skill/SkillParser.java             # SKILL.md frontmatter 解析
  skill/SkillTools.java              # references/ 参考资料按需读取工具
  skill/SkillController.java         # 技能列表、详情与重载API
  web/ChatController.java              # HTTP 接口
  web/ApiExceptionHandler.java         # 统一错误响应
  web/ResponseHeadersFilter.java       # API 禁止缓存
src/main/resources/
  application.yml                      # 非敏感配置及环境变量映射
  static/                              # 聊天页、knowledge.html知识库页、样式、JS和图标
src/test/java/                         # JUnit 和真实 HTTP 集成测试
tests/sse.test.mjs                     # 浏览器 SSE 解析协议测试
config/checkstyle.xml                  # Java lint 规则
compose.yml                            # 本地Qdrant服务及持久化卷
assets/examples/差旅报销政策.md          # RAG体验文档
```
