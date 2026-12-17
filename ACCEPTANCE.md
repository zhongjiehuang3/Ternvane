# UK Employment Radar · Delivery and verification

[English](ACCEPTANCE.md) · [简体中文](ACCEPTANCE.zh-CN.md)

12 December 2026, Europe/London. These figures record the first acceptance run. The application queries its database or recalculates from source files for current values.

[Online access](https://ternvane.zhongjiehuang.com/) · [Daily report](https://ternvane.zhongjiehuang.com/#/daily) · [Data quality](https://ternvane.zhongjiehuang.com/#/quality) · [Operational instructions](README.md) · [Operational Note](OPERATIONS.md) · [Mobile Screenshots](docs/mobile.png)

![Market overview of real production data](docs/overview.png)

## Population and initial results

The [Home Office register for 11 December 2026](https://www.gov.uk/government/publications/register-of-licensed-sponsors-workers) had SHA-256 `363dfe3b6e85daaef63feee7abbb231dc82a46645f5d02a0c4cd7b335f10a238`. An independent Python CSV count agreed with the SQLite import and the MySQL API.

| Measure | Organisations or rows | Notes |
|---|---:|---|
| Raw records | 142,628 | All routes, ratings and duplicates |
| Distinct organisations | 127,538 | Name, town and county after case and whitespace normalisation |
| All Skilled Worker organisations | 122,187 | All ratings |
| Rows matching both conditions | 122,597 | Before deduplication |
| A-rated Skilled Worker organisations | **122,052** | Denominator for coverage |
| Accepted matches | **85,050** | **69.6834%** including 72,073 exact legal names and 12,977 normalised names with location evidence |
| Distinct Companies House numbers | 84,625 | A legal entity may have multiple sites |
| Unlinked | 37,002 | 22,659 unmatched, 14,174 pending review and 169 conflicts |
| At least one linked set of accounts | 1,384 | 1.1339% |
| At least one usable financial amount | **1,381** | **1.1315%** |
| Average headcount | 1,017 | 0.8333% |
| Usable annual wage estimate | **53** | **0.0434%** with another 121,999 unknown |
| Estimated wages above £54,700 | **17** | Raising the threshold to £70,000 leaves 12 |
| Scored with default settings | 53 | 52 high coverage, one limited coverage and 121,999 unscored |

Across all sponsorship routes, 86,824 organisations matched 86,359 company numbers. The match rate measures rules-based coverage. Confirm the legal entity and reporting scope before investigating an individual employer.

The [Companies House basic snapshot](https://download.companieshouse.gov.uk/en_output.html) dated 11 December 2026 contained 5,693,276 records. Two malformed rows were logged and skipped. This monthly file date does not establish the date of each corporate change.

Seven [daily accounts ZIPs](https://download.companieshouse.gov.uk/en_accountsdata.html) covered 3, 4, 5, 8, 9, 10 and 11 December. Of 102,815 members, 1,417 were selected. The parser extracted supported facts from 1,408. Nine had no supported facts or were skipped. The result contained 2,865 financial observations including comparative periods.

## Storage and retention

- Both Tomcat instances shared the database on server 2. No project SQL dump or backup timer was retained. The application SHA-256 at acceptance was `ca65010f551919e679cc07bc94306aea70b78163cf0d981b3290a4c073818b9f`.
- File sizes and hashes for nine official files were verified before cleanup. The three retained originals totalled 635,890,792 bytes (606.43 MiB). Removing six older ZIPs freed approximately 664.30 MiB. Metadata for all nine remained available.
- MySQL contained 35 tables with an estimated 314,359,808 bytes of data and indexes. The database and retained inputs occupied about 906 MiB before logs, programs, caches and working space.
- The Java 21 production worker used a 384 MiB heap, a 600 MiB systemd limit and an 85% CPU quota. Local runs defaulted to a 512 MiB heap. For an independent machine, allow at least two CPU cores, 4 GiB RAM and initially 10–20 GiB of disk.

## Pages and Charts

| Module | Interactive view |
|---|---|
| [Market Overview](https://ternvane.zhongjiehuang.com/#/overview) | City Rankings, Match Ring Charts, Field Coverage, Route Distribution, Total Breakout, Inbound and Outbound Columns, Net Growth, Cumulative Change, Rating Stacking, Calendar Heatmaps |
| [Sponsorship Intelligence](https://ternvane.zhongjiehuang.com/#/sponsorship) | Current rating and route, state sangki, observation time, day change, county and date heat, event timeline |
| [Geographic Intelligence](https://ternvane.zhongjiehuang.com/#/geographic) | City and County Rankings, Coverage, Over-Threshold Institutions, Entry, Output, Regional Trends, Ranking Competition and Time Heatmap |
| [Industry Intelligence](https://ternvane.zhongjiehuang.com/#/industry) | SIC tree chart, sunrise chart, employee size, industry and county crossover, wages, growth, trends and rankings |
| [Salary Intelligence](https://ternvane.zhongjiehuang.com/#/salary) | Fixed wage box, threshold sensitivity, population scatter, revenue bubble, industry and region median, fiscal period history, threshold-over trends, coverage |
| [Financial Intelligence](https://ternvane.zhongjiehuang.com/#/financial) | Revenue vs. Profit, Assets vs. Liabilities, Size, Maturity, Box Line, Growth Matrix, History and Multi-Company Comparisons |
| [Growth Intelligence](https://ternvane.zhongjiehuang.com/#/growth) | Revenue and Employee Quadrants, Growth Rankings, Growth Matrix, Financial Year Trends, Industry Heat |
| [Risk Intelligence](https://ternvane.zhongjiehuang.com/#/risks) | Signal types, industries, time series, new signal heat, financial breakouts and enterprise events |
| [Employer Ranking](https://ternvane.zhongjiehuang.com/#/ranking) | Hierarchical ranking, radar, weighted composition, score distribution, coverage variance, historical rankings and ranking competitions |
| [Company Explorer](https://ternvane.zhongjiehuang.com/#/companies) | Match basis, single-institution profile, reporting details, salary, number, finance, risk events, score, peer median, and 2–4 home comparison |
| [Historical Replay](https://ternvane.zhongjiehuang.com/#/replay) | Date comparison, city/county and industry rankings, business scores, playback and speed controls |
| [Daily Intelligence](https://ternvane.zhongjiehuang.com/#/daily) | Model-free statistical reports, date comparison bar charts, source statuses, clickable modules and agencies |
| [Data Quality](https://ternvane.zhongjiehuang.com/#/quality) | Match funnel, field coverage heat, check timeline, success rate, integrity, task timeout, exception distribution, original file retention |
| [System Settings](https://ternvane.zhongjiehuang.com/#/settings) | Scheduling, versioning, operation queues, synchronization, manual verification and rollback controls. This page is for configuration and description |

Charts must meet the conditions of disclosure, comparability and historical length. When there is no real list for the next day, the change type chart shows No Data. The baseline was not marked as new in its entirety, nor was it filled with zeros or simulated curves.

## On-line acceptance

[Test output and time per page](docs/verification.txt) · [Review the script](ops/verify-baseline.py) · [Interaction testing](ops/browser-smoke.cjs) · [Chart testing](ops/chart-smoke.cjs)

- Java test 13 passes all items, with no failures, errors, or skips. Covers ratings and path must-co-exist, cost scales, comparison ranges, name conflicts, missing values, transaction locks, re-entries, shift de-entries, rollback lists, and original cleanup. Preserves last valid data for corrupted, incomplete files.
- Using the official full CSV, test copies and originals were imported into separate temporary repositories, with a line removed, to verify one-time addition, zero exit and rollback. The two imports total the 285,255  row. Test dates and changes never entered the production repository.
- After the originals were cleared, the independent recalculation was again adopted. Specify two server addresses to check for HTTPS, and the home page, application home page, script, and overview interface are all HTTP 200.The health interface returns to nodes 1 and 2 respectively, sharing MySQL and a valid list. Both shared Tomcats had pre-warm-up time during the rolling release, and the pre-warmed original applications passed the health check. The document summary has been checked to remove the temporary packages from this release and the old programs that have been replaced.
- At the time of initial acceptance, the synchronization service of the server 2 is active and enabled. Online manual queuing, repeated synchronization, aggregation and reporting are tested. The server backup timer does not exist and the project backup directory does not exist. The first intelligence and recalculation versions were generated on the same day. The quality page retained an exceptional record for the length of an industry field during the development upstream phase, which has been fixed and successfully re-aggregated.
- Chrome Completes page-by-page load checks of the 14 modules in the public network. The desktop width is 1440 pixels, and this single switch takes about 0.56–6.89 seconds, the overview 1.56 seconds, the risk 4.83 seconds, and the playback 6.89 seconds. The measurements included web and page rendering, were affected by cache state, and did not include high concurrent stress testing.
- Web interaction verification includes 393 pixel narrowscreen navigation, light and dark themes, zoom, pan, fullscreen, PNG and CSV downloads, search by name, salary threshold and 5D weighting updates, follow and unfollow, two-company comparison, detail drilling, no snapshot dates. After cleaning the test concerns, there are no remaining concern records in the vault. The dual city and dual SIC screenings result in 38,157 and 10,209 institutions respectively. Multi-industry models have 702 groups, including Unknown.

## On-demand ingestion checks on 14 December 2026

- On server 2, `ternvane-sync.timer` checks every 30 seconds. Before migration the persistent worker group used about 359 MiB. The new JVM exits after each check. The memory limit during import is unchanged.
- All 18 Java tests passed. Two independent JVM invocations used the same temporary database, exited normally and avoided duplicate work. Read-only queries also covered 11 cases including pending commands, held locks, interrupted jobs and invalid timestamps.
- All 60 checks passed during the switch. Tomcat, Nginx and MySQL kept their process IDs. Seven applications on both hosts returned HTTP 200 across all 14 endpoints.
- The 23:00 London retry found no outstanding failures and appended one `NO_DATA_CHANGE` record. The process exited at 23:00:09. At 23:00:30 the idle check skipped Java. The next task was due at 08:00. Another 40 health checks passed. This check did not perform a full import.

## Follow-up and limitations

1. Only one register date was initially available. First sync, manual queuing and duplicate prevention passed. A full cross-day cycle was still pending. Cross-day changes and rank movement require more observations.
2. Daily accounts include new filings only. The prior month was unavailable. Few employers disclosed comparable wages and headcount together. Extracted facts remain queryable after cleanup, but deleted files cannot be reprocessed locally.
3. Names and locations may change or repeat. Ambiguous records remain unmerged. Matching used public bulk files without a Companies House API key.
4. Wage estimates prioritise research. They cannot establish vacancies, individual pay, sponsorship willingness or hiring probability. Interactive weights recalculate the selected population while saved ranks retain national defaults.
5. Both web servers depend on one database. An outage affects both. The owner manages recovery copies and disaster recovery independently.

[Original test output](docs/verification.txt) · [Chinese notes](docs/verification.zh-CN.txt)
