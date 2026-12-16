import { esc,fmt,known,money,pct,ratio,date,time,words,asJson,company,table,card,plot,button,stamp,metrics,metric,grid,notice,empty,select,fields,external } from './ui.js'
import { bars,series,heat,draw,historyMessage } from './charts.js'
import { modelNotes,wageNotes } from './analysis.js'
import { changeName } from './market.js'

const status = source => {
  const value=source.last_status??source.status
  return stamp(value?words(value):'No check recorded',value==='FAILED'||value==='REJECTED'?'warn':value?'accent':'')
}
const bytes=value=>known(value)?fmt(value/1048576)+' MiB':'—'
export async function quality(ctx) {
  const {get,page}=ctx
  const data=await get('quality')
  const {sources,runs,files,quality,coverage,snapshotCount,failedRuns}=data
  const counts=coverage?.matching??{}, usable=coverage?.coverage??{}, snapshot=coverage?.snapshot??{}
  const gaps=asJson(data.gaps,[])
  const working=runs.filter(r=>r.status==='RUNNING')
  const failure=sources.filter(r=>r.last_status==='FAILED')
  const last=runs.filter(r=>r.finished_at)
  const unmatched=known(counts.cohort)?counts.cohort-counts.matched:null
  page(metrics(metric('Register snapshots',fmt(snapshotCount),date(snapshot.published_on)+' latest valid release','quality',true),
      metric('Raw source files',fmt(data.stats.files),bytes(data.stats.bytes)+' retained','daily'),
      metric('Unlinked organisations',fmt(unmatched),fmt(counts.conflicting)+' identity conflicts','users'),
      metric('Failed runs',fmt(failedRuns),failure.length?failure.length+' source errors':'All tracked sources checked below','risk'))+
    (failure.length?notice(failure.map(r=>r.title+' · '+r.last_detail).join(' / '),'warning'):'')+
    (gaps.length?notice('Dates flagged during the daily archive scan · '+gaps.join(', ')+'. Official publication days may vary.','warning'):'')+
    (working.length?card('Processing now','Refreshes automatically while open',working.map(r=>`<div class="content-pad">${esc(r.stage)} · ${fmt(r.records_count)} rows
      <progress aria-label="Download progress" ${r.bytes_total?`value="${r.bytes_done}" max="${r.bytes_total}"`:''}></progress>${bytes(r.bytes_done)} / ${bytes(r.bytes_total)}</div>`).join('')):'')+
    card('Official sources','Publication frequency and system checks are separate. Times use Europe/London.',
      table([['Source',r=>external(r.url,r.title)],['Last check',r=>time(r.checked_at)],['Result',status],['Released',r=>date(r.published_on)],
        ['Last successful check',r=>time(r.last_success)],['Size',r=>bytes(r.file_bytes)],['Rows',r=>fmt(r.records_count),true]],sources))+
    grid(plot('funnel','Legal identity matching','A-rated Skilled Worker organisations and distinct matched legal entities')+
      plot('fieldCoverage','Source field coverage','Known fields by observation date'))+
    grid(plot('process','Synchronization timeline','Check completion and failures by task')+plot('runtime','Last processing duration','Seconds by completed task'))+
    grid(plot('success','Historical check success','Proportion of completed runs without errors')+
      plot('complete','Data completeness','Coverage by analytical observation date'))+
    plot('issues','Observed data issues','Separate counts · one record can have multiple issues','short')+
    card('Check history','No new version, unchanged content and failures are reported separately.',table([['Task','source_id'],['Started',r=>time(r.started_at)],['Status',status],['Rows',r=>fmt(r.records_count),true],['Detail','detail']],runs.slice(0,40)))+
    card('Source catalogue and rights','The worker retains the latest processed release of each product. Earlier file identifiers, checksums, facts and analytical history remain in the database.',sources.map(r=>`<div class="source-row"><div>${external(r.url,r.title)}<p>${esc(r.cadence)}</p></div><div>${external(r.licence_url,r.licence)}</div></div>`).join(''))+
    card('Source file history','Earlier official links may expire. The checksum identifies the file used at import.',
      table([['Attachment',r=>external(r.url,r.version_key)],['Status',status],['Raw file',r=>r.retained?'Retained':'Removed'],['Acquired',r=>time(r.fetched_at)],['Published','published_on'],['Size',r=>bytes(r.file_bytes)],['SHA-256',r=>`<code>${esc(r.sha256)}</code>`],['Notes','detail']],files))+
    notice('Raw files are official records. Matching rates and ratios are calculated. Candidate confidence and research scores are heuristic. Unknown means insufficient evidence. Reports more than three years old are excluded from current wage references.'))
  const funnel=[['A-rated Skilled Worker',counts.cohort],['Matched entries',counts.matched],['Unique legal entities',counts.legal_entities]]
  draw('funnel',{series:[{type:'funnel',left:'4%',width:'60%',top:15,bottom:16,gap:5,minSize:'15%',maxSize:'98%',sort:'none',
    label:{position:'inside',fontSize:11,color:'#081925',formatter:p=>p.name+'\n'+fmt(p.value)},itemStyle:{borderWidth:0},
    data:funnel.map(([name,value])=>({name,value}))}]},()=>ctx.set('companies'),!!counts.cohort)
  const records=quality.filter(row=>row.metric_key!=='history.snapshots')
  heat('fieldCoverage',records,'measured_on','metric_key','value_number',{format:pct,rotate:0})
  const timeRows=new Map()
  for(const row of records) {
    if(!timeRows.has(row.measured_on))timeRows.set(row.measured_on,{day:row.measured_on})
    timeRows.get(row.measured_on)[row.metric_key]=row.value_number
  }
  series('complete',[...timeRows.values()],[['identity.matched','Matched'],['accounts.employees','Employees'],['accounts.financial','Financial'],['accounts.wages','Wages']],{format:pct,pretty:pct})
  const success=new Map()
  for (const row of data.historical) {
    const point=success.get(row.day)??{day:row.day,tasks:0,failures:0}
    point.tasks+=row.total
    point.failures+=row.failures
    point.rate=(point.tasks-point.failures)/point.tasks
    success.set(row.day,point)
  }
  series('success',[...success.values()],[['rate','Success rate']],{format:pct,pretty:pct,min:0,max:1})
  const durations=last.map(r=>({label:r.source_id,value:(new Date(r.finished_at)-new Date(r.started_at))/1000}))
  bars('runtime',[...new Map(durations.reverse().map(r=>[r.label,r])).values()])
  const names=[...new Set(runs.map(r=>r.source_id))]
  draw('process',{grid:{top:8,left:18,right:25,bottom:18,containLabel:true},xAxis:{type:'time'},yAxis:{type:'category',data:names,axisLabel:{fontSize:10}},
    tooltip:{formatter:p=>p.name},series:[{type:'scatter',symbolSize:12,data:runs.map(r=>({value:[r.started_at,r.source_id],name:r.source_id+' · '+words(r.status)+'\n'+time(r.started_at),
      itemStyle:{color:r.status==='FAILED'?'#fb8e9b':r.status==='RUNNING'?'#edbd78':'#49c5af'}}))}]},null,runs.length>0)
  bars('issues',[['Missing county',snapshot.missing_fields?.county],['No legal match',unmatched],['Review candidates',counts.review],['Duplicate route entries',snapshot.missing_fields?.duplicateRouteRecords],['Conflicts',counts.conflicting],['Failed runs',failedRuns],['Missing town',snapshot.missing_fields?.town]].map(([label,value])=>({label,value})))
}
function linked(route,title,body) {
  return card(title,'',`<div class="report-body">${body}<a class="data-link" href="#/${route}">Explore ${esc(title.toLowerCase())} →</a></div>`)
}
const reportList=(items,render,message)=>items?.length?`<ul>${items.map(row=>`<li>${render(row)}</li>`).join('')}</ul>`:`<p>${esc(message)}</p>`
function datedReport(r) {
  const market=r.overview?.snapshot
  const changes=r.overview?.changes
  const counts=r.overview?.matching
  const trends=rows=>reportList(rows,row=>esc(row.label)+' · '+fmt(row.additions)+' in / '+fmt(row.exits)+' out','No reported movement for this observation.')
  return `<div class="report-date">${date(r.day)} · Register release ${date(market?.published_on)}</div>`+
    (market?metrics(metric('All sponsors',fmt(market.roster_count),'Latest validated release','companies'),metric('A-rated Skilled Worker',fmt(market.a_skilled_count),'Register cohort','sponsorship',true),
      metric('Legal matches',fmt(counts.matched),ratio(counts.matched,counts.cohort)+' matched','link'),metric('Over £54,700',fmt(r.highAtDefaultThreshold),'Prior observation '+fmt(r.previousHighAtDefaultThreshold),'salary')):notice('No validated sponsor file available for this report.','warning'))+
    (r.calculationStatus==='NO_DATA'?notice('Daily calculations were unavailable at publication. See Data Quality for run details.','warning'):'')+
    grid(linked('overview','National market',`<p>${fmt(market?.skilled_count)} Skilled Worker organisations · ${fmt(market?.rows_count)} official records.</p>`)+
      linked('sponsorship','Sponsor status',r.sponsorRelease&&known(changes?.additions)?
        `<p>${fmt(changes.additions)} entries, ${fmt(changes.exits)} exits and ${fmt(changes.rating_changes)} rating changes.</p>`:
        '<p>No comparable register change is available for this report day.</p>'))+
    grid(linked('industry','Industry changes',trends(r.industry))+linked('geographic','Local changes',trends(r.geography)))+
    grid(linked('financial','New accounts',reportList(r.accounts,row=>company(row)+' · period ending '+date(row.period_end),'No newly published matched accounts were observed for this day.'))+
      linked('salary','New wage observations',reportList(r.salary,row=>company(row)+' · '+date(row.period_end)+' · '+money(row.average_wage)+(known(row.wage_change)?' · change '+money(row.wage_change):''),'No new annual wage observations for this date.')))+
    grid(linked('ranking','Research priorities',reportList(r.priorities,row=>company(row)+' · '+esc(row.tier)+' · #'+fmt(row.rank_value)+(row.prior_rank?' from #'+fmt(row.prior_rank):''),'No employers meet the rating conditions.'))+
      linked('risks','New risk observations',reportList(r.newRisks,row=>esc(words(row.risk_type))+' · '+fmt(row.value),'No newly recorded signals.')))+
    linked('quality','Source checks',table([['Source','source_id'],['Check',row=>time(row.started_at)],['Result',status],['Detail','detail']],r.sources))
}
export async function daily(ctx) {
  const {get,page,s}=ctx
  const data=await get('reports',{date:s.reportDay||''})
  if (!data.available) return page(empty('The worker has not published a report for this date.'))
  const other=s.reportCompare && s.reportCompare!==data.report.day?await get('reports',{date:s.reportCompare}):null
  const options=data.history.map(r=>[r.day,date(r.day)])
  page(`<div class="control-panel"><label>Report ${select('reportDay',options,data.report.day)}</label><label>Compare ${select('reportCompare',[['','Choose another day'],...options.filter(pair=>pair[0]!==data.report.day)],s.reportCompare)}</label>${stamp('Revision '+data.revision+' · '+time(data.generatedAt))}</div>`+
    plot('reportChart','Register and wage observations','Latest validated publication and daily research count','short')+
    datedReport(data.report)+(other?.available?datedReport(other.report):''))
  const rows=[data.report,other?.report].filter(Boolean).map(r=>({day:r.day,total:r.overview?.snapshot?.roster_count,matched:r.overview?.matching?.matched,above:r.highAtDefaultThreshold}))
  series('reportChart',rows,[['total','All sponsors','bar'],['matched','Matched','bar'],['above','Above threshold','bar']],{single:true,click:row=>ctx.change('reportDay',row.day)})
}
export async function settings(ctx) {
  const {page,meta}=ctx
  page(card('Local and server operation','The server uses the configured regional clock.',fields({'Application node':meta.node,'Storage engine':meta.database,'Time zone':meta.zone,
    'Calculation version':meta.chartVersion,'Scoring version':meta.model,'Default salary threshold':money(meta.threshold)}))+
    grid(card('Daily schedule','The worker checks for actual new releases and recovers missed daily slots.',
      table([['Task',row=>esc(words(row[0]))],['London time',row=>esc(row[1])]],Object.entries(meta.schedule)))+
      card('Manual operations','Administrative commands run in the background on the synchronization worker.',
        `<div class="admin-controls"><label>Operator key <input class="field-input" id="admin-key" type="password" autocomplete="off"></label>
          ${select('task',[['all','All stages'],...Object.keys(meta.schedule).map(key=>[key,words(key)])],ctx.s.task,'Sync task')}
          <div class="inline-actions">${button('sync','Queue sync','replay','primary')}${button('commands','Task status','clock')}</div>
          ${button('rollback','Restore prior register','replay','danger')}
          <div id="command-result" role="status">${meta.adminConfigured?'':'Set the administrator token in the private configuration to enable commands.'}</div></div>`))+
    card('How the indicators are calculated','The salary threshold and dimension weights are browser preferences.',
      `<div class="method"><p>${esc(wageNotes)}</p><p>${esc(modelNotes)}</p>
       <p>Annual periods span 350–380 days. Wage references require GBP wages, a positive average headcount with consistent units and the same reporting context. Pension, employer contributions and total staff costs are kept separate.</p>
       <p>Salary uses a bounded curve centred on the selected threshold. Growth averages available revenue, profit, staff and wage changes. Stability considers net assets, net profit, changes in cash and liabilities. Size uses logarithmic staff counts. Sponsorship history needs at least 30 observed days.</p>
       <p>Raw records use the original Home Office and Companies House files. A sponsor entry is keyed by normalized name, town and county. Names alone cannot establish a fuzzy match. Unmatched entries stay in the market.</p>
       <a href="#/quality" class="data-link">Source files, coverage and checks →</a></div>`))
}

