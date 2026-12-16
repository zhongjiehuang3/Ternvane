import { $,esc,fmt,short,known,pct,ratio,date,words,asJson,company,table,card,plot,button,stamp,metrics,metric,grid,notice,empty,pagination,listToPairs,select,external } from './ui.js'
import { bars,donut,series,calendar,draw,noPlot,heat,race,palette,historyMessage } from './charts.js'

const changeTypes={ENTRY:'Entered',REENTRY:'Returned',EXIT:'Absent from register',A_TO_B:'A → B',B_TO_A:'B → A',SKILLED_ADDED:'Skilled Worker added',SKILLED_REMOVED:'Skilled Worker removed',LOCATION_REVIEW:'Possible relocation',ROUTES_CHANGED:'Route change',RATING_CHANGED:'Rating change'}
export const changeName = value => changeTypes[value] ?? words(value)
const rankingRows = rows => rows.map(row=>({...row,label:row.code ?? row.label,value:row.population}))
const byDay = rows => {
  const dates=new Map()
  for (const row of rows) {
    if(!dates.has(row.day)) dates.set(row.day,[])
    dates.get(row.day).push(row)
  }
  return [...dates].map(([day,rows])=>({day,rows}))
}
function changeRows(history,category='event_type') {
  const labels=[...new Set(history.map(row=>row[category]))]
  return [byDay(history).map(day=>({day:day.day,...Object.fromEntries(day.rows.map(row=>[row[category],row.value]))})),
    labels.map(label=>[label,changeName(label),'bar'])]
}

export async function overview(ctx) {
  const {get, page, filter, set, s}=ctx
  const [data, timeline]=await Promise.all([get('overview'),get('timeline')])
  if(!data.available) return page(empty(data.message))
  const {snapshot:snap,matching:m,coverage,changes}=data
  const places=await get('locations',{dimension:'town'})
  const baseline=+snap.first_snapshot===1
  const filtered=!!(s.sic.length+s.town.length+s.county.length+s.q.length)
  const matches=[{label:'Matched',value:m.matched},{label:'Review',value:m.review},{label:'Unmatched',value:m.cohort-m.matched-m.review}]
  const history=grid(plot('stock','Sponsor register history','UK totals by official publication date')+
    plot('movement','Entries and exits','Exits are shown below the axis'))+
    grid(plot('net','Net register change','Change since the previous official file')+plot('cumulative','Cumulative change','Relative to the first snapshot in view'))+
    grid(plot('ratings','Ratings over time','Organisations can hold multiple licence types')+plot('calendar','Change calendar','Number of entries and exits by publication day'))
  page(metrics(
    metric('All sponsors',fmt(snap.roster_count),fmt(snap.rows_count)+' raw register records','companies'),
    metric('Skilled Worker',fmt(snap.skilled_count),ratio(snap.skilled_count,snap.roster_count)+' of all sponsors','users'),
    metric('A-rated Skilled Worker',fmt(snap.a_skilled_count),ratio(snap.a_skilled_count,snap.skilled_count)+' of Skilled Worker sponsors','sponsorship',true),
    metric('Matched organisations',fmt(m.matched),ratio(m.matched,m.cohort)+' of '+fmt(m.cohort)+' selected','link'))+
    `<div class="micro-strip"><span>New <b>${fmt(changes.additions)}</b></span><span>Exits <b>${fmt(changes.exits)}</b></span><span>Rating changes <b>${fmt(changes.rating_changes)}</b></span><span>Legal entities <b>${fmt(m.legal_entities)}</b></span><span>With accounts data <b>${fmt(coverage.financial)}</b></span>${stamp(baseline?'First register snapshot':date(snap.published_on),'accent')}</div>`+
    (filtered?notice('The three national totals and register history cover the UK. Matching, locations and coverage reflect the selected filters.'):'')+
    grid(plot('places','Leading sponsor cities','UKVI town or city · select a bar to filter','large')+
         plot('match','Company identity matching','Selected organisations · Companies House','large'),'wide')+
    grid(plot('coverage','Disclosure coverage','Share of the selected organisations with usable data','short')+
         plot('routes','Sponsorship routes','UK register · a sponsor may appear on multiple routes','short'))+
    (baseline?notice('The first register establishes the baseline. Entry, exit and growth measures will become available after the next validated release.'):'')+
    history+
    `<div class="info">${external(snap.source_url,'Official register CSV')} · Published ${date(snap.published_on)} · Counts use the organisation name, town and county after case and whitespace normalization. Each count represents sponsor entries. Vacancy counts are unknown.</div>`)
  bars('places',places.rows,'population','label',row=>filter('town',row.place),fmt,11)
  donut('match',matches,ratio(m.matched,m.cohort),'match rate',()=>set('companies'))
  const rates=[['Matched',m.matched],['Financial data',coverage.financial],['Employee count',coverage.employees],['Annual pay',coverage.wages]]
  bars('coverage',rates.map(([label,count])=>({label,value:m.cohort?count/m.cohort:null})),'value','label',r=>set(r.label==='Annual pay'?'salary':'quality'),pct)
  bars('routes',listToPairs(snap.route_counts).sort((a,b)=>b.value-a.value),'value','label',()=>set('sponsorship'),fmt,7)
  const jump=row=>set('replay/'+row.day)
  series('stock',timeline,[['population','All sponsors'],['skilled','Skilled Worker'],['a_skilled','A-rated Skilled Worker']],{click:jump,scale:true})
  const points=timeline.map(row=>({...row,removed:known(row.exits)?-row.exits:null,cumulative:row.population-timeline[0].population}))
  series('movement',points,[['additions','Entries','bar'],['removed','Exits','bar',palette()[4]]],{single:true,stack:true,click:jump})
  series('net',timeline,[['net','Net change']],{single:true,click:jump})
  series('cumulative',points,[['cumulative','Change']],{area:true,click:jump})
  const ratings=timeline.map(row=>({day:row.day,...row.rating_counts}))
  const labels=[...new Set(timeline.flatMap(row=>Object.keys(row.rating_counts)))]
  series('ratings',ratings,labels.map(label=>[label,label,'bar']),{stack:true,click:jump})
  calendar('calendar',timeline)
}
export async function sponsorship(ctx) {
  const {get,page,set}=ctx
  const data=await get('sponsorship')
  if(!data.available) return page(empty(data.message))
  const total=label=>data.distribution.filter(x=>x.event_type===label).reduce((sum,x)=>x.value+sum,0)
  const value=type=>data.baseline?'—':fmt(total(type))
  page(metrics(metric('New to register',value('ENTRY'),'First observed appearance','plus'),metric('Absent from register',value('EXIT'),'Reason unknown','minus'),
     metric('A to B',value('A_TO_B'),'Observed rating change','risk'),metric('B to A',value('B_TO_A'),'Observed recovery','sponsorship'))+
    notice('A missing register entry records an observed absence. Its cause is unknown. Tenure starts with the first observation in this database.')+
    grid(plot('currentRating','Current sponsor ratings','UK register · all licence types')+plot('currentRoute','Current routes','UK register · multiple routes possible'))+
    grid(plot('flow','Sponsorship transitions','Observed changes · all licence routes')+plot('tenure','Observed sponsorship duration','Time since first appearance'))+
    grid(plot('change','Daily status changes','By publication date')+plot('heat','Entries and exits by county','Events by county and publication day'))+
    plot('sponsorTimeline','Organisation event timeline','Select an event to open its organisation')+
    card('Change log','Open an organisation for its full sponsor history.',
      table([['Organisation',company],['Date',r=>date(r.event_on)],['Change',r=>esc(changeName(r.event_type))],['Town','town'],['County','county']],data.events,
      data.baseline?historyMessage:'No events found within the selected period.')+pagination(data)))
  bars('currentRating',listToPairs(data.ratings).sort((a,b)=>b.value-a.value),'value','label',()=>set('companies'),fmt,9)
  bars('currentRoute',listToPairs(data.routes).sort((a,b)=>b.value-a.value),'value','label',()=>set('companies'),fmt,9)
  const transitions={ENTRY:['First observed','On register'],REENTRY:['Previously absent','On register'],EXIT:['Listed','Absent'],A_TO_B:['Prior A','Now B'],B_TO_A:['Prior B','Now A'],SKILLED_ADDED:['Other route','Skilled Worker'],SKILLED_REMOVED:['Previously Skilled Worker','Other routes only']}
  const links=data.distribution.filter(r=>transitions[r.event_type]).map(r=>({source:transitions[r.event_type][0],target:transitions[r.event_type][1],value:r.value}))
  draw('flow',{series:[{type:'sankey',left:12,right:135,top:25,bottom:25,nodeGap:14,nodeWidth:12,label:{color:palette()[0]},lineStyle:{color:'gradient',curveness:.5},
    data:[...new Set(links.flatMap(x=>[x.source,x.target]))].map(name=>({name})),links}]},null,links.length>0,historyMessage)
  if(data.baseline) noPlot('tenure',historyMessage)
  else bars('tenure',data.tenure,'value','band',()=>set('companies'))
  const [changes,types]=changeRows(data.history)
  series('change',changes,types,{stack:true,single:true})
  heat('heat',data.geography,'day','label','value',{click:row=>ctx.filter('county',row.place)})
  const names=[...new Set(data.events.map(r=>r.name))].slice(0,8)
  const events=data.events.filter(r=>names.includes(r.name))
  draw('sponsorTimeline',{grid:{containLabel:true,left:20,right:18,top:20,bottom:20},xAxis:{type:'time'},yAxis:{type:'category',data:names,axisLabel:{width:140,overflow:'truncate'}},
    tooltip:{formatter:p=>p.data.name},series:[{type:'scatter',symbolSize:11,data:events.map(row=>({name:row.name+' · '+changeName(row.event_type)+' · '+row.event_on,value:[row.event_on,row.name]}))}]},
    p=>set('company/'+events[p.dataIndex].org_id),events.length>0,historyMessage)
}

function trendPlots(type) {
  return grid(plot('trend',type+' trends','Largest groups by observation date')+plot('race',type+' ranking replay','Use the timeline to animate validated observations'))+
    grid(plot('geoHeat','Population through time','Totals by observation day')+plot('netHeat','Net changes','Register additions less exits'))
}
function trends(rows,click) {
  const frames=byDay(rows)
  const main=frames.at(-1)?.rows.slice(0,5)??[]
  const simplified=frames.map(f=>({day:f.day,...Object.fromEntries(f.rows.map(r=>[r.code,r.population]))}))
  series('trend',simplified,main.map(row=>[row.code,row.label.slice(0,25)]),{scale:true})
  heat('geoHeat',rows,'day','label','population',{history:true,click})
  heat('netHeat',rows.map(row=>({...row,net:known(row.additions)&&known(row.exits)?row.additions-row.exits:null})),'day','label','net',{click})
  race('race',frames.map(f=>({day:f.day,rows:f.rows.map(row=>({...row,value:row.population}))})),click)
}
export async function geographic(ctx) {
  const {get,page,filter,s}=ctx
  const data=await get('geography')
  if(!data.available) return page(empty(data.message))
  const dimension=s.dimension, places=data.rows
  const choose=row=>filter(dimension,row.place??row.code)
  const label=dimension==='county'?'County':'City'
  const knownPlaces=places.filter(p=>p.place!=='unknown')
  const detail=places.map(r=>({...r,rate:r.population?r.financial/r.population:null}))
  page(`<div class="control-panel">${button('town','Town / City','geographic',dimension==='town'?'selected':'')}${button('county','County','geographic',dimension==='county'?'selected':'')}<span class="duration-label">Home Office · ${date(data.snapshotOn)}</span></div>`+
    grid(plot('locations',label+' ranking','Official location fields · click to filter','large')+plot('localCoverage','Financial coverage','Share of local organisations with financial disclosures','large'))+
    ctx.threshold()+
    grid(plot('above','Above the selected wage reference','Organisations with comparable GBP disclosure')+plot('geoEvents','Local entries and exits','All licence routes in each location · latest release'))+
    trendsMarkup()+
    card(label+' breakdown','Missing locations stay in the Unknown group. Select a location to narrow the analysis.',
      table([[label,r=>`<button class="text-button" data-place="${esc(r.place)}">${esc(r.label)}</button>`],
        ['Organisations',r=>fmt(r.population),true],['Legal entities',r=>fmt(r.legal_entities),true],['Matched',r=>ratio(r.matched,r.population),true],
        ['Financial data',r=>ratio(r.financial,r.population),true],['Over threshold',r=>fmt(r.high),true],['Entries',r=>fmt(r.additions),true],['Exits',r=>fmt(r.exits),true]],places.slice(0,60))))
  function trendsMarkup(){return trendPlots(label)}
  bars('locations',knownPlaces,'population','label',choose)
  bars('localCoverage',detail.filter(p=>p.place!=='unknown'),'rate','label',choose,pct)
  bars('above',detail.filter(r=>r.high>0).sort((a,b)=>b.high-a.high),'high','label',choose)
  series('geoEvents',knownPlaces.slice(0,8),[['additions','Added','bar'],['exits','Exited','bar',palette()[4]]],{single:true,label:'label',click:choose})
  trends(data.series,choose)
}

export async function industry(ctx) {
  const {page,get,filter,s}=ctx
  const data=await get('industry')
  if(!data.available) return page(empty(data.message))
  const rows=data.rows
  const choose=row=>filter('sic',row.code)
  const sectors=new Map()
  for (const row of rows) {
    const code=row.code==='Unknown'?'Unknown':row.code.slice(0,2)
    if (!sectors.has(code)) sectors.set(code,{name:code,children:[],value:0})
    const sector=sectors.get(code)
    sector.value+=row.population
    sector.children.push({name:row.code+' · '+row.label,value:row.population,code:row.code})
  }
  const groups=[...sectors.values()].sort((a,b)=>b.value-a.value)
  page(`<div class="control-panel">${button('primary','Primary SIC',null,!s.multi?'selected':'')}${button('multi','All disclosed SIC codes',null,s.multi?'selected':'')}${stamp(s.multi?'Multiple membership · totals overlap':'One industry per organisation')}</div>`+
    grid(plot('tree','Sponsor population by industry','Click a SIC tile to filter · scroll to zoom','large')+plot('sun','SIC hierarchy','Two-digit division and five-digit code','large'),'wide')+
    ctx.threshold()+
    grid(plot('sectorPay','Above the wage threshold','Disclosed organisations by industry')+plot('industryStaff','Employee size by industry','Disclosed headcount in the leading industries'))+
    grid(plot('cross','Industry and county','Sponsor count · highest populated intersections')+plot('industryGrowth','Annual revenue change','Median comparable annual growth by industry'))+
    trendPlots('Industry')+
    card('Industry breakdown',fmt(rows.length)+' industry groups including unknown classifications',
      table([['SIC',r=>`<button class="text-button" data-sic="${esc(r.code)}">${esc(r.code)}</button>`],['Industry','label'],
        ['Sponsors',r=>fmt(r.population),true],['Net change',r=>known(r.exits)&&known(r.additions)?fmt(r.additions-r.exits):'—',true],
        ['Growth rate',r=>pct(r.growth_rate),true],['Median wage',r=>known(r.median_wage)?'£'+fmt(Math.round(r.median_wage)):'—',true],['Over threshold',r=>fmt(r.high),true]],rows)))
  const pick=p=>{if(p.data?.code)choose(p.data)}
  draw('tree',{tooltip:{formatter:p=>p.name+'\n'+fmt(p.value)+' organisations'},series:[{type:'treemap',breadcrumb:{show:false},nodeClick:false,roam:true,
    top:9,bottom:13,left:13,right:13,visibleMin:70,label:{show:true,fontWeight:600,fontSize:11,formatter:p=>p.name.slice(0,28)+'\n'+fmt(p.value)},
    levels:[{itemStyle:{gapWidth:3}},{itemStyle:{gapWidth:1,borderWidth:1},colorSaturation:[.42,.78]},{colorSaturation:[.38,.75]}],data:groups}]},pick,rows.length>0)
  draw('sun',{series:[{type:'sunburst',radius:['13%','91%'],nodeClick:false,sort:'desc',label:{minAngle:12,formatter:p=>p.data.code??p.name,fontSize:9},data:groups}]},pick,rows.length>0)
  heat('cross',data.cross,'label','code','population',{click:choose})
  const headcounts=rows.slice(0,12).flatMap(r=>Object.entries(r.employee_bands??{}).map(([band,value])=>({band,value,code:r.code})))
  heat('industryStaff',headcounts,'band','code','value',{click:choose})
  bars('sectorPay',rows.filter(r=>r.high>0).sort((a,b)=>b.high-a.high),'high','label',choose)
  bars('industryGrowth',rows.filter(r=>known(r.revenue_growth)).sort((a,b)=>b.revenue_growth-a.revenue_growth),'revenue_growth','label',choose,pct)
  trends(data.series,choose)
}
export async function replay(ctx) {
  const {s,get,page,dates}=ctx
  const available=dates.filter(d=>(!s.from||d>=s.from))
  const day=s.date||available.at(-1)
  const position=available.indexOf(day)
  const compare=s.compareDay && s.compareDay!==day?s.compareDay:''
  const controls=`<div class="control-panel"><label>Observation <input type="date" class="field-input" value="${esc(day)}" data-field="date"></label>
    ${button('play',s.playing?'Pause':'Play',s.playing?'pause':'play')}
    <input class="threshold" aria-label="Replay timeline" type="range" min="0" max="${Math.max(0,available.length-1)}" step="1" value="${Math.max(0,position)}" data-field="timeline" ${available.length<2?'disabled':''}>
    ${select('speed',[[2400,'0.5×'],[1200,'1×'],[600,'2×'],[300,'4×']],s.speed,'Playback speed')}
    <label>Compare ${select('compareDay',[['','Choose date'],...dates.filter(d=>d!==day).map(d=>[d,date(d)])],compare,'Comparison date')}</label></div>`
  if (position<0) return page(controls+empty('No validated register publication exists on this date.'))
  const data=await get('replay',{date:day,exact:1})
  if(!data.available) return page(controls+empty(data.message))
  const other=compare?await get('replay',{date:compare,exact:1}):null
  const values=data.overview.snapshot
  const change=key=>other?.available?fmt(values[key]-other.overview.snapshot[key])+' vs '+date(compare):date(day)
  page(controls+metrics(metric('All sponsors',fmt(values.roster_count),change('roster_count'),'companies'),metric('Skilled Worker',fmt(values.skilled_count),change('skilled_count'),'users'),
      metric('A-rated Skilled Worker',fmt(values.a_skilled_count),change('a_skilled_count'),'sponsorship',true),metric('Matched',fmt(data.overview.matching.matched),'Within filters','link'))+
    (available.length<2?notice('One official register snapshot is available. Playback will activate with the next validated publication.'):'')+
    grid(plot('raceG','Location ranking',date(day))+plot('raceI','Industry ranking',date(day)))+
    grid(plot('raceE','Employer research scores','High coverage · '+date(day))+plot('vs','Publication comparison','Select another historical date to compare'))+
    card('Employer status',date(day),table([['Organisation',company],['Company no.','company_number'],['Industry','industry'],['Coverage',r=>pct(r.coverage),true],['Score',r=>fmt(r.score),true]],data.leaders)))
  bars('raceG',data.places,'population','label',r=>ctx.filter(s.dimension,r.place))
  bars('raceI',data.industries,'population','label',r=>ctx.filter('sic',r.code))
  bars('raceE',data.leaders,'score','name',r=>ctx.set('company/'+r.id))
  if(other?.available) series('vs',[other.overview.snapshot,values].map(r=>({...r,day:r.published_on})),[['roster_count','All','bar'],['skilled_count','Skilled Worker','bar'],['a_skilled_count','A rated','bar']])
  else noPlot('vs','Choose a second publication date to compare.')
}

