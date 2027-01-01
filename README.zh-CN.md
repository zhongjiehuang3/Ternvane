# Ternvane · UK Employment Radar

[English](README.md) · [简体中文](README.zh-CN.md)

[在线仪表盘](https://ternvane.zhongjiehuang.com/) · [薪资调查清单](https://ternvane.zhongjiehuang.com/#/salary) · [每日情报](https://ternvane.zhongjiehuang.com/#/daily) · [数据质量与来源](https://ternvane.zhongjiehuang.com/#/quality) · [首批数据和验收记录](docs/acceptance.zh-CN.md)

这是运行在三台现有 Tomcat 上的 Java MVC 应用。三台应用读取服务器 2 的同一套 MySQL 数据。服务器 2 上独立的 Java 进程检查官方文件，只保留各来源最新已处理的原始文件，在同一套业务库内保留历史事实和计算结果。关闭本机浏览器、退出开发环境或重启 Web 服务不会停止每日任务。项目不需要订阅服务、外部地理编码服务或 AI 模型。

**使用边界**　默认研究对象必须在同一条 Home Office 记录上同时具有 `Worker (A rating)` 和 `Skilled Worker`。每一行机构统计代表按名称和地点去重的登记对象。担保资格不说明招聘状态、CoS 名额、岗位工资、个别岗位的担保意愿。公开年报的人均工资只适合确定优先调查顺序。高于门槛不能证明正在招高薪岗位，低于门槛也不能排除高薪岗位。注册状态、逾期和财务变化是观察信号，不能推断破产、撤证原因或招聘变化。

开发与核验请参阅[本地运行](#本地运行)、[测试](#测试)和[运维手册](docs/operations.zh-CN.md)。

界面默认使用英语。点击顶栏的「中文」或访问 `?lang=zh` 切换语言。公司法定名称、官方证据、注册号和原始数值保持原样。

## 企业需求

[每日情报](https://ternvane.zhongjiehuang.com/?lang=zh#/daily) 记录核实中的需求总数、新增、变更、关闭和来源覆盖。英国 [Find a Tender](https://www.find-tender.service.gov.uk/) 首次读取近五天的公告，以后从上次成功时间向前重叠两小时。采购只列有明确期限的在招公告。

每日将两个目录与已收录且登记名称唯一匹配的英国企业比对。SimplifyJobs 和 YC OSS 仅提供链接线索。首次核验分批持续进行，有新线索时优先处理。未命中 30 天后再查，临时失败 24 小时后可重试，已接入的招聘板每日增量更新。仅接入发布方名称匹配、含英国岗位的 Greenhouse、Lever、Ashby 招聘板。内容未变时只刷新核对日期，失败或空列表保留历史并暂停展示。具体签约主体和签证政策请核实原文。

日报最多精选 12 条采购公告和 12 个岗位，优先覆盖不同雇主，标注规则识别的领域和任务、来源摘录、已披露的薪资或合同预估额、交付期与截止时间。未披露的字段留空。招聘、外包采购和工签资格分开解读。

主页通过 `GET /api/highlights` 展示不同机构的至多 8 条有效需求。仅取当天或前一天的日报，过滤采集失败的来源、缺少摘录、已截止或被替换的条目。

[数据质量](https://ternvane.zhongjiehuang.com/?lang=zh#/quality) 显示数据机容量、清理计数和最近 90 天读数。缺少历史基线的增长值显示为横线。详见[保留规则与恢复验证](docs/operations.zh-CN.md#demand)。

## 快速使用

请使用 [ternvane.zhongjiehuang.com](https://ternvane.zhongjiehuang.com/)。原有 www 书签会永久跳转到独立域名。浏览器按域名分别保存数据，旧入口的关注标识、门槛、主题和对比选择不会自动转移。

1. 先看 Market Overview 的登记日、研究范围、已匹配数和有效披露数。全国总数明确标注为英国全量。地区、行业和匹配覆盖率随筛选器变化。
2. 在 Salary Intelligence 拖动门槛，点企业名称查看财务期、报表范围、单位和 XBRL 标签。切换到 Employer Ranking 可调整五项权重，高覆盖和有限覆盖单独排名。
3. 在 Company Explorer 输入机构名称或 Companies House 注册编号。选择两到四个机构后点击 Compare。确认每列币种、主体和期间。可以收藏没有公司编号的机构。
4. 在 Historical Replay 拖动时间轴或选择日期。只播放已验证的名单发布日期。单日基线不产生新增、退出、历史增长或变化动画。没有发布记录的精确日期显示 No Data。
5. 点击图表右上角工具放大、缩小、全屏或下载 PNG。放大后拖动平移，双击还原。选中地区或行业可联动筛选和钻取。页面 CSV 按每批最多 1,000 条输出，行业分类可输出至 1,500 组。完整官方 CSV 和 ZIP 链接见 Data Quality。

读数据无需管理员权限。关注列表以浏览器生成的随机标识分隔，主题、权重、门槛和对比选择保存在该浏览器。清理浏览器存储会丢失访问原关注列表的标识。管理操作需要独立的操作密钥。使用可信设备通过 HTTPS 打开 System Settings，在 Operator key 输入该密钥，提交任务后查看队列状态。密钥仅保留在本页内存，刷新后要重新输入。切勿输入服务器登录密码或 MySQL 管理密码。

## 免费官方数据

| 数据 | 官方入口 | 系统行为与权利说明 |
|---|---|---|
| Home Office / UKVI | [Register of licensed sponsors – workers](https://www.gov.uk/government/publications/register-of-licensed-sponsors-workers) | 动态选择当期 CSV，完整保留所有路线和评级。[OGL v3.0](https://www.nationalarchives.gov.uk/doc/open-government-licence/version/3/)，第三方权利除外 |
| Companies House | [Basic Company Data](https://download.companieshouse.gov.uk/en_output.html) | 通常按月发布，优先完整 ZIP，分卷必须到齐。[产品元数据和署名许可](https://www.data.gov.uk/dataset/4462e41a-7413-4359-97f5-420b6ca5f9c0/basic-company-data) |
| Companies House | [Daily accounts](https://download.companieshouse.gov.uk/en_accountsdata.html) | 按官方列表获取滚动窗口中的电子财报，处理后仅留最新一期原始文件，通常周二至周六发布。保留期有限，周二批次可能覆盖三天。免费开放下载，单份申报的权利可能不同 |
| Companies House | [Previous-month accounts](https://download.companieshouse.gov.uk/en_monthlyaccountsdata.html) | 检查上月归档产品。无可用附件时显示实际状态。月份是覆盖期间，缺少明确发布日期时使用发现日作为最早可用日 |
| Companies House | [Public API](https://developer.company-information.service.gov.uk/) | 可选，用于核验和补缺。未配置密钥时不发请求。见[官方频率限制](https://developer-specs.company-information.service.gov.uk/guides/rateLimiting)。本应用串行间隔至少 650ms，缓存七日，处理 429 和服务器错误。只存选择后的企业和账目字段 |

上表列出担保名单和企业资料的来源。采购与招聘线索的来源见[企业需求](#企业需求)。原始批量文件放在 Web 根目录以外。服务器不产生数据库备份，不设置备份定时器，备份由使用者安排。检索层只保存与机构身份和财报相关的字段，不扩充董事、雇员或个人联系人目录。页面列出来源、权利说明、最近检查、最近成功检查、文件时间、大小、SHA-256 和处理情况。原始文件中的企业登记地址可能与个人住址重合，运维时应限制归档访问并遵守来源条款。

## 本地运行

使用 JDK 21。已有 Maven 时，`./mvnw` 直接调用它。否则脚本使用 `curl`、`shasum` 和 `tar` 下载、校验并解压 Maven。首次构建从 Maven Central 获取依赖。项目自带 ECharts 5.6.0 和许可证。

在仓库根目录构建应用并初始化本地 SQLite 数据库。默认路径为 `data/radar.sqlite`。使用独立的测试配置，避免连接生产数据库。

```sh
./mvnw -q package
./ops/radar init
./ops/radar serve 8765
```

打开[本地仪表盘](http://127.0.0.1:8765/ternvane/)。首次启动会下载嵌入式 Tomcat 和注解依赖。空库也能查看界面、切换语言和访问质量中心。

### 数据导入与任务运行

如需导入官方数据，在另一个终端运行 `./ops/radar sync all`。已有归档时，该命令会检查可用的新批次。同步和调度独立于 Web 进程。

```sh
./ops/radar once
./ops/radar sync sponsor
./ops/radar sync accounts
./ops/radar sync basic
./ops/radar sync match
./ops/radar sync charts
./ops/radar sync demand
./ops/radar sync maintenance
./ops/radar sync report
./ops/radar sync retry
```

命令可分别使用。`once` 处理一条排队命令和当天已到期的任务，完成后退出。本地调试可用 `daemon` 持续轮询。`sync all` 完成一次全流程，`sync retry` 重新检查完整链路。`sync accounts` 同时检查每日及每月财报，解析现有已匹配对象。基本数据先归档，`match` 负责读档匹配并补扫新增注册号。`charts` 和 `report` 可单独重算。局部同步后，定时任务按计划生成新的汇总和报告。招聘入口核验与批次设置见[运维手册](docs/operations.zh-CN.md#招聘入口核验)。

### 模块与持久化

| 目录 | 功能 |
|---|---|
| [Java MVC](src/main/java/uk/employment/radar) | [`RadarController`](src/main/java/uk/employment/radar/web/RadarController.java) 负责 HTTP 和参数校验，`service` 负责统计、风险、评分、队列与调度，`model` 提供 JDBC 事务与名称规范化，`source` 读取真实数据 |
| [Web 视图](src/main/webapp) | 原生 ES 模块、响应式样式和 Apache ECharts，使用相对 URL 支持 Tomcat 上下文 |
| [数据库定义](src/main/resources/schema.sql) | 应用表、原始文件和运行日志。索引和兼容迁移见 [Db.java](src/main/java/uk/employment/radar/model/Db.java) |
| [运维](ops) | 本地启动、MySQL 初始化、单节点滚动部署、systemd、备份恢复和数据复核 |
| [测试](src/test/java/uk/employment/radar) | 独立临时库和内存测试。测试数据不写入应用库 |

数据库以 `organisations.id` 为内部键，确认或规则接受的法律实体使用 `company_number` 外部键。`sponsor_snapshots` 保存每次有效发布的数量和指纹。`sponsor_records`、`sponsor_roster`、`company_identity_matches`、`company_profile_history` 使用左闭右开有效区间。`sponsor_status_history` 与 `identity_events` 保存事件。`financial_reports`、`financial_metrics`、`salary_metrics` 通过原始附件、ZIP 成员、文档摘要和标签上下文追溯。`market_index` 是当前可重建的查询索引。`daily_market_metrics`、行业与地理指标、风险事件、评分历史和每日报告保存按日的分析结果。报告同一天再次生成时增加版本号。

CSV 和 ZIP 采用流式读取。企业匹配第一遍扫描机构名称、注册地和历史名称，第二遍持久化入选候选和已关联实体。财报先读目录，用注册编号过滤，再解析相关文档。`accounts_batches` 和 `accounts_targets` 记录扫描范围，新增注册号只对仍保留的原始附件补扫，已删除的历史增量包无法用于重新解析新匹配的机构。远程地址与来源受限，下载使用临时文件，可续传。入库前核验响应长度、ZIP 可读性、SHA-256、CSV 列定义、必填字段和异常缩减比例。上游有可用校验和时还会比对。系统生成的 SHA-256 用于后续完整性复检，不表示上游签名。

### 配置

复制 [配置示例](ops/radar.example.properties) 到仓库之外。用 `RADAR_CONFIG` 指向该文件，或通过 JVM 属性 `radar.config` 指定。环境变量形式为键名转大写，点号转下划线并加 `RADAR_` 前缀，例如 `RADAR_DB_URL` 和 `RADAR_SCHEDULE_ACCOUNTS`。本地启动脚本另支持 `RADAR_HEAP`、`RADAR_WEBAPP`。共享机器要给本地数据库和配置文件设置访问控制。

| 键 | 默认或生产选择 |
|---|---|
| `timezone` | `Europe/London`，伦敦夏令时自动处理 |
| `db.url`、`db.user`、`db.password` | 无配置时为本地 `data/radar.sqlite`。生产通过启用身份验证的 TLS 连接 MySQL |
| `db.pool`、`db.migrate` | 生产 Web 使用 4 个连接且关闭迁移。单独的数据服务负责建表和迁移 |
| `db.socket.timeout.ms` | 180000，长任务可通过配置调整 |
| `archive`、`archive.reserve.gib` | 本地 `data/archive`。生产 `/var/lib/ternvane/archive`，预留 8 GiB，触发后停止新下载并记录原因 |
| `companies.house.api.key` | 默认空，配置在 worker 上。无密钥仍可使用所有批量数据 |
| `admin.token` | Web 端独立操作密钥。空值关闭手动管理入口 |
| `sponsor.minimum.rows`、`basic.minimum.rows` | 默认 1000 和 1000000，是截断保护下限，不用来计算或预设实时总数 |
| `sponsor.max.drop.percent`、`sponsor.max.exits.percent` | 默认 3 和 2，控制异常缩减与异常消失比例。触发后隔离文件，须核实来源，不应直接放宽限制 |

### 每日调度

| 伦敦时间 | 配置键 | 操作 |
|---|---|---|
| 08:00 | `schedule.accounts` | 检查每日与每月电子财报，解析、检查遗漏、清理旧原件 |
| 12:00 | `schedule.basic` | 检查最新企业基础快照 |
| 18:00 | `schedule.sponsor` | 检查 UKVI 名单与变更 |
| 20:00 | `schedule.match` | 身份匹配、人工决策、补扫财报 |
| 21:00 | `schedule.charts` | 生成聚合、风险、薪资覆盖率和评分 |
| 21:25 | `schedule.demand` | 按公告编号跟踪采购与招聘，抽取交付任务、条件、金额和期限 |
| 21:50 | `schedule.maintenance` | 关闭过期需求、执行保留策略、记录存储用量 |
| 22:00 | `schedule.report` | 发布确定性报告 |
| 23:00 | `schedule.retry` | 检查当天未解决失败并重试 |
| 23:35 后 | 配置 `companies.house.api.key` 时启用 | 最多选 5 个需核验的已关联企业 |

伦敦服务器上的 `ternvane-sync.timer` 每 30 秒检查队列和下次执行时间。有命令、任务到期或需要恢复时，才启动独立的 Java 导入程序。任务完成后进程退出并释放内存。三个网站节点始终由各自的 Tomcat 提供服务。

任务时间用 `HH:mm`，设置 `off` 可关闭单项。修改 worker 配置后，下一轮检查会重新计算时间。Web 设置页读取 Tomcat 配置，应保持时间键一致。调度器按当日任务槽补跑，MySQL 使用数据库命名锁，SQLite 使用文件锁。重复文件和重复扫描按版本跳过。命令完成状态可在设置页查看。

官方发布时间不受调度控制。`NO_NEW_VERSION` 表示没有更新的可用附件，`NO_DATA_CHANGE` 表示已检查内容未改变或没有新增可处理数据，`FAILED` 记录实际失败，`UPDATED` 表示新数据或衍生结果已保存。`REJECTED` 为已隔离文件。错误、空响应、历史缺口不会生成退出名单。每日可用报告并不意味着当日有官方名单发布。若停机超过官方窗口，程序只能补抓仍然存在的附件和可用月包，无法推断丢失的披露。

## 分析方法

### 统计范围与覆盖率

| 指标 | 分母与范围 |
|---|---|
| Skilled Worker 占比 | 以所选英国名单中的全部去重机构为分母。计算 A 级占比时，分母为 Skilled Worker 担保机构数。 |
| 匹配率与披露覆盖率 | 分母为筛选后的全部机构，含未匹配机构。每个指标对同一机构只计一次。不同地点的登记对象可能共用注册号。 |
| 工资覆盖率 | 以筛选后的全部机构为分母，计算 `covered / total`。直方图只统计可用的年度英镑人均工资，未知数为 `unknown = total − covered`。 |
| 参评比例 | 在符合筛选条件的 A 级 Skilled Worker 担保机构中计算 `rated / population`。单家机构的评分覆盖率另按权重计算。 |

名单或披露缺失时，无法据此认定市场活动为零。首次有效名单用于建立基线。新增和退出数量需要与上一份有效名单比较。

### 匹配与日期

- 名称、城市、郡清除 BOM、规范大小写、首尾和连续空白。三项合成登记对象键。保留重复行在原文件，对同一对象的相同路径与评级去重。公司多地点登记可能对应一个注册编号，两个统计量分开显示。
- 匹配依赖法定后缀、名称标准化、历史名称及注册地。精确法定名称和有地理支持的规范化名称可被接受。相似名、旧名和接近的多候选留作复核，保存最多四个候选、方法和置信分。置信分不是实测准确率。名称或地点变化可能产生新登记键，地点复核和已匹配公司的法定名称变更另行保留。不能自动确定两个不同登记对象一定是同一机构。
- 财务期间与文件可用日期分离。优先采用披露的申报日，否则单日批次使用官方覆盖日，多日和月度包显示覆盖区间。仅选取已处理且 `available_on` 不晚于观察日的财报。即使报告期末早于观察日，之后才可用的披露也不会计入当日统计。历史回放按官方可用日期和当时有效的身份区间进行，原始获取时间单独保存。该模型按天重建，不提供同日任意时刻的逐笔回放。
- SIC 默认按主代码互斥统计。多行业模式允许同一机构出现在多个分组，各组合计可能超过机构总数。未分类的机构保留在 `Unknown` 组。地理分析使用名单原始城市和郡，不推断经纬度。

### 员工人数、工资与增长

- 对同一份财报，员工人数分档的下限依次为 0、10、50、250、1,000。人数缺失时不计入任何档。例如，披露的 250 名员工从财报可用之日起计入 250–999 人档。
- 工资参考取同范围同期间 GBP 工资薪金总额除以正的平均员工人数。仅接受 350–380 天年度、相同统计口径和无冲突事实。养老金、雇主社保、总员工成本独立保存。`scale` 非零的人数单位有歧义，排除该人数。薪资筛选按报告期末向前追溯至多三年，严格使用 `average_wage > threshold`。人均工资恰好为 £30,000、£40,000 或 £50,000 时归入较高档，恰好为 £54,700、£70,000 或 £100,000 时归入较低档。
- 可比增长要求币种一致、主体范围一致、期间均为完整年度且新期间开始距上一期结束 1–35 日。未注明合并口径的报告仅在同一文档内使用比较期。增长率为 `(本期 - 上期) / abs(上期)`。上期为零或缺失不计算比例。仅在分母有效时计算人均营收、人均利润和利润率。按实际财务期展示趋势。

### 评分

- 评分只纳入当期 A-rated Skilled Worker。默认工资、成长、财务稳定、规模、担保历史依次为 40、25、20、10、5。将有证据的正权重之和除以总权重得到覆盖率，至少两项有效且覆盖率达 60% 才给分。工资权重为正时必须有本期工资依据。85% 及以上列入高覆盖层，其余已评分企业列入有限覆盖层。按层内有效权重重新归一，缺失保持未知。其他机构保留在名录中。
- 工资维度采用 `50 + 45 × tanh(1.5 × (人均工资 / 门槛 - 1))`。成长按营收、利润、人数、工资中有数据的变化平均计算，单项 `50 + 175 × 增长率`。稳定性使用净资产正负 80/15、净利润正负 75/30、现金变化 `50 + 100 × 增长率`、负债变化 `55 - 100 × 增长率` 的可用项平均。规模为 `100 × ln(1 + 平均人数) / ln(10001)`。有至少 30 天的市场观察跨度后再计算当前担保区间天数占一年比例。维度限定在 0–100。评分是启发式调查依据。自定义参数重算当前横截面，保存的历史名次和默认名次变化采用默认全国模型。

### 分页与抽样

数据查询按页返回，默认每页 25 个机构，最多 100 个。财务散点、成长、工资、评分系列分别最多抽取 900、600、2200、2000 个样本。指标和分布在抽样前计算。Web 每节点并行查询上限为 3，部分响应最多缓存 35 秒。仪表盘检查新结果，质量页每 30 秒刷新。

## 查询接口

公网 API 使用 [`https://ternvane.zhongjiehuang.com/api/`](https://ternvane.zhongjiehuang.com/api/health)。仅在本机直连 Tomcat 时使用 `/ternvane/api/`。使用 `GET` 查询 JSON 或下载 CSV。管理与关注操作使用 `POST` 和 JSON 请求体。

| 路径 | 用途 |
|---|---|
| `health`、`meta`、`dates` | 数据库可用性、节点、调度、版本、有效名单日期 |
| `overview`、`timeline`、`sponsorship` | 市场总览、历史与状态变更 |
| `options`、`locations`、`geography`、`industry` | 筛选项、排行、地区和 SIC 聚合 |
| `salary`、`financial`、`growth`、`risks`、`ranking` | 工资、财务、成长、风险和可调整评分 |
| `companies`、`company/{id}` | 企业分页与来源级画像，企业注册编号通过 `q` 检索 |
| `replay`、`reports`、`quality` | 回放、每日情报和同步质量 |
| `highlights` | 从近期[企业需求](#企业需求)日报中选取至多 8 家不同机构的有效线索 |
| `export` | 导出 CSV。`dataset` 可选 `companies`、`geography`、`industry`、`changes`、`salary` 或 `ranking` |
| `watchlist`、`admin` | 关注列表使用 `X-Radar-Viewer`。管理命令使用 `X-Radar-Admin`，包括 `sync`、`review`、`verify`、`rollback` 和 `status` |

查询参数支持 `date`、`exact=1`、`from`、`scope=a|skilled|all`、`q`、重复的 `town`、`county` 和 `sic`、`multi=1`、`dimension=town|county`、`page`、`limit`、`threshold`、`weights`、`tier=high|limited`、`currency` 和 `statement=ANY|GROUP|ENTITY|UNCLASSIFIED`。指定 `exact=1` 找不到当日有效名单则返回 `available=false`。不指定时使用截至所选日最近有效版本。榜单强制使用 A 级 Skilled Worker。

```sh
curl -fsS 'http://127.0.0.1:8765/ternvane/api/overview'
curl -fsS 'http://127.0.0.1:8765/ternvane/api/companies?town=sheffield&limit=10'
curl -fsS 'http://127.0.0.1:8765/ternvane/api/ranking?threshold=70000&weights=35,25,25,10,5'
```

## 生产运行与保留策略

见 [运维手册](docs/operations.zh-CN.md)。按部署要求只维护一套生产 MySQL 业务库。服务器不做备份。每种来源只保留最新处理成功的一期原件，分卷视为一期。处理失败时保留最后有效文件。旧附件的名称、网址、发布时间、SHA-256、导入日志、业务事实和历史指标继续保存在数据库内。对已处理且清理过的文件，即便官网仍列出也不会重复下载。页面中 Removed 表示清理了本机原文件，不表示删除企业或撤销资质。现有线上调度按伦敦时间执行，不需要桌面端自动化。

## 测试

### 本地测试

在仓库根目录运行 Java 测试。测试使用内存样本和临时数据库。打包时会再次执行测试，生成 `target/ternvane.war`。

```sh
./mvnw -q test
./mvnw -q package
```

[本地应用](#本地运行)启动后，可使用 Node.js、`playwright-core` 和 Chrome 验证双语导航。

```sh
node ops/browser-smoke.cjs http://127.0.0.1:8765/ternvane/ --language-only
```

`browser-smoke.cjs` 支持通过 `CHROME_PATH` 指定浏览器，通过 `PLAYWRIGHT_CORE` 指定模块路径。`chart-smoke.cjs` 使用 Chrome 通道。

### 需要数据的检查

大文件测试使用已下载的官方名单和临时数据库，覆盖导入、差异和回滚。请将示例文件名替换为实际批次。独立核验要求本地和被测系统使用相同批次。完整交互测试需要薪资数据，并在临时浏览器上下文中添加和取消测试收藏。

```sh
./ops/test-volume data/archive/sponsor/*2026-12-11.csv
python3 ops/verify-baseline.py http://127.0.0.1:8765/ternvane/
node ops/browser-smoke.cjs http://127.0.0.1:8765/ternvane/ --pages-only
node ops/browser-smoke.cjs http://127.0.0.1:8765/ternvane/ --interactions-only
node ops/chart-smoke.cjs http://127.0.0.1:8765/ternvane/
```

## 发布与恢复

固定使用 `ternvane.war`，Maven 使用 `current`。每次发布记录 Git 提交、UTC 时间和包摘要。来源快照的日期用于识别原始数据，随数据独立备份到服务器外。
