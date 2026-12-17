# UK Employment Radar · 交付与核验

[English](ACCEPTANCE.md) · [简体中文](ACCEPTANCE.zh-CN.md)

2026 年 12 月 12 日，Europe/London。以下是首次验收时的实测值，应用实时数字均来自数据库查询或从原始文件重新计算。

[在线入口](https://ternvane.zhongjiehuang.com/) · [每日情报](https://ternvane.zhongjiehuang.com/#/daily) · [数据质量](https://ternvane.zhongjiehuang.com/#/quality) · [运行说明](README.zh-CN.md) · [运维说明](OPERATIONS.zh-CN.md) · [移动端截图](docs/mobile.png)

![真实生产数据的市场总览](docs/overview.png)

## 统计口径与第一次结果

[2026 年 12 月 11 日 Home Office 名单](https://www.gov.uk/government/publications/register-of-licensed-sponsors-workers) 的 SHA-256 为 `363dfe3b6e85daaef63feee7abbb231dc82a46645f5d02a0c4cd7b335f10a238`。独立 Python CSV 复算、SQLite 导入和 MySQL 接口一致。原始数据行不包含标题行。

| 口径 | 机构或行数 | 说明 |
|---|---:|---|
| 原始全部记录 | 142,628 | 包括全部路径、评级和重复记录 |
| 全部去重机构 | 127,538 | 机构名、城市、郡，规范大小写与空白 |
| 全部 Skilled Worker | 122,187 | 包括其他评级 |
| 同行满足两个筛选条件 | 122,597 | 去重前 |
| A-rated Skilled Worker | **122,052** | 以下覆盖率分母 |
| 已接受的关联 | **85,050** | **69.6834%**，其中精确法定名称 72,073，标准化名称加地理证据 12,977 |
| 不同 Companies House 注册编号 | 84,625 | 同一法律实体可能在多个地点登记 |
| 尚未关联 | 37,002 | 22,659 无匹配，14,174 待复核，169 冲突 |
| 至少有一份关联财报记录 | 1,384 | 1.1339% |
| 至少一个可用财务金额指标 | **1,381** | **1.1315%** |
| 有平均员工数据 | 1,017 | 0.8333% |
| 有可用年度工资参考 | **53** | **0.0434%**，另有 121,999 个 Unknown |
| 工资参考严格超过 £54,700 | **17** | 将门槛调至 £70,000 后为 12 个 |
| 默认配置下有评级 | 53 | 高覆盖组 52，有限覆盖组 1，余下 121,999 未评级 |

全名单所有担保路径共 86,824 个机构关联到 86,359 个注册编号。匹配率衡量能建立规则关联的比例，不代表逐一核实后的准确率。对潜在雇主应进一步查验注册主体和披露口径。

[Companies House 基础快照](https://download.companieshouse.gov.uk/en_output.html) 使用 2026-12-11 版本。流式扫描 5,693,276 条记录，记录并跳过 2 条结构异常行。该产品按月提供，文件日期不等于所有公司资料的当日变更时间。

[Companies House 每日财报](https://download.companieshouse.gov.uk/en_accountsdata.html) 首次取得 12 月 3、4、5、8、9、10、11 日七个 ZIP。识别 102,815 个报表成员，选中 1,417 个，1,408 个提取到支持的事实，9 个未取得支持事实或被跳过。得到 2,865 条财务观测，包含比较期、币种及范围差异。该数字不能充当企业数。验收时[上月财报页面](https://download.companieshouse.gov.uk/en_monthlyaccountsdata.html)标明文件暂不可用。可选 API 未配置密钥，未使用或验证真实 API 调用。

## 存储与保留

- 一套生产业务库，位于服务器 2。两台 Tomcat 共享。没有为本项目保留服务器端 SQL 备份或自动备份任务，未操作其他应用的备份。最新应用包 SHA-256 为 `ca65010f551919e679cc07bc94306aea70b78163cf0d981b3290a4c073818b9f`。
- 9 份官方文件在清理前逐一比对了大小及哈希。清理旧日包后保留 3 个最新原件，合计 635,890,792 字节，约 606.43 MiB。移除 6 个旧财报 ZIP，释放约 664.30 MiB。9 份来源记录全部保留。重复同步检测到官网仍列出 7 个日包，重扫 0 个，新增财务观测 0 条，二次清理 0 个。
- MySQL 共 35 张表，数据与索引估算 314,359,808 字节，约 300 MiB。生产主数据和当前原始文件合计约 906 MiB，不包括数据库自身日志、应用、缓存及运行空间。本地验证用 SQLite 约 255 MiB。多日累计表、索引和 MySQL 日志仍会增长。
- Java 21，正式 worker 堆上限 384 MiB、systemd 内存上限 600 MiB、CPUQuota 85%。本地默认堆 512 MiB。在独立本机建议至少 2 个 CPU 核、4 GiB 内存、初始预留 10–20 GiB 存储供新旧文件交替、月包、索引和临时文件使用。长期建议按实测月增长重新估算。服务器 2 当前磁盘余量约 35 GiB，worker 下载保留底线为 8 GiB。此为容量估算，不承诺固定使用寿命。

## 页面与图表

| 模块 | 可交互视图 |
|---|---|
| [Market Overview](https://ternvane.zhongjiehuang.com/#/overview) | 城市排行、匹配环图、字段覆盖、路线分布、总量折线、进出双向柱、净增长、累计变化、评级堆叠、日历热力图 |
| [Sponsorship Intelligence](https://ternvane.zhongjiehuang.com/#/sponsorship) | 当前评级和路线、状态桑基、观察时长、日变更、郡与日期热力、事件时间轴 |
| [Geographic Intelligence](https://ternvane.zhongjiehuang.com/#/geographic) | 城市及郡排行、覆盖率、超门槛机构、进出、地区趋势、排名竞赛与时间热力图 |
| [Industry Intelligence](https://ternvane.zhongjiehuang.com/#/industry) | SIC 树图、旭日图、员工规模、行业与郡交叉热力、工资、成长、趋势与排名回放 |
| [Salary Intelligence](https://ternvane.zhongjiehuang.com/#/salary) | 固定工资分箱、门槛敏感度、人数散点、营收气泡、行业和地区中位数、财报期历史、超门槛趋势、覆盖率 |
| [Financial Intelligence](https://ternvane.zhongjiehuang.com/#/financial) | 营收与利润、资产与负债、规模、时效、箱线、增长矩阵、历史及多企业对比 |
| [Growth Intelligence](https://ternvane.zhongjiehuang.com/#/growth) | 营收与员工四象限、成长排行、增长矩阵、财报期趋势、行业热力 |
| [Risk Intelligence](https://ternvane.zhongjiehuang.com/#/risks) | 信号类型、行业、时间序列、新信号热力、财务散点和企业事件 |
| [Employer Ranking](https://ternvane.zhongjiehuang.com/#/ranking) | 分层排行、雷达、加权构成、评分分布、覆盖率散点、历史名次和排名竞赛 |
| [Company Explorer](https://ternvane.zhongjiehuang.com/#/companies) | 匹配依据、单机构档案、申报明细、工资、人数、财务、风险事件、评分、同行中位数和 2–4 家对比 |
| [Historical Replay](https://ternvane.zhongjiehuang.com/#/replay) | 日期对比、城市/郡和行业排行、企业得分、播放和速度控件 |
| [Daily Intelligence](https://ternvane.zhongjiehuang.com/#/daily) | 无模型生成的统计报告、日期对比柱图、来源状态、可点击模块及机构 |
| [Data Quality](https://ternvane.zhongjiehuang.com/#/quality) | 匹配漏斗、字段覆盖热力、检查时间轴、成功率、完整性、任务耗时、异常分布、原始文件保留状态 |
| [System Settings](https://ternvane.zhongjiehuang.com/#/settings) | 调度、版本、操作队列、同步、人工核验与名单回滚控制。此页用于配置和说明 |

图表需要满足披露、可比性与历史长度条件。没有第二天真实名单时，变化类图表显示 No Data。未将基线全部标作新增，也未用零或模拟曲线填充。

## 上线验收

[测试输出与逐页耗时](docs/verification.txt) · [复核脚本](ops/verify-baseline.py) · [交互测试](ops/browser-smoke.cjs) · [图表测试](ops/chart-smoke.cjs)

- Java 测试 13 项全部通过，无失败、错误或跳过。覆盖评级和路径必须同行、费用口径、比较范围、名称冲突、缺失值、事务锁、重入、调度去重、名单回滚和原件清理。对损坏、未完成的文件保留上次有效数据。
- 使用官方完整 CSV 在独立临时库中分别导入去掉一行的测试副本和原件，验证一次新增、零退出和回滚。两次导入合计 285,255 行。测试用日期和变更从未进入生产库。
- 清理原件后，独立复算再次通过。分别指定两台服务器地址检查 HTTPS，网站首页、应用首页、脚本、总览接口均为 HTTP 200。健康接口分别返回节点 1 和 2，共用 MySQL 和一份有效名单。两台共享 Tomcat 滚动发布期间有预热时间，预热后原有应用的健康检查均通过。核对文件摘要后已经移除本次发布的临时包与被替换的旧程序。
- 首次验收时，服务器 2 的同步服务处于 active 和 enabled。线上手动操作队列、重复同步、聚合和报告均实测通过。服务器备份计时器不存在，项目备份目录不存在。已生成同日首批情报及重算版本。质量页保留开发上线阶段一条行业字段长度异常记录，该问题已修复，重新聚合成功。
- Chrome 完成公网 14 个模块的逐页加载检查。桌面宽 1440 像素，本次单次切换耗时约 0.56–6.89 秒，总览 1.56 秒、风险 4.83 秒、回放 6.89 秒。该测量包含网络与页面渲染，受缓存状态影响，未进行高并发压力测试。
- 公网交互验证包括 393 像素窄屏导航、浅色与深色主题、缩放、平移、全屏、PNG 和 CSV 下载、按名称搜索、工资门槛和五维权重更新、关注与取消、两家企业对比、详情钻取、无快照日期。清理测试关注后库内无残留关注记录。双城市和双 SIC 筛选分别得到 38,157 和 10,209 个机构。多行业模式有 702 组，包括 Unknown。

## 2026 年 12 月 14 日按需导入复核

- 服务器 2 由 `ternvane-sync.timer` 每 30 秒检查一次。切换前常驻进程所在服务组占用约 359 MiB。首次检查完成后 Java 进程退出，空闲时服务组消失。导入期间的内存上限保持不变。
- 18 项 Java 测试通过。独立 JVM 两次读取同一临时库，均自行退出，已执行的任务没有重复运行。另用只读查询模拟了排队、锁占用、中断恢复和失效时间戳等 11 种情况。
- 切换期间两台站点共 60 次健康检查全部通过，Tomcat、Nginx 和 MySQL 进程号保持不变。之后逐台访问 7 个网页应用，14 个入口均返回 HTTP 200。
- 伦敦时间 23:00 自动触发一次重试检查。当天没有未解决的失败，数据库只新增一条 `NO_DATA_CHANGE` 记录。23:00:09 进程退出，23:00:30 的空闲检查跳过 Java，下一次定时任务为次日 08:00。该时段另外 40 次健康检查均通过。此次检查没有执行全量导入。

## 后续观察与边界

1. 目前只有 1 个真实的担保名单日期。首次同步、手动队列和定时去重已验证，尚未经历完整的跨日生产调度周期。跨日转移、排名竞赛、历史报告对比要等更多真实发布。历史按日重建，不能还原同一天任意时刻的状态。
2. 官方每日财报只覆盖新增申报。上月归档暂不可用，工资、平均人数和可比范围同时披露较少。清理旧日包后仍能查已提取事实、出处和历史结果。后续新匹配的企业若要重扫已清理的原件，需重新取得相应官方文件，超过官方保留期可能无法补齐。
3. 名称和地点可能改变或重复。未能确认的机构继续保留，需复核的记录不自动合并。未配置 Companies House API 密钥，实测匹配依据是批量数据。已知有 2 条结构异常基础数据和 9 个未取得支持事实的匹配报表成员。
4. 工资参考仅用于排序调查。无法据此确定实际岗位、工资、担保意愿或招聘概率。可调权重重算所选截面的参考分，已持久化的历史名次使用全国默认模型。财务增长和风险信号不能直接推论招聘趋势或破产。
5. 两台 Web 服务器共用一个数据库。数据库不可用时两个节点的数据查询都会受影响。按要求，数据库备份和灾难恢复由使用者安排。业务库中的历史版本支持逻辑回滚，无法恢复丢失的数据库。

[中文版测试记录](docs/verification.zh-CN.txt) · [原始输出](docs/verification.txt)
