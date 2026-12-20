const groups={
 'All cases':()=>true,'Open reviews':r=>r.status==='REVIEW','New deals':r=>businessEvent(r)==='New deal',
 'Stage changes':r=>!!r.previousStage,'Wall crossing':r=>!!r.crossing||!!r.insider,
 'Pending wall crossings':r=>r.crossing==='Pending','Reports':()=>true,
 'Protected changes':r=>r.deal.kind==='PROTECTED','Pending second review':r=>r.status==='SECOND_REVIEW',
 'Data exceptions':r=>['INCOMPLETE','AMBIGUOUS'].includes(r.status),'Sanctions hits':r=>r.sanctioned,
 'Escalations':r=>r.status==='ESCALATED','Watch list':r=>r.status==='WATCHED',
 'Restricted list':r=>r.status==='RESTRICTED','Insiders':r=>r.insider
}
let category='All cases',activeTab='Checks',sortColumn=1,descending=true,activity=[],visible=[],selectedId
const drafts=new Map()
function localTime(timestamp){
 return new Date(timestamp).toLocaleString('sv-SE')
}

const labels={NEW:'New deal',UPDATED:'Stage change',PROTECTED:'Protected change',LAG:'Data exception',DENIED:'Access exception',RETRY:'Security review',
 SECOND_REVIEW:'Pending second review',REVIEW:'Open',INCOMPLETE:'Incomplete',RESTRICTED:'Restricted',ENDED:'Ended',
 AMBIGUOUS:'Confirm identity',ESCALATED:'Escalated',WATCHED:'Watch list',RECEIVED:'Case received'}
const phrase=v=>labels[v]||v.replaceAll('_',' ').toLowerCase().replace(/^./,x=>x.toUpperCase())
const businessEvent=r=>r.crossing?'Wall crossing':r.sanctioned?'Sanctions hit':r.previousStage?'Stage change':phrase(r.deal.kind)
const stage=r=>[r.previousStage,r.stage||'Mandated'].filter(Boolean).join(' → ')
let headers,visibleRows,security
const values=r=>[r.reference,r.received?.replace('T',' ').slice(0,19),businessEvent(r),r.deal.project,
 r.company?.name||r.deal.target,r.instruments?.join(', ')||'—',r.deal.desk,stage(r),phrase(r.status)]
function securityRows(watch){
 const items=new Map()
 const byId=new Map(state.runs.map(r=>[r.deal.eventId,r]))
 const list=watch?state.runs.filter(r=>r.status==='WATCHED').flatMap(r=>(r.instruments||[]).map(id=>({
  SECURITY_ID:id,DESK:r.deal.desk,EVENT_ID:r.deal.eventId,ACTIVITY:'Monitoring',PERMITTED:'No trade block',
  EFFECTIVE:r.watchedAt?.slice(0,10)||'—'}))):state.list
 for(const item of list){
  const r=byId.get(item.EVENT_ID)
  if(!r)continue
  const id=item.SECURITY_ID
  if(!items.has(id))items.set(id,{id,r,links:[],dates:[],scope:new Set()})
  const group=items.get(id)
  group.links.push(r)
  group.dates.push(item.EFFECTIVE)
  group.scope.add(item.DESK+' · '+item.ACTIVITY+' / '+item.PERMITTED)
 }
 return [...items.values()].map(g=>({...g,cells:[g.id,g.dates.sort()[0],g.r.company?.name||g.r.deal.target,
  [...g.scope].join(' | '),g.links.map(r=>r.reference).join(', ')]}))
}
function buildRows(){
 headers=['Reference','Received','Event','Project','Issuer','Securities','Desk','Stage','Status']
 if(['Watch list','Restricted list'].includes(category)){
  headers=['Security','Date added','Issuer','Desk · Scope / Still allowed','Source cases']
  return securityRows(category==='Watch list')
 }
 const records=state.runs.filter(groups[category])
 if(['Wall crossing','Pending wall crossings','Insiders'].includes(category)){
  headers=['Reference','Requested','Project','Employee','Requested by','Business reason','Decision','Reviewed by']
  return records.map(r=>({r,cells:[r.reference,r.requestedAt?localTime(r.requestedAt):'—',r.deal.project,r.insider||r.candidate,
    r.requestedBy||'—',r.wallReason,r.crossing||'Approved',r.reviewedBy||'—']}))
 }
 if(category==='Reports'){
  headers=['Reference','Received','Project','Desk','Stage','Decision','Second reviewer','Flags']
  return records.map(r=>({r,cells:[r.reference,values(r)[1],r.deal.project,r.deal.desk,stage(r),phrase(r.status),r.secondReviewer||'—',r.risk?'Yes':'—']}))
 }
 return records.map(r=>({r,cells:values(r)}))
}
function resetFilters(){
 category='All cases';activeTab='Checks';$('filter').value='';$('category').value=category
}
function choose(name){
 category=name;current=null;security=null;sortColumn=1;descending=true;$('filter').value='';
 activeTab=name==='Reports'?'History':name==='Wall crossing'?'Insiders':'Checks';$('category').value=name;draw()
}
function menuButton(root,name,fn,chosen=false){
 const b=document.createElement('button');b.textContent=name;b.onclick=fn;b.classList.toggle('on',chosen);root.append(b);return b
}
function toggleResearch(open){
 $('mcpActions').hidden=!open;$('researchMenu').setAttribute('aria-expanded',String(open))
}
function launch(label){
 const button=[...$('mcpActions').querySelectorAll('button')].find(b=>b.textContent===label)
 if(button&&!button.disabled)button.click()
 else $('msg').textContent='Select a deal to run this check.'
}
function navigation(){
 for(const key of Object.keys(groups))$('category').add(new Option(key,key))
 $('category').onchange=()=>choose($('category').value)
 $('filter').oninput=()=>draw()
 $('all').onclick=()=>{resetFilters();draw()}
 $('lists').onclick=()=>choose('Restricted list')
 $('reports').onclick=()=>choose('Reports')
 $('wall').onclick=()=>choose('Wall crossing')
 $('actor').onchange=draw
 $('researchMenu').onclick=()=>toggleResearch($('mcpActions').hidden)
 document.addEventListener('click',e=>{if(e.target!==$('researchMenu'))toggleResearch(false)})
 document.addEventListener('keydown',e=>{if(e.key==='Escape'){toggleResearch(false);closeInvestigation()}})
 $('export').onclick=()=>{
  const csv=[headers,...visibleRows.map(row=>row.cells)].map(row=>row.map(v=>'"'+String(v??'').replaceAll('"','""')+'"').join(',')).join('\r\n')
  const a=document.createElement('a');a.href=URL.createObjectURL(new Blob([csv],{type:'text/csv'}));a.download='control-room.csv';a.click();URL.revokeObjectURL(a.href)
 }
 $('note').oninput=()=>drafts.set(current,$('note').value)
 $('noteForm').onsubmit=async e=>{
  e.preventDefault();const id=current,body=$('note').value.trim()
  if(!id||!body)return
  const button=e.target.querySelector('button');button.disabled=true
  try{
   const response=await fetch('/api/deals/'+encodeURIComponent(id)+'/notes',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({body})})
   if(!response.ok)throw Error('Could not save note')
   if(drafts.get(id)?.trim()===body)drafts.delete(id)
   if(current===id){$('note').value=drafts.get(id)||'';await refreshActivity(id)}
  }catch(err){$('msg').textContent=err.message}finally{button.disabled=false}
 }
}
function draw(){
 if(!state)return
 $('side').replaceChildren()
 for(const [key,match] of Object.entries(groups)){
  if(key==='All cases'||key==='Watch list'){
   const heading=document.createElement('div');heading.className='h';heading.textContent=key==='All cases'?'Work queues':'Lists';$('side').append(heading)
  }
  const b=menuButton($('side'),key,()=>choose(key),key===category)
  const count=document.createElement('i');count.textContent=key==="Restricted list"||key==="Watch list"?securityRows(key==="Watch list").length:state.runs.filter(match).length;b.append(count)
 }
 const query=$('filter').value.trim().toLowerCase()

 visibleRows=buildRows().filter(item=>[...item.cells,item.r.deal.eventId].join(' ').toLowerCase().includes(query))
 visibleRows.sort((a,b)=>String(a.cells[sortColumn]).localeCompare(String(b.cells[sortColumn]))*(descending?-1:1))
 const chosen=visibleRows.find(x=>x.r.deal.eventId===current&&(!x.id||x.id===security))||visibleRows[0]
 const r=chosen?.r
 visible=visibleRows.map(row=>row.r)
 security=chosen?.id
 current=r?.deal.eventId
 if(current!==selectedId){activeTab='Checks';activity=[];selectedId=current;$('note').value=drafts.get(current)||''}
 $('mode').textContent='Synthetic · '+state.transport+' · '+(r?.mode||'Java 21')
 $('connection').textContent='Connected · '+state.transport;$('connection').className='ok'

 $('count').textContent=visible.length+' '+(security?'securities':'records')
 for(const [id,groups] of Object.entries({lists:['Watch list','Restricted list'],reports:['Reports'],wall:['Wall crossing','Pending wall crossings','Insiders']}))
  $(id).classList.toggle('on',groups.includes(category))
 $('all').classList.toggle('on',!['lists','reports','wall'].some(id=>$(id).classList.contains('on')))
 drawResearch(r)
 const table=$('tbl');table.replaceChildren()
 const header=table.createTHead().insertRow()
 headers.forEach((title,i)=>{
  const th=document.createElement('th');th.textContent=title+(sortColumn===i?(descending?' ▼':' ▲'):'')
  th.onclick=()=>{descending=i===sortColumn?!descending:false;sortColumn=i;draw()};header.append(th)
 })
 const body=table.createTBody()
 for(const item of visibleRows){
  const row=body.insertRow();row.classList.toggle('sel',item===chosen);row.tabIndex=0
  for(const val of item.cells)row.insertCell().textContent=val
  row.onclick=()=>{current=item.r.deal.eventId;security=item.id;draw()}
  row.onkeydown=e=>{if(e.key==='Enter')row.click()}
 }
 $('activity').replaceChildren();$('noteForm').hidden=!r
 if(!r){
  $('heading').textContent='No matching cases';$('tabs').replaceChildren();$('view').textContent='Change filters or trigger research.';return
 }
 $('heading').innerHTML='<b>'+esc(r.reference)+'</b><span>Project '+esc(r.deal.project)+' / '+esc(r.deal.target)+'</span><strong class="st pill">'+esc(phrase(r.status))+'</strong>'
 renderTab(r);refreshActivity(current)
}
async function refreshActivity(id){
 try{
  const response=await fetch('/api/deals/'+encodeURIComponent(id)+'/activity')
  if(!response.ok)throw Error('Activity unavailable')
  const rows=await response.json()
  if(current!==id)return
  activity=rows
  $('activity').innerHTML=rows.map(x=>'<div class="msg"><div class="w"><b>'+esc(x.ACTOR)+'</b> · '+localTime(x.LOGGED)+'</div>'+esc(x.ACTOR==='Analyst note'?x.ACTION_NAME:phrase(x.ACTION_NAME))+'</div>').join('')
  if(activeTab==='History')renderTab(visible.find(r=>r.deal.eventId===id))
 }catch(err){if(current===id)$('activity').textContent=err.message}
}
function tableOf(columns,rows){
 return '<table class="t2"><thead><tr>'+columns.map(s=>'<th>'+esc(s)+'</th>').join('')+'</tr></thead><tbody>'+
 rows.map(row=>'<tr>'+row.map(s=>'<td>'+esc(s??'—')+'</td>').join('')+'</tr>').join('')+'</tbody></table>'
}
function finding(s,r){
 const o=s.output
 if(!o)return ['HOLD',r.reason]
 switch(s.step){
  case 'IDENTITY':return [r.company?'PASS':'REVIEW',r.company?.parent||'Confirm company']
  case 'SECURITIES':return [o.instruments.length?'PASS':'HOLD',o.instruments.join(', ')]
  case 'CONFLICTS':return o.sourceVersion!==o.replicaVersion?['HOLD','Replica behind source']:
   [o.relatedDeals.length||o.restrictions.length?'FLAG':'PASS',[...o.relatedDeals,...o.restrictions].join(' · ')||'No related exposure']
  case 'VERIFY':return s.verified?['PASS','Independent register matches']:['HOLD',r.reason]
  case 'MONITOR':return [o.sanctioned||o.volumeMultiple>=3?'FLAG':'PASS',(o.sanctioned?'Sanctioned · ':'')+o.volumeMultiple+'× normal volume']
  default:return ['INFO',s.finding||o.source]
 }
}
function traceContent(run){
 const rules=run.mode==='Rules'
 return '<p><b>'+esc(rules?'Rules only · model disabled':run.mode)+'</b> · '+esc(run.reason)+'</p>'+
  (run.steps.length&&!run.steps[0].instructions?'<p>Earlier snapshot or intake hold. Run a preview to check current evidence.</p>':'')+
  run.steps.map(s=>'<fieldset><legend>'+esc(s.step)+' · '+esc(s.tool)+'</legend>'+
   esc(s.instructions||'No specialist assessment recorded')+
   (s.choices?'<p>Optional tools · '+esc(s.choices.join(', '))+' &nbsp; Used · '+esc(s.requestedTool||'None')+'</p>':'')+
   (s.verified===true?'<p class="pass">Independent register matches the family, version, deals and restrictions.</p>':'')+
   (s.modelNote?'<p>'+esc(s.modelNote)+'</p>':'')+
   '<p>Prior findings · '+esc(Object.keys(s.inputFindings||{}).join(', ')||'None')+'</p>'+
   '<pre style="white-space:pre-wrap">'+esc(JSON.stringify(s.handoff||s.output||{},null,2))+'</pre></fieldset>').join('')
}
function renderTab(r){
 $('tabs').replaceChildren()
 for(const t of ['Checks','Issuer & securities','Related deals','Insiders','Agent trace','History']){
  menuButton($('tabs'),t,()=>{activeTab=t;renderTab(r)},activeTab===t)
 }
 const instrumentRows=state.list.filter(x=>x.EVENT_ID===current)
 const exposure=r.steps.find(x=>x.step==='CONFLICTS')?.output
 let html=''
 if(activeTab==='Checks'){
  const fields=[['Deal',r.deal.project],['Event',businessEvent(r)],['Stage',stage(r)],['Issuer',r.company?.name||r.deal.target],['Parent',r.company?.parent],['Securities',r.instruments?.join(', ')],['Desk',r.deal.desk]]
  html='<fieldset><legend>Case</legend><div class="f">'+fields.map(([k,v])=>'<span>'+k+'</span><span>'+esc(v||'—')+'</span>').join('')+'</div></fieldset>'
  html+='<fieldset><legend>Automated checks</legend><table class="t2"><tr><th>Check</th><th>Finding</th><th>Result</th><th>Tool</th><th>Evidence</th></tr>'
  for(const step of r.steps){
   const [status,message]=finding(step,r)
   html+='<tr><td>'+esc(step.step)+'</td><td>'+esc(message)+'</td><td class="'+(status==='FLAG'?'flag':status==='PASS'?'pass':'rev')+'">'+status+'</td><td>'+esc(step.tool)+' · '+step.ms+' ms</td><td><details><summary>Raw</summary></details></td></tr><tr hidden><td colspan="5"><pre>'+esc(JSON.stringify(step,null,2))+'</pre></td></tr>'
  }
  html+='</table></fieldset><fieldset><legend>Decision</legend>'+esc(r.reason)+'<div id="review"></div></fieldset>'
  html+='<div id="list">'+instrumentRows.map(s=>esc(s.SECURITY_ID)+' · '+esc(s.ACTIVITY)).join('<br>')+'</div>'
 }else if(activeTab==='Agent trace'){
  html='<button id="previewRun">Run read-only preview</button> <span id="traceLabel">Saved case</span><div id="traceContent">'+traceContent(r)+'</div>'
 }else if(activeTab==='Issuer & securities'){
  html=tableOf(['Instrument','Desk','Restriction','Permitted','Effective'],(r.instruments||[]).map(id=>{
   const row=instrumentRows.find(x=>x.SECURITY_ID===id)
   return [id,r.deal.desk,row?.ACTIVITY||(r.status==='WATCHED'?'Watch':'—'),row?.PERMITTED,row?.EFFECTIVE]
  }))
 }else if(activeTab==='Related deals'){
  html=!exposure||exposure.sourceVersion!==exposure.replicaVersion?'Current evidence unavailable.':tableOf(['Related deal'],exposure.relatedDeals.map(x=>[x]))+(exposure.relatedDeals.length?'':'No related deals found.')
 }else if(activeTab==='Insiders'){
  html=r.crossing||r.insider?tableOf(['Employee','Reason','Decision','Reviewer'],[[r.insider||r.candidate,r.wallReason,r.crossing||'Approved',r.reviewedBy||'—']]):'No insiders recorded.'
  html+='<fieldset><legend>Wall crossing</legend><div id="review"></div></fieldset>'
 }else html=tableOf(['Time','Actor','Activity'],activity.map(a=>[localTime(a.LOGGED),a.ACTOR,a.ACTOR==='Analyst note'?a.ACTION_NAME:phrase(a.ACTION_NAME)]))+'<p>Trace ID '+esc(r.traceId)+'</p>'
 $('view').innerHTML=html
 if(activeTab==='Agent trace'){
  const btn=$('previewRun'),label=$('traceLabel'),content=$('traceContent')
  btn.onclick=async()=>{
   btn.disabled=true
   label.textContent='Checking current evidence…'
   try{
    const response=await fetch('/api/deals/'+encodeURIComponent(r.deal.eventId)+'/preview',{method:'POST'})
    if(!response.ok)throw Error()
    content.innerHTML=traceContent(await response.json())
    label.textContent='Preview · saved case unchanged'
   }catch{label.textContent='Preview unavailable'}
   finally{btn.disabled=false}
  }
 }
 for(const d of $('view').querySelectorAll('details')){
  d.ontoggle=()=>{d.closest('tr').nextElementSibling.hidden=!d.open}
 }
 if(activeTab==='Checks'||activeTab==='Insiders')renderDecisions(r)
 if(category==='Reports'){
  const summary=document.createElement('fieldset')
  summary.innerHTML='<legend>Review report</legend><p>'+visible.filter(x=>x.risk).length+' flagged · '+visible.filter(x=>x.status==='SECOND_REVIEW').length+' awaiting second review · '+securityRows(false).length+' restricted securities across all cases</p>'
  menuButton(summary,'Download report',()=>$('export').click())
  menuButton(summary,'Point-in-time audit',()=>launch('Build audit pack'))
  menuButton(summary,'Reconciliation',()=>launch('Reconcile the published list'))
  $('view').prepend(summary)
 }
 if(security){
  const scope=document.createElement('fieldset')
  scope.innerHTML='<legend>'+esc(security)+' · Source cases</legend>'
  for(const linked of visibleRows.find(row=>row.id===security).links)
   menuButton(scope,linked.reference+' · '+linked.deal.desk,()=>{resetFilters();current=linked.deal.eventId;draw()})
  $('view').prepend(scope)
 }
}
document.addEventListener('DOMContentLoaded',navigation)
