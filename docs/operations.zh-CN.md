# Ternvane 运维手册

[English](operations.md) · [简体中文](operations.zh-CN.md)

[返回 README](../README.zh-CN.md) · [线上质量中心](https://ternvane.zhongjiehuang.com/#/quality) · [系统设置](https://ternvane.zhongjiehuang.com/#/settings)

## 运行拓扑

- 三台现有 Java 21 / Tomcat 11 部署同一份 `ternvane.war`。服务器 1 监听本机 881，服务器 2 监听本机 882，服务器 4 监听本机 884。[独立域名](https://ternvane.zhongjiehuang.com/) 是唯一提供应用的公网入口。Nginx 将根路径映射至本机 Tomcat 的 `/ternvane/`，www 的旧路径只做 308 永久跳转。
- 服务器 2 的现有 MySQL 实例使用独立的 `ternvane` 库。三台 Web 应用通过现有私有链路连接 `127.0.0.1` 的 `332` 端口。JDBC 使用 `VERIFY_IDENTITY` 和单独的 CA 信任库。服务器 1 依赖既有转发服务。服务器 2 的数据库仍是单点。多个 Web 节点不能替代数据库容灾。
- Web 配置为 `/var/lib/application-cluster/app-config/ternvane.properties`，同目录放置信任库。Web 用户 `ternvane_web` 读取应用库并写入关注项和管理队列。数据服务 `ternvane_sync` 只在应用库内进行数据维护和迁移。无需把数据库管理员账号长期写入服务配置。
- 服务器 2 开机启用 `ternvane-sync.timer`，每 30 秒以 `ternvane` 用户检查队列和调度时间。`ternvane-sync.service` 按需运行一次，结束后释放 Java 进程。程序在 `/opt/ternvane/worker`，配置在 `/etc/ternvane/worker.properties`，归档在 `/var/lib/ternvane/archive`。三个 Tomcat 都不负责导入。当前没有服务器端备份计时器。
- 管理密钥在 Web 配置内，独立于系统登录、数据库密码和可选的 Companies House API key。此次部署在本机保存了一份用户专属副本 `~/.config/ternvane/operator.key`，文件权限 `0600`。仅通过本人设备使用。不要加入版本控制、邮件或聊天。轮换时同步更新三台受限配置和本机副本，逐台重启 Web。若管理密钥为空，网页操作会返回 403。

### 动态分流和目录采集

两台的 `zh-app-balance@节点号.service` 根据实时负载和健康状态分流公开 GET。概览有本地缓存，压力接近时留在入口。管理、关注、带用户标识的公司清单和写入继续在本机处理。若重建 HTTPS 配置，请保留线上三个 `/opt/zh-app-balance/current/ternvane-*.inc` 引用，或用该目录的 `routes.py` 对模板执行 `decorate(raw, "ternvane")`。普通 WAR 更新无需修改 Nginx。

服务器 2 是唯一同步调度者。`RADAR_DISTRIBUTE_INDEX=1` 开启后，仅当负载读数新鲜且指示服务器 1 有余量时，才由 1 提取四个指定官方页面的附件链接与日期。服务器 1 的 `ternvane-index.socket` 按需启动受限进程，仅接收服务器 2 的目录请求。脚本和入口片段位于 `/opt/ternvane-index/current`。服务器 2 复核来源、日期及分卷，失败时直接访问官方页面。大文件的下载、归档、处理和入库仍只在服务器 2 运行。若需恢复全部本地采集，在服务配置中将该开关设为 0，执行 `sudo systemctl daemon-reload`，下次启动导入程序时生效。

## 独立域名与证书

2026-12-12 在阿里云为 `ternvane.zhongjiehuang.com` 增加了两个默认线路 A 记录，TTL 600 秒。沿用现有双节点轮询方式，未更改根域、www 或其他主机记录。DNS 轮询不提供故障时自动摘除节点的保证。服务器 1 的系统盘在线扩到 40 GiB，根分区是 `/dev/vda3`，文件系统是 ext4。公网按流量计费，峰值 100 Mbps。

Nginx 主配置已包含 `/etc/portfolio-apex/*.conf`。两台主机各自持有本机的证书和私钥。每次发布 WAR 时保留以下配置，无需重新签发证书。

1. [HTTP 配置](../ops/ternvane-domain-http.conf) 部署至 `/etc/portfolio-apex/ternvane-domain-http.conf`，将 `@PEER@` 替换成对端的公网 IPv4。两端均建立 `/var/lib/ternvane-acme/.well-known/acme-challenge`。只从对端接收专用验证主机的令牌请求。若更换服务器地址，应同时更新 DNS、两端对端地址和访问名单。
2. 每台机器通过已有 Certbot 账户运行 `certbot certonly --webroot -w /var/lib/ternvane-acme --cert-name ternvane.zhongjiehuang.com -d ternvane.zhongjiehuang.com`。两端 HTTP 验证路径均需先就绪。本机缺失的令牌通过另一台 Nginx 获取。
3. [HTTPS 配置](../ops/ternvane-domain-https.conf) 部署至 `/etc/portfolio-apex/ternvane-domain-https.conf`，`@PORT@` 替换成本机的 Tomcat 端口。每次改动 Nginx 后执行 `sudo nginx -t && sudo systemctl reload nginx`。
4. [续期脚本](../ops/ternvane-reload) 安装到 `/etc/letsencrypt/renewal-hooks/deploy/ternvane-reload`，权限 `0755`。由现有 `certbot.timer` 自动续期，证书更新后仅重载 Nginx。两台主机已分别通过 `sudo certbot renew --cert-name ternvane.zhongjiehuang.com --dry-run` 测试。
5. 两台主机的 www 虚拟主机均加载 [旧链接跳转规则](../ops/ternvane-moved.conf)，文件位于 `/etc/portfolio-monitor/case-studies.d/ternvane-moved.conf`。旧的反向代理已删除。www 的默认路由连接同一台 Tomcat，因此需要保留这条跳转规则，防止 www 再次直接提供应用。跳转去掉 `/ternvane` 前缀，保留后续路径和查询参数。

在运维工作站设置 `NODE1_ADDRESS`、`NODE2_ADDRESS` 和 `NODE4_ADDRESS` 后运行 [`./ops/check-domain`](../ops/check-domain)，可逐一核验 HTTP 转 HTTPS、旧链接跳转、HTTPS 资源、数据库连接和本地 DNS 结果。

## 日常检查

以下命令在服务器 2 上执行。系统时钟可能按其他时区显示日志。应用按 `Europe/London` 时区调度，日志中的 ISO 时间以 UTC 保存。

```sh
sudo systemctl is-active ternvane-sync.timer
sudo systemctl is-enabled ternvane-sync.timer
sudo systemctl show ternvane-sync.service -p ActiveState -p Result -p MainPID
sudo sh -c 'if test -s /run/ternvane-sync/next; then date -u -d "@$(cat /run/ternvane-sync/next)"; fi'
sudo journalctl -u ternvane-sync.service -n 40 --utc --no-pager
df -h /var/lib/ternvane
sudo du -sh /var/lib/ternvane/archive
curl -fsS http://127.0.0.1:882/ternvane/api/health
```

计时器应为 `active` 和 `enabled`。空闲时服务为 `inactive`，主进程号为 0，最近一次结果可能是 `exec-condition`。导入期间服务为 `activating`，systemd 不会重叠启动。维护时先停计时器并等当前任务结束，维护后重新启动计时器。

`/run/ternvane-sync/next` 仅缓存下次调度的 UTC 时间戳。首次检查、重启、文件缺失或配置更新时，Java 会从任务记录重新计算。排队命令和未完成的任务优先于缓存时间。检查队列失败时会改由 Java 通过 JDBC 检查。若空闲时仍反复启动 Java，请核对日志、客户端配置与 CA 文件权限。

服务器 1 使用 `http://127.0.0.1:881/ternvane/api/health`，服务器 4 使用 `http://127.0.0.1:884/ternvane/api/health`。

以下示例分别向服务器 1 和 2 的指定地址发送请求。检查全部三个节点时，参见 [`ops/check-domain`](../ops/check-domain)。

```sh
for host in "$NODE1_ADDRESS" "$NODE2_ADDRESS"; do
  curl --fail --show-error --silent --noproxy '*' --resolve "ternvane.zhongjiehuang.com:443:$host" \
    https://ternvane.zhongjiehuang.com/api/health
  curl --fail --show-error --silent --noproxy '*' --resolve "ternvane.zhongjiehuang.com:443:$host" \
    https://ternvane.zhongjiehuang.com/api/overview
done
```

查看最近 20 个任务，不输出机密配置。

```sh
sudo mysql --defaults-file=/etc/ternvane/client.cnf --no-login-paths ternvane \
  -e 'SELECT id,source_id,started_at,status,stage,records_count,detail FROM data_sync_runs ORDER BY id DESC LIMIT 20'
```

若官方页面暂时无法访问，保留最后有效快照。先看质量页文件、错误和版本，再检查 systemd 日志。`NO_NEW_VERSION` 不需要处理。`FAILED` 会触发当日 23:00 的重试检查。若服务停机，启动后会按当日已经过的时间槽执行，旧的手动命令中断后应核实任务日志，避免重复做回滚等操作。

## 手动同步与回滚

一般使用设置页的操作队列。也可在服务器 2 以 worker 身份运行以下命令。CLI 和定时任务争用同一把数据库锁，在已有导入运行时不会叠加执行。

```sh
sudo -u ternvane env RADAR_CONFIG=/etc/ternvane/worker.properties \
  java -XX:+UseSerialGC -Xmx384m \
  -cp '/opt/ternvane/worker/WEB-INF/classes:/opt/ternvane/worker/WEB-INF/lib/*' \
  uk.employment.radar.RadarMain sync all
```

- **身份复核**　在 Company Explorer 打开 Needs review，进入企业页查看候选及依据。管理密钥需要先在设置页输入并通过一次命令状态请求。复核只允许链接存在的企业档案，拒绝后仍保留机构。复核通过队列触发匹配，随后可按顺序执行 `charts`、`report` 或等待定时任务。
- **注册名单回滚**　仅在已知最近一份有效名单错误并且存在上一个有效版本时使用。操作前检查自行安排的恢复点。在设置页使用 Restore prior register 并确认。任务恢复前一个有效区间、保留无效标记和源文件、重新计算当天汇总和报告。CLI 的 `rollback-sponsor` 只执行数据回退，另需运行 `sync charts` 及 `sync report`。首份基线不能回退。已隔离或已回退的原始文件不会自动启用。
- **更大范围的恢复**　如需回退公司资料、财报或多个日期，使用自行安排的恢复点，在隔离环境恢复，核验后再切换。不要直接覆盖生产库。历史重建粒度为日期。回滚直接操作多个历史日期前应优先恢复对应日期的备份副本。
- **断点与完整性**　半成品在归档目录的 `.partial` 内。网络中断后使用续传。应用只让满足完整性要求的文件进入事务。如果整份最新文件已经被隔离，需比较来源与本地 SHA-256、数据结构和异常比例，待官方更正或经独立核实后再决定是否重处理。禁止用空文件顶替新版本。
- **存储不足**　服务器 2 配置保留 8 GiB。移到新磁盘时先检查自行安排的恢复点并停止 worker，把整个归档连同目录结构复制到受控位置，对 `archive_path` 非空的保留文件逐个复核 `source_files.sha256` 后切换挂载或 `archive`。若更改路径，同步调整 systemd 的 `ReadWritePaths`。重新启动后检查每日财报窗口和差距。旧附件由同步任务在新文件核验成功后清理。

## 仅保留当前业务库

生产没有服务器自动备份，没有数据库转储文件，也没有宿主机备份定时器。数据库恢复由使用者自行安排。技术性滚动部署暂存的旧应用包只用于发布失败时恢复程序，与数据库数据无关。发布成功后自动删除暂存版本。`/etc/ternvane/client.cnf` 是连接受限业务库的 MySQL 客户端配置。

每次同步完成后，`retention` 会在同一导入锁内检查更早的已处理版本。每种来源保留最新已处理的一期，分卷全部保留。新文件未解析、校验失败、异常缩减或只到达部分分卷时，不能替代上一份成功文件。清理旧附件前检查路径限定、完整性和最新文件 SHA-256。只清空已移除附件的 `source_files.archive_path`，保留文件清单、来源版本、发布时间、校验和、财报事实和时间序列。重复同步不重新拉取已处理的旧文件。待处理和失败文件需单独排查。

财报每天都是增量，文件清理与保留已解析数据是分开的。删除旧附件后仍可查看已入库的财务期和报表事实，但无法从服务器重新解析该 ZIP 中当时未匹配的公司或用新解析器从头复算。官方失效链接也无法恢复原始文件。数据库逻辑回放和上次名单回滚不需要旧 CSV。它们无法替代使用者自行安排的数据库恢复。

```sh
sudo mysql --defaults-file=/etc/ternvane/client.cnf --no-login-paths ternvane \
  -e "SELECT source_id,COUNT(*) AS provenance,SUM(archive_path<>'') AS retained,SUM(IF(archive_path<>'',file_bytes,0)) AS bytes_kept FROM source_files GROUP BY source_id"
```

仓库中的 `ops/local-snapshot.py` 和 `ops/restore-backup` 是离线手动工具，不会被部署或自动执行。前者支持 SQLite 复制到新的目标文件及完整性检查，后者只接受使用者提供的 MySQL 压缩转储、SHA-256、客户端配置和空的 `ternvane_restore_` 前缀库。线上不自动执行这两类操作。恢复后应先在独立环境核对最近有效名单、机构数、财务披露数量、文件摘要和回放状态。

## 新环境与滚动发布

运行 `./mvnw -q package` 后得到 `target/ternvane.war`。发布前核对 SHA-256，确认可回退程序版本。三台主机均需 Java 21、兼容 Jakarta Servlet 6.1 的 Tomcat 和受限配置。数据主机还需 Bash 5、JDK 的 `javap`、`curl`、MySQL 客户端、Python 3、`unzip`、`gzip`、`systemd` 和专用 `ternvane` 用户。现成运维脚本针对这两台 Ubuntu 主机。其他环境应按实际路径、端口、CA 证书和用户调整。纯本机 SQLite 不需要运行开库或 Nginx 脚本。

1. 仅在一套全新的目标库上使用 `ops/provision.py`。它要求与现有服务器一致的本机管理员入口、332 端口、CA 和用户目录。脚本会拒绝覆盖同名库、账号和应用配置。通过终端输入管理密码，不能将其放入参数或脚本。现有线上库已经配置完成，不要重新初始化。
2. 安全传递应用专属的 Web 配置与公共信任库到三台 Tomcat 节点，设置 `node.name` 为 1、2 或 4。Web 配置所有者为 `root`，`tomcat` 组可读。worker 数据库配置、客户端配置和 API 密钥仅保留在数据主机。
3. 确认已按上文配置独立域名、证书和旧链接跳转。将新 WAR 和 `ops/release-node` 置于节点的 `/opt/ternvane/stage/`。从常驻模式迁移时，先确认队列为空、没有执行中的导入且数据库锁空闲，再执行 `sudo systemctl disable --now ternvane-sync.service`。数据主机使用 `ops/update-worker` 更新 worker 并运行迁移。该脚本会暂停已启用的计时器，遇到正在执行的任务会拒绝替换，退出时恢复计时器。首次建表完成后，`ops/provision.py grants` 只为 Web 添加关注和队列写权限。首次部署运行 `sync all` 建立基线。
4. 仅在服务器 2 将 `ops/ternvane-due` 安装到 `/opt/ternvane/ops/`，所有者 `root:ternvane`，权限 `0750`。确认 `/etc/ternvane/client.cnf` 和公共 CA 证书 `/etc/ternvane/mysql-ca.pem` 归 `root:ternvane`，权限 `0640`，客户端使用 `VERIFY_IDENTITY`。将 `ops/ternvane-sync.service` 和 `ops/ternvane-sync.timer` 安装到 `/etc/systemd/system/`，执行 `sudo systemctl daemon-reload` 和 `sudo systemctl enable --now ternvane-sync.timer`。
5. 先在服务器 2 执行 `sudo /opt/ternvane/stage/release-node 882 /opt/ternvane/stage "$EXPECTED_SHA256"`。脚本检查 Nginx 配置，预展开 WAR，保存旧版，重启该节点的共享 Tomcat，检查本机应用和独立域名的 HTTPS 健康接口。验证失败时恢复上一个包。发布与回退均不改动 Nginx 路由。不要同时重启两台主机。
6. 确认 882 的首页、`health`、`overview`、HTTPS 和原有应用健康状态均正常。现有共享服务在 Tomcat 预热期间可能短时拒绝请求。随后依次在 1 号机的 881 和 4 号机的 884 做相同发布和检查。最后从公网逐个验证三个节点。
7. 发布完成并核验后清理临时包和本次替换的旧包。应用回退不自动逆转数据库迁移。

<a id="demand"></a>

## 需求保留、容量监控和发布验收

- 单个数据任务在现有导入锁内运行。采集保存结构化字段和有限摘录。不会归档新来源的网页和附件。分页失败时保留上次数据并标出来源失败。英国岗位列表异常缩减时检查原站是否有分页或地区变化。
- 按来源和公告或岗位编号去重。撤销、过期、完整岗位列表中消失或新版本替换时关闭旧记录。开放需求一直保留。关闭满 `demand.detail.days`（90 天）移除明细，满 `demand.summary.days`（365 天）移除记录。月度分类统计长期保留。日报仅保存记录引用和当日计数。
- 每七天清理超过七天的 API 缓存和 `.partial` 内符合命名规则的临时文件。每天精简超过 30 天且无原件关联的普通成功任务进度。保留状态、错误、文件来源、财务和注册历史、人工决定、恢复及合规资料。

### 容量预警

数据机可用空间降到 `storage.warning.gib`（默认 10 GiB，至少高于预留量 1 GiB）时预警，降到下载预留量（线上 8 GiB）时标为严重。按 7 日磁盘减量预计 30 天内触及下限也会预警。检查日报、质量页和 worker 日志。1、7、30 日增量基于数据库表与索引估算。磁盘变化还受同机服务影响。

### 多站发布

- 多站发布以现有 `scripts/record_release.py` 包裹安装和验收命令。按本次发布在同一文件系统预建独立受限目录，用 `TERNVANE_HOLD_PRIOR` 同时传给 `update-worker` 和 `release-node`。配套静态主站包可通过 `TERNVANE_ROOT_SHA256` 指定。先核验离线包、旧 worker、数据库加密备份和节点特有文件，再逐台切换。保留全部旧文件直至验收完成。
- 每个节点在上线前、上线后和发生回退时分别以 `before`、`after`、`rollback` 调用节点上的 `bash verify-node 阶段 节点号` 和本机的 `node ops/verify-release.cjs 阶段 节点号 地址`。检查共享路由与隐私文件摘要、声明、诊断默认状态、拒绝授权、管理权限及来源许可。回退时复原同一节点保存的两个应用与原 worker，保留兼容的新增表，再复核原版。验收和自动回执完成后只移除本次暂存的旧版。服务器外保留构建、配置校验、备份和验收记录。

配套主站首页变更时，在节点切换步骤中同步更新 `entry-formal.json` 中的 `applications.portfolio.indexSha256`。从已校验的 `ROOT.war` 计算首页摘要。按主站部署手册用 Sumbrim 的 `ops/cluster/refresh_portfolio_static.py` 更新各节点自己的 `lab_entry.py`，仅允许新增或移除本次变更的主站路径。重启准入服务，验证 Nginx 配置和两轮新鲜健康状态。回退时一起还原原始准入配置和路径清单。不要跨节点复制配置。

## 招聘入口核验

每日 `demand` 任务将两份公开目录与当前可唯一匹配的企业全量比对。`hiring_scan` 按企业保存最近成功核验日期、线索和到期时间。优先验证直接链接和官网线索，再按名称验证三个平台。入口发布方及英国岗位均通过才接入。首次比对和岗位发布日期分开统计。日报中的核验数含已接入与成功核验但未匹配的企业，临时失败未完成首次核验的不计入。

调度器每十分钟检查待办，后台批次共用现有写锁，临近日常任务时让行。遇到 HTTP 429 时停止本批，临时失败 24 小时后可重试，未命中 30 天后重新检查。只保存规范化的招聘入口和官网域名，不存原始目录。

| 配置或命令 | 作用 |
|---|---|
| `hiring.batch.seconds` | 设置每批的时间预算，默认为 150 秒。已开始的企业核验可以在预算用完后继续完成。设为 `0` 关闭后台批次。 |
| `schedule.demand=off` | 同时关闭每日需求检查和后台发现。 |
| `ops/radar sync explore` | 手动运行一批招聘入口核验。 |
