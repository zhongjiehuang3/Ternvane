# Ternvane · UK Employment Radar

[English](README.md) · [简体中文](README.zh-CN.md)

[Dashboard](https://ternvane.zhongjiehuang.com/) · [Salary research](https://ternvane.zhongjiehuang.com/#/salary) · [Daily report](https://ternvane.zhongjiehuang.com/#/daily) · [Data quality](https://ternvane.zhongjiehuang.com/#/quality) · [Acceptance records](docs/acceptance.md)

Ternvane is a Java MVC application on three Tomcat hosts. All read the same MySQL database on server 2. An independent Java worker on that server checks official files, retains the latest successfully processed original from each source and stores historical facts and calculations in MySQL. Closing a browser or restarting the web application leaves daily jobs running. No subscription, external geocoder or AI model is required.

**Interpreting the results** · The default population requires both `Worker (A rating)` and `Skilled Worker` on the same Home Office record. Counts use distinct name and location pairs. A licence alone says nothing about vacancies, CoS allocations, pay or willingness to sponsor an individual role. Average wages from annual accounts help prioritise research. They cannot establish or rule out a high-paying vacancy. Registration changes, overdue filings and financial movements are signals for investigation. They do not explain insolvency, licence removal or changes in recruitment.

For development, see [Running locally](#running-locally), [Testing](#testing) and the [operations guide](docs/operations.md).

## Employer demand

The [daily report](https://ternvane.zhongjiehuang.com/#/daily) counts open, new, revised and closed items and reports source coverage. [Find a Tender](https://www.find-tender.service.gov.uk/) starts with the previous five days and then overlaps the last successful check by two hours. Procurement requires an active tender and a deadline.

Hiring discovery matches the entire eligible UK register against both directories daily. SimplifyJobs and YC OSS provide link hints. Only matching publishers with UK vacancies on Greenhouse, Lever or Ashby enter the feed. Background batches resume per company, prioritise new hints, recheck misses after 30 days and retry transient errors after 24 hours. Known boards refresh daily. An unchanged feed updates the last check date. Failed or empty checks preserve history and suppress display. Confirm employer identity and sponsorship terms in the original notice.

Each report selects up to 12 tenders and 12 vacancies across employers, with rule-based topics, task excerpts, stated pay or estimated contract value, dates and source links. Missing information stays unknown. Hiring alone gives no evidence of outsourcing or visa sponsorship.

The portfolio reads `GET /api/highlights` for up to eight distinct organisations. It uses only today’s or yesterday’s report and skips failed sources, missing excerpts, expired and superseded entries.

[Data quality](https://ternvane.zhongjiehuang.com/#/quality) shows data-host capacity, cleanup counts and 90 days of observations. A dash means the baseline is missing. See [retention and release checks](docs/operations.md#demand).

## Getting started

Open the dashboard on its dedicated domain. The old www address redirects here. Watchlists, themes, thresholds and comparisons stored under the previous origin stay there. English is the default. Select **中文** in the toolbar or use `?lang=zh` to switch languages. Registered company names, source evidence, identifiers and reported figures retain their original values.

1. Start with Market Overview. Check the register date, scope, matches and usable disclosures. UK totals are labelled separately. Region, sector and match coverage follow your filters.
2. In Salary Intelligence, adjust the threshold and open an employer to inspect the period, scope, units and XBRL tags. Employer Ranking has five adjustable weights and separate lists for high and limited coverage.
3. Search Company Explorer by organisation or Companies House number. Select two to four organisations to compare. Check the entity, currency and period in each column. You can follow an organisation without a company number.
4. In Historical Replay, choose a date or move the timeline. Only verified, dated registers appear. A single baseline cannot establish entries, exits or growth. Missing release dates stay empty.
5. Use chart controls to zoom, enter full screen or download PNGs. Drag to zoom and double-click to reset. Combine region and industry filters to drill down. CSV exports cover up to 1,000 records per batch or 1,500 industry groups. Data Quality links to complete official CSV and ZIP files.

Viewing data requires no administrator access. A random browser identifier separates watchlists. Clearing site storage loses access to that list and local preferences. To submit jobs, use System Settings over HTTPS on a trusted device. The operator key stays in memory until refresh. Check the queue after submission. Keep server and MySQL credentials out of this field.

## Official data sources

| Source | Official publication | Use and licensing |
|---|---|---|
| Home Office / UKVI | [Register of licensed sponsors – workers](https://www.gov.uk/government/publications/register-of-licensed-sponsors-workers) | Select the current CSV and preserve every route and rating. [OGL v3.0](https://www.nationalarchives.gov.uk/doc/open-government-licence/version/3/) applies, subject to third-party rights. |
| Companies House | [Basic Company Data](https://download.companieshouse.gov.uk/en_output.html) | Usually published monthly. Prefer the complete ZIP. For a split release, require every part. See [metadata and attribution](https://www.data.gov.uk/dataset/4462e41a-7413-4359-97f5-420b6ca5f9c0/basic-company-data). |
| Companies House | [Daily accounts](https://download.companieshouse.gov.uk/en_accountsdata.html) | Process filings within the published rolling window and retain only the latest processed release on disk. Updates usually run Tuesday to Saturday. Tuesday may cover three days. Downloads are free. Rights vary by filing. |
| Companies House | [Previous-month accounts](https://download.companieshouse.gov.uk/en_monthlyaccountsdata.html) | Check the previous month’s archive and report missing files. The month indicates coverage. If a publication date is unavailable, use the discovery date as the earliest availability date. |
| Companies House | [Public API](https://developer.company-information.service.gov.uk/) | Optional verification and gap filling require an API key. Observe [official rate limits](https://developer-specs.company-information.service.gov.uk/guides/rateLimiting). Send serial requests at least 650 ms apart, cache for seven days, handle 429 and server errors, and retain only selected company and accounts fields. |

The table covers the sponsor register and company records. See [Employer demand](#employer-demand) for procurement notices and vacancies. Bulk files stay outside the web root. The owner manages backups locally. The search index contains fields needed for matching organisations and analysing accounts. It excludes directories of directors, employees and personal contacts. Data Quality reports sources, rights, checks, the latest successful check, file timestamps, sizes, SHA-256 digests and processing states. Restrict access to source archives and observe licence terms because registered offices can also be home addresses.

## Running locally

Use JDK 21. The [Maven wrapper](mvnw) uses an installed Maven when available. Otherwise it uses `curl`, `shasum` and `tar` to download, verify and extract Maven. The first build fetches dependencies from Maven Central. ECharts 5.6.0 and its licence are bundled.

From the repository root, build the application and initialise the default SQLite database at `data/radar.sqlite`. Use a separate local configuration and keep production credentials outside the checkout.

```sh
./mvnw -q package
./ops/radar init
./ops/radar serve 8765
```

Open the [local dashboard](http://127.0.0.1:8765/ternvane/). The first launch downloads embedded Tomcat and the annotation API. An empty database supports navigation, language selection and the Data Quality view.

### Importing data and running jobs

To import official data, run `./ops/radar sync all` in a separate terminal. With an existing archive the command checks for new releases. Synchronisation and scheduling run independently of the web process.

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

Run each command independently. `once` handles one queued command and any due jobs, then exits. Use `daemon` for continuous local polling. `sync all` processes the full pipeline. `sync retry` checks the chain again. `sync accounts` checks daily and monthly releases for matched employers. The [operations guide](docs/operations.md#hiring-discovery) covers hiring discovery and batch settings.

### Modules and storage

| Directory | Responsibility |
|---|---|
| [Java MVC](src/main/java/uk/employment/radar) | [`RadarController`](src/main/java/uk/employment/radar/web/RadarController.java) validates HTTP requests. Services compute statistics, risks and scores. The source layer reads official records. |
| [Browser](src/main/webapp) | Native ES modules, responsive styles and Apache ECharts. Relative URLs support a Tomcat context path. |
| [Schema](src/main/resources/schema.sql) | Application data, file provenance and run logs. See [Db.java](src/main/java/uk/employment/radar/model/Db.java) for indexes and upgrades. |
| [Operations](ops) | Local startup, MySQL setup, rolling releases, systemd, offline recovery and data checks. |
| [Tests](src/test/java/uk/employment/radar) | Temporary and in-memory fixtures keep test records out of production. |

The internal organisation key is `organisations.id`. A reviewed or automatically accepted company match uses `company_number` as its external identifier. Register snapshots, periods of validity, accounts, match decisions and file provenance support historical queries. Distinct sites can share a company number.

CSV and ZIP input streams are read incrementally. Matching first scans names, locations and historical names, then stores shortlisted candidates and linked entities. Accounts are indexed by company number before the relevant documents are parsed. `accounts_batches` and `accounts_targets` track coverage so new matches can be processed separately.

### Configuration

Copy the [configuration example](ops/radar.example.properties) outside the repository. Set `RADAR_CONFIG` or the JVM property `radar.config` to its location. For environment overrides, uppercase keys, replace dots with underscores and prefix them with `RADAR_`. Examples include `RADAR_DB_URL` and `RADAR_SCHEDULE_ACCOUNTS`.

| Key | Default or production option |
|---|---|
| `timezone` | `Europe/London` adjusts for daylight saving. |
| `db.url`, `db.user`, `db.password` | Local builds default to `data/radar.sqlite`. Production verifies MySQL identity over TLS. |
| `db.pool`, `db.migrate` | The production web pool uses four connections and disables migrations. The data service owns schema changes. |
| `db.socket.timeout.ms` | The default is 180000 ms. Adjust for long-running jobs. |
| `archive`, `archive.reserve.gib` | Local files use `data/archive`. Production uses `/var/lib/ternvane/archive` and reserves 8 GiB. Downloads stop if the reserve is reached. |
| `companies.house.api.key` | Optional worker setting. Bulk products remain available without a key. |
| `admin.token` | Separate web operator key. An empty value disables manual administration. |
| `sponsor.minimum.rows`, `basic.minimum.rows` | Minimum row counts of 1,000 and 1,000,000 protect against truncated files. |
| `sponsor.max.drop.percent`, `sponsor.max.exits.percent` | Default limits of 3% and 2% flag abnormal drops in volume and exits. |

### Daily schedule

| London time | Configuration key | Task |
|---|---|---|
| 08:00 | `schedule.accounts` | Check and parse daily and monthly accounts, identify gaps and retire older files |
| 12:00 | `schedule.basic` | Check the latest Companies House basic company data |
| 18:00 | `schedule.sponsor` | Check the UKVI register and record changes |
| 20:00 | `schedule.match` | Match companies, apply manual reviews and scan accounts for new matches |
| 21:00 | `schedule.charts` | Calculate aggregates, risks, wage coverage and scores |
| 21:25 | `schedule.demand` | Check tenders and vacancies, extract tasks, conditions, amounts and deadlines |
| 21:50 | `schedule.maintenance` | Close expired items, apply retention and measure storage |
| 22:00 | `schedule.report` | Publish the daily report |
| 23:00 | `schedule.retry` | Check the day for unresolved failures and try again |
| After 23:35 | `companies.house.api.key` configured | Select up to five linked companies for verification |

On server 2, `ternvane-sync.timer` checks the queue and next due time every 30 seconds. A short-lived Java process runs the work and exits.

Set a schedule to `off` to disable that task. Otherwise use London time in `HH:mm` format. The next worker invocation picks up updated configuration.

Publication times depend on the source. `NO_NEW_VERSION` means there was no new file. The last valid results remain available during upstream outages. Check the quality page for the precise batch and status.

## Analysis methods

### Populations and coverage

| Measure | Denominator and scope |
|---|---|
| Skilled Worker share | All distinct sponsors on the selected UK register. The A-rated share uses Skilled Worker sponsors as its denominator. |
| Match and disclosure rates | All organisations in the selected cohort, including unmatched ones. Count each organisation once per measure. Several sites can share a company number. |
| Wage coverage | `covered / total` for the selected organisations. The histogram includes only eligible annual GBP averages. `unknown = total − covered`. |
| Ranking participation | `rated / population` among A-rated Skilled Worker sponsors that match the filters. Coverage for an individual score uses weights. |

A missing register or disclosure gives no evidence of zero activity. The first register establishes a baseline. Entry and exit counts require a previous valid register.

### Matching and dates

- Remove byte order marks and normalise case and whitespace in names, towns and counties. The three fields form the register key. Preserve original rows and deduplicate identical routes and ratings for each key. Report organisations and distinct company numbers separately.
- Match on legal suffixes, normalised names, historical names and registered location. Accept exact legal names or normalised names with location evidence. Retain up to four ambiguous candidates with methods and confidence scores for review. A confidence score is a heuristic. A changed name or address can create a new key.
- Keep financial periods separate from publication dates. Prefer disclosed filing dates. Otherwise show the official date for a daily batch or the coverage range for a multi-day release. Include a processed filing only when `available_on` is on or before the observation date. An earlier period end alone cannot make a later disclosure available.
- Default SIC counts use the primary code. Multiple-sector mode allows an employer to contribute to several groups. Keep unclassified employers under `Unknown`. Geography uses recorded towns and counties without inferring coordinates.

### Headcount, pay and growth

- For a given report, headcount bands start at 0, 10, 50, 250 and 1,000 employees. Omit missing headcounts from all bands. A company reporting 250 employees enters the 250–999 band from the disclosure’s availability date.
- Divide annual GBP wages and salaries by positive average headcount for the same scope and period. Require 350–380 days and consistent disclosures. Record pensions, employer contributions and staff costs separately. Exclude headcounts with ambiguous scaling. The wage filter looks back up to three years by period end and requires `average_wage > threshold`. In the histogram, exact values of £30,000, £40,000 and £50,000 enter the next band. Values of £54,700, £70,000 and £100,000 stay in the lower band.
- Compare full years only in the same currency and reporting scope. Require the new period to begin 1–35 days after the preceding period ends. With unclear consolidation scope, use only comparatives in the same document. Growth is `(current − prior) / abs(prior)`. Leave rates unknown for zero or missing denominators. Show trends by financial period.

### Scoring

- Score current A-rated Skilled Worker sponsors only. Salary, growth, stability, size and sponsorship history have weights of 40, 25, 20, 10 and 5. Coverage is the fraction of positive weight with evidence. Require two dimensions and 60% coverage, plus wage evidence if its weight is positive. High coverage starts at 85%. Renormalise observed weights within each tier and leave missing facts unknown.
- Salary uses `50 + 45 × tanh(1.5 × (mean wage / threshold − 1))`. Growth averages `50 + 175 × growth` for available revenue, profit, headcount and wage changes. Stability averages positive/negative net assets (80/15), positive/negative net income (75/30), cash (`50 + 100 × growth`) and liabilities (`55 − 100 × growth`). Size uses `100 × ln(1 + mean headcount) / ln(10001)`. After 30 observed days, sponsorship history measures the current interval as a fraction of a year. Clamp each dimension to 0–100. Custom weights apply to the current cross-section. Stored historical changes use national defaults.

### Pagination and sampling

Results default to 25 organisations per page and allow up to 100. Plot samples are capped at 900 financial points, 600 growth points, 2,200 wage points and 2,000 scores. Compute statistics before sampling. Each node allows three concurrent queries. Some responses are cached for up to 35 seconds. Data Quality refreshes every 30 seconds.

## Query interface

Use the public [API health check](https://ternvane.zhongjiehuang.com/api/health) to verify availability. Production paths start at `/api/`. The local context uses `/ternvane/api/`. Use `GET` for queries and CSV downloads. Watchlist updates and operator commands use `POST` with a JSON body.

| Path | Use |
|---|---|
| `health`, `meta`, `dates` | Database availability, node, schedule, versions and valid register dates |
| `overview`, `timeline`, `sponsorship` | Market overview, history and changes in sponsorship status |
| `options`, `locations`, `geography`, `industry` | Filter options, leading locations, geographic groups and SIC groups |
| `salary`, `financial`, `growth`, `risks`, `ranking` | Wages, accounts, growth, risk signals and adjustable scores |
| `companies`, `company/{id}` | Company search, profile and source evidence. Pass the registration number in `q`. |
| `replay`, `reports`, `quality` | Historical replay, daily reports and data quality |
| `highlights` | Up to eight distinct organisations from a recent [demand report](#employer-demand). |
| `export` | CSV exports accept `dataset` values `companies`, `geography`, `industry`, `changes`, `salary` and `ranking`. |
| `watchlist`, `admin` | Watchlists use `X-Radar-Viewer`. Operator commands, reviews and synchronisation use `X-Radar-Admin`. |

Supported parameters include `date`, `exact=1`, `from`, `scope=a|skilled|all`, `q`, repeated `town`, `county` and `sic` fields, `multi=1`, `dimension=town|county`, `page`, `limit`, `threshold`, `weights`, `tier=high|limited`, `currency` and `statement=ANY|GROUP|ENTITY|UNCLASSIFIED`. With `exact=1` a missing register on the selected date returns `available=false`. Otherwise the latest valid register up to that date is used. Rankings always use A-rated Skilled Worker sponsors.

```sh
curl -fsS 'http://127.0.0.1:8765/ternvane/api/overview'
curl -fsS 'http://127.0.0.1:8765/ternvane/api/companies?town=sheffield&limit=10'
curl -fsS 'http://127.0.0.1:8765/ternvane/api/ranking?threshold=70000&weights=35,25,25,10,5'
```

## Production and retention

See the [operations guide](docs/operations.md). All three hosts share one production MySQL database. The server keeps only the latest successfully processed original per source, including all parts of a split release. Parsed facts remain queryable. The owner manages recovery copies off the servers.

## Testing

### Local tests

Run the Java tests from the repository root. They use in-memory samples and temporary databases. The package step reruns them and builds `target/ternvane.war`.

```sh
./mvnw -q test
./mvnw -q package
```

With the [local server](#running-locally) running, use Node.js, `playwright-core` and Chrome to check bilingual navigation.

```sh
node ops/browser-smoke.cjs http://127.0.0.1:8765/ternvane/ --language-only
```

Set `CHROME_PATH` to select the browser for `browser-smoke.cjs`. Both scripts accept a module path in `PLAYWRIGHT_CORE`. The chart script uses the Chrome channel.

### Checks that require imported data

The volume test exercises imports, differences and rollback in a temporary database. Replace the example filename with a downloaded official register. Independent verification needs the same source batch locally and on the tested system. The full interaction suite requires salary records and adds and removes a favourite in a temporary browser context.

```sh
./ops/test-volume data/archive/sponsor/*2026-12-11.csv
python3 ops/verify-baseline.py http://127.0.0.1:8765/ternvane/
node ops/browser-smoke.cjs http://127.0.0.1:8765/ternvane/ --pages-only
node ops/browser-smoke.cjs http://127.0.0.1:8765/ternvane/ --interactions-only
node ops/chart-smoke.cjs http://127.0.0.1:8765/ternvane/
```

## Release and recovery

Keep `ternvane.war` and use `current` for Maven. Record the Git commit, UTC release time and package digest. The dates of source snapshots describe the underlying data. Preserve them independently of the application in dated, off-host backups.
