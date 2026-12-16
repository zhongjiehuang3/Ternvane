import { $,esc,fmt,short,money,known,pct,ratio,date,words,asJson,company,table,card,plot,button,stamp,metrics,metric,grid,notice,empty,pagination,select,fields,external } from './ui.js'
import { bars,series,draw,noPlot,radar,heat,palette } from './charts.js'
import { changeName } from './market.js'
import { wageNotes,modelNotes } from './analysis.js'

const ids = ['salary','growth','stability','size','sponsorship']
const numeric = ['revenue','gross_profit','operating_profit','pre_tax_profit','net_profit','assets','fixed_assets','current_assets','cash','liabilities',
 'current_liabilities','noncurrent_liabilities','net_assets','equity','employees','wages','pension','social_security','staff_costs','average_wage']
const status = roster=>!roster?'Absent from register':roster.a_worker?'A-rated Skilled Worker':roster.skilled_worker?'Skilled Worker':'Other sponsor route'
export const search = s=>`<form class="control-panel" id="search-form"><div class="company-search"><input type="search" aria-label="Employer name or registration number" class="field-input" name="q" value="${esc(s.q)}" placeholder="Search by employer or company number" maxlength="160"></div>${button('search','Search','search','primary')}${button('watch-only','Watchlist','star',s.watch?'selected':'')}${button('review-only','Needs review','sponsorship',s.review?'selected':'')}</form>`
const watch=(ctx,id)=>`<button type="button" class="button ${ctx.hasStar(id)?'selected':''}" data-star="${id}" aria-label="${ctx.hasStar(id)?'Unwatch':'Watch'} company" aria-pressed="${ctx.hasStar(id)}">${ctx.hasStar(id)?'★ Watching':'☆ Watch'}</button>`

export async function companies(ctx) {
  const {s,get,page}=ctx
  const data=await get('companies',{watch:s.watch?1:0,review:s.review?1:0})
  if(!data.available) return page(search(s)+empty(data.message))
  page(search(s)+card('Employer directory','All selected sponsors, including organisations without a company number.',
    table([['Organisation',company],['Town',r=>esc(r.town||'Unknown')],['Number',r=>esc(r.company_number||'—')],
      ['SIC',r=>esc(r.sic||'Unknown')],['Match',r=>stamp(words(r.match_method),r.company_number?'accent':'')],
      ['Sponsor status',r=>esc(status(r))],['Watch',r=>watch(ctx,r.id)],['Compare',ctx.compareButton]],data.rows,
      s.watch?'Your watchlist has no matching organisations. Use Watch beside a company to follow it.':'No matching organisations in the current filters.')+pagination(data))+
    plot('companyMatches','Match evidence on this page','Select a bar to view the corresponding employer','short'))
  bars('companyMatches',data.rows.filter(row=>known(row.confidence)),'confidence','name',row=>ctx.set('company/'+row.id),pct)
}
function latest(data) {
  return data.accounts.find(r=>r.reporting_role==='PRIMARY')??data.accounts[0]
}
function timeline(data,account) {
  if(!account) return []
  const seen=new Set()
  return data.accounts.filter(row=>{
    if(row.scope!==account.scope || row.currency!==account.currency || seen.has(row.period_end)) return false
    if(row.scope==='UNCLASSIFIED' && account.document_sha!==row.document_sha) return false
    seen.add(row.period_end)
    return true
  }).reverse().map(row=>({...row,day:row.period_end}))
}
function comparablePeriod(report,rows) {
  if (!report || report.currency==='XXX') return null
  const annual=r=>{
    const n=(Date.parse(r.period_end)-Date.parse(r.period_start))/86400000+1
    return n>=350 && n<=380
  }
  if(!annual(report))return null
  return rows.findLast(r=>{
    const gap=(Date.parse(report.period_start)-Date.parse(r.period_end))/86400000
    return gap>=1 && gap<=35 && annual(r)
  })
}
function currentScore(data) {
  return data.sponsor?.a_worker && data.match?.company_number && data.scores[0]?.observed_on===data.scoreDate?data.scores[0]:null
}
function reviewPanel(ctx,details) {
  if(!ctx.meta.adminConfigured) return ''
  const options=asJson(details.match?.candidates,[])
  const id=details.organisation.id
  return card('Identity review','Manual decisions require the operator key. Fuzzy and ambiguous candidates remain unlinked until review.',
    table([['Name','name'],['Locality','locality'],['Number','number'],['Evidence',r=>esc(words(r.method))],['Confidence',r=>pct(r.confidence),true],
       ['Review',r=>`<button class="button" data-review="${id}" data-number="${esc(r.number)}">Confirm match</button>`]],options,'No candidate supplied by the latest matching run.')+
    `<div class="control-panel"><input class="field-input" id="review-note" placeholder="Review evidence" maxlength="600" aria-label="Review evidence">
    <button class="button" data-review="${id}" data-number="">Reject match</button>
    ${details.match?.company_number?`<button class="button" data-verify="${esc(details.match.company_number)}">Check Companies House API</button>`:''}</div>`)
}
function reportList(reports) {
  return table([['Period',r=>esc((r.period_start||'Unknown')+' – '+r.period_end)],['Scope',r=>esc(words(r.scope))],['Currency','currency'],
    ['Role',r=>esc(words(r.reporting_role))],['Registered',r=>esc(r.filed_on??(r.filing_from?r.filing_from+' – '+r.filing_to:'Unknown'))],
    ['Published','available_on'],['Source',r=>external(r.source_url,'Official ZIP')],
    ['Filing detail',r=>`<details class="disclosure"><summary>Inspect</summary><div class="hash">${esc(r.archive_member)}<br>${esc(r.document_sha)}</div>
      ${Object.entries(asJson(r.provenance)).map(([k,v])=>`<div>${esc(words(k))} · ${fmt(r[k])} · ${esc(v.tag)} / ${esc(v.context)}${v.conflictingDuplicates?' · conflict':''}</div>`).join('')}</details>`]],reports,'No supported financial disclosure has been linked.')
}
export async function profile(ctx) {
  const {page,get,param,s}=ctx
  const data=await get('company/'+param)
  if(!data.available) return page(empty(data.message))
  const o=data.organisation, p=data.profile, m=data.match
  const report=data.accounts.find(r=>r.report_id===s.reportId)??latest(data)
  const history=timeline(data,report)
  const score=currentScore(data)
  const scoreData=asJson(score?.payload)
  const events=[...data.events,...data.identityEvents,...data.risks.map(r=>({...r,event_on:r.opened_on,event_type:r.risk_type}))]
    .sort((a,b)=>b.event_on.localeCompare(a.event_on))
  const peers=asJson(data.peers?.payload)
  const prior=comparablePeriod(report,history)
  const facts=report?numeric.map(key=>({key,value:report[key],prior:prior?.[key]})):[]
  const source=report?report.currency+' · '+words(report.scope)+' · '+date(report.period_end):'Awaiting a linked filing'
  const title=`<section class="card"><div class="detail-header"><div><h2>${esc(o.name)}</h2><div class="legend-inline">${stamp(status(data.sponsor),data.sponsor?.a_worker?'accent':'')}${stamp(m?.company_number||'No legal match')}${stamp(words(m?.method))}</div></div>
     <div class="inline-actions">${watch(ctx,o.id)}${ctx.compareButton(o)}</div></div>
     ${fields({'Register town':o.town,'County':o.county,'First observed':date(o.first_seen),'Registered name':p?.company_name,'Company status':p?.company_status,'Company category':p?.category,
     'Incorporated':date(p?.incorporated_on),'Dissolved':date(p?.dissolved_on),'Registered address':Object.values(asJson(p?.address_json)).join(', '),
     'Industry codes':Object.entries(asJson(p?.sic_json)).map(([k,v])=>k+' · '+v).join(' / '),'Accounts category':p?.accounts_category,'Last accounts':date(p?.accounts_made_up),
     'Next accounts due':date(p?.accounts_due),'Confirmation statement':date(p?.confirmation_made_up),'Next statement due':date(p?.confirmation_due),
     'Match confidence':pct(m?.confidence),'Profile release':date(p?.published_on),'Former names':asJson(p?.previous_names,[]).map(r=>r.name).join(' / ')})}</section>`
  page(title+metrics(metric('Annual reference',money(report?.average_wage),'Comparable GBP wages','salary',true),
    metric('Average staff',fmt(report?.employees),'Selected report period','users'),
    metric('Default score',score?fmt(score.score):'Unrated',score?score.tier:'Insufficient evidence','ranking'),
    metric('Active signals',fmt(data.risks.filter(r=>!r.closed_on).length),'As of '+date(data.asOf),'risk'))+
    (report?`<div class="control-panel"><label>Financial statement ${select('reportId',data.accounts.map(r=>[r.report_id,r.period_end+' · '+r.currency+' · '+words(r.scope)+' · '+words(r.reporting_role)]),report.report_id)}</label></div>`:'')+
    grid(plot('history','Reported financial performance',source)+plot('salaryHistory','Annual wage reference','Comparable disclosed annual periods'))+
    grid(plot('staffHistory','Average employee count','Financial reporting period')+plot('profileRadar','Reference score','Disclosed dimensions · default model'))+
    grid(plot('companyEvents','Observed events','Sponsor changes, identity reviews and risk signals')+plot('peer','Industry comparison',p?.sic_title||'Primary SIC unavailable'))+
    grid(plot('ranks','Ranking history','Within the original coverage tier')+
      card('Score evidence',score?date(score.observed_on):'No rating',
       (score?table([['Dimension',r=>esc(words(r))],['Score',r=>fmt(scoreData.dimensions?.[r]),true],['Effective weight',r=>pct(scoreData.effectiveWeights?.[r]),true]],ids):empty('Unrated · insufficient data or inactive eligibility.'))))+
    card('Financial facts',source,table([['Measure',r=>esc(words(r.key))],['Selected',r=>fmt(r.value),true],['Prior period',r=>fmt(r.prior),true],
      ['Absolute change',r=>known(r.value)&&known(r.prior)?fmt(r.value-r.prior):'—',true]],facts,'No linked financial facts.'))+
    notice(wageNotes)+card('Sponsorship history','Date intervals use an exclusive end date.',table([['Licence rating','rating'],['Route','route_name'],['Observed from','start_on'],['Until',r=>esc(r.end_on||'Latest observation')]],data.routes))+
    card('Event evidence','Official status changes and computed public-record signals.',table([['Day','event_on'],['Event',r=>esc(changeName(r.event_type))],['Evidence',r=>esc(r.evidence_json??r.text_after??r.after_json??r.before_json??'—')]],events))+
    card('Accounts archive','Registration windows are shown when the exact filing day is unknown.',reportList(data.accounts))+
    card('Sources and matching',m?.match_version||'No verified company match',`<div class="content-pad">${external(data.registerSource?.url,'Sponsor register')} · ${external(p?.source_url,'Basic company data')} · Last updated ${date(data.registerSource?.published_on)}${data.apiVerification?.map(r=>`<details class="disclosure"><summary>API check ${esc(r.stored_at)}</summary><div class="hash">${esc(r.payload)}</div></details>`).join('')??''}</div>`)+reviewPanel(ctx,data))
  series('history',history,[['revenue','Revenue'],['net_profit','Net profit'],['net_assets','Net assets'],['cash','Cash']])
  series('staffHistory',history,[['employees','Employees']],{type:'bar'})
  series('salaryHistory',history,[['average_wage','Reference']],{pretty:money})
  radar('profileRadar',score?[scoreData]:[],ids)
  series('ranks',data.scores.filter(r=>r.tier===score?.tier).reverse().map(r=>({...r,day:r.observed_on})),[['rank_position','Position']],{inverse:true,min:1})
  const timelineEvents=events.slice(0,35)
  const eventNames=[...new Set(timelineEvents.map(e=>changeName(e.event_type)))]
  draw('companyEvents',{grid:{left:16,right:24,top:18,bottom:11,containLabel:true},xAxis:{type:'category',data:[...new Set(timelineEvents.map(e=>e.event_on))].reverse()},
    yAxis:{type:'category',data:eventNames,axisLabel:{width:135,overflow:'truncate'}},
    series:[{type:'scatter',symbolSize:13,data:timelineEvents.map(row=>({name:changeName(row.event_type),value:[row.event_on,changeName(row.event_type)]}))}]},null,events.length>0)
  if (data.peers && peers.salary && known(report?.average_wage) && known(peers.median_wage)) {
    bars('peer',[{label:o.name,value:report.average_wage},{label:'Industry median',value:peers.median_wage}],'value','label',null,money)
  } else noPlot('peer','A disclosed company reference and an industry median are required.')
}

export async function comparison(ctx) {
  const {page,get,s}=ctx
  if (s.compare.length<2) return page(empty('Select two to four employers in Company Explorer.','Choose employers to compare'))
  const items=[]
  for (const id of s.compare) {
    const data=await get('company/'+id)
    if (!data.available) continue
    const r=data.accounts.find(item=>item.currency===s.currency&&item.scope===s.compareScope&&item.reporting_role==='PRIMARY')??latest(data)
    items.push({id,name:data.organisation.name,sponsor:status(data.sponsor),industry:data.profile?.sic_title,number:data.match?.company_number,score:currentScore(data),...r,id})
  }
  const eligible=items.filter(r=>r.currency===s.currency&&r.scope===s.compareScope)
  const selectScope=select('compareScope',[['ENTITY','Single entity'],['GROUP','Consolidated'],['UNCLASSIFIED','Unclassified']],s.compareScope)
  page(`<div class="control-panel"><label>Currency ${select('currency',s.currencies.map(v=>[v,v]),s.currency)}</label><label>Scope ${selectScope}</label></div>`+
    notice('Each column identifies its own reporting period. Financial charts show the selected currency and scope. Unclassified disclosures are listed individually for review.')+
    card('Side-by-side disclosures','Missing values stay unknown.',table([['Measure','key'],...items.map(r=>[r.name,row=>esc(row[r.id]),true])],
      ['number','sponsor','industry','period_start','period_end','scope','currency',...numeric].map(key=>({key:words(key),...Object.fromEntries(items.map(r=>[r.id,numeric.includes(key)?fmt(r[key]):r[key]??'—']))}))))+
    grid(plot('comparison','Financial comparison',s.currency+' · '+words(s.compareScope))+plot('companyPay','Wage reference comparison','GBP · same statement scope'))+
    grid(plot('staff','Average staff','Disclosed average headcount')+plot('companyScores','Score comparison','Default scores on shared dimensions'))+
    card('Selected employers','Open a profile for source-level evidence.',table([['Organisation',company],['Period end',r=>date(r.period_end)],['Statement','scope'],['Selection',ctx.compareButton]],items)))
  const go=row=>ctx.set('company/'+row.id)
  const comparable=s.compareScope==='UNCLASSIFIED'?[]:eligible
  series('comparison',comparable,[['revenue','Revenue','bar'],['net_profit','Net profit','bar'],['cash','Cash','bar']],{label:'name',rotate:24,click:go})
  bars('companyPay',comparable,'average_wage','name',go,money)
  bars('staff',comparable,'employees','name',go)
  radar('companyScores',items.filter(r=>r.score).map(r=>asJson(r.score.payload)),ids)
}

