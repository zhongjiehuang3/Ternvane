import { uiText as t, locale } from './language.js'
import { esc, fmt, known, time, date, stamp, company, external, notice, card, table, asJson } from './ui.js'

const zh = locale === 'zh-CN'
const label = (english, chinese) => zh ? chinese : english
const families = {
  'AI & automation': '人工智能与自动化',
  Software: '软件与技术',
  Data: '数据与分析',
  People: '人才与培训',
  Marketing: '市场与获客',
  Finance: '财务与融资',
  'Risk & compliance': '安全与合规',
  'Supply chain': '供应链与采购',
  Expansion: '业务扩张',
  Operations: '企业运营',
  Other: '其他'
}
const family = value => zh ? families[value] || value : value
const mb = n => known(n) ? fmt(n / 1e6) + ' MB' : '—'
const gb = n => known(n) ? fmt(n / 1e9) + ' GB' : '—'
const signed = n => known(n) ? (n > 0 ? '+' : '') + mb(n) : '—'
const when = value =>
  value
    ? new Date(value).toLocaleString(locale, {
        dateStyle: 'medium',
        timeStyle: 'short',
        timeZone: 'Europe/London'
      })
    : '—'
const pair = (a, b) => '<div><dt>' + esc(a) + '</dt><dd>' + esc(b || '—') + '</dd></div>'

function detail(item, first, day) {
  const d = item.details, job = item.kind === 'HIRING'
  const closed = item.closed_on || item.deadline && Date.parse(item.deadline) <= Date.now()
  const badge = closed
    ? label('No longer current', '已失效或更新')
    : item.observed_on === day
      ? (item.event_kind === 'NEW' ? label('New', '新发现') : label('Changed', '有变更'))
      : label('Tracked', '跟踪中')
  const name = item.org_id
    ? company({ org_id: item.org_id, name: item.organisation })
    : esc(item.organisation)
  const budget = job
    ? d?.pay
    : d?.amount
      ? d.currency + ' ' + fmt(d.amount) + (d.gross ? label(' incl. tax', ' 含税') : label(' excl. tax', ' 未税'))
      : null
  const terms = d?.requirement ? '<p>' + esc(d.requirement) + '</p>' : ''
  const body = d
    ? '<ul>' +
        d.tasks.map(v => '<li>' + esc(v) + '</li>').join('') + '</ul>' + terms + '<dl class="demand-attrs">' +
        pair(job ? label('Stated pay', '公告薪资') : label('Estimated value', '预估合同总额'), budget) +
        pair(
          job
            ? label('Location', '地点')
            : d.interest
              ? label('Register interest by', '意向登记截止')
              : label('Submit by · London', '提交截止 · 伦敦时间'),
          job ? d.location : when(item.deadline)
        ) +
        pair(label('First observed', '首次发现'), date(item.first_seen)) +
        (d.volume ? pair(label('Scale mentioned', '涉及规模'), d.volume) : '') +
        (d.starts ? pair(label('Contract period', '合同期'), date(d.starts) + ' – ' + date(d.ends)) : '') +
        (
          d.sme
            ? pair(label('Supplier suitability', '供应商条件'), label('SMEs indicated in notice', '公告标注适合中小企业'))
            : ''
        ) + '</dl>'
    : '<p>' + label('Details retired under retention policy.', '已按保留规则清除详情。') + '</p>'
  return '<details class="demand-entry" ' +
    (first ? 'open' : '') + '><summary><span class="demand-label">' +
    stamp(job ? label('Hiring', '招聘') : label('Procurement', '采购'), job ? '' : 'accent') +
    esc(item.organisation) + '</span><strong>' +
    esc(item.title) + '</strong>' +
    stamp(badge, closed ? 'warn' : '') + '</summary><div class="demand-copy"><div>' + name + ' · ' +
    esc(family(item.sector)) + ' / ' +
    esc(item.tag) + '</div>' + body +
    external(item.source_url, label('Read the original', '查看原文')) + '</div></details>'
}

export function demandBlock(report) {
  const d = report.demands
  if (!d) return ''
  const warning = d.checked < d.expected
    ? notice(
        label(
          'Incomplete coverage. Only sources checked successfully today are shown.',
          '采集未全部完成，仅列出当天成功核实的来源。'
        ),
        'warning'
      )
    : ''
  const scan = d.discovery
  const coverage = scan?.eligible
    ? '<div class="demand-intro">' +
        esc(
          label('Companies checked', '已核验企业') + ' ' + fmt(scan.verified) + ' / ' + fmt(scan.eligible) + ' · ' +
            label('Awaiting first completed check', '待首次核验完成') + ' ' +
            fmt(scan.eligible - scan.verified) + ' · ' +
            label('Retry pending', '待重试') + ' ' +
            fmt(scan.deferred)
        ) + '</div>'
    : ''
  const platforms = (d.boards || []).map(
    x => ({ greenhouse: 'Greenhouse', ashby: 'Ashby', lever: 'Lever' }[x.provider] || x.provider) + ' ' + x.n
  ).join(' · ')
  const meta = [
    label('Tracked', '跟踪中') + ' ' + fmt(d.count),
    label('New', '新增') + ' ' + fmt(d.added),
    label('Changed', '变更') + ' ' + fmt(d.changed),
    label('Closed', '关闭') + ' ' + fmt(d.closed),
    label('Feeds', '来源') + ' ' + d.checked + '/' + d.expected
  ].join('  ·  ')
  return card(
    label('Employer demand', '企业需求'),
    meta,
    warning + coverage +
      (
        platforms
          ? '<div class="demand-intro">' + label('Employer boards', '招聘入口') + ' · ' + esc(platforms) +
              '</div>'
          : ''
      ) + '<div class="demand-intro">' +
      label(
        'Selected notices at publication. A job does not imply outsourcing or visa sponsorship. Confirm deadlines and eligibility at source.',
        '以下为发布时的精选公告。招聘信息不能证明企业愿意外包或提供工签。截止时间、预算和资格以原文为准。'
      ) + '</div>' +
      (
        d.items.length
          ? d.items.map((item, i) => detail(item, i === 0, report.day)).join('')
          : notice(
              d.expiredDetails
                ? label('Archived details expired.', '归档明细已过保留期。')
                : label('No verified listings for this date.', '当日无可核实需求。')
            )
      ) + '<div class="demand-intro">' +
      d.sources.map(
        x => esc(x.employer || x.source_id) + ' · ' + esc(t(x.status)) + ' · ' + time(x.finished_at)
      ).join('　') + '</div>'
  )
}

export function capacity(s, samples) {
  if (!s) return ''
  const flag = s.alert_level !== 'OK' || s.forecastWarning
  const alert = flag
    ? notice(
        label(
          'Storage warning. Check free space and the download reserve on the data host.',
          '容量预警，请检查数据机可用空间和下载预留空间。'
        ),
        'warning'
      )
    : ''
  if (!samples)
    return alert + '<a class="data-link" href="#/quality">' + label('Storage', '存储监控') + ' · ' +
      esc(s.alert_level) + ' · ' +
      label('Database', '数据库') + ' ' +
      mb(s.databaseBytes) + ' · ' +
      label('Free', '可用') + ' ' +
      gb(s.free_bytes) + '</a>'
  const a = asJson(s.actions)
  return card(
    label('Storage & retention', '存储与定期清理'),
    when(s.measured_at) + ' · ' + label('Data host · database size includes indexes', '数据机 · 数据库估算含索引'),
    alert + '<dl class="demand-attrs">' +
      pair(label('Database', '数据库'), mb(s.databaseBytes)) +
      pair(label('Retained files', '保留原件'), mb(s.archive_bytes)) +
      pair(label('Free space', '磁盘可用'), gb(s.free_bytes)) +
      pair(label('Download reserve', '下载预留'), gb(s.reserve_bytes)) +
      pair(label('1-day growth', '数据库日增量'), signed(s.growth1)) +
      pair(label('7-day growth', '数据库 7 日增量'), signed(s.growth7)) +
      pair(label('30-day growth', '数据库 30 日增量'), signed(s.growth30)) +
      pair(
        label('Days to reserve at 7-day disk trend', '按磁盘近 7 日趋势距预留下限'),
        known(s.daysToReserve) ? String(s.daysToReserve) : '—'
      ) + '</dl>' + '<div class="demand-intro">' +
      label('Latest cleanup', '最近清理') + ' · ' +
      Object.entries(a).map(([k, v]) => esc(t(k)) + ' ' + fmt(v)).join(' · ') + '</div>' +
      '<details class="storage-trend"><summary>' +
      label('Daily readings · last 90 days', '最近 90 天读数') + '</summary>' +
      table(
        [
          [t('Date'), 'observed_on'],
          [label('Database', '数据库'), r => mb(r.db_bytes)],
          [label('Raw files', '原件'), r => mb(r.archive_bytes)],
          [label('Free space', '可用空间'), r => gb(r.free_bytes)]
        ],
        samples.slice().reverse()
      ) + '</details>'
  )
}
