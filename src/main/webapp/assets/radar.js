import { $, $$, esc, fmt, money, date, words, asJson, icon, button, select, table, notice, empty, saveFile } from './ui.js'
import { dispose, chartAction } from './charts.js'
import { overview, sponsorship, geographic, industry, replay } from './market.js'
import { salary, financial, growth, risks, ranking } from './analysis.js'
import { companies, profile, comparison } from './explorer.js'
import { quality, daily, settings } from './operations.js'

const modules={
  overview:['Market Overview','Track the UK sponsor register and the evidence behind employer research.',overview],
  sponsorship:['Sponsorship Intelligence','Follow observed entries, absences, rating changes and route transitions.',sponsorship],
  geographic:['Geographic Intelligence','Explore towns and counties as recorded by the Home Office.',geographic],
  industry:['Industry Intelligence','Explore all industry groups using Companies House SIC codes.',industry],
  salary:['Salary Intelligence','Prioritise employer research using comparable annual wage disclosures.',salary],
  financial:['Financial Intelligence','Explore reported figures and their reporting periods.',financial],
  growth:['Growth Intelligence','Compare consecutive annual disclosures under consistent reporting conditions.',growth],
  risks:['Risk Intelligence','Inspect public signals and the records behind them.',risks],
  ranking:['Employer Ranking','Adjust the weights and compare eligible employers within coverage tiers.',ranking],
  companies:['Company Explorer','Find registered and non-company sponsors, track organisations and compare disclosures.',companies],
  replay:['Historical Replay','Reconstruct the register and known company evidence at each observation.',replay],
  daily:['Daily Intelligence','Review the daily statistical briefing and its source records.',daily],
  quality:['Data Quality','Inspect source availability, file integrity, processing and disclosure coverage.',quality],
  settings:['System Settings','Review the scheduler, run manual checks and inspect the methodology.',settings],
  company:['Company Profile','Sponsor history, identity evidence and financial reports.',profile],
  compare:['Company Comparison','Compare up to four employers from your selection.',comparison]
}
const sections={overview:'Market',salary:'Employer analysis',companies:'Research',quality:'System'}
const initial=asJson(localStorage.getItem('radar-preferences'))
const viewer=localStorage.getItem('radar-key') || Array.from(crypto.getRandomValues(new Uint8Array(24)),b=>b.toString(16).padStart(2,'0')).join('')
localStorage.setItem('radar-key',viewer)
const state={
  q:'',town:[],county:[],sic:[],scope:'a',multi:false,threshold:initial.threshold??54700,weights:initial.weights??[40,25,20,10,5],
  tier:'high',date:'',exact:false,range:90,from:'',dimension:'town',currency:'GBP',statement:'ANY',currencies:['GBP'],compareScope:'ENTITY',
  page:1,watch:false,review:false,type:'',reportId:null,compareDay:'',speed:1200,playing:false,reportDay:'',reportCompare:'',task:'all',
  compare:initial.compare??[],stars:initial.stars??[],theme:initial.theme==='light'?'light':'dark'
}
const main=$('#dashboard')
let route='',param='',meta,dates=[],options={},filterDate='',generation=0,pending,clock,debounce,operator=''
function persist() {
  const {threshold,weights,compare,stars,theme}=state
  localStorage.setItem('radar-preferences',JSON.stringify({threshold,weights,compare,stars,theme}))
}
function theme() {
  document.documentElement.dataset.theme=state.theme
  $('#theme-toggle').innerHTML=icon(state.theme==='dark'?'sun':'moon')
}
function set(routeName) { location.hash='/'+routeName }
function routeFromHash() {
  const [key,argument]=location.hash.replace(/^#\/?/,'').split('/')
  return [Object.hasOwn(modules,key)?key:'overview',argument??'']
}
function navigation() {
  $('#mobile-menu').innerHTML=icon('menu')
  $('#navigation').innerHTML=Object.entries(modules).slice(0,14).map(([key,entry])=>
    (sections[key]?`<div class="nav-group">${sections[key]}</div>`:'')+
    `<a class="nav-link" data-route="${key}" href="#/${key}">${icon(key==='risks'?'risk':key)}<span>${entry[0]}</span></a>`).join('')
}
function locationChange() {
  clearTimeout(clock)
  const [next,argument]=routeFromHash()
  if(route==='replay' && !['company','companies','compare','replay'].includes(next)) state.date=''
  if (route==='daily' && state.reportDay && ['overview','sponsorship','industry','geographic','salary','financial','risks','ranking','company'].includes(next)) {state.date=state.reportDay; state.exact=false}
  if (next==='replay' && /^\d{4}-\d\d-\d\d$/.test(argument)) state.date=argument
  state.playing=false
  state.page=1
  state.reportId=null
  if(route!==next) state.type=''
  route=next; param=argument
  toggleMenu(false)
  window.scrollTo(0,0)
  render()
}
function toggleMenu(open) {
  document.body.classList.toggle('nav-open',open)
  $('#nav-overlay').hidden=!open
  $('#mobile-menu').setAttribute('aria-expanded',String(open))
}
function updatePeriod() {
  const base=route==='replay'?dates.at(-1)||meta.today:state.date||meta.today
  if(state.range>0) {
    const start=new Date(base+'T12:00:00Z')
    start.setUTCDate(start.getUTCDate()-state.range+1)
    state.from=start.toISOString().slice(0,10)
  } else state.from=''
}
function query(overrides={}) {
  const p=new URLSearchParams()
  for(const key of ['scope','q','sic','town','county','date','from','multi','page','dimension','weights','threshold','currency','statement','tier']) {
    const value=state[key]
    if (value===''||value===false) continue
    if (Array.isArray(value)&&key!=='weights') value.forEach(item=>p.append(key,item))
    else p.set(key,value===true?'1':String(value))
  }
  if(state.exact && state.date) p.set('exact','1')
  for(const [key,value] of Object.entries(overrides)) {
    if(value===null) p.delete(key)
    else p.set(key,value)
  }
  return p.toString()
}
async function request(path,signal,postBody=null) {
  const headers={'X-Radar-Viewer':viewer}
  if(postBody) headers['Content-Type']='application/json'
  if(path==='admin')headers['X-Radar-Admin']=operator
  const response=await fetch('api/'+path,{headers,signal,method:postBody?'POST':'GET',body:postBody?JSON.stringify(postBody):undefined})
  let result
  try {result=await response.json()}catch(e){if(signal?.aborted)throw e;throw new Error('The application returned HTTP '+response.status)}
  if (!response.ok) throw new Error(result.error||'The request failed.')
  return result
}
function get(path,extra={},signal) {
  if(['meta','dates','health','quality'].includes(path)) return request(path,signal)
  return request(path+'?'+query(extra),signal)
}
function compareButton(item) {
  const picked=state.compare.includes(+item.id)
  return `<button type="button" class="button ${picked?'selected':''}" data-compare="${item.id}" aria-pressed="${picked}">${picked?'✓ Selected':'+ Compare'}</button>`
}
function thresholdControl() {
  return `<div class="control-panel"><label for="salary-range">Annual wage threshold</label>
    <input class="threshold" id="salary-range" type="range" min="5000" max="200000" step="100" data-field="threshold" value="${state.threshold}">
    <output class="control-value" id="salary-value">${money(state.threshold)}</output>${button('reset-pay','Reset','replay')}</div>`
}
const filterNames={town:'City',county:'County',sic:'Industry'}
function filter(key,raw) {
  const value=String(raw)
  if(!state[key].includes(value))state[key].push(value)
  state.page=1
  if(route==='industry' || route==='geographic')set('companies')
  else render()
}
function exclude(key,value) {
  state[key]=state[key].filter(item=>item!==value)
  state.page=1;render()
}
function change(key,value) {
  state[key]=value
  state.page=1
  if (key==='range') state.playing=false
  if (key==='date') state.exact=!!value
  persist()
  render()
}
function filterBar() {
  const panel=$('#filters')
  const notice=$('#filter-notice')
  panel.hidden=['company','compare','quality','daily','settings'].includes(route)
  if(panel.hidden) {
    panel.innerHTML=''
    notice.innerHTML=state.date&&['compare','company'].includes(route)?`<div class="filter-tags">As of ${date(state.date)} ${button('latest','Latest','replay')}</div>`:''
    return
  }
  panel.innerHTML=`<div class="filter-prefix">${icon('filter')}Filters</div>`+
    (route==='ranking'?'':select('scope',[['a','A-rated Skilled Worker'],['skilled','All Skilled Worker'],['all','All sponsor routes']],state.scope,'Sponsor route'))+
    Object.entries(filterNames).map(([key,name])=>`<details class="filter-item" data-filter="${key}"><summary class="button">${name}${state[key].length?' · '+state[key].length:''} ${icon('down')}</summary>
      <div class="select-panel"><input type="search" class="field-input" placeholder="Find ${name.toLowerCase()}" aria-label="Find ${name}"><ul></ul>
      <div class="inline-actions">${button('filter-apply','Apply','check','primary')}${button('filter-clear','Clear')}</div></div></details>`).join('')+
    select('range',[[7,'7 days'],[30,'30 days'],[90,'90 days'],[180,'180 days'],[365,'365 days'],[0,'All history']],state.range,'Time range')+
    `<div class="filters-end">${route!=='replay'?`<label class="asof">As of <input class="field-input" aria-label="As of date" type="date" max="${meta.today}" value="${state.date||meta.latest?.published_on||''}" data-field="date"></label>`:''}
      ${button('clear-filters','Reset','replay')}</div>`
  const tags=[]
  for (const key of Object.keys(filterNames)) {
    for (const value of state[key]) tags.push(`<button class="filter-tag" data-omit="${key}" data-item="${esc(value)}">${filterNames[key]} · ${esc(value)} ×</button>`)
  }
  if(state.q) tags.push(`<button class="filter-tag" data-do="clear-query">Search · ${esc(state.q)} ×</button>`)
  if(state.date)tags.push(`<button class="filter-tag" data-do="latest">As of ${date(state.date)} ×</button>`)
  if(state.multi)tags.push('<button class="filter-tag" data-do="primary">Multiple SIC codes ×</button>')
  notice.innerHTML=tags.length?`<div class="filter-tags">${tags.join('')}</div>`:''
  for(const picker of $$('.filter-item')) {
    const key=picker.dataset.filter
    const list=$('ul',picker)
    const search=$('input',picker)
    const checked=new Set(state[key])
    function show() {
      const term=search.value.toLowerCase()
      const values=options[key==='sic'?'industry':key]??[]
      const visible=values.filter(row=>((row.code||'')+' '+row.label).toLowerCase().includes(term)).slice(0,80)
      list.innerHTML=visible.map(row=>{
        const value=row.code??row.place
        return `<li><label><input type="checkbox" value="${esc(value)}" ${checked.has(value)?'checked':''}>${esc((row.code?value+' · ':'')+row.label)} (${fmt(row.population)})</label></li>`
      }).join('')||'<li class="content-pad">No matching groups</li>'
    }
    picker.addEventListener('toggle',async()=>{
      if(!picker.open)return
      $$('.filter-item').forEach(other=>{if(other!==picker)other.open=false})
      const wanted=state.date||'latest'
      if (wanted!==filterDate) {
        list.innerHTML='<li class="content-pad">Loading available groups…</li>'
        try {
          options=await request('options?date='+encodeURIComponent(state.date))
          filterDate=wanted
        } catch (e) { list.innerHTML='<li class="content-pad">'+esc(e.message)+'</li>';return }
      }
      show();search.focus()
    })
    list.addEventListener('change',e=>{if(e.target.checked)checked.add(e.target.value);else checked.delete(e.target.value)})
    search.addEventListener('input',show)
    $('[data-do="filter-apply"]',picker).onclick=()=>change(key,[...checked].slice(0,30))
    $('[data-do="filter-clear"]',picker).onclick=()=>change(key,[])
  }
}
function heading() {
  const [title,description]=modules[route]
  document.title=title+' · UK Employment Radar'
  for (const el of $$('.nav-link')) {
    if(el.dataset.route===route || (['company','compare'].includes(route)&&el.dataset.route==='companies'))el.setAttribute('aria-current','page')
    else el.removeAttribute('aria-current')
  }
  $('#breadcrumb').textContent=title
  $('#page-title').textContent=title
  $('#page-description').textContent=description
  const comparison=state.compare.length?`<a class="button selected" href="#/compare">${icon('compare')} Compare (${state.compare.length})</a>${button('clear-compare','Clear','cross')}`:''
  $('#heading-actions').innerHTML=comparison+
    (['overview','companies','geographic','industry','salary','ranking','sponsorship'].includes(route)?button('export','Export CSV','download'):'')+
    (route==='overview'?`<a class="button primary" href="#/companies">${icon('search')} Explore employers</a>`:'')+
    (['company','compare'].includes(route)?`<a class="button" href="#/companies">Directory</a>`:'')
}
function waitForNext() {
  const items=dates.filter(d=>!state.from||d>=state.from)
  if (items.length<2) {state.playing=false;return}
  const next=items[items.indexOf(state.date)+1]
  if (!next) {state.playing=false;const control=$('[data-do=play]');if(control)control.innerHTML=icon('play')+'Play';return}
  clock=setTimeout(()=>change('date',next),state.speed)
}
async function render(quiet=false) {
  if(!meta)return
  clearTimeout(clock)
  pending?.abort()
  const active=++generation
  pending=new AbortController()
  const signal=pending.signal
  if(route==='replay' && !state.date && dates.length)state.date=dates.at(-1)
  const s=structuredClone(state)
  updatePeriod()
  s.from=state.from
  if(!quiet) {
    heading()
    filterBar()
    if (!s.playing) {
      dispose()
      main.innerHTML='<div class="loading"><i class="spinner"></i><strong>Loading official observations</strong></div>'
    }
  }
  const ctx={s,meta,param,dates,change,set,filter,compareButton,threshold:thresholdControl,hasStar:id=>state.stars.includes(+id),
    get:(path,overrides)=>get(path,overrides,signal),
    page:html=>{
      if (active!==generation) throw new DOMException('View changed','AbortError')
      dispose()
      main.innerHTML=html
      $('#announcer').textContent=modules[route][0]+' loaded'
    }}
  try {
    await modules[route][2](ctx)
    if(active!==generation)return
    if(s.playing&&route==='replay')waitForNext()
    if(route==='quality')clock=setTimeout(()=>render(true),30000)
  } catch (error) {
    if(error.name==='AbortError'||active!==generation)return
    console.error(error)
    main.innerHTML=notice(error.message,'error')+`<div>${button('reload','Retry','replay')}</div>`
  }
}
function flash(message) {
  const element=document.createElement('div')
  element.className='toast';element.setAttribute('role','status');element.textContent=message
  document.body.append(element)
  setTimeout(()=>element.remove(),4800)
}
async function admin(body) {
  operator=$('#admin-key')?.value.trim()||operator
  if (!operator) {
    const entry=prompt('Enter the operator key from the server configuration.')
    if (!entry)return
    operator=entry.trim()
  }
  const result=await request('admin',undefined,body)
  if(Array.isArray(result)) {
    const target=$('#command-result')
    if(target)target.innerHTML=table([['ID','id'],['Operation','command_type'],['Status','command_status'],['Result','outcome']],result)
  } else flash('Queued task #'+result.id+'. Follow progress in System Settings.')
}
async function execute(key,target) {
  switch(key) {
    case 'png':case 'full':case 'zoom-in':case 'zoom-out':return chartAction(key,target)
    case 'clear-query':return change('q','')
    case 'clear-filters': Object.assign(state,{q:'',town:[],county:[],sic:[],date:'',multi:false,watch:false,review:false,type:'',scope:'a',range:90,page:1});return render()
    case 'reload':return render()
    case 'next':state.page++;return render()
    case 'prev':state.page=Math.max(1,state.page-1);return render()
    case 'town':case 'county':return change('dimension',key)
    case 'primary':case 'multi':return change('multi',key==='multi')
    case 'reset-pay':return change('threshold',meta.threshold)
    case 'reset-weights':return change('weights',meta.weights.slice())
    case 'limited-tier':case 'high-tier':return change('tier',key.split('-')[0])
    case 'clear-risk':return change('type','')
    case 'latest':return change('date','')
    case 'search':return change('q',$('[name=q]').value.trim())
    case 'watch-only':state.review=false;return change('watch',!state.watch)
    case 'review-only':state.watch=false;return change('review',!state.review)
    case 'clear-compare':state.compare=[];persist();if(route==='compare')return set('companies');return render()
    case 'play':{
      const items=dates.filter(d=>!state.from||d>=state.from)
      if(items.length<2)return flash('A second validated register is required.')
      state.playing=!state.playing
      if(state.playing&&(!state.date||items.at(-1)===state.date))state.date=items[0]
      return render()
    }
    case 'export':{
      const dataset=({overview:'companies',sponsorship:'changes'})[route]??route
      const url='api/export?'+query({dataset,page:Math.floor((state.page-1)*25/1000)+1,watch:state.watch?1:0,review:state.review?1:0})
      const response=await fetch(url,{headers:{'X-Radar-Viewer':viewer}})
      if(!response.ok)throw new Error('Export failed. Try a smaller selection.')
      const link=URL.createObjectURL(await response.blob())
      saveFile('radar-'+dataset+'-'+(state.date||meta.today)+'.csv',link)
      setTimeout(()=>URL.revokeObjectURL(link),2000)
      return flash('Exported up to 1,000 rows. The original source archives are linked in Data Quality.')
    }
    case 'sync':return admin({command:'sync',task:state.task})
    case 'commands':return admin({command:'status'})
    case 'rollback':if(confirm('Restore the previous validated sponsor snapshot and invalidate the latest release?'))return admin({command:'rollback',confirm:true})
  }
}
document.addEventListener('click',async e=>{
  const el=e.target.closest('button,a')
  if(!e.target.closest('.filter-item')) $$('.filter-item').forEach(p=>{p.open=false})
  if(!el)return
  const d=el.dataset
  try {
    if(el.id==='mobile-menu')return toggleMenu(true)
    if(el.id==='nav-overlay')return toggleMenu(false)
    if(el.id==='theme-toggle') {state.theme=state.theme==='dark'?'light':'dark';persist();theme();return render()}
    if(d.do)return await execute(d.do,el)
    if(d.omit)return exclude(d.omit,d.item)
    if(d.place)return filter(state.dimension,d.place)
    if(d.sic)return filter('sic',d.sic)
    if(d.compare){
      const id=+d.compare
      const selected=state.compare.includes(id)
      if(!selected && state.compare.length>=4)return flash('Choose up to four employers at once.')
      if(selected)state.compare=state.compare.filter(x=>x!==id)
      else state.compare.push(id)
      persist()
      heading()
      if(route==='compare')return render()
      el.outerHTML=compareButton({id})
    }
    if(d.star) {
      const id=+d.star, watch=!state.stars.includes(id)
      await request('watchlist',undefined,{id,watch})
      if(watch)state.stars.push(id)
      else state.stars=state.stars.filter(v=>v!==id)
      persist()
      if (state.watch)return render()
      el.classList.toggle('selected',watch)
      el.setAttribute('aria-pressed',String(watch))
      el.textContent=watch?'★ Watching':'☆ Watch'
    }
    if (d.review && confirm(d.number?'Confirm the selected Companies House entity?':'Mark this identity as reviewed and unlinked?'))
      await admin({command:'review',organisation:+d.review,number:d.number,note:$('#review-note').value})
    if(d.verify)await admin({command:'verify',number:d.verify})
    if(d.route)toggleMenu(false)
  } catch(err) {flash(err.message)}
})
document.addEventListener('submit',e=>{if(e.target.id==='search-form'){e.preventDefault();change('q',$('[name=q]').value.trim())}})
document.addEventListener('change',e=>{
  const key=e.target.dataset.field
  if (!key || e.target.type==='range')return
  if(key==='task'){state.task=e.target.value;return}
  if(key==='date' && route==='replay')state.playing=false
  change(key,['range','speed','reportId'].includes(key)?Number(e.target.value):e.target.value)
})
document.addEventListener('input',e=>{
  const field=e.target.dataset.field
  const weight=e.target.dataset.weight
  if(!['threshold','timeline'].includes(field) && weight===undefined)return
  if (weight!==undefined) {
    state.weights[+weight]=+e.target.value
    $('#weight-'+weight).textContent=e.target.value
    if (!state.weights.some(v=>v>0)) {state.weights[+weight]=1;e.target.value='1';$('#weight-'+weight).textContent='1'}
  } else if(field==='threshold') {
    state.threshold=+e.target.value
    $('#salary-value').textContent=money(state.threshold)
  } else {
    state.date=dates.filter(d=>!state.from||d>=state.from)[+e.target.value]
    state.playing=false
  }
  state.page=1
  persist();clearTimeout(debounce)
  debounce=setTimeout(()=>render(true),260)
})
setInterval(async()=>{
  if (!meta || document.hidden || state.playing) return
  try {
    const [fresh,list]=await Promise.all([request('meta'),request('dates')])
    const changed=meta.latest?.fetched_at!==fresh.latest?.fetched_at || fresh.today!==meta.today || meta.updated!==fresh.updated
    if (!changed)return
    meta=fresh;dates=list.map(r=>r.day);filterDate=''
    $('#sidebar-status').textContent=fmt(dates.length)+' validated '+(dates.length===1?'snapshot':'snapshots')
    if(!state.date && !['settings','company','companies','compare','replay'].includes(route))render(true)
  } catch(e) { flash('Automatic refresh failed. Last observations retained.') }
},120000)
window.addEventListener('hashchange',locationChange)
window.addEventListener('keydown',e=>{if(e.key==='Escape'){toggleMenu(false);$('.expanded')?.classList.remove('expanded')}})
async function init() {
  navigation()
  theme()
  try{
    [meta,dates]=await Promise.all([request('meta'),request('dates')])
    dates=dates.map(row=>row.day)
    state.currencies=meta.currencies?.filter(k=>k!=='XXX')??['GBP','EUR','USD']
    if(!state.currencies.includes('GBP'))state.currencies.unshift('GBP')
    $('#sidebar-status').textContent=fmt(dates.length)+' validated '+(dates.length===1?'snapshot':'snapshots')
    $('#data-pulse span').textContent=meta.latest?'Register · '+date(meta.latest.published_on):'Awaiting official release'
    if (!meta.latest)$('#data-pulse .signal').classList.add('warn')
    locationChange()
  }catch(error){
    main.innerHTML=notice(error.message,'error')+button('restart','Reconnect','replay')
    $('[data-do=restart]').onclick=init
  }
}
init()

