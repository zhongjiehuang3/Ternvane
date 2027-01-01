# Ternvane operations guide

[English](operations.md) · [简体中文](operations.zh-CN.md)

[README](../README.md) · [Data Quality](https://ternvane.zhongjiehuang.com/#/quality) · [Settings](https://ternvane.zhongjiehuang.com/#/settings)

## Production topology

- All three Java 21 / Tomcat 11 hosts run the same `ternvane.war`. Server 1 listens locally on 881, server 2 on 882 and server 4 on 884. Nginx maps the [public domain](https://ternvane.zhongjiehuang.com/) to the local Tomcat context.
- All web applications use the `ternvane` schema in the MySQL instance on server 2. The private link listens on `127.0.0.1` port `332`. JDBC uses `VERIFY_IDENTITY` and an application-specific CA truststore. Server 1 depends on its forwarding service.
- The truststore sits beside `/var/lib/application-cluster/app-config/ternvane.properties`. The web user `ternvane_web` reads application data and writes watchlists and queue entries. The `ternvane_sync` account maintains and migrates this schema only.
- Server 2 enables `ternvane-sync.timer` at boot. It checks every 30 seconds as `ternvane`. The on-demand `ternvane-sync.service` releases its JVM on completion. The worker runs from `/opt/ternvane/worker` using `/etc/ternvane/worker.properties`.
- Keep the operator key separate from system credentials, MySQL passwords and the optional Companies House API key. The owner-only file `~/.config/ternvane/operator.key` on the workstation uses mode `0600`. Never expose credentials in screenshots, URLs or source control.

### Request routing and index collection

Each `zh-app-balance@NODE.service` instance routes public GET requests by health and load. Keep cached overview requests local at similar pressure. Administration, watchlists, personalised company lists and writes stay local. When rebuilding HTTPS, retain all three `/opt/zh-app-balance/current/ternvane-*.inc` references or apply `decorate(raw, "ternvane")` from `routes.py`. A WAR update does not require Nginx changes.

Server 2 alone schedules synchronisation. With `RADAR_DISTRIBUTE_INDEX=1` and fresh load readings, server 1 can extract links and dates from four approved official pages. The restricted `ternvane-index.socket` accepts requests from server 2 only. Scripts and routing snippets live in `/opt/ternvane-index/current`. Server 2 validates sources, dates and parts and falls back to the original sites. It still handles all large files and database ingestion. Set the option to 0 and run `sudo systemctl daemon-reload` to collect locally on the next invocation.

## Domain and certificates

Two A records for `ternvane.zhongjiehuang.com` were added on 12 December 2026 with a TTL of 600 seconds. DNS rotation alone cannot guarantee removal of an unavailable host.

The Nginx configuration includes `/etc/portfolio-apex/*.conf`. Each host owns its certificate and private key. Preserve the following settings across releases.

1. Install the [HTTP configuration](../ops/ternvane-domain-http.conf) under `/etc/portfolio-apex/`. Replace `@PEER@` with the peer IPv4 address. Create `/var/lib/ternvane-acme/.well-known/acme-challenge` on both hosts. Restrict the peer challenge host to its counterpart.
2. Once both HTTP challenge paths work, run `certbot certonly --webroot -w /var/lib/ternvane-acme --cert-name ternvane.zhongjiehuang.com -d ternvane.zhongjiehuang.com` on each host. A missing local token is requested from the peer.
3. Install the [HTTPS configuration](../ops/ternvane-domain-https.conf) under `/etc/portfolio-apex/`. Substitute the local connector for `@PORT@`. Check changes with `sudo nginx -t && sudo systemctl reload nginx`.
4. Install the [renewal hook](../ops/ternvane-reload) at `/etc/letsencrypt/renewal-hooks/deploy/ternvane-reload` with mode `0755`. The existing `certbot.timer` renews certificates and reloads Nginx. Verify with `sudo certbot renew --cert-name ternvane.zhongjiehuang.com --dry-run`.
5. The www hosts include the [legacy redirect](../ops/ternvane-moved.conf) at `/etc/portfolio-monitor/case-studies.d/ternvane-moved.conf`. It strips the `/ternvane` prefix and preserves the remaining path and query. Retain it to avoid serving the application on www.

Set `NODE1_ADDRESS`, `NODE2_ADDRESS` and `NODE4_ADDRESS` on the workstation. Run [the domain check](../ops/check-domain) for redirects, HTTPS resources, MySQL connectivity and local DNS.

## Routine inspection

Run these checks on server 2. System logs may use the host’s local time zone. Jobs follow `Europe/London` time and the application stores ISO timestamps in UTC.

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

Check that the timer is `active` and `enabled`. When idle the service is `inactive`, its main PID is 0 and the last result can be `exec-condition`. During import the service is `activating` and systemd prevents overlapping runs. Before maintenance stop the timer and wait for the current job to finish. Restart the timer afterwards.

`/run/ternvane-sync/next` caches only the next UTC timestamp. Java reconstructs it from job records after restart, configuration changes or a missing file. Pending and unfinished work takes priority. A failed queue check falls back to JDBC. If Java repeatedly starts while idle, inspect logs, client settings and CA permissions.

Use `http://127.0.0.1:881/ternvane/api/health` on server 1 and `http://127.0.0.1:884/ternvane/api/health` on server 4.

The example below pins requests to the addresses of servers 1 and 2. For checks across all three nodes, see [`ops/check-domain`](../ops/check-domain).

```sh
for host in "$NODE1_ADDRESS" "$NODE2_ADDRESS"; do
  curl --fail --show-error --silent --noproxy '*' --resolve "ternvane.zhongjiehuang.com:443:$host" \
    https://ternvane.zhongjiehuang.com/api/health
  curl --fail --show-error --silent --noproxy '*' --resolve "ternvane.zhongjiehuang.com:443:$host" \
    https://ternvane.zhongjiehuang.com/api/overview
done
```

View the most recent 20 tasks, without outputting confidential configuration.

```sh
sudo mysql --defaults-file=/etc/ternvane/client.cnf --no-login-paths ternvane \
  -e 'SELECT id,source_id,started_at,status,stage,records_count,detail FROM data_sync_runs ORDER BY id DESC LIMIT 20'
```

Keep the last valid snapshot during upstream outages. Review files, errors and versions in Data Quality before inspecting systemd logs. `NO_NEW_VERSION` requires no action. `FAILED` triggers a retry at 23:00. On restart the worker checks elapsed slots for the current day. Inspect interrupted commands before repeating any rollback.

## Manual synchronisation and recovery

Normally, queue an operation in Settings. You can also run the following command as the worker on server 2. The command and scheduled tasks acquire the same database lock to prevent concurrent imports.

```sh
sudo -u ternvane env RADAR_CONFIG=/etc/ternvane/worker.properties \
  java -XX:+UseSerialGC -Xmx384m \
  -cp '/opt/ternvane/worker/WEB-INF/classes:/opt/ternvane/worker/WEB-INF/lib/*' \
  uk.employment.radar.RadarMain sync all
```

- **Review a match.** In Company Explorer select Needs review, open an organisation and examine candidate companies and evidence. Enter the operator key in Settings and check command status first. You can link only an existing company profile. Rejecting a match preserves the organisation. After the queued match runs, run `charts` and then `report`, or wait for the scheduler.
- **Restore the previous register.** Use this only when the latest accepted register is wrong and a valid predecessor exists. Check the local recovery point. In Settings select Restore prior register and confirm. The job restores the previous validity interval, retains the invalid flag and source file, and recomputes the daily aggregates and report. The CLI command `rollback-sponsor` only restores the register. Follow it with `sync charts` and `sync report`. The first baseline cannot be rolled back. Quarantined and withdrawn files remain inactive.
- **Restore a wider data set.** For company data, accounts or several historical dates, restore the appropriate dated recovery copy in isolation. Validate it before switching traffic. Never overwrite the production database in place. Historical reconstruction uses day-level precision.
- **Resume interrupted downloads.** Incomplete files stay in `.partial` under the archive directory. Resume after connectivity returns. Only verified files enter a transaction. If the entire latest release is quarantined, compare source and local SHA-256 digests, schemas and anomaly rates. Wait for a correction or independent verification before reprocessing. Never substitute an empty file.
- **Handle low disk space.** Server 2 reserves 8 GiB for this application’s import checks. Before moving the archive, verify the owner’s local recovery point and stop the worker. Copy the complete directory tree to controlled storage. For each retained file with a nonempty `archive_path`, verify `source_files.sha256` before changing the mount or `archive` setting. Update systemd’s `ReadWritePaths` if the path changes. After restarting, check daily accounts coverage and gaps. The sync job removes old attachments after their replacements pass validation.

## Retention

The owner manages recovery copies off the servers. No database dumps or backup timers are kept in production. During a rolling release the previous application is available only until health checks succeed. The restricted MySQL client configuration is `/etc/ternvane/client.cnf`.

After each sync, `retention` runs under the same import lock. It keeps every part of the latest successfully processed release for each source. An unparsed, invalid, unusually small or incomplete release cannot displace it. Before deleting any older attachment, the job checks the path, completeness and SHA-256 of the latest files. It clears only the deleted attachment’s `source_files.archive_path`. File inventories, versions, publication dates, checksums, accounting facts and time series remain available. Subsequent runs skip processed files. Investigate pending and failed items separately.

Daily accounts are incremental. Removing an old ZIP preserves parsed financial periods and facts in the database. The server can no longer use that ZIP to match previously unlinked companies or rerun a new parser. An expired official link may prevent another download. Historical queries and restoring the previous register work without old CSVs. Full database recovery still requires the owner’s local recovery copy.

```sh
sudo mysql --defaults-file=/etc/ternvane/client.cnf --no-login-paths ternvane \
  -e "SELECT source_id,COUNT(*) AS provenance,SUM(archive_path<>'') AS retained,SUM(IF(archive_path<>'',file_bytes,0)) AS bytes_kept FROM source_files GROUP BY source_id"
```

The repository includes two manual offline tools. Neither runs or ships in production. `ops/local-snapshot.py` copies SQLite into a new file and checks integrity. `ops/restore-backup` requires an operator-supplied compressed MySQL dump, its SHA-256, a client configuration and an empty database whose name begins with `ternvane_restore_`. In an isolated environment verify the latest valid register, organisation and filing counts, file digests and replay state.

## Provisioning and rolling deployment

Run `./mvnw -q package` to build `target/ternvane.war`. Verify SHA-256 and identify a compatible revision for recovery. All three nodes require Java 21, a Jakarta Servlet 6.1 container and restricted configuration. The data host also needs Bash 5, `javap`, `curl` and a MySQL client.

1. Use `ops/provision.py` only for a new schema with the expected administrator access, port 332, CA and account directories. The script refuses existing schemas, users and application settings. Enter secrets interactively.
2. Distribute the web configuration and public truststore securely to the three nodes. Set `node.name` to 1, 2 or 4. The root-owned web configuration is readable by the tomcat group. Keep worker settings, client configuration and API credentials on the data host.
3. Verify DNS, TLS and redirects. Stage the WAR and `ops/release-node` in `/opt/ternvane/stage/`. When migrating a persistent worker, check that the queue and import lock are idle before running `sudo systemctl disable --now ternvane-sync.service`. Run `ops/update-worker` on the data host. It pauses the timer, rejects busy workers and resumes scheduling on exit. After creating tables, `ops/provision.py grants` grants the web user watchlist and queue writes. Run `sync all` for the first baseline.
4. On server 2 install `ops/ternvane-due` in `/opt/ternvane/ops/` as `root:ternvane`, mode `0750`. Use mode `0640` and the same owner and group for `/etc/ternvane/client.cnf` and `/etc/ternvane/mysql-ca.pem`. Verify `VERIFY_IDENTITY`. Install the sync service and timer from `ops/` under `/etc/systemd/system/`, then run `sudo systemctl daemon-reload` and `sudo systemctl enable --now ternvane-sync.timer`.
5. Start on server 2 with `sudo /opt/ternvane/stage/release-node 882 /opt/ternvane/stage "$EXPECTED_SHA256"`. The script checks Nginx, expands the WAR, stages the previous version and restarts shared Tomcat. It checks local and HTTPS health, restores the old application on failure and removes temporary files on success. It preserves Nginx routing.
6. Verify the home page, health, overview, HTTPS and other applications on port 882 before repeating the process with 881 on server 1 and then 884 on server 4. Tomcat can briefly refuse requests during startup. Test each address externally.
7. Remove the staged upload after verification. Rolling back an application does not automatically reverse schema changes.

<a id="demand"></a>

## Demand retention, capacity and release verification

- The existing ingest lock covers demand and maintenance jobs. Store structured fields and short excerpts. Skip raw pages and attachments for these feeds. Failed pagination preserves prior data and marks coverage incomplete. Investigate pagination or location changes after a large board contraction.
- Deduplicate by source and notice or job identifier. Close on withdrawal, expiry, disappearance from a complete board or revision. Keep open items, remove detail after `demand.detail.days` (90 days closed) and summaries after `demand.summary.days` (365 days closed). Keep monthly counts by category. Reports hold references and counts.
- Every seven days, remove API cache and recognised temporary files in `.partial` older than seven days. Compact ordinary successful progress over 30 days old without linked files. Keep statuses, errors, provenance, company and financial history, manual decisions, recovery material and compliance records.

### Capacity alerts

Warn below `storage.warning.gib` (default 10 GiB, minimum 1 GiB above the reserve) and mark critical at the download reserve (8 GiB in production). A seven-day free-space trend reaching the reserve within 30 days also triggers warnings. Check the report, quality page and worker logs. Database growth compares estimated data and index allocations 1, 7 and 30 days apart. Other services also affect disk space.

### Coordinated releases

- Wrap the coordinated rollout and checks in the portfolio’s `scripts/record_release.py`. Pass a unique restricted directory on the same filesystem as `TERNVANE_HOLD_PRIOR` to both `update-worker` and `release-node`. Set `TERNVANE_ROOT_SHA256` for a paired static ROOT release. Verify the offline packages, original worker, encrypted dump and node-specific artifacts before switching one node at a time.
- For each node run `bash verify-node PHASE NODE` on the host and `node ops/verify-release.cjs PHASE NODE ADDRESS` locally for each phase (`before`, `after`, `rollback` if needed). Compare shared routing, privacy and configuration hashes. Check notices, opt-out, default diagnostics, admin access and attribution. Restore the original worker and matching prior web applications per node on rollback and verify again. The added tables are backward compatible. Only clean up this release’s staging area after acceptance and automatic receipts. Keep recovery and check records off-host.

When the paired homepage changes, update the `applications.portfolio.indexSha256` binding in each host’s `entry-formal.json` as part of that switch. Derive the hash from the verified `ROOT.war`. Follow the portfolio guide and run Sumbrim’s `ops/cluster/refresh_portfolio_static.py` against each host’s own `lab_entry.py`. Limit changes to the reviewed portfolio paths. Restart admission, validate Nginx and wait for two fresh healthy observations. Restore both host-specific files on rollback.

## Hiring discovery

The daily `demand` job matches both directories against the full, uniquely identified company index. The `hiring_scan` table stores current hints and one checkpoint per company. Batches favour published links, then company sites, then provider names. A published board must match the publisher and list UK jobs. A verified company can have no matching board. Interrupted work resumes at the next unprocessed company.

The scheduler checks for pending work every ten minutes. Batches use the existing writer lock and yield to scheduled jobs. HTTP 429 stops the batch. Retry temporary failures after 24 hours and unmatched companies after 30 days.

| Setting or command | Effect |
|---|---|
| `hiring.batch.seconds` | Sets the time budget per batch. The default is 150 seconds. The current company check can finish after the budget expires. Set it to `0` to disable background batches. |
| `schedule.demand=off` | Disables daily demand checks and background discovery. |
| `ops/radar sync explore` | Runs an extra discovery batch manually. |
