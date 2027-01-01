import { demandBlock, capacity } from './demand.js'
import { uiText } from "./language.js";
import {
  esc, fmt, known, money, pct, ratio, date, time, words, asJson, company, table, card, plot, button, stamp,
  metrics, metric, grid, notice, empty, select, fields, external
} from './ui.js'
import { bars, series, heat, draw, historyMessage } from './charts.js'
import { modelNotes, wageNotes } from './analysis.js'
import { changeName } from './market.js'

const status = source => {
  const value = source.last_status ?? source.status
  return stamp(
    value ? words(value) : uiText("No check recorded"),
    value === 'FAILED' || value === 'REJECTED' ? 'warn' : value ? 'accent' : ''
  )
}
const bytes = value => known(value) ? fmt(value / 1048576) + ' MiB' : '—'

export async function quality(ctx) {
  const { get, page } = ctx
  const data = await get('quality')
  const { sources, runs, files, quality, coverage, snapshotCount, failedRuns } = data
  const counts = coverage?.matching ?? {},
    usable = coverage?.coverage ?? {},
    snapshot = coverage?.snapshot ?? {}
  const gaps = asJson(data.gaps, [])
  const working = runs.filter(r => r.status === 'RUNNING')
  const failure = sources.filter(r => r.last_status === 'FAILED')
  const last = runs.filter(r => r.finished_at)
  const unmatched = known(counts.cohort) ? counts.cohort - counts.matched : null
  page(
    metrics(
      metric(
        uiText("Register snapshots"),
        fmt(snapshotCount),
        date(snapshot.published_on) + ` ${uiText("latest valid release")}`,
        'quality',
        true
      ),
      metric(
        uiText("Raw source files"),
        fmt(data.stats.files),
        bytes(data.stats.bytes) + ` ${uiText("retained")}`,
        'daily'
      ),
      metric(
        uiText("Unlinked organisations"),
        fmt(unmatched),
        fmt(counts.conflicting) + ` ${uiText("identity conflicts")}`,
        'users'
      ),
      metric(
        uiText("Failed runs"),
        fmt(failedRuns),
        failure.length
          ? failure.length + ` ${uiText("source errors")}`
          : uiText("All tracked sources checked below"),
        'risk'
      )
    ) +
      capacity(data.storage?.current, data.storage?.samples) +
      (
        failure.length
          ? notice(failure.map(r => uiText(r.title) + ' · ' + r.last_detail).join(' / '), 'warning')
          : ''
      ) +
      (
        gaps.length
          ? notice(
              `${uiText("Dates flagged during the daily archive scan ·")} ` + gaps.join(', ') +
                uiText(". Official publication days may vary."),
              'warning'
            )
          : ''
      ) +
      (
        working.length
          ? card(
              uiText("Processing now"),
              uiText("Refreshes automatically while open"),
              working.map(
                r =>
                  `<div class="content-pad">${esc(r.stage)} · ${fmt(r.records_count)} rows
      <progress aria-label="${uiText("Download progress")}" ${r.bytes_total ? `value="${r.bytes_done}" max="${r.bytes_total}"` : ''}></progress>${bytes(r.bytes_done)} / ${bytes(r.bytes_total)}</div>`
              ).join('')
            )
          : ''
      ) +
      card(
        uiText("Data sources"),
        uiText("Publication frequency and system checks are separate. Times use Europe/London."),
        table(
          [
            [uiText("Source"), r => external(r.url, uiText(r.title))],
            [uiText("Last check"), r => time(r.checked_at)],
            [uiText("Result"), status],
            [uiText("Released"), r => date(r.published_on)],
            [uiText("Last successful check"), r => time(r.last_success)],
            [uiText("Size"), r => bytes(r.file_bytes)],
            [uiText("Rows"), r => fmt(r.records_count), true]
          ],
          sources
        )
      ) +
      grid(
        plot(
          'funnel',
          uiText("Legal identity matching"),
          uiText("A-rated Skilled Worker organisations and distinct matched legal entities")
        ) +
          plot('fieldCoverage', uiText("Source field coverage"), uiText("Known fields by observation date"))
      ) +
      grid(
        plot('process', uiText("Synchronization timeline"), uiText("Check completion and failures by task")) +
          plot('runtime', uiText("Last processing duration"), uiText("Seconds by completed task"))
      ) +
      grid(
        plot(
          'success',
          uiText("Historical check success"),
          uiText("Proportion of completed runs without errors")
        ) +
          plot('complete', uiText("Data completeness"), uiText("Coverage by analytical observation date"))
      ) +
      plot(
        'issues',
        uiText("Observed data issues"),
        uiText("Separate counts · one record can have multiple issues"),
        'short'
      ) +
      card(
        uiText("Check history"),
        uiText("No new version, unchanged content and failures are reported separately."),
        table(
          [
            [uiText("Task"), 'source_id'],
            [uiText("Started"), r => time(r.started_at)],
            [uiText("Status"), status],
            [uiText("Rows"), r => fmt(r.records_count), true],
            [uiText("Detail"), 'detail']
          ],
          runs.slice(0, 40)
        )
      ) +
      card(
        uiText("Source catalogue and rights"),
        uiText("The worker retains the latest processed release of each product. Earlier file identifiers, checksums, facts and analytical history remain in the database."),
        sources.map(
          r =>
            `<div class="source-row"><div>${external(r.url, uiText(r.title))}<p>${esc(uiText(r.cadence))}</p></div><div>${external(r.licence_url, uiText(r.licence))}</div></div>`
        ).join('')
      ) +
      card(
        uiText("Source file history"),
        uiText("Earlier official links may expire. The checksum identifies the file used at import."),
        table(
          [
            [uiText("Attachment"), r => external(r.url, r.version_key)],
            [uiText("Status"), status],
            [uiText("Raw file"), r => r.retained ? uiText("Retained") : uiText("Removed")],
            [uiText("Acquired"), r => time(r.fetched_at)],
            [uiText("Published"), 'published_on'],
            [uiText("Size"), r => bytes(r.file_bytes)],
            ['SHA-256', r => `<code>${esc(r.sha256)}</code>`],
            [uiText("Notes"), 'detail']
          ],
          files
        )
      ) +
      notice(
        uiText("Raw files are official records. Matching rates and ratios are calculated. Candidate confidence and research scores are heuristic. Unknown means insufficient evidence. Reports more than three years old are excluded from current wage references.")
      )
  )
  const funnel = [
    [uiText("A-rated Skilled Worker"), counts.cohort],
    [uiText("Matched entries"), counts.matched],
    [uiText("Unique legal entities"), counts.legal_entities]
  ]
  draw(
    'funnel',
    {
      series: [{
        type: 'funnel',
        left: '4%',
        width: '60%',
        top: 15,
        bottom: 16,
        gap: 5,
        minSize: '15%',
        maxSize: '98%',
        sort: 'none',
        label: {
          position: 'inside',
          fontSize: 11,
          color: '#081925',
          formatter: p => p.name + '\n' + fmt(p.value)
        },
        itemStyle: { borderWidth: 0 },
        data: funnel.map(([name, value]) => ({ name, value }))
      }]
    },
    () => ctx.set('companies'),
    !!counts.cohort
  )
  const records = quality.filter(row => row.metric_key !== 'history.snapshots')
  heat('fieldCoverage', records, 'measured_on', 'metric_key', 'value_number', { format: pct, rotate: 0 })
  const timeRows = new Map()
  for (const row of records) {
    if (!timeRows.has(row.measured_on)) timeRows.set(row.measured_on, { day: row.measured_on })
    timeRows.get(row.measured_on)[row.metric_key] = row.value_number
  }
  series(
    'complete',
    [...timeRows.values()],
    [
      ['identity.matched', uiText("Matched")],
      ['accounts.employees', uiText("Employees")],
      ['accounts.financial', uiText("Financial")],
      ['accounts.wages', uiText("Wages")]
    ],
    { format: pct, pretty: pct }
  )
  const success = new Map()
  for (const row of data.historical) {
    const point = success.get(row.day) ?? { day: row.day, tasks: 0, failures: 0 }
    point.tasks += row.total
    point.failures += row.failures
    point.rate = (point.tasks - point.failures) / point.tasks
    success.set(row.day, point)
  }
  series(
    'success',
    [...success.values()],
    [['rate', uiText("Success rate")]],
    { format: pct, pretty: pct, min: 0, max: 1 }
  )
  const durations = last.map(
    r => ({ label: r.source_id, value: (new Date(r.finished_at) - new Date(r.started_at)) / 1000 })
  )
  bars('runtime', [...new Map(durations.reverse().map(r => [r.label, r])).values()])
  const names = [...new Set(runs.map(r => r.source_id))]
  draw(
    'process',
    {
      grid: { top: 8, left: 18, right: 25, bottom: 18, containLabel: true },
      xAxis: { type: 'time' },
      yAxis: { type: 'category', data: names, axisLabel: { fontSize: 10 } },
      tooltip: { formatter: p => p.name },
      series: [{
        type: 'scatter',
        symbolSize: 12,
        data: runs.map(
          r => ({
            value: [r.started_at, r.source_id],
            name: r.source_id + ' · ' + words(r.status) + '\n' + time(r.started_at),
            itemStyle: {
              color: r.status === 'FAILED' ? '#fb8e9b' : r.status === 'RUNNING' ? '#edbd78' : '#49c5af'
            }
          })
        )
      }]
    },
    null,
    runs.length > 0
  )
  bars(
    'issues',
    [
      [uiText("Missing county"), snapshot.missing_fields?.county],
      [uiText("No legal match"), unmatched],
      [uiText("Review candidates"), counts.review],
      [uiText("Duplicate route entries"), snapshot.missing_fields?.duplicateRouteRecords],
      [uiText("Conflicts"), counts.conflicting],
      [uiText("Failed runs"), failedRuns],
      [uiText("Missing town"), snapshot.missing_fields?.town]
    ].map(([label, value]) => ({ label, value }))
  )
}

function linked(route, title, body) {
  return card(
    title,
    '',
    `<div class="report-body">${body}<a class="data-link" href="#/${route}">${uiText("Explore")} ${esc(title.toLowerCase())} →</a></div>`
  )
}

const reportList = (items, render, message) =>
  items?.length
    ? `<ul>${items.map(row => `<li>${render(row)}</li>`).join('')}</ul>`
    : `<p>${esc(message)}</p>`

function datedReport(r) {
  const market = r.overview?.snapshot
  const changes = r.overview?.changes
  const counts = r.overview?.matching
  const trends = rows => reportList(
    rows,
    row =>
      esc(row.label) + ' · ' + fmt(row.additions) + ` ${uiText("in /")} ` + fmt(row.exits) +
        ` ${uiText("out")}`,
    uiText("No reported movement for this observation.")
  )
  return `<div class="report-date">${date(r.day)} ${uiText("· Register release")} ${date(market?.published_on)}</div>` +
    (
      market
        ? metrics(
            metric(
              uiText("All sponsors"),
              fmt(market.roster_count),
              uiText("Latest validated release"),
              'companies'
            ),
            metric(
              uiText("A-rated Skilled Worker"),
              fmt(market.a_skilled_count),
              uiText("Register cohort"),
              'sponsorship',
              true
            ),
            metric(
              uiText("Legal matches"),
              fmt(counts.matched),
              ratio(counts.matched, counts.cohort) + ` ${uiText("matched")}`,
              'link'
            ),
            metric(
              uiText("Over £54,700"),
              fmt(r.highAtDefaultThreshold),
              `${uiText("Prior observation")} ` + fmt(r.previousHighAtDefaultThreshold),
              'salary'
            )
          )
        : notice(uiText("No validated sponsor file available for this report."), 'warning')
    ) +
    (
      r.calculationStatus === 'NO_DATA'
        ? notice(
            uiText("Daily calculations were unavailable at publication. See Data Quality for run details."),
            'warning'
          )
        : ''
    ) +
    demandBlock(r) +
    capacity(r.storage) +
    grid(
      linked(
        'overview',
        uiText("National market"),
        `<p>${fmt(market?.skilled_count)} ${uiText("Skilled Worker organisations ·")} ${fmt(market?.rows_count)} ${uiText("official records.")}</p>`
      ) +
        linked(
          'sponsorship',
          uiText("Sponsor status"),
          r.sponsorRelease && known(changes?.additions)
            ? `<p>${fmt(changes.additions)} entries, ${fmt(changes.exits)} ${uiText("exits and")} ${fmt(changes.rating_changes)} ${uiText("rating changes.")}</p>`
            : `<p>${uiText("No comparable register change is available for this report day.")}</p>`
        )
    ) +
    grid(
      linked('industry', uiText("Industry changes"), trends(r.industry)) +
        linked('geographic', uiText("Local changes"), trends(r.geography))
    ) +
    grid(
      linked(
        'financial',
        uiText("New accounts"),
        reportList(
          r.accounts,
          row => company(row) + ` ${uiText("· period ending")} ` + date(row.period_end),
          uiText("No newly published matched accounts were observed for this day.")
        )
      ) +
        linked(
          'salary',
          uiText("New wage observations"),
          reportList(
            r.salary,
            row =>
              company(row) + ' · ' + date(row.period_end) + ' · ' + money(row.average_wage) +
                (known(row.wage_change) ? ` ${uiText("· change")} ` + money(row.wage_change) : ''),
            uiText("No new annual wage observations for this date.")
          )
        )
    ) +
    grid(
      linked(
        'ranking',
        uiText("Research priorities"),
        reportList(
          r.priorities,
          row =>
            company(row) + ' · ' + esc(row.tier) + ' · #' + fmt(row.rank_value) +
              (row.prior_rank ? ` ${uiText("from #")}` + fmt(row.prior_rank) : ''),
          uiText("No employers meet the rating conditions.")
        )
      ) +
        linked(
          'risks',
          uiText("New risk observations"),
          reportList(
            r.newRisks,
            row => esc(words(row.risk_type)) + ' · ' + fmt(row.value),
            uiText("No newly recorded signals.")
          )
        )
    ) +
    linked(
      'quality',
      uiText("Source checks"),
      table(
        [
          [uiText("Source"), 'source_id'],
          [uiText("Check"), row => time(row.started_at)],
          [uiText("Result"), status],
          [uiText("Detail"), 'detail']
        ],
        r.sources
      )
    )
}

export async function daily(ctx) {
  const { get, page, s } = ctx
  const data = await get('reports', { date: s.reportDay || '' })
  if (!data.available) return page(empty(uiText("The worker has not published a report for this date.")))
  const other = s.reportCompare && s.reportCompare !== data.report.day
    ? await get('reports', { date: s.reportCompare })
    : null
  const options = data.history.map(r => [r.day, date(r.day)])
  page(
    `<div class="control-panel"><label>${uiText("Report")} ${select('reportDay', options, data.report.day)}</label><label>${uiText("Compare")} ${select('reportCompare', [['', uiText("Choose another day")], ...options.filter(pair => pair[0] !== data.report.day)], s.reportCompare)}</label>${stamp(`${uiText("Revision")} ` + data.revision + ' · ' + time(data.generatedAt))}</div>` +
      plot(
        'reportChart',
        uiText("Register and wage observations"),
        uiText("Latest validated publication and daily research count"),
        'short'
      ) +
      datedReport(data.report) +
      (other?.available ? datedReport(other.report) : '')
  )
  const rows = [data.report, other?.report].filter(Boolean).map(
    r => ({
      day: r.day,
      total: r.overview?.snapshot?.roster_count,
      matched: r.overview?.matching?.matched,
      above: r.highAtDefaultThreshold
    })
  )
  series(
    'reportChart',
    rows,
    [
      ['total', uiText("All sponsors"), 'bar'],
      ['matched', uiText("Matched"), 'bar'],
      ['above', uiText("Above threshold"), 'bar']
    ],
    { single: true, click: row => ctx.change('reportDay', row.day) }
  )
}

export async function settings(ctx) {
  const { page, meta } = ctx
  page(
    card(
      uiText("Local and server operation"),
      uiText("The server uses the configured regional clock."),
      fields({
        'Application node': meta.node,
        'Storage engine': meta.database,
        'Time zone': meta.zone,
        'Calculation version': meta.chartVersion,
        'Scoring version': meta.model,
        'Default salary threshold': money(meta.threshold)
      })
    ) +
      grid(
        card(
          uiText("Daily schedule"),
          uiText("The worker checks for actual new releases and recovers missed daily slots."),
          table(
            [[uiText("Task"), row => esc(words(row[0]))], [uiText("London time"), row => esc(row[1])]],
            Object.entries(meta.schedule)
          )
        ) +
          card(
            uiText("Manual operations"),
            uiText("Administrative commands run in the background on the synchronization worker."),
            `<div class="admin-controls"><label>${uiText("Operator key")} <input class="field-input" id="admin-key" type="password" autocomplete="off"></label>
          ${select('task', [['all', uiText("All stages")], ...Object.keys(meta.schedule).map(key => [key, words(key)])], ctx.s.task, uiText("Sync task"))}
          <div class="inline-actions">${button('sync', uiText("Queue sync"), 'replay', 'primary')}${button('commands', uiText("Task status"), 'clock')}</div>
          ${button('rollback', uiText("Restore prior register"), 'replay', 'danger')}
          <div id="command-result" role="status">${meta.adminConfigured ? '' : uiText("Set the administrator token in the private configuration to enable commands.")}</div></div>`
          )
      ) +
      card(
        uiText("How the indicators are calculated"),
        uiText("The salary threshold and dimension weights are browser preferences."),
        `<div class="method"><p>${esc(wageNotes)}</p><p>${esc(modelNotes)}</p>
       <p>${uiText("Annual periods span 350–380 days. Wage references require GBP wages, a positive average headcount with consistent units and the same reporting context. Pension, employer contributions and total staff costs are kept separate.")}</p>
       <p>${uiText("Salary uses a bounded curve centred on the selected threshold. Growth averages available revenue, profit, staff and wage changes. Stability considers net assets, net profit, changes in cash and liabilities. Size uses logarithmic staff counts. Sponsorship history needs at least 30 observed days.")}</p>
       <p>${uiText("Raw records use the original Home Office and Companies House files. A sponsor entry is keyed by normalized name, town and county. Names alone cannot establish a fuzzy match. Unmatched entries stay in the market.")}</p>
       <a href="#/quality" class="data-link">${uiText("Source files, coverage and checks →")}</a></div>`
      )
  )
}
