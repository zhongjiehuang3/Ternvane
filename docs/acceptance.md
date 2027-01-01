# UK Employment Radar · Delivery and verification

[English](acceptance.md) · [简体中文](acceptance.zh-CN.md)

12 December 2026, `Europe/London`. These figures record the first acceptance run. The application queries its database or recalculates from source files for current values.

[Online access](https://ternvane.zhongjiehuang.com/) · [Daily report](https://ternvane.zhongjiehuang.com/#/daily) · [Data quality](https://ternvane.zhongjiehuang.com/#/quality) · [README](../README.md) · [Operations guide](operations.md) · [Mobile screenshot](mobile.png)

![Market overview of real production data](overview.png)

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
| [Market Overview](https://ternvane.zhongjiehuang.com/#/overview) | City rankings, match rates, disclosure coverage, routes, register totals, entries and exits, net and cumulative changes, ratings and a calendar heatmap |
| [Sponsorship Intelligence](https://ternvane.zhongjiehuang.com/#/sponsorship) | Ratings and routes, a Sankey diagram of status changes, time observed, daily changes, a county-by-date heatmap and an event timeline |
| [Geographic Intelligence](https://ternvane.zhongjiehuang.com/#/geographic) | Town and county rankings, coverage, organisations above the wage threshold, entries and exits, trends, changes in rank and a time heatmap |
| [Industry Intelligence](https://ternvane.zhongjiehuang.com/#/industry) | SIC treemap and sunburst, headcount bands, industries by county, wages, growth, trends and changes in rank |
| [Salary Intelligence](https://ternvane.zhongjiehuang.com/#/salary) | Wage bands, threshold sensitivity, headcount scatter plot, revenue bubble chart, industry and regional medians, reporting periods, above-threshold trends and coverage |
| [Financial Intelligence](https://ternvane.zhongjiehuang.com/#/financial) | Revenue and profit, assets and liabilities, employer size, age of accounts, box plots, growth matrix, history and company comparisons |
| [Growth Intelligence](https://ternvane.zhongjiehuang.com/#/growth) | Revenue and headcount quadrants, growth rankings, growth matrix, financial year trends and an industry heatmap |
| [Risk Intelligence](https://ternvane.zhongjiehuang.com/#/risks) | Signal types, industries, time series, heatmap of new signals, financial scatter plots and company events |
| [Employer Ranking](https://ternvane.zhongjiehuang.com/#/ranking) | Rankings by coverage tier, radar chart, score weights and distribution, coverage scatter plot, historical ranks and ranking changes |
| [Company Explorer](https://ternvane.zhongjiehuang.com/#/companies) | Matching evidence, company profile, filings, wages, headcount, accounts, risks, scores, peer medians and comparisons of 2–4 organisations |
| [Historical Replay](https://ternvane.zhongjiehuang.com/#/replay) | Date comparisons, town, county and industry rankings, employer scores, playback and speed controls |
| [Daily Intelligence](https://ternvane.zhongjiehuang.com/#/daily) | Rule-based statistical reports, date comparison charts, source status and links to modules and organisations |
| [Data Quality](https://ternvane.zhongjiehuang.com/#/quality) | Matching funnel, disclosure heatmap, check timeline, success rate, integrity, task duration, errors and file retention |
| [System Settings](https://ternvane.zhongjiehuang.com/#/settings) | Schedule, versions, command queue, synchronisation, manual verification and register rollback controls |

Charts depend on the available disclosures, comparable periods and length of the series. Until a second valid register became available, change charts showed `No Data`. The baseline established the starting population. No entries, zeros or simulated trends were added to fill the gap.

## On-line acceptance

[Test output and time per page](verification.txt) · [Review the script](../ops/verify-baseline.py) · [Interaction testing](../ops/browser-smoke.cjs) · [Chart testing](../ops/chart-smoke.cjs)

- All 13 Java tests passed with no failures, errors or skips. They covered route and rating pairs, cost scaling, comparable periods, name conflicts, missing values, transaction locks, re-entry, duplicate scheduling, register rollback and file retention. Corrupt or incomplete inputs left the last valid snapshot in place.
- The import test loaded a copy of the official register with one row removed, then the full CSV, into an isolated temporary database. The two imports totalled 285,255 rows. The test confirmed one entry, zero exits and a successful rollback. Test dates and changes stayed out of production.
- Independent checks passed again after file cleanup. HTTPS requests pinned to each server returned HTTP 200 for the main site, dashboard, script and overview API. Health checks identified nodes 1 and 2, which shared MySQL and one valid register. Existing applications passed health checks after each Tomcat instance warmed up. After verification of the file digests, the temporary packages and superseded applications were removed.
- At initial acceptance, the synchronisation service on server 2 was active and enabled. Manual queuing, repeat synchronisation, aggregation and reporting passed. The server had no backup timer or project backup directory. The first report and its recalculation ran on the same day. Data Quality retained the original industry field length error after the fix and successful recalculation.
- Chrome loaded all 14 public modules at a desktop width of 1440 pixels. Page switches took about 0.56–6.89 seconds. The overview took 1.56 seconds, risks 4.83 seconds and replay 6.89 seconds. These timings include network and rendering time and depend on cache state. The run did not measure high concurrency.
- Interaction checks covered navigation at 393 pixels, both themes, zoom, pan, full screen, PNG and CSV downloads, name search, wage thresholds, five ranking weights, watchlists, two-company comparison, company details and dates without a snapshot. Cleanup left no watchlist entries. Two towns selected 38,157 organisations and two SIC codes selected 10,209. Multi-sector mode returned 702 groups including `Unknown`.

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
5. At acceptance, both web servers depended on one database. An outage would have affected both. The owner manages recovery copies and disaster recovery independently.

[Original test output](verification.txt) · [Chinese notes](verification.zh-CN.txt)
