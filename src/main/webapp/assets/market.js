import { uiText } from "./language.js";
import {
  $, esc, fmt, short, known, pct, ratio, date, words, asJson, company, table, card, plot, button, stamp,
  metrics, metric, grid, notice, empty, pagination, listToPairs, select, external
} from './ui.js'
import { bars, donut, series, calendar, draw, noPlot, heat, race, palette, historyMessage } from './charts.js'

const changeTypes = {
  ENTRY: uiText("Entered"),
  REENTRY: uiText("Returned"),
  EXIT: uiText("Absent from register"),
  A_TO_B: 'A → B',
  B_TO_A: 'B → A',
  SKILLED_ADDED: uiText("Skilled Worker added"),
  SKILLED_REMOVED: uiText("Skilled Worker removed"),
  LOCATION_REVIEW: uiText("Possible relocation"),
  ROUTES_CHANGED: uiText("Route change"),
  RATING_CHANGED: uiText("Rating change")
}
export const changeName = value => changeTypes[value] ?? words(value)
const rankingRows = rows => rows.map(row => ({ ...row, label: row.code ?? row.label, value: row.population }))
const byDay = rows => {
  const dates = new Map()
  for (const row of rows) {
    if (!dates.has(row.day)) dates.set(row.day, [])
    dates.get(row.day).push(row)
  }
  return [...dates].map(([day, rows]) => ({ day, rows }))
}

function changeRows(history, category = 'event_type') {
  const labels = [...new Set(history.map(row => row[category]))]
  return [
    byDay(history).map(
      day => ({ day: day.day, ...Object.fromEntries(day.rows.map(row => [row[category], row.value])) })
    ),
    labels.map(label => [label, changeName(label), 'bar'])
  ]
}

export async function overview(ctx) {
  const { get, page, filter, set, s } = ctx
  const [data, timeline] = await Promise.all([get('overview'), get('timeline')])
  if (!data.available) return page(empty(data.message))
  const { snapshot: snap, matching: m, coverage, changes } = data
  const places = await get('locations', { dimension: 'town' })
  const baseline = +snap.first_snapshot === 1
  const filtered = !!(s.sic.length + s.town.length + s.county.length + s.q.length)
  const matches = [
    { label: uiText("Matched"), value: m.matched },
    { label: uiText("Review"), value: m.review },
    { label: uiText("Unmatched"), value: m.cohort - m.matched - m.review }
  ]
  const history = grid(
    plot('stock', uiText("Sponsor register history"), uiText("UK totals by official publication date")) +
      plot('movement', uiText("Entries and exits"), uiText("Exits are shown below the axis"))
  ) +
    grid(
      plot('net', uiText("Net register change"), uiText("Change since the previous official file")) +
        plot('cumulative', uiText("Cumulative change"), uiText("Relative to the first snapshot in view"))
    ) +
    grid(
      plot('ratings', uiText("Ratings over time"), uiText("Organisations can hold multiple licence types")) +
        plot('calendar', uiText("Change calendar"), uiText("Number of entries and exits by publication day"))
    )
  page(
    metrics(
      metric(
        uiText("All sponsors"),
        fmt(snap.roster_count),
        fmt(snap.rows_count) + ` ${uiText("raw register records")}`,
        'companies'
      ),
      metric(
        uiText("Skilled Worker"),
        fmt(snap.skilled_count),
        ratio(snap.skilled_count, snap.roster_count) + ` ${uiText("of all sponsors")}`,
        'users'
      ),
      metric(
        uiText("A-rated Skilled Worker"),
        fmt(snap.a_skilled_count),
        ratio(snap.a_skilled_count, snap.skilled_count) + ` ${uiText("of Skilled Worker sponsors")}`,
        'sponsorship',
        true
      ),
      metric(
        uiText("Matched organisations"),
        fmt(m.matched),
        ratio(m.matched, m.cohort) + ` ${uiText("of")} ` + fmt(m.cohort) + ` ${uiText("selected")}`,
        'link'
      )
    ) +
      `<div class="micro-strip"><span>${uiText("New")} <b>${fmt(changes.additions)}</b></span><span>${uiText("Exits")} <b>${fmt(changes.exits)}</b></span><span>${uiText("Rating changes")} <b>${fmt(changes.rating_changes)}</b></span><span>${uiText("Legal entities")} <b>${fmt(m.legal_entities)}</b></span><span>${uiText("With accounts data")} <b>${fmt(coverage.financial)}</b></span>${stamp(baseline ? uiText("First register snapshot") : date(snap.published_on), 'accent')}</div>` +
      (
        filtered
          ? notice(
              uiText("The three national totals and register history cover the UK. Matching, locations and coverage reflect the selected filters.")
            )
          : ''
      ) +
      grid(
        plot(
          'places',
          uiText("Leading sponsor cities"),
          uiText("UKVI town or city · select a bar to filter"),
          'large'
        ) +
          plot(
            'match',
            uiText("Company identity matching"),
            uiText("Selected organisations · Companies House"),
            'large'
          ),
        'wide'
      ) +
      grid(
        plot(
          'coverage',
          uiText("Disclosure coverage"),
          uiText("Share of the selected organisations with usable data"),
          'short'
        ) +
          plot(
            'routes',
            uiText("Sponsorship routes"),
            uiText("UK register · a sponsor may appear on multiple routes"),
            'short'
          )
      ) +
      (
        baseline
          ? notice(
              uiText("The first register establishes the baseline. Entry, exit and growth measures will become available after the next validated release.")
            )
          : ''
      ) + history +
      `<div class="info">${external(snap.source_url, uiText("Official register CSV"))} ${uiText("· Published")} ${date(snap.published_on)} ${uiText("· Counts use the organisation name, town and county after case and whitespace normalization. Each count represents sponsor entries. Vacancy counts are unknown.")}</div>`
  )
  bars('places', places.rows, 'population', 'label', row => filter('town', row.place), fmt, 11)
  donut('match', matches, ratio(m.matched, m.cohort), uiText("match rate"), () => set('companies'))
  const rates = [
    [uiText("Matched"), m.matched],
    [uiText("Financial data"), coverage.financial],
    [uiText("Employee count"), coverage.employees],
    [uiText("Annual pay"), coverage.wages]
  ]
  bars(
    'coverage',
    rates.map(([label, count]) => ({ label, value: m.cohort ? count / m.cohort : null })),
    'value',
    'label',
    r => set(r.label === uiText("Annual pay") ? 'salary' : 'quality'),
    pct
  )
  bars(
    'routes',
    listToPairs(snap.route_counts).sort((a, b) => b.value - a.value),
    'value',
    'label',
    () => set('sponsorship'),
    fmt,
    7
  )
  const jump = row => set('replay/' + row.day)
  series(
    'stock',
    timeline,
    [
      ['population', uiText("All sponsors")],
      ['skilled', uiText("Skilled Worker")],
      ['a_skilled', uiText("A-rated Skilled Worker")]
    ],
    { click: jump, scale: true }
  )
  const points = timeline.map(
    row => ({
      ...row,
      removed: known(row.exits) ? -row.exits : null,
      cumulative: row.population - timeline[0].population
    })
  )
  series(
    'movement',
    points,
    [['additions', uiText("Entries"), 'bar'], ['removed', uiText("Exits"), 'bar', palette()[4]]],
    { single: true, stack: true, click: jump }
  )
  series('net', timeline, [['net', uiText("Net change")]], { single: true, click: jump })
  series('cumulative', points, [['cumulative', uiText("Change")]], { area: true, click: jump })
  const ratings = timeline.map(row => ({ day: row.day, ...row.rating_counts }))
  const labels = [...new Set(timeline.flatMap(row => Object.keys(row.rating_counts)))]
  series('ratings', ratings, labels.map(label => [label, label, 'bar']), { stack: true, click: jump })
  calendar('calendar', timeline)
}

export async function sponsorship(ctx) {
  const { get, page, set } = ctx
  const data = await get('sponsorship')
  if (!data.available) return page(empty(data.message))
  const total = label => data.distribution.filter(x => x.event_type === label).reduce(
    (sum, x) => x.value + sum,
    0
  )
  const value = type => data.baseline ? '—' : fmt(total(type))
  page(
    metrics(
      metric(uiText("New to register"), value('ENTRY'), uiText("First observed appearance"), 'plus'),
      metric(uiText("Absent from register"), value('EXIT'), uiText("Reason unknown"), 'minus'),
      metric(uiText("A to B"), value('A_TO_B'), uiText("Observed rating change"), 'risk'),
      metric(uiText("B to A"), value('B_TO_A'), uiText("Observed recovery"), 'sponsorship')
    ) +
      notice(
        uiText("A missing register entry records an observed absence. Its cause is unknown. Tenure starts with the first observation in this database.")
      ) +
      grid(
        plot('currentRating', uiText("Current sponsor ratings"), uiText("UK register · all licence types")) +
          plot('currentRoute', uiText("Current routes"), uiText("UK register · multiple routes possible"))
      ) +
      grid(
        plot('flow', uiText("Sponsorship transitions"), uiText("Observed changes · all licence routes")) +
          plot('tenure', uiText("Observed sponsorship duration"), uiText("Time since first appearance"))
      ) +
      grid(
        plot('change', uiText("Daily status changes"), uiText("By publication date")) +
          plot('heat', uiText("Entries and exits by county"), uiText("Events by county and publication day"))
      ) +
      plot(
        'sponsorTimeline',
        uiText("Organisation event timeline"),
        uiText("Select an event to open its organisation")
      ) +
      card(
        uiText("Change log"),
        uiText("Open an organisation for its full sponsor history."),
        table(
          [
            [uiText("Organisation"), company],
            [uiText("Date"), r => date(r.event_on)],
            [uiText("Change"), r => esc(changeName(r.event_type))],
            [uiText("Town"), 'town'],
            [uiText("County"), 'county']
          ],
          data.events,
          data.baseline ? historyMessage : uiText("No events found within the selected period.")
        ) +
          pagination(data)
      )
  )
  bars(
    'currentRating',
    listToPairs(data.ratings).sort((a, b) => b.value - a.value),
    'value',
    'label',
    () => set('companies'),
    fmt,
    9
  )
  bars(
    'currentRoute',
    listToPairs(data.routes).sort((a, b) => b.value - a.value),
    'value',
    'label',
    () => set('companies'),
    fmt,
    9
  )
  const transitions = {
    ENTRY: [uiText("First observed"), uiText("On register")],
    REENTRY: [uiText("Previously absent"), uiText("On register")],
    EXIT: [uiText("Listed"), uiText("Absent")],
    A_TO_B: [uiText("Prior A"), uiText("Now B")],
    B_TO_A: [uiText("Prior B"), uiText("Now A")],
    SKILLED_ADDED: [uiText("Other route"), uiText("Skilled Worker")],
    SKILLED_REMOVED: [uiText("Previously Skilled Worker"), uiText("Other routes only")]
  }
  const links = data.distribution.filter(r => transitions[r.event_type]).map(
    r => ({ source: transitions[r.event_type][0], target: transitions[r.event_type][1], value: r.value })
  )
  draw(
    'flow',
    {
      series: [{
        type: 'sankey',
        left: 12,
        right: 135,
        top: 25,
        bottom: 25,
        nodeGap: 14,
        nodeWidth: 12,
        label: { color: palette()[0] },
        lineStyle: { color: 'gradient', curveness: .5 },
        data: [...new Set(links.flatMap(x => [x.source, x.target]))].map(name => ({ name })),
        links
      }]
    },
    null,
    links.length > 0,
    historyMessage
  )
  if (data.baseline) noPlot('tenure', historyMessage)
  else bars('tenure', data.tenure, 'value', 'band', () => set('companies'))
  const [changes, types] = changeRows(data.history)
  series('change', changes, types, { stack: true, single: true })
  heat('heat', data.geography, 'day', 'label', 'value', { click: row => ctx.filter('county', row.place) })
  const names = [...new Set(data.events.map(r => r.name))].slice(0, 8)
  const events = data.events.filter(r => names.includes(r.name))
  draw(
    'sponsorTimeline',
    {
      grid: { containLabel: true, left: 20, right: 18, top: 20, bottom: 20 },
      xAxis: { type: 'time' },
      yAxis: { type: 'category', data: names, axisLabel: { width: 140, overflow: 'truncate' } },
      tooltip: { formatter: p => p.data.name },
      series: [{
        type: 'scatter',
        symbolSize: 11,
        data: events.map(
          row => ({
            name: row.name + ' · ' + changeName(row.event_type) + ' · ' + row.event_on,
            value: [row.event_on, row.name]
          })
        )
      }]
    },
    p => set('company/' + events[p.dataIndex].org_id),
    events.length > 0,
    historyMessage
  )
}

function trendPlots(type) {
  return grid(
    plot('trend', type + ` ${uiText("trends")}`, uiText("Largest groups by observation date")) +
      plot(
        'race',
        type + ` ${uiText("ranking replay")}`,
        uiText("Use the timeline to animate validated observations")
      )
  ) +
    grid(
      plot('geoHeat', uiText("Population through time"), uiText("Totals by observation day")) +
        plot('netHeat', uiText("Net changes"), uiText("Register additions less exits"))
    )
}

function trends(rows, click) {
  const frames = byDay(rows)
  const main = frames.at(-1)?.rows.slice(0, 5) ?? []
  const simplified = frames.map(
    f => ({ day: f.day, ...Object.fromEntries(f.rows.map(r => [r.code, r.population])) })
  )
  series('trend', simplified, main.map(row => [row.code, row.label.slice(0, 25)]), { scale: true })
  heat('geoHeat', rows, 'day', 'label', 'population', { history: true, click })
  heat(
    'netHeat',
    rows.map(
      row => ({ ...row, net: known(row.additions) && known(row.exits) ? row.additions - row.exits : null })
    ),
    'day',
    'label',
    'net',
    { click }
  )
  race(
    'race',
    frames.map(f => ({ day: f.day, rows: f.rows.map(row => ({ ...row, value: row.population })) })),
    click
  )
}

export async function geographic(ctx) {
  const { get, page, filter, s } = ctx
  const data = await get('geography')
  if (!data.available) return page(empty(data.message))
  const dimension = s.dimension, places = data.rows
  const choose = row => filter(dimension, row.place ?? row.code)
  const label = dimension === 'county' ? uiText("County") : uiText("City")
  const knownPlaces = places.filter(p => p.place !== 'unknown')
  const detail = places.map(r => ({ ...r, rate: r.population ? r.financial / r.population : null }))
  page(
    `<div class="control-panel">${button('town', uiText("Town / City"), 'geographic', dimension === 'town' ? 'selected' : '')}${button('county', uiText("County"), 'geographic', dimension === 'county' ? 'selected' : '')}<span class="duration-label">${uiText("Home Office ·")} ${date(data.snapshotOn)}</span></div>` +
      grid(
        plot(
          'locations',
          label + ` ${uiText("ranking")}`,
          uiText("Official location fields · click to filter"),
          'large'
        ) +
          plot(
            'localCoverage',
            uiText("Financial coverage"),
            uiText("Share of local organisations with financial disclosures"),
            'large'
          )
      ) +
      ctx.threshold() +
      grid(
        plot(
          'above',
          uiText("Above the selected wage reference"),
          uiText("Organisations with comparable GBP disclosure")
        ) +
          plot(
            'geoEvents',
            uiText("Local entries and exits"),
            uiText("All licence routes in each location · latest release")
          )
      ) +
      trendsMarkup() +
      card(
        label + ` ${uiText("breakdown")}`,
        uiText("Missing locations stay in the Unknown group. Select a location to narrow the analysis."),
        table(
          [
            [label, r => `<button class="text-button" data-place="${esc(r.place)}">${esc(r.label)}</button>`],
            [uiText("Organisations"), r => fmt(r.population), true],
            [uiText("Legal entities"), r => fmt(r.legal_entities), true],
            [uiText("Matched"), r => ratio(r.matched, r.population), true],
            [uiText("Financial data"), r => ratio(r.financial, r.population), true],
            [uiText("Over threshold"), r => fmt(r.high), true],
            [uiText("Entries"), r => fmt(r.additions), true],
            [uiText("Exits"), r => fmt(r.exits), true]
          ],
          places.slice(0, 60)
        )
      )
  )

  function trendsMarkup() {
    return trendPlots(label)
  }

  bars('locations', knownPlaces, 'population', 'label', choose)
  bars('localCoverage', detail.filter(p => p.place !== 'unknown'), 'rate', 'label', choose, pct)
  bars('above', detail.filter(r => r.high > 0).sort((a, b) => b.high - a.high), 'high', 'label', choose)
  series(
    'geoEvents',
    knownPlaces.slice(0, 8),
    [['additions', uiText("Added"), 'bar'], ['exits', uiText("Exited"), 'bar', palette()[4]]],
    { single: true, label: 'label', click: choose }
  )
  trends(data.series, choose)
}

export async function industry(ctx) {
  const { page, get, filter, s } = ctx
  const data = await get('industry')
  if (!data.available) return page(empty(data.message))
  const rows = data.rows
  const choose = row => filter('sic', row.code)
  const sectors = new Map()
  for (const row of rows) {
    const code = row.code === 'Unknown' ? 'Unknown' : row.code.slice(0, 2)
    if (!sectors.has(code)) sectors.set(code, { name: code, children: [], value: 0 })
    const sector = sectors.get(code)
    sector.value += row.population
    sector.children.push({ name: row.code + ' · ' + row.label, value: row.population, code: row.code })
  }
  const groups = [...sectors.values()].sort((a, b) => b.value - a.value)
  page(
    `<div class="control-panel">${button('primary', uiText("Primary SIC"), null, !s.multi ? 'selected' : '')}${button('multi', uiText("All disclosed SIC codes"), null, s.multi ? 'selected' : '')}${stamp(s.multi ? uiText("Multiple membership · totals overlap") : uiText("One industry per organisation"))}</div>` +
      grid(
        plot(
          'tree',
          uiText("Sponsor population by industry"),
          uiText("Click a SIC tile to filter · scroll to zoom"),
          'large'
        ) +
          plot('sun', uiText("SIC hierarchy"), uiText("Two-digit division and five-digit code"), 'large'),
        'wide'
      ) +
      ctx.threshold() +
      grid(
        plot('sectorPay', uiText("Above the wage threshold"), uiText("Disclosed organisations by industry")) +
          plot(
            'industryStaff',
            uiText("Employee size by industry"),
            uiText("Disclosed headcount in the leading industries")
          )
      ) +
      grid(
        plot(
          'cross',
          uiText("Industry and county"),
          uiText("Sponsor count · highest populated intersections")
        ) +
          plot(
            'industryGrowth',
            uiText("Annual revenue change"),
            uiText("Median comparable annual growth by industry")
          )
      ) +
      trendPlots(uiText("Industry")) +
      card(
        uiText("Industry breakdown"),
        fmt(rows.length) + ` ${uiText("industry groups including unknown classifications")}`,
        table(
          [
            ['SIC', r => `<button class="text-button" data-sic="${esc(r.code)}">${esc(r.code)}</button>`],
            [uiText("Industry"), 'label'],
            [uiText("Sponsors"), r => fmt(r.population), true],
            [
              uiText("Net change"),
              r => known(r.exits) && known(r.additions) ? fmt(r.additions - r.exits) : '—',
              true
            ],
            [uiText("Growth rate"), r => pct(r.growth_rate), true],
            [
              uiText("Median wage"),
              r => known(r.median_wage) ? '£' + fmt(Math.round(r.median_wage)) : '—',
              true
            ],
            [uiText("Over threshold"), r => fmt(r.high), true]
          ],
          rows
        )
      )
  )
  const pick = p => {
    if (p.data?.code) choose(p.data)
  }
  draw(
    'tree',
    {
      tooltip: { formatter: p => p.name + '\n' + fmt(p.value) + ` ${uiText("organisations")}` },
      series: [{
        type: 'treemap',
        breadcrumb: { show: false },
        nodeClick: false,
        roam: true,
        top: 9,
        bottom: 13,
        left: 13,
        right: 13,
        visibleMin: 70,
        label: {
          show: true,
          fontWeight: 600,
          fontSize: 11,
          formatter: p => p.name.slice(0, 28) + '\n' + fmt(p.value)
        },
        levels: [
          { itemStyle: { gapWidth: 3 } },
          { itemStyle: { gapWidth: 1, borderWidth: 1 }, colorSaturation: [.42, .78] },
          { colorSaturation: [.38, .75] }
        ],
        data: groups
      }]
    },
    pick,
    rows.length > 0
  )
  draw(
    'sun',
    {
      series: [{
        type: 'sunburst',
        radius: ['13%', '91%'],
        nodeClick: false,
        sort: 'desc',
        label: { minAngle: 12, formatter: p => p.data.code ?? p.name, fontSize: 9 },
        data: groups
      }]
    },
    pick,
    rows.length > 0
  )
  heat('cross', data.cross, 'label', 'code', 'population', { click: choose })
  const headcounts = rows.slice(0, 12).flatMap(
    r => Object.entries(r.employee_bands ?? {}).map(([band, value]) => ({ band, value, code: r.code }))
  )
  heat('industryStaff', headcounts, 'band', 'code', 'value', { click: choose })
  bars('sectorPay', rows.filter(r => r.high > 0).sort((a, b) => b.high - a.high), 'high', 'label', choose)
  bars(
    'industryGrowth',
    rows.filter(r => known(r.revenue_growth)).sort((a, b) => b.revenue_growth - a.revenue_growth),
    'revenue_growth',
    'label',
    choose,
    pct
  )
  trends(data.series, choose)
}

export async function replay(ctx) {
  const { s, get, page, dates } = ctx
  const available = dates.filter(d => (!s.from || d >= s.from))
  const day = s.date || available.at(-1)
  const position = available.indexOf(day)
  const compare = s.compareDay && s.compareDay !== day ? s.compareDay : ''
  const controls = `<div class="control-panel"><label>${uiText("Observation")} <input type="date" class="field-input" value="${esc(day)}" data-field="date"></label>
    ${button('play', s.playing ? uiText("Pause") : uiText("Play"), s.playing ? 'pause' : 'play')}
    <input class="threshold" aria-label="${uiText("Replay timeline")}" type="range" min="0" max="${Math.max(0, available.length - 1)}" step="1" value="${Math.max(0, position)}" data-field="timeline" ${available.length < 2 ? 'disabled' : ''}>
    ${select('speed', [[2400, '0.5×'], [1200, '1×'], [600, '2×'], [300, '4×']], s.speed, uiText("Playback speed"))}
    <label>${uiText("Compare")} ${select('compareDay', [['', uiText("Choose date")], ...dates.filter(d => d !== day).map(d => [d, date(d)])], compare, uiText("Comparison date"))}</label></div>`
  if (position < 0)
    return page(controls + empty(uiText("No validated register publication exists on this date.")))
  const data = await get('replay', { date: day, exact: 1 })
  if (!data.available) return page(controls + empty(data.message))
  const other = compare ? await get('replay', { date: compare, exact: 1 }) : null
  const values = data.overview.snapshot
  const change = key =>
    other?.available
      ? fmt(values[key] - other.overview.snapshot[key]) + ` ${uiText("vs")} ` + date(compare)
      : date(day)
  page(
    controls +
      metrics(
        metric(uiText("All sponsors"), fmt(values.roster_count), change('roster_count'), 'companies'),
        metric(uiText("Skilled Worker"), fmt(values.skilled_count), change('skilled_count'), 'users'),
        metric(
          uiText("A-rated Skilled Worker"),
          fmt(values.a_skilled_count),
          change('a_skilled_count'),
          'sponsorship',
          true
        ),
        metric(uiText("Matched"), fmt(data.overview.matching.matched), uiText("Within filters"), 'link')
      ) +
      (
        available.length < 2
          ? notice(
              uiText("One official register snapshot is available. Playback will activate with the next validated publication.")
            )
          : ''
      ) +
      grid(
        plot('raceG', uiText("Location ranking"), date(day)) +
          plot('raceI', uiText("Industry ranking"), date(day))
      ) +
      grid(
        plot('raceE', uiText("Employer research scores"), `${uiText("High coverage ·")} ` + date(day)) +
          plot('vs', uiText("Publication comparison"), uiText("Select another historical date to compare"))
      ) +
      card(
        uiText("Employer status"),
        date(day),
        table(
          [
            [uiText("Organisation"), company],
            [uiText("Company no."), 'company_number'],
            [uiText("Industry"), 'industry'],
            [uiText("Coverage"), r => pct(r.coverage), true],
            [uiText("Score"), r => fmt(r.score), true]
          ],
          data.leaders
        )
      )
  )
  bars('raceG', data.places, 'population', 'label', r => ctx.filter(s.dimension, r.place))
  bars('raceI', data.industries, 'population', 'label', r => ctx.filter('sic', r.code))
  bars('raceE', data.leaders, 'score', 'name', r => ctx.set('company/' + r.id))
  if (other?.available)
    series(
      'vs',
      [other.overview.snapshot, values].map(r => ({ ...r, day: r.published_on })),
      [
        ['roster_count', uiText("All"), 'bar'],
        ['skilled_count', uiText("Skilled Worker"), 'bar'],
        ['a_skilled_count', uiText("A rated"), 'bar']
      ]
    )
  else noPlot('vs', uiText("Choose a second publication date to compare."))
}
