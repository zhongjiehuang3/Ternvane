import { uiText, locale } from "./language.js";

export const $ = (selector, root = document) => root.querySelector(selector)
export const $$ = (selector, root = document) => Array.from(root.querySelectorAll(selector))
export const esc = value => String(value ?? '').replace(
  /[&<>"']/g,
  c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]
)
export const asJson = (value, fallback = {}) => {
  try {
    return typeof value === 'string' ? JSON.parse(value) : value ?? fallback
  } catch {
    return fallback
  }
}
export const known = value => value !== null && value !== undefined && value !== '' && Number.isFinite(+value)
const number = new Intl.NumberFormat(locale, { maximumFractionDigits: 1 })
const compact = new Intl.NumberFormat(locale, { notation: 'compact', maximumFractionDigits: 1 })
export const fmt = value => known(value) ? number.format(value) : '—'
export const short = value => known(value) ? compact.format(value) : '—'
export const money = value => known(value) ? '£' + fmt(Math.round(value)) : '—'
export const pct = value =>
  known(value) ? (+value * 100).toLocaleString(locale, { maximumFractionDigits: 3 }) + '%' : '—'
export const ratio = (value, total) => known(value) && +total > 0 ? pct(value / total) : '—'
export const date = value =>
  value
    ? new Date(String(value).slice(0, 10) + 'T12:00:00Z').toLocaleDateString(
        locale,
        { day: 'numeric', month: 'short', year: 'numeric', timeZone: 'Europe/London' }
      )
    : '—'
export const time = value =>
  value
    ? new Date(value).toLocaleString(locale, {
        day: 'numeric',
        month: 'short',
        hour: '2-digit',
        minute: '2-digit',
        timeZone: 'Europe/London'
      })
    : '—'
export const words = value => uiText(
  String(value ?? "Unknown").toLowerCase().replaceAll('_', ' ').replace(/(^| )\w/g, c => c.toUpperCase())
)
const paths = {
  overview: 'M3 3h7v8H3z M14 3h7v5h-7z M3 15h7v6H3z M14 12h7v9h-7z',
  sponsorship: 'M12 2 4 5v6q0 7 8 11 8-4 8-11V5Z M8 12l3 3 5-6',
  geographic: 'M20 10c0 5-8 12-8 12S4 15 4 10a8 8 0 1 1 16 0Z M15 10a3 3 0 1 1-6 0 3 3 0 0 1 6 0',
  industry: 'M3 21V4h5v10l6-5v5l7-5v12Z M7 18h1m4 0h1m4 0h1',
  salary: 'M17 6c-3-5-10-3-9 3v5q0 5-3 6h14 M5 12h10',
  financial: 'M3 9 12 3l9 6H3Z M5 12v6m5-6v6m4-6v6m5-6v6M3 21h18',
  growth: 'M3 17 9 11l4 4 8-10 M15 5h6v6',
  risk: 'M12 3 2 21h20Z M12 10v4m0 3v.4',
  ranking: 'M4 20v-8h4v8H4Zm6 0V4h4v16h-4Zm6 0V9h4v11h-4Z',
  companies: 'M3 21V4l12-1v18M15 9h6v12H2 M7 8h1m3 0h.3M7 12h1m3 0h.3M7 16h1m3 0h.3',
  replay: 'M3 12a9 9 0 1 0 3-7L3 8m0-5v5h5 M12 7v5l4 2',
  daily: 'M5 2h10l4 4v16H5Z M14 2v6h5 M8 12h8m-8 4h8',
  quality: 'M4 5a8 3 0 1 0 16 0 8 3 0 1 0-16 0 M4 5v14c1 4 15 4 16 0V5 M4 12c1 4 15 4 16 0',
  settings: 'M3 6h6m4 0h8M3 12h12m4 0h2M3 18h2m4 0h12 M9 4h4v4H9z M15 10h4v4h-4z M5 16h4v4H5z',
  filter: 'M3 4h18l-7 8v7l-4 2v-9Z',
  down: 'm6 9 6 6 6-6',
  open: 'm9 5 7 7-7 7',
  full: 'M3 9V3h6m6 0h6v6m0 6v6h-6m-6 0H3v-6',
  download: 'M12 3v12m-5-5 5 5 5-5 M4 16v5h16v-5',
  plus: 'M5 12h14M12 5v14',
  minus: 'M5 12h14',
  search: 'M17 10a7 7 0 1 1-14 0 7 7 0 0 1 14 0Zm-2 5 6 6',
  sun: 'M17 12a5 5 0 1 1-10 0 5 5 0 1 1 10 0M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1 1m12 12 1 1M5 19l1-1M18 6l1-1',
  moon: 'M21 14A9 9 0 0 1 10 3a9 9 0 1 0 11 11Z',
  menu: 'M4 6h16M4 12h16M4 18h16',
  star: 'm12 3 3 6 7 1-5 5 1 7-6-4-6 4 1-7-5-5 7-1Z',
  clock: 'M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0 M12 7v5l3 2',
  play: 'M6 4v16l13-8Z',
  pause: 'M7 5v14M17 5v14',
  cross: 'M6 6l12 12M18 6 6 18',
  link: 'M14 4h6v6m0-6L9 15M11 5H4v15h15v-7',
  users: 'M15 7a4 4 0 1 1-8 0 4 4 0 0 1 8 0M3 20c0-9 16-9 16 0m0-16q4 4 0 7m1 4q3 1 3 5',
  check: 'm4 12 5 5 11-11',
  calendar: 'M3 5h18v16H3zM3 10h18M7 3v4m10-4v4',
  compare: 'M3 7h17l-4-4M21 17H4l4 4',
  empty: 'M3 4v16h18M6 15l3-4m3 2 3-4m3 2 3-5'
}
export const icon = key =>
  `<svg viewBox="0 0 24 24" aria-hidden="true" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round"><path d="${paths[key] ?? paths.overview}"/></svg>`
export const iconButton = (action, label, glyph) =>
  `<button class="icon-button" type="button" data-do="${action}" aria-label="${esc(label)}" title="${esc(label)}">${icon(glyph)}</button>`
export const button = (action, label, glyph, extra = '') =>
  `<button class="button ${extra}" type="button" data-do="${action}">${glyph ? icon(glyph) : ''}${esc(label)}</button>`
export const metric = (title, value, detail, glyph, accent = false) =>
  `<div class="metric ${accent ? 'emphasis' : ''}"><label>${esc(title)}${icon(glyph)}</label><strong>${esc(value)}</strong><small>${esc(detail)}</small></div>`
export const metrics = (...values) => `<div class="metrics">${values.join('')}</div>`
export const grid = (body, kind = '') => `<div class="grid ${kind}">${body}</div>`
export const notice = (text, style = '') => `<div class="notice ${style}">${esc(text)}</div>`
export const empty = (message = uiText("No observations available for this selection."), title = uiText("No Data")) =>
  `<div class="empty">${icon('empty')}<strong>${esc(title)}</strong><span>${esc(uiText(message))}</span></div>`
export const card = (title, subtitle, body, tools = '') =>
  `<section class="card"><div class="card-head"><div><h2>${esc(title)}</h2>${subtitle ? `<p>${esc(subtitle)}</p>` : ''}</div>${tools}</div>${body}</section>`
export const plot = (id, title, subtitle, size = '') => card(
  title,
  subtitle,
  `<div class="chart-window"><div class="plot ${size}" id="plot-${id}" role="figure" aria-label="${esc(title)}"></div></div>`,
  `<div class="card-tools">${iconButton('zoom-out', uiText("Zoom out"), 'minus')}${iconButton('zoom-in', uiText("Zoom in. Drag to pan."), 'plus')}${iconButton('png', uiText("Download chart as PNG"), 'download')}${iconButton('full', uiText("Toggle fullscreen"), 'full')}</div>`
)
export const external = (url, label) =>
  /^https:\/\/[a-z0-9.-]+\//i.test(url ?? '')
    ? `<a class="data-link" target="_blank" rel="noopener noreferrer" href="${esc(url)}">${esc(label)} ${icon('link')}</a>`
    : '—'
export const company = row =>
  `<a href="#/company/${Number(row.org_id ?? row.id)}" class="company-name">${esc(row.name)}</a>`
export const stamp = (text, kind = '') => `<span class="stamp ${kind}">${esc(text)}</span>`
export const fields = values =>
  `<dl class="detail-grid">${Object.entries(values).map(([key, value]) => `<div><dt>${esc(uiText(key))}</dt><dd>${esc(value || '—')}</dd></div>`).join('')}</dl>`
export const table = (columns, rows, missing = uiText("No matching records.")) => {
  if (!rows?.length) return empty(missing)
  return `<div class="data-table-wrap"><table class="data-table"><thead><tr>${columns.map(([title,, numeric]) => `<th class="${numeric ? 'num' : ''}">${esc(title)}</th>`).join('')}</tr></thead><tbody>${rows.map(row => `<tr>${columns.map(([, render, numeric]) => `<td class="${numeric ? 'num' : ''}">${typeof render === 'function' ? render(row) : esc(row[render] ?? '—')}</td>`).join('')}</tr>`).join('')}</tbody></table></div>`
}
export const pagination = (data, count = data.total) => {
  const page = data.page || 1
  const pages = Math.ceil(count / data.limit) || 1
  return `<div class="table-footer"><span>${fmt(count)} ${uiText("records · Page")} ${fmt(page)} ${uiText("of")} ${fmt(pages)}</span><div class="pagination">
    <button type="button" data-do="prev" class="button" ${page <= 1 ? 'disabled' : ''}>${uiText("Previous")}</button>
    <button type="button" data-do="next" class="button" ${page >= pages ? 'disabled' : ''}>${uiText("Next")}</button></div></div>`
}
export const option = (value, label, active) =>
  `<option value="${esc(value)}" ${String(value) === String(active) ? 'selected' : ''}>${esc(label)}</option>`
export const select = (key, values, active, label) =>
  `<select class="field-input" aria-label="${esc(label ?? key)}" data-field="${key}">${values.map(([id, title]) => option(id, title, active)).join('')}</select>`
export const listToPairs = values => Object.entries(values || {}).map(([label, value]) => ({ label, value }))

export function saveFile(name, url) {
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = name
  anchor.click()
}

export function downloadRows(name, rows) {
  if (!rows.length) return
  const keys = [...new Set(rows.flatMap(row => Object.keys(row)))]

  function quote(value) {
    let text = value == null ? '' : typeof value === 'object' ? JSON.stringify(value) : String(value)
    if (typeof value === 'string' && /^[=\-+@\r\n\t]/.test(text)) text = "'" + text
    return '"' + text.replaceAll('"', '""') + '"'
  }

  const blob = new Blob(
    [[keys, ...rows.map(row => keys.map(k => row[k]))].map(row => row.map(quote).join(',')).join('\r\n')],
    { type: 'text/csv;charset=utf-8' }
  )
  const url = URL.createObjectURL(blob)
  saveFile(name + '.csv', url)
  setTimeout(() => URL.revokeObjectURL(url), 2000)
}
