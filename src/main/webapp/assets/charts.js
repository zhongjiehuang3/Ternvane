import { uiText } from "./language.js";
import { $, esc, fmt, short, known, pct, empty, saveFile } from './ui.js'

const live = new Map()
const reduced = matchMedia('(prefers-reduced-motion: reduce)').matches
const css = name => getComputedStyle(document.documentElement).getPropertyValue('--' + name).trim()
export const palette = () => [
  css('accent'),
  css('blue'),
  css('purple'),
  css('warning'),
  css('danger'),
  '#55b6de',
  '#a5b968',
  '#d581c3'
]
const axis = () => ({
  axisLine: { lineStyle: { color: css('line') } },
  axisTick: { show: false },
  axisLabel: { color: css('muted'), fontSize: 10, hideOverlap: true },
  splitLine: { lineStyle: { color: css('line-soft'), type: 'dashed' } }
})
const metricAxis = (format = short) => ({
  ...axis(),
  type: 'value',
  axisLabel: { ...axis().axisLabel, formatter: format }
})
const categories = (data, extra = {}) => ({
  ...axis(),
  type: 'category',
  data,
  splitLine: { show: false },
  axisLabel: { ...axis().axisLabel, ...extra }
})
const legend = () => ({
  type: 'scroll',
  textStyle: { color: css('muted'), fontSize: 10 },
  top: 0,
  left: 9,
  right: 9,
  itemWidth: 12,
  itemHeight: 8,
  itemGap: 15
})
const cartesian = (multiple, extra = {}) => ({
  grid: { left: 16, right: 24, top: multiple ? 39 : 22, bottom: 16, containLabel: true, ...extra },
  legend: multiple ? legend() : undefined,
  dataZoom: [{
    type: 'inside',
    filterMode: 'none',
    zoomOnMouseWheel: 'ctrl',
    moveOnMouseMove: true,
    preventDefaultMouseMove: false
  }]
})
export const historyMessage = uiText("A second validated observation is needed for this history.")

export function dispose() {
  for (const view of live.values()) {
    view.observer.disconnect()
    view.chart.dispose()
  }
  live.clear()
}

export function noPlot(id, reason = uiText("No comparable observations in this selection.")) {
  const el = $('#plot-' + id)
  if (!el) return
  el.classList.add('empty')
  el.innerHTML = empty(reason)
  $('.card-tools', el.closest('.card')).hidden = true
}

export function draw(id, option, action, available = true, reason) {
  const el = $('#plot-' + id)
  if (!el) return
  if (!available) {
    noPlot(id, reason);
    return
  }
  const chart = window.echarts.init(el, null, {
    renderer: 'canvas',
    devicePixelRatio: Math.min(devicePixelRatio, 2)
  })
  const observer = new ResizeObserver(() => {
    if (!chart.isDisposed()) chart.resize()
  })
  observer.observe(el.parentElement)
  const view = { chart, observer, zoom: 1, x: 0, y: 0 }
  live.set(el.id, view)
  chart.setOption({
    color: palette(),
    backgroundColor: 'transparent',
    textStyle: { fontFamily: getComputedStyle(document.body).fontFamily, color: css('muted') },
    animation: !reduced,
    animationDuration: 380,
    animationDurationUpdate: 460,
    animationEasing: 'cubicOut',
    ...option,
    tooltip: {
      trigger: 'item',
      confine: true,
      renderMode: 'richText',
      backgroundColor: css('panel-alt'),
      borderColor: css('line'),
      textStyle: { color: css('text'), fontSize: 11 },
      ...option.tooltip
    }
  })
  if (action) chart.on('click', p => {
    if (view.zoom === 1 && !view.dragged) action(p)
  })
  let pointer
  const clip = el.parentElement
  clip.addEventListener('pointerdown', e => {
    view.dragged = false
    if (view.zoom === 1) return
    pointer = { x: e.clientX - view.x, y: e.clientY - view.y }
    clip.setPointerCapture(e.pointerId)
  })
  clip.addEventListener('pointermove', e => {
    if (!pointer) return
    view.dragged = true
    view.x = e.clientX - pointer.x
    view.y = e.clientY - pointer.y
    transform(el, view)
  })
  clip.addEventListener('lostpointercapture', () => {
    pointer = null
  })
  el.addEventListener('dblclick', () => {
    view.zoom = 1;
    transform(el, view)
  })
  return chart
}

function transform(el, view) {
  const bound = (offset, length) => Math.max(-length * (view.zoom - 1), Math.min(0, offset))
  view.x = bound(view.x, el.clientWidth)
  view.y = bound(view.y, el.clientHeight)
  el.style.transformOrigin = '0 0'
  el.style.transform = `translate(${view.x}px,${view.y}px) scale(${view.zoom})`
  el.parentElement.classList.toggle('panning', view.zoom > 1)
}

export async function chartAction(action, button) {
  const card = button.closest('.card')
  const el = $('.plot', card)
  const view = live.get(el?.id)
  if (!view) return
  if (action === 'png') {
    saveFile(
      el.id + '.png',
      view.chart.getDataURL({ type: 'png', backgroundColor: css('panel'), pixelRatio: 2 })
    )
  } else if (action === 'full') {
    if (document.fullscreenElement) await document.exitFullscreen()
    else if (card.classList.contains('expanded')) card.classList.remove('expanded')
    else {
      try {
        if (document.fullscreenEnabled && card.requestFullscreen) await card.requestFullscreen()
        else card.classList.add('expanded')
      } catch {
        // Embedded and managed browsers may deny the native fullscreen API.
        card.classList.add('expanded')
      }
    }
  } else {
    const next = Math.max(1, Math.min(4, view.zoom + (action === 'zoom-in' ? .5 : -.5)))
    view.x -= (next - view.zoom) * el.clientWidth / 2
    view.y -= (next - view.zoom) * el.clientHeight / 2
    view.zoom = next
    transform(el, view)
  }
}

export function bars(id, rows, field = 'value', label = 'label', click, format = fmt, limit = 10) {
  const items = rows.filter(row => known(row[field])).slice(0, limit)
  const maxWidth = ($('#plot-' + id)?.clientWidth || 480) < 420 ? 95 : 160
  const colors = palette()
  return draw(
    id,
    {
      ...cartesian(false, { right: 64, top: 8, bottom: 10 }),
      xAxis: { ...metricAxis(), show: false },
      yAxis: {
        ...categories(items.map(row => row[label]), { interval: 0, width: maxWidth, overflow: 'truncate' }),
        inverse: true,
        axisLine: { show: false }
      },
      dataZoom: [{ type: 'inside', yAxisIndex: 0, zoomOnMouseWheel: 'ctrl' }],
      tooltip: { formatter: p => items[p.dataIndex][label] + '\n' + format(p.value) },
      series: [{
        type: 'bar',
        barMaxWidth: 15,
        barCategoryGap: '37%',
        data: items.map(item => item[field]),
        showBackground: true,
        backgroundStyle: { borderRadius: 3, color: css('panel-alt') },
        itemStyle: {
          borderRadius: 3,
          color: new echarts.graphic.LinearGradient(0, 0, 1, 0, [
            { offset: 0, color: colors[1] },
            { offset: 1, color: colors[0] }
          ])
        },
        label: {
          show: true,
          position: 'right',
          distance: 7,
          color: css('text'),
          fontSize: 10,
          formatter: p => format(p.value)
        }
      }]
    },
    click ? p => click(items[p.dataIndex]) : null,
    items.length > 0
  )
}

export function donut(id, rows, center, description, click) {
  const items = rows.filter(row => known(row.value) && row.value > 0)
  const narrow = ($('#plot-' + id)?.clientWidth ?? 600) < 410
  const cx = narrow ? '50%' : '29%', cy = narrow ? '38%' : '50%'
  draw(
    id,
    {
      legend: {
        ...legend(),
        orient: 'vertical',
        left: narrow ? 'center' : '57%',
        right: 'auto',
        top: narrow ? '73%' : 'middle',
        bottom: 5,
        itemGap: 12,
        formatter: label => label + '  ' + fmt(items.find(row => row.label === label)?.value)
      },
      title: {
        text: center,
        subtext: description,
        left: cx,
        top: cy,
        textAlign: 'center',
        textVerticalAlign: 'middle',
        padding: [0, 0, 0, 0],
        itemGap: 6,
        textStyle: { fontSize: narrow ? 19 : 21, fontWeight: 690, color: css('text') },
        subtextStyle: { fontSize: 10, color: css('muted') }
      },
      series: [{
        type: 'pie',
        radius: narrow ? ['41%', '59%'] : ['46%', '67%'],
        center: [cx, cy],
        minShowLabelAngle: 6,
        itemStyle: { borderWidth: 2, borderColor: css('panel'), borderRadius: 4 },
        label: { show: false },
        data: items.map(row => ({ name: row.label, value: row.value }))
      }]
    },
    click ? p => click(items[p.dataIndex]) : null,
    items.length > 0
  )
}

export function series(id, rows, dimensions, opts = {}) {
  const valid = rows.filter(row => dimensions.some(([key]) => known(row[key])))
  const single = opts.single === true
  const multiple = dimensions.length > 1
  const fmtVal = opts.format ?? short
  const labels = rows.map(row => row[opts.label ?? 'day'])
  const all = dimensions.map(([key, name, type, color], index) => {
    const kind = type ?? opts.type ?? 'line'
    return {
      name,
      type: kind,
      stack: opts.stack ? 'combined' : undefined,
      barMaxWidth: 35,
      symbolSize: 6,
      smooth: false,
      showSymbol: rows.length <= 45,
      sampling: kind === 'line' ? 'lttb' : undefined,
      itemStyle: { color: color ?? palette()[index % 8], borderRadius: kind === 'bar' ? 3 : 0 },
      areaStyle: opts.area && kind === 'line' ? { opacity: .14 } : undefined,
      data: rows.map(row => known(row[key]) ? row[key] : null)
    }
  })
  draw(
    id,
    {
      ...cartesian(multiple),
      xAxis: categories(labels, { width: opts.width || 78, overflow: 'truncate', rotate: opts.rotate ?? 0 }),
      yAxis: {
        ...metricAxis(fmtVal),
        inverse: !!opts.inverse,
        scale: !!opts.scale,
        min: opts.min,
        max: opts.max
      },
      tooltip: { trigger: 'axis', valueFormatter: opts.pretty ?? fmt },
      series: all
    },
    opts.click ? p => opts.click(rows[p.dataIndex], p) : null,
    valid.length >= (single ? 1 : 2),
    single ? undefined : historyMessage
  )
}

export function scatter(id, rows, x, y, labels, options = {}) {
  const points = rows.filter(
    row => known(row[x]) && known(row[y]) && (!options.size || known(row[options.size]))
  )
  const toText = options.percent ? p => pct(p) : fmt
  draw(
    id,
    {
      ...cartesian(false, { top: 24, right: 20, bottom: 30 }),
      xAxis: {
        ...metricAxis(options.percent ? p => pct(p) : short),
        name: labels[0],
        nameLocation: 'middle',
        nameGap: 25,
        nameTextStyle: { fontSize: 10 }
      },
      yAxis: {
        ...metricAxis(options.percent ? p => pct(p) : short),
        name: labels[1],
        nameGap: 7,
        nameTextStyle: { fontSize: 10 }
      },
      tooltip: {
        formatter: p => [
          p.data.name,
          labels[0] + '   ' + toText(p.value[0]),
          labels[1] + '   ' + toText(p.value[1]),
          options.size ? labels[2] + '   ' + fmt(p.value[2]) : ''
        ].filter(Boolean).join('\n')
      },
      series: [{
        type: 'scatter',
        large: false,
        clip: true,
        symbolSize: v => options.size ? Math.min(40, 5 + 3 * Math.log10(1 + Math.abs(v[2]))) : 8,
        itemStyle: { opacity: .72 },
        emphasis: { scale: 1.5 },
        markLine: options.quadrants
          ? { silent: true, data: [{ xAxis: 0 }, { yAxis: 0 }], symbol: 'none', label: { show: false } }
          : undefined,
        data: points.map(row => ({ name: row.name, value: [row[x], row[y], row[options.size] ?? 0] }))
      }]
    },
    p => {
      location.hash = '/company/' + points[p.dataIndex].id
    },
    points.length > 0
  )
}

export function heat(id, rows, x, y, value, opts = {}) {
  const items = rows.filter(row => known(row[value]))
  const xs = [...new Set(items.map(row => row[x]))].slice(0, opts.columns || 15)
  const ys = [...new Set(items.map(row => row[y]))].slice(0, opts.rows || 10)
  const shown = items.filter(row => xs.includes(row[x]) && ys.includes(row[y]))
  const points = shown.map(row => [xs.indexOf(row[x]), ys.indexOf(row[y]), +row[value]])
  const vals = points.map(p => p[2])
  const format = opts.format ?? fmt
  const min = Math.min(0, ...vals), max = Math.max(.0001, ...vals)
  draw(
    id,
    {
      ...cartesian(false, { bottom: 18, top: 8, right: 12 }),
      xAxis: categories(xs, { rotate: opts.rotate ?? 28, width: 80, overflow: 'truncate' }),
      yAxis: categories(ys, { width: 112, overflow: 'truncate', interval: 0 }),
      tooltip: { formatter: p => xs[p.value[0]] + ' · ' + ys[p.value[1]] + '\n' + format(p.value[2]) },
      visualMap: {
        min,
        max,
        show: false,
        inRange: {
          color: min < 0
            ? [css('danger'), css('panel-alt'), css('accent')]
            : [css('panel-alt'), css('blue'), css('accent')]
        }
      },
      series: [{
        type: 'heatmap',
        data: points,
        itemStyle: { borderWidth: 2, borderColor: css('panel'), borderRadius: 4 },
        label: { show: xs.length < 6, fontSize: 10, formatter: p => format(p.value[2]), color: css('text') }
      }]
    },
    opts.click ? p => opts.click(shown[p.dataIndex]) : null,
    shown.length > 0 && (!opts.history || xs.length >= 2),
    opts.history ? historyMessage : undefined
  )
}

export function race(id, frames, click) {
  if (frames.length < 2) return noPlot(id, historyMessage)
  const top = frames.map(frame => frame.rows.slice(0, 10))
  const order = top.map(rows => rows.map(r => r.label))
  const colors = palette()
  draw(
    id,
    {
      baseOption: {
        timeline: {
          axisType: 'category',
          autoPlay: false,
          loop: false,
          playInterval: 1350,
          data: frames.map(f => f.day),
          label: { color: css('muted'), fontSize: 10 },
          left: 9,
          right: 10,
          bottom: 0,
          controlStyle: { color: css('accent'), borderColor: css('muted') }
        },
        grid: { left: 12, right: 55, top: 12, bottom: 54, containLabel: true },
        xAxis: { ...metricAxis(), show: false },
        yAxis: { ...categories(order[0], { width: 120, overflow: 'truncate', interval: 0 }), inverse: true },
        series: [{
          type: 'bar',
          realtimeSort: true,
          barMaxWidth: 16,
          label: { show: true, position: 'right', color: css('text'), fontSize: 10, valueAnimation: true },
          itemStyle: { borderRadius: 3, color: p => colors[p.dataIndex % colors.length] }
        }]
      },
      options: frames.map(
        (_, i) => ({
          yAxis: { data: order[i] },
          series: [{ data: top[i].map(row => ({ name: row.label, value: row.value, record: row })) }]
        })
      )
    },
    p => {
      if (p.data?.record) click?.(p.data.record)
    }
  )
}

export function calendar(id, rows) {
  const data = rows.filter(r => known(r.additions) && known(r.exits)).map(r => [r.day, r.additions + r.exits])
  if (!data.length) return noPlot(id, historyMessage)
  const end = data.at(-1)[0]
  const start = new Date(end)
  start.setUTCDate(start.getUTCDate() - 364)
  draw(
    id,
    {
      calendar: {
        range: [start.toISOString().slice(0, 10), end],
        cellSize: ['auto', 'auto'],
        left: 43,
        right: 16,
        top: 44,
        bottom: 28,
        dayLabel: { color: css('muted') },
        monthLabel: { color: css('muted') },
        yearLabel: { show: false },
        itemStyle: { color: css('panel-alt'), borderColor: css('panel'), borderWidth: 2 }
      },
      tooltip: { formatter: p => p.value[0] + ' · ' + fmt(p.value[1]) + ` ${uiText("entries and exits")}` },
      visualMap: {
        min: 0,
        max: Math.max(1, ...data.map(d => d[1])),
        show: false,
        inRange: { color: [css('panel-hover'), css('accent')] }
      },
      series: [{ type: 'heatmap', coordinateSystem: 'calendar', data }]
    },
    p => {
      location.hash = '/replay/' + p.value[0]
    }
  )
}

export function radar(id, rows, labels) {
  const complete = rows.filter(row => row.dimensions)
  const comparable = labels.filter(key => complete.every(row => known(row.dimensions[key])))
  if (comparable.length < 3 || !complete.length)
    return noPlot(id, uiText("Three shared disclosed dimensions are needed for a radar chart."))
  draw(id, {
    legend: { ...legend(), formatter: name => name.slice(0, 29) },
    radar: {
      radius: '61%',
      center: ['50%', '55%'],
      axisName: { color: css('muted'), fontSize: 10 },
      splitArea: { show: false },
      splitLine: { lineStyle: { color: css('line') } },
      axisLine: { lineStyle: { color: css('line') } },
      indicator: comparable.map(key => ({ name: key[0].toUpperCase() + key.slice(1), max: 100 }))
    },
    series: [{
      type: 'radar',
      areaStyle: { opacity: .1 },
      data: complete.map(
        row => ({ name: row.name, value: comparable.map(key => Math.round(row.dimensions[key])) })
      )
    }]
  })
}
