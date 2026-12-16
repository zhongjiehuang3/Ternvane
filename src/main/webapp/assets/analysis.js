import { $,esc,fmt,short,money,known,pct,ratio,date,words,asJson,company,table,card,plot,button,stamp,metrics,metric,grid,notice,empty,pagination,listToPairs,select,fields } from './ui.js'
import { bars,donut,series,draw,noPlot,heat,scatter,race,radar,palette,historyMessage } from './charts.js'

const dims=['salary','growth','stability','size','sponsorship']
const riskLabel=key=>({ACCOUNTS_DUE_PASSED:'Accounts due date passed',CONFIRMATION_DUE_PASSED:'Confirmation date passed',
    REGISTRATION_STATUS:'Other registered status',LIQUIDATION_STATUS:'Liquidation or insolvency status',
    NEGATIVE_NET_ASSETS:'Negative net assets',LIABILITIES_INCREASE:'Rising liabilities',CONSECUTIVE_LOSSES:'Consecutive losses',CASH_DECLINE:'Cash decline'})[key] ?? words(key)
const riskNotes='Signals describe observed disclosures or register events. A passed due date is based on the last snapshot and may have since been resolved. These signals do not establish impending insolvency.'
export const wageNotes='The wage reference divides disclosed annual wages and salaries by the same-period average headcount. It helps prioritise research. A high reference cannot establish an open role, its salary or willingness to sponsor. A low reference can coexist with high-paying roles.'
const financeNotes='Comparisons use consecutive comparable annual periods within the same company, scope and currency. Unclassified figures are compared only within one filing. Financial growth alone provides no evidence of recruitment.'
const rounded=x=>known(x)?fmt(Math.round(x)):'—'

function periods(company,chosen) {
  if(!company?.accounts?.length) return []
  const target=chosen??company.accounts[0]
  const seen=new Set()
  return company.accounts.filter(r=>{
    if(r.currency!==target.currency || r.scope!==target.scope || seen.has(r.period_end))return false
    if (r.scope==='UNCLASSIFIED' && target.document_sha && r.document_sha!==target.document_sha) return false
    seen.add(r.period_end)
    return true
  }).reverse().map(r=>({...r,day:r.period_end}))
}
export async function salary(ctx) {
  const {s,page,get,set,filter}=ctx
  const data=await get('salary')
  if(!data.available) return page(empty(data.message))
  const top=data.rows[0]??data.points[0]
  const selected=top?await get('company/'+top.id):null
  const wageRecords=periods(selected,selected?.accounts.find(r=>r.report_id===top?.wage_report_id))
  const binNames=['< £30k','£30–40k','£40–50k','£50–54.7k','> £54.7–70k','> £70–100k','> £100k']
  const companies=data.rows
  page(ctx.threshold()+metrics(metric('Reference above threshold',fmt(data.over),'Strictly above '+money(data.threshold),'salary',true),
      metric('Usable wage references',fmt(data.covered),ratio(data.covered,data.total)+' of selected organisations','users'),
      metric('Unknown',fmt(data.unknown),'No eligible annual GBP reference','risk'),metric('Selected organisations',fmt(data.total),'All active filters applied','companies'))+
    notice(wageNotes)+
    grid(plot('hist','Wage reference distribution','Fixed GBP bands · annual wages only')+plot('payThreshold','Threshold sensitivity','Number above the chosen threshold and nearby values'))+
    card('Research shortlist','Sorted by average annual wages, strictly above '+money(data.threshold),
      table([['Organisation',company],['Average wage',r=>money(r.average_wage),true],['Staff',r=>fmt(r.wage_employees),true],['Period end',r=>date(r.wage_end)],['Scope',r=>esc(words(r.wage_scope))],['Town','town'],['Compare',ctx.compareButton]],companies,
          'No disclosed annual references exceed this threshold.')+pagination(data,data.over))+
    grid(plot('payStaff','Wage reference and staff','Same report period · select a company')+plot('payRevenue','Wages and revenue','Bubble area indicates employee count'))+
    grid(plot('sectorPay','Industry median reference','Median of disclosed employer averages · select to filter')+
         plot('regionPay','County median reference','Locations as reported by UKVI'))+
    grid(plot('payHistory','Reported wage history',top?.name??'No qualifying report')+plot('payHigh','Above-threshold trend','Daily observations at the selected threshold'))+
    plot('payCoverage','Disclosure coverage','Selected organisations with eligible wages and matching headcounts','short'))
  const bins=data.bins.map((value,i)=>({day:binNames[i],value}))
  series('hist',bins,[['value','Organisations','bar']],{single:true,rotate:24})
  const checks=[...new Set([30000,40000,50000,54700,70000,100000,s.threshold])].sort((a,b)=>a-b)
  const steps=checks.map(t=>({day:money(t),amount:t,count:data.sensitivity?.[t]??(data.covered===data.points.length?data.points.filter(p=>p.average_wage>t).length:null)}))
  series('payThreshold',steps,[['count','Above threshold']],{area:true,single:true,rotate:28,click:row=>ctx.change('threshold',row.amount)})
  scatter('payStaff',data.points,'wage_employees','average_wage',['Employees','Wage reference · GBP'])
  scatter('payRevenue',data.points,'wage_revenue','average_wage',['Revenue · GBP','Wage reference · GBP','Employees'],{size:'wage_employees'})
  bars('sectorPay',data.industry,'median','label',r=>filter('sic',r.code),money)
  bars('regionPay',data.geography,'median','label',r=>filter('county',r.code),money)
  series('payHistory',wageRecords,[['average_wage','Annual wage']],{pretty:money,click:()=>set('company/'+top.id)})
  series('payHigh',data.history,[['over','Above threshold']],{area:true})
  bars('payCoverage',[{label:'Selected',value:data.total},{label:'Known',value:data.covered},{label:'Unknown',value:data.unknown}],'value','label',()=>set('quality'))
}
function financeControls(s) {
  return `<div class="control-panel">
    <label>Currency ${select('currency',s.currencies.map(code=>[code,code]),s.currency)}</label>
    <label>Statement scope ${select('statement',[['ANY','All scopes · labelled'],['ENTITY','Single entity'],['GROUP','Consolidated'],['UNCLASSIFIED','Unclassified']],s.statement)}</label>
    <span class="duration-label">Reporting periods and publication dates are shown separately</span></div>`
}
const columns=[['Employer',company],['Revenue',r=>rounded(r.revenue),true],['Net profit',r=>rounded(r.net_profit),true],['Margin',r=>pct(r.margin),true],
  ['Employees',r=>fmt(r.employees),true],['Scope',r=>esc(words(r.scope))],['Period',r=>date(r.period_end)],['Published',r=>date(r.available_on)]]
export async function financial(ctx) {
  const {s,get,page,set}=ctx
  const data=await get('financial')
  if(!data.available) return page(empty(data.message))
  const leaders=data.points.filter(r=>known(r.revenue)).sort((a,b)=>b.revenue-a.revenue)
  const first=leaders[0]??data.points[0]
  const details=first?await get('company/'+first.id):null
  const history=periods(details,details?.accounts.find(row=>row.report_id===first?.report_id))
  const unit=s.currency
  const choose=row=>set('company/'+row.id)
  page(financeControls(s)+metrics(metric('Financial disclosures',fmt(data.financial),'Latest report in selection','financial',true),
    metric('Employee disclosures',fmt(data.employees),'Usable average staff counts','users'),metric('Comparable reports',fmt(data.comparable),'At least one measurable change','compare'),
    metric('Selected population',fmt(data.total),ratio(data.financial,data.total)+' financial coverage','companies'))+
    notice(financeNotes)+
    grid(plot('rvp','Revenue and net profit',unit+' · latest reported period')+plot('age','Statement age','Time since reported period end'))+
    grid(plot('balance','Assets and liabilities','Matched statement and currency · '+unit)+plot('scale','Business scale','Bubble size indicates reported headcount'))+
    grid(plot('box','Financial distributions','Minimum, quartiles and maximum · '+unit)+plot('growthHeat','Annual growth patterns','Comparable period-on-period movements'))+
    grid(plot('financialHistory','Financial history',first?.name??'Select an employer')+plot('financialCompare','Employer comparison','Revenue and profit in '+unit+' · selected disclosures'))+
    card('Financial observations','Charts use a bounded sample. Open an employer to trace individual facts.',
      table([...columns,['Compare',ctx.compareButton]],(leaders.length?leaders:data.points).slice(0,30))))
  scatter('rvp',data.points,'revenue','net_profit',['Revenue · '+unit,'Net profit · '+unit])
  bars('age',listToPairs(data.ages))
  const balance=data.points.filter(r=>known(r.assets)&&known(r.liabilities)).slice(0,10)
  series('balance',balance,[['assets','Total assets','bar'],['liabilities','Total liabilities','bar']],{single:true,label:'name',rotate:30,click:choose})
  scatter('scale',data.points,'revenue','net_assets',['Revenue','Net assets','Employees'],{size:'employees'})
  const entries=Object.entries(data.distributions)
  const box=entries.map(([key,r])=>({name:words(key),value:[r.min,r.q1,r.median,r.q3,r.max]}))
  draw('box',{grid:{left:15,right:25,top:15,bottom:15,containLabel:true},xAxis:{type:'category',data:box.map(p=>p.name),axisLabel:{rotate:32,fontSize:10}},yAxis:{type:'value',axisLabel:{formatter:short}},
    series:[{type:'boxplot',data:box,itemStyle:{color:palette()[1],borderColor:palette()[0]}}]},null,box.length>0)
  growthMatrix('growthHeat',data.growth,choose)
  series('financialHistory',history,[['revenue','Revenue'],['net_profit','Net profit'],['cash','Cash']],{click:()=>choose(first)})
  series('financialCompare',leaders.slice(0,7),[['revenue','Revenue','bar'],['net_profit','Net profit','bar']],{single:true,label:'name',rotate:25,click:choose})
}
const growthKeys=['revenue','net_profit','employees','wages','cash','net_assets']
function growthMatrix(id,companies,choose) {
  const cells=companies.slice(0,20).flatMap(row=>growthKeys.map(key=>({metric:words(key),name:row.name,value:row[key+'_growth'],id:row.id})))
  heat(id,cells,'metric','name','value',{format:pct,click:choose})
}
export async function growth(ctx) {
  const {get,page,s,set}=ctx
  const data=await get('growth')
  if(!data.available) return page(empty(data.message))
  const candidate=data.growthTop[0]??data.growth[0]
  const details=candidate?await get('company/'+candidate.id):null
  const history=periods(details,details?.accounts.find(r=>r.report_id===candidate?.report_id))
  const choose=row=>set('company/'+row.id)
  page(financeControls(s)+notice(financeNotes)+
    grid(plot('quadrants','Revenue and headcount growth',fmt(data.comparable)+' organisations with at least one comparable metric')+plot('matrix','Growth matrix','Changes vs a comparable annual period'))+
    grid(plot('grow','Reported growth trend',candidate?.name??'No comparable statements')+plot('growing','Revenue growth leaders','Percentage change · click a bar for evidence'))+
    plot('sectorGrowth','Industry growth heatmap','Median annual change among companies with comparable reports')+
    card('Comparable growth','Rates use the absolute value of the prior period as the denominator.',
      table([['Employer',company],...growthKeys.map(key=>[words(key),r=>pct(r[key+'_growth']),true]),['Period end',r=>date(r.period_end)]],data.growthTop)))
  scatter('quadrants',data.growth,'revenue_growth','employees_growth',['Revenue change','Employees change'],{percent:true,quadrants:true})
  growthMatrix('matrix',data.growth,choose)
  series('grow',history,[['revenue','Revenue'],['net_profit','Net profit'],['wages','Wages']],{click:()=>choose(candidate)})
  bars('growing',data.growthTop,'revenue_growth','name',choose,pct)
  heat('sectorGrowth',data.industry.flatMap(row=>growthKeys.map(key=>({metric:words(key),industry:row.label,code:row.code,value:row[key]}))),
    'metric','industry','value',{format:pct,click:r=>ctx.filter('sic',r.code)})
}
export async function risks(ctx) {
  const {s,get,page,set}=ctx
  const [data,finance]=await Promise.all([get('risks',s.type?{type:s.type}:{}),get('financial')])
  if(!data.available) return page(empty(data.message))
  const groups=data.distribution.map(row=>({...row,label:riskLabel(row.risk_type)}))
  const timeSeries=new Map()
  data.series.forEach(r=>{
    const item=timeSeries.get(r.day)??{day:r.day,total:0}
    item.total+=r.value
    timeSeries.set(r.day,item)
  })
  page(notice(riskNotes)+(s.type?`<div>${button('clear-risk','Clear '+riskLabel(s.type),'cross')}</div>`:'')+
    grid(plot('riskCount','Active signals by type','Select a bar to filter supporting observations')+plot('riskIndustry','Signals by industry','Primary SIC · number of active signals'))+
    grid(plot('riskTime','Signal count over time','Daily observations across the market')+plot('riskHeat','First observation of open signals','By type and date'))+
    grid(plot('riskPoint','Net assets and cash','Select an employer for its filings')+plot('riskEvents','Employer events','Most recent open signals on this page'))+
    card('Risk observations',fmt(data.total)+' signals · select an employer to inspect the source',
      table([['Employer',company],['Signal',r=>esc(riskLabel(r.risk_type))],['Observed',r=>date(r.opened_on)],['Evidence',r=>esc(Object.entries(asJson(r.evidence_json)).map(([key,value])=>words(key)+' '+value).join(' · '))]],data.rows)+pagination(data)))
  bars('riskCount',groups,'value','label',r=>ctx.change('type',r.risk_type))
  bars('riskIndustry',data.industries,'value','code',r=>ctx.filter('sic',r.code))
  series('riskTime',[...timeSeries.values()],[['total','Open signals']],{area:true})
  heat('riskHeat',data.openings.map(r=>({...r,label:riskLabel(r.risk_type)})),'day','label','value',{history:true})
  scatter('riskPoint',finance.points,'cash','net_assets',['Cash · GBP','Net assets · GBP'])
  const items=data.rows.slice(0,9)
  draw('riskEvents',{grid:{left:15,top:16,right:30,bottom:12,containLabel:true},xAxis:{type:'category',data:[...new Set(items.map(r=>r.opened_on))]},yAxis:{type:'category',data:items.map(r=>r.name),axisLabel:{width:140,overflow:'truncate',interval:0}},
    tooltip:{formatter:p=>p.name},series:[{type:'scatter',symbolSize:12,itemStyle:{color:palette()[4]},data:items.map((r,i)=>({name:r.name+' · '+riskLabel(r.risk_type),value:[r.opened_on,i]}))}]},
    p=>set('company/'+items[p.dataIndex].org_id),items.length>0)
}
export const modelNotes='Only A-rated Skilled Worker organisations qualify. A score needs two disclosed weighted dimensions and at least 60% coverage. A positive salary weight also requires usable wages in the selected report. High coverage begins at 85%. Disclosed weights are rescaled to 100% within each tier. The score is a research heuristic. Hiring probability is unknown.'
export async function ranking(ctx) {
  const {s,get,page,set}=ctx
  const data=await get('ranking')
  if(!data.available) return page(empty(data.message))
  const selected=data.rows
  const choose=row=>set('company/'+row.id)
  const grouped=new Map()
  for (const item of data.history) {
    if(!grouped.has(item.day))grouped.set(item.day,[])
    grouped.get(item.day).push({...item,label:item.name,value:item.value})
  }
  const rankSeries=Array.from(grouped,([day,rows])=>({day,...Object.fromEntries(rows.map(r=>[r.id,r.value]))}))
  const changes=new Map(data.movement.map(r=>[r.id,r]))
  const weights=`<div class="weight-grid content-pad">${dims.map((key,i)=>`<label>${words(key)} <b class="control-value" id="weight-${i}">${s.weights[i]}</b><input data-weight="${i}" type="range" min="0" max="100" value="${s.weights[i]}"></label>`).join('')}</div>`
  page(ctx.threshold()+card('Scoring weights','Relative importance · changes apply to all ranked organisations',weights,button('reset-weights','Reset','replay'))+
    notice(modelNotes)+
    metrics(metric('Eligible sponsors',fmt(data.population),'A-rated Skilled Worker only','sponsorship'),metric('Rated',fmt(data.rated),ratio(data.rated,data.population)+' of eligible sponsors','ranking'),
      metric('Unrated',fmt(data.unrated),'Insufficient disclosed evidence','risk'),metric('Selected tier',fmt(data.total),data.tier,'users',true))+
    `<div class="inline-actions">${button('high-tier','High coverage',null,s.tier==='high'?'selected':'')}${button('limited-tier','Limited coverage',null,s.tier==='limited'?'selected':'')}</div>`+
    grid(plot('leaders','Research priorities','Within the selected coverage tier','large')+plot('radar','Dimension scores','Shared disclosed dimensions for the top three on this page','large'))+
    card('Employer ranking','Expand the scoring basis to inspect weights and missing dimensions.',
      table([['Employer',company],['Rank',r=>fmt(r.rank),true],['Change',r=>{const move=changes.get(r.id);return move?.newPriority?'New top 25':fmt(move?.movement)},true],
        ['Score',r=>fmt(r.score),true],['Coverage',r=>pct(r.coverage),true],['Pay reference',r=>money(r.average_wage),true],
        ['Scoring basis',r=>`<details class="disclosure"><summary>View evidence</summary>${dims.map(key=>`<div>${words(key)} · ${fmt(r.dimensions[key])} · ${pct(r.effectiveWeights[key])}</div>`).join('')}<div>Missing · ${esc(r.missing.join(', ')||'None')}</div></details>`],['Compare',ctx.compareButton]],selected,'No employers meet this tier’s disclosure requirements.')+pagination(data))+
    grid(plot('mix','Weighted contribution','Disclosed dimensions only')+plot('scoreHist','Score distribution','Across the selected tier'))+
    grid(plot('qualityScores','Score and coverage','Click a point to inspect an employer')+plot('ranks','Ranking history','Top ten at the default national settings'))+
    plot('rankRace','Historical ranking replay','Default research scores · positions within the selected tier'))
  bars('leaders',selected,'score','name',choose)
  radar('radar',selected.slice(0,3),dims)
  const mix=selected.slice(0,8).map(row=>({name:row.name,id:row.id,...Object.fromEntries(dims.map(k=>[k,known(row.dimensions[k])&&known(row.effectiveWeights[k])?row.dimensions[k]*row.effectiveWeights[k]:null]))}))
  series('mix',mix,dims.map(k=>[k,words(k),'bar']),{single:true,stack:true,label:'name',rotate:26,click:choose})
  series('scoreHist',data.histogram.map((count,i)=>({day:i*10+'–'+(i+1)*10,count})),[['count','Employers','bar']],{single:true})
  scatter('qualityScores',data.points.map(row=>({...row,percent:row.coverage*100})),'percent','score',['Coverage %','Score'])
  series('ranks',rankSeries,selected.slice(0,5).map(row=>[row.id,row.name]),{inverse:true,min:1})
  race('rankRace',Array.from(grouped,([day,rows])=>({day,rows:rows.map(r=>({...r,value:+r.score.toFixed(1),label:'#'+r.value+' '+r.name}))})),choose)
}

