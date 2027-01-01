import { uiText } from "./language.js";
import {
  $, esc, fmt, short, money, known, pct, ratio, date, words, asJson, company, table, card, plot, button,
  stamp, metrics, metric, grid, notice, empty, pagination, select, fields, external
} from './ui.js'
import { bars, series, draw, noPlot, radar, heat, palette } from './charts.js'
import { changeName } from './market.js'
import { wageNotes, modelNotes } from './analysis.js'

const ids = ['salary', 'growth', 'stability', 'size', 'sponsorship']
const numeric = [
  'revenue', 'gross_profit', 'operating_profit', 'pre_tax_profit', 'net_profit', 'assets', 'fixed_assets',
  'current_assets', 'cash', 'liabilities', 'current_liabilities', 'noncurrent_liabilities', 'net_assets',
  'equity', 'employees', 'wages', 'pension', 'social_security', 'staff_costs', 'average_wage'
]
const status = roster =>
  !roster
    ? uiText("Absent from register")
    : roster.a_worker
      ? uiText("A-rated Skilled Worker")
      : roster.skilled_worker ? uiText("Skilled Worker") : uiText("Other sponsor route")
export const search = s =>
  `<form class="control-panel" id="search-form"><div class="company-search"><input type="search" aria-label="${uiText("Employer name or registration number")}" class="field-input" name="q" value="${esc(s.q)}" placeholder="${uiText("Search by employer or company number")}" maxlength="160"></div>${button('search', uiText("Search"), 'search', 'primary')}${button('watch-only', uiText("Watchlist"), 'star', s.watch ? 'selected' : '')}${button('review-only', uiText("Needs review"), 'sponsorship', s.review ? 'selected' : '')}</form>`
const watch = (ctx, id) =>
  `<button type="button" class="button ${ctx.hasStar(id) ? 'selected' : ''}" data-star="${id}" aria-label="${ctx.hasStar(id) ? uiText("Unwatch") : uiText("Watch")} company" aria-pressed="${ctx.hasStar(id)}">${ctx.hasStar(id) ? uiText("★ Watching") : uiText("☆ Watch")}</button>`

export async function companies(ctx) {
  const { s, get, page } = ctx
  const data = await get('companies', { watch: s.watch ? 1 : 0, review: s.review ? 1 : 0 })
  if (!data.available) return page(search(s) + empty(data.message))
  page(
    search(s) +
      card(
        uiText("Employer directory"),
        uiText("All selected sponsors, including organisations without a company number."),
        table(
          [
            [uiText("Organisation"), company],
            [uiText("Town"), r => esc(r.town || uiText("Unknown"))],
            [uiText("Number"), r => esc(r.company_number || '—')],
            ['SIC', r => esc(r.sic || uiText("Unknown"))],
            [uiText("Match"), r => stamp(words(r.match_method), r.company_number ? 'accent' : '')],
            [uiText("Sponsor status"), r => esc(status(r))],
            [uiText("Watch"), r => watch(ctx, r.id)],
            [uiText("Compare"), ctx.compareButton]
          ],
          data.rows,
          s.watch
            ? uiText("Your watchlist has no matching organisations. Use Watch beside a company to follow it.")
            : uiText("No matching organisations in the current filters.")
        ) +
          pagination(data)
      ) +
      plot(
        'companyMatches',
        uiText("Match evidence on this page"),
        uiText("Select a bar to view the corresponding employer"),
        'short'
      )
  )
  bars(
    'companyMatches',
    data.rows.filter(row => known(row.confidence)),
    'confidence',
    'name',
    row => ctx.set('company/' + row.id),
    pct
  )
}

function latest(data) {
  return data.accounts.find(r => r.reporting_role === 'PRIMARY') ?? data.accounts[0]
}

function timeline(data, account) {
  if (!account) return []
  const seen = new Set()
  return data.accounts.filter(row => {
    if (row.scope !== account.scope || row.currency !== account.currency || seen.has(row.period_end))
      return false
    if (row.scope === 'UNCLASSIFIED' && account.document_sha !== row.document_sha) return false
    seen.add(row.period_end)
    return true
  }).reverse().map(row => ({ ...row, day: row.period_end }))
}

function comparablePeriod(report, rows) {
  if (!report || report.currency === 'XXX') return null
  const annual = r => {
    const n = (Date.parse(r.period_end) - Date.parse(r.period_start)) / 86400000 + 1
    return n >= 350 && n <= 380
  }
  if (!annual(report)) return null
  return rows.findLast(r => {
    const gap = (Date.parse(report.period_start) - Date.parse(r.period_end)) / 86400000
    return gap >= 1 && gap <= 35 && annual(r)
  })
}

function currentScore(data) {
  return data.sponsor?.a_worker && data.match?.company_number &&
    data.scores[0]?.observed_on === data.scoreDate
    ? data.scores[0]
    : null
}

function reviewPanel(ctx, details) {
  if (!ctx.meta.adminConfigured) return ''
  const options = asJson(details.match?.candidates, [])
  const id = details.organisation.id
  return card(
    uiText("Identity review"),
    uiText("Manual decisions require the operator key. Fuzzy and ambiguous candidates remain unlinked until review."),
    table(
      [
        [uiText("Name"), 'name'],
        [uiText("Locality"), 'locality'],
        [uiText("Number"), 'number'],
        [uiText("Evidence"), r => esc(words(r.method))],
        [uiText("Confidence"), r => pct(r.confidence), true],
        [
          uiText("Review"),
          r =>
            `<button class="button" data-review="${id}" data-number="${esc(r.number)}">${uiText("Confirm match")}</button>`
        ]
      ],
      options,
      uiText("No candidate supplied by the latest matching run.")
    ) +
      `<div class="control-panel"><input class="field-input" id="review-note" placeholder="${uiText("Review evidence")}" maxlength="600" aria-label="${uiText("Review evidence")}">
    <button class="button" data-review="${id}" data-number="">${uiText("Reject match")}</button>
    ${details.match?.company_number ? `<button class="button" data-verify="${esc(details.match.company_number)}">${uiText("Check Companies House API")}</button>` : ''}</div>`
  )
}

function reportList(reports) {
  return table(
    [
      [uiText("Period"), r => esc((r.period_start || uiText("Unknown")) + ' – ' + r.period_end)],
      [uiText("Scope"), r => esc(words(r.scope))],
      [uiText("Currency"), 'currency'],
      [uiText("Role"), r => esc(words(r.reporting_role))],
      [
        uiText("Registered"),
        r => esc(r.filed_on ?? (r.filing_from ? r.filing_from + ' – ' + r.filing_to : uiText("Unknown")))
      ],
      [uiText("Published"), 'available_on'],
      [uiText("Source"), r => external(r.source_url, uiText("Official ZIP"))],
      [
        uiText("Filing detail"),
        r =>
          `<details class="disclosure"><summary>${uiText("Inspect")}</summary><div class="hash">${esc(r.archive_member)}<br>${esc(r.document_sha)}</div>
      ${Object.entries(asJson(r.provenance)).map(([k, v]) => `<div>${esc(words(k))} · ${fmt(r[k])} · ${esc(v.tag)} / ${esc(v.context)}${v.conflictingDuplicates ? ` ${uiText("· conflict")}` : ''}</div>`).join('')}</details>`
      ]
    ],
    reports,
    uiText("No supported financial disclosure has been linked.")
  )
}

export async function profile(ctx) {
  const { page, get, param, s } = ctx
  const data = await get('company/' + param)
  if (!data.available) return page(empty(data.message))
  const o = data.organisation, p = data.profile, m = data.match
  const report = data.accounts.find(r => r.report_id === s.reportId) ?? latest(data)
  const history = timeline(data, report)
  const score = currentScore(data)
  const scoreData = asJson(score?.payload)
  const events = [
    ...data.events,
    ...data.identityEvents,
    ...data.risks.map(r => ({ ...r, event_on: r.opened_on, event_type: r.risk_type }))
  ].sort((a, b) => b.event_on.localeCompare(a.event_on))
  const peers = asJson(data.peers?.payload)
  const prior = comparablePeriod(report, history)
  const facts = report ? numeric.map(key => ({ key, value: report[key], prior: prior?.[key] })) : []
  const source = report
    ? report.currency + ' · ' + words(report.scope) + ' · ' + date(report.period_end)
    : uiText("Awaiting a linked filing")
  const title = `<section class="card"><div class="detail-header"><div><h2>${esc(o.name)}</h2><div class="legend-inline">${stamp(status(data.sponsor), data.sponsor?.a_worker ? 'accent' : '')}${stamp(m?.company_number || uiText("No legal match"))}${stamp(words(m?.method))}</div></div>
     <div class="inline-actions">${watch(ctx, o.id)}${ctx.compareButton(o)}</div></div>
     ${fields({ 'Register town': o.town, 'County': o.county, 'First observed': date(o.first_seen), 'Registered name': p?.company_name, 'Company status': p?.company_status, 'Company category': p?.category, 'Incorporated': date(p?.incorporated_on), 'Dissolved': date(p?.dissolved_on), 'Registered address': Object.values(asJson(p?.address_json)).join(', '), 'Industry codes': Object.entries(asJson(p?.sic_json)).map(([k, v]) => k + ' · ' + v).join(' / '), 'Accounts category': p?.accounts_category, 'Last accounts': date(p?.accounts_made_up), 'Next accounts due': date(p?.accounts_due), 'Confirmation statement': date(p?.confirmation_made_up), 'Next statement due': date(p?.confirmation_due), 'Match confidence': pct(m?.confidence), 'Profile release': date(p?.published_on), 'Former names': asJson(p?.previous_names, []).map(r => r.name).join(' / ') })}</section>`
  page(
    title +
      metrics(
        metric(
          uiText("Annual reference"),
          money(report?.average_wage),
          uiText("Comparable GBP wages"),
          'salary',
          true
        ),
        metric(uiText("Average staff"), fmt(report?.employees), uiText("Selected report period"), 'users'),
        metric(
          uiText("Default score"),
          score ? fmt(score.score) : uiText("Unrated"),
          score ? score.tier : uiText("Insufficient evidence"),
          'ranking'
        ),
        metric(
          uiText("Active signals"),
          fmt(data.risks.filter(r => !r.closed_on).length),
          `${uiText("As of")} ` + date(data.asOf),
          'risk'
        )
      ) +
      (
        report
          ? `<div class="control-panel"><label>${uiText("Financial statement")} ${select('reportId', data.accounts.map(r => [r.report_id, r.period_end + ' · ' + r.currency + ' · ' + words(r.scope) + ' · ' + words(r.reporting_role)]), report.report_id)}</label></div>`
          : ''
      ) +
      grid(
        plot('history', uiText("Reported financial performance"), source) +
          plot(
            'salaryHistory',
            uiText("Annual wage reference"),
            uiText("Comparable disclosed annual periods")
          )
      ) +
      grid(
        plot('staffHistory', uiText("Average employee count"), uiText("Financial reporting period")) +
          plot('profileRadar', uiText("Reference score"), uiText("Disclosed dimensions · default model"))
      ) +
      grid(
        plot(
          'companyEvents',
          uiText("Observed events"),
          uiText("Sponsor changes, identity reviews and risk signals")
        ) +
          plot('peer', uiText("Industry comparison"), p?.sic_title || uiText("Primary SIC unavailable"))
      ) +
      grid(
        plot('ranks', uiText("Ranking history"), uiText("Within the original coverage tier")) +
          card(
            uiText("Score evidence"),
            score ? date(score.observed_on) : uiText("No rating"),
            (
              score
                ? table(
                    [
                      [uiText("Dimension"), r => esc(words(r))],
                      [uiText("Score"), r => fmt(scoreData.dimensions?.[r]), true],
                      [uiText("Effective weight"), r => pct(scoreData.effectiveWeights?.[r]), true]
                    ],
                    ids
                  )
                : empty(uiText("Unrated · insufficient data or inactive eligibility."))
            )
          )
      ) +
      card(
        uiText("Financial facts"),
        source,
        table(
          [
            [uiText("Measure"), r => esc(words(r.key))],
            [uiText("Selected"), r => fmt(r.value), true],
            [uiText("Prior period"), r => fmt(r.prior), true],
            [
              uiText("Absolute change"),
              r => known(r.value) && known(r.prior) ? fmt(r.value - r.prior) : '—',
              true
            ]
          ],
          facts,
          uiText("No linked financial facts.")
        )
      ) +
      notice(wageNotes) +
      card(
        uiText("Sponsorship history"),
        uiText("Date intervals use an exclusive end date."),
        table(
          [
            [uiText("Licence rating"), 'rating'],
            [uiText("Route"), 'route_name'],
            [uiText("Observed from"), 'start_on'],
            [uiText("Until"), r => esc(r.end_on || uiText("Latest observation"))]
          ],
          data.routes
        )
      ) +
      card(
        uiText("Event evidence"),
        uiText("Official status changes and computed public-record signals."),
        table(
          [
            [uiText("Day"), 'event_on'],
            [uiText("Event"), r => esc(changeName(r.event_type))],
            [
              uiText("Evidence"),
              r => esc(r.evidence_json ?? r.text_after ?? r.after_json ?? r.before_json ?? '—')
            ]
          ],
          events
        )
      ) +
      card(
        uiText("Accounts archive"),
        uiText("Registration windows are shown when the exact filing day is unknown."),
        reportList(data.accounts)
      ) +
      card(
        uiText("Sources and matching"),
        m?.match_version || uiText("No verified company match"),
        `<div class="content-pad">${external(data.registerSource?.url, uiText("Sponsor register"))} · ${external(p?.source_url, uiText("Basic company data"))} ${uiText("· Last updated")} ${date(data.registerSource?.published_on)}${data.apiVerification?.map(r => `<details class="disclosure"><summary>${uiText("API check")} ${esc(r.stored_at)}</summary><div class="hash">${esc(r.payload)}</div></details>`).join('') ?? ''}</div>`
      ) +
      reviewPanel(ctx, data)
  )
  series('history', history, [
    ['revenue', uiText("Revenue")],
    ['net_profit', uiText("Net profit")],
    ['net_assets', uiText("Net assets")],
    ['cash', uiText("Cash")]
  ])
  series('staffHistory', history, [['employees', uiText("Employees")]], { type: 'bar' })
  series('salaryHistory', history, [['average_wage', uiText("Reference")]], { pretty: money })
  radar('profileRadar', score ? [scoreData] : [], ids)
  series(
    'ranks',
    data.scores.filter(r => r.tier === score?.tier).reverse().map(r => ({ ...r, day: r.observed_on })),
    [['rank_position', uiText("Position")]],
    { inverse: true, min: 1 }
  )
  const timelineEvents = events.slice(0, 35)
  const eventNames = [...new Set(timelineEvents.map(e => changeName(e.event_type)))]
  draw(
    'companyEvents',
    {
      grid: { left: 16, right: 24, top: 18, bottom: 11, containLabel: true },
      xAxis: { type: 'category', data: [...new Set(timelineEvents.map(e => e.event_on))].reverse() },
      yAxis: { type: 'category', data: eventNames, axisLabel: { width: 135, overflow: 'truncate' } },
      series: [{
        type: 'scatter',
        symbolSize: 13,
        data: timelineEvents.map(
          row => ({ name: changeName(row.event_type), value: [row.event_on, changeName(row.event_type)] })
        )
      }]
    },
    null,
    events.length > 0
  )
  if (data.peers && peers.salary && known(report?.average_wage) && known(peers.median_wage)) {
    bars(
      'peer',
      [
        { label: o.name, value: report.average_wage },
        { label: uiText("Industry median"), value: peers.median_wage }
      ],
      'value',
      'label',
      null,
      money
    )
  } else noPlot('peer', uiText("A disclosed company reference and an industry median are required."))
}

export async function comparison(ctx) {
  const { page, get, s } = ctx
  if (s.compare.length < 2)
    return page(
      empty(
        uiText("Select two to four employers in Company Explorer."),
        uiText("Choose employers to compare")
      )
    )
  const items = []
  for (const id of s.compare) {
    const data = await get('company/' + id)
    if (!data.available) continue
    const r = data.accounts.find(
      item =>
        item.currency === s.currency && item.scope === s.compareScope && item.reporting_role === 'PRIMARY'
    ) ??
      latest(data)
    items.push({
      id,
      name: data.organisation.name,
      sponsor: status(data.sponsor),
      industry: data.profile?.sic_title,
      number: data.match?.company_number,
      score: currentScore(data),
      ...r,
      id
    })
  }
  const eligible = items.filter(r => r.currency === s.currency && r.scope === s.compareScope)
  const selectScope = select(
    'compareScope',
    [
      ['ENTITY', uiText("Single entity")],
      ['GROUP', uiText("Consolidated")],
      ['UNCLASSIFIED', uiText("Unclassified")]
    ],
    s.compareScope
  )
  page(
    `<div class="control-panel"><label>${uiText("Currency")} ${select('currency', s.currencies.map(v => [v, v]), s.currency)}</label><label>${uiText("Scope")} ${selectScope}</label></div>` +
      notice(
        uiText("Each column identifies its own reporting period. Financial charts show the selected currency and scope. Unclassified disclosures are listed individually for review.")
      ) +
      card(
        uiText("Side-by-side disclosures"),
        uiText("Missing values stay unknown."),
        table(
          [[uiText("Measure"), 'key'], ...items.map(r => [r.name, row => esc(row[r.id]), true])],
          ['number', 'sponsor', 'industry', 'period_start', 'period_end', 'scope', 'currency', ...numeric].map(
            key => ({
              key: words(key),
              ...Object.fromEntries(items.map(r => [r.id, numeric.includes(key) ? fmt(r[key]) : r[key] ?? '—']))
            })
          )
        )
      ) +
      grid(
        plot('comparison', uiText("Financial comparison"), s.currency + ' · ' + words(s.compareScope)) +
          plot('companyPay', uiText("Wage reference comparison"), uiText("GBP · same statement scope"))
      ) +
      grid(
        plot('staff', uiText("Average staff"), uiText("Disclosed average headcount")) +
          plot('companyScores', uiText("Score comparison"), uiText("Default scores on shared dimensions"))
      ) +
      card(
        uiText("Selected employers"),
        uiText("Open a profile for source-level evidence."),
        table(
          [
            [uiText("Organisation"), company],
            [uiText("Period end"), r => date(r.period_end)],
            [uiText("Statement"), 'scope'],
            [uiText("Selection"), ctx.compareButton]
          ],
          items
        )
      )
  )
  const go = row => ctx.set('company/' + row.id)
  const comparable = s.compareScope === 'UNCLASSIFIED' ? [] : eligible
  series(
    'comparison',
    comparable,
    [
      ['revenue', uiText("Revenue"), 'bar'],
      ['net_profit', uiText("Net profit"), 'bar'],
      ['cash', uiText("Cash"), 'bar']
    ],
    { label: 'name', rotate: 24, click: go }
  )
  bars('companyPay', comparable, 'average_wage', 'name', go, money)
  bars('staff', comparable, 'employees', 'name', go)
  radar('companyScores', items.filter(r => r.score).map(r => asJson(r.score.payload)), ids)
}
