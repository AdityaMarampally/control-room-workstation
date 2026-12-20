
const $=x=>document.getElementById(x), esc=x=>String(x).replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;')
const scenarios=[
 ['Falcon','Contoso Ltd','NEW','Family conflict'],['Orion','Vale Robotics','UPDATED','Stage change'],
 ['Lark','Contoso Ltd','PROTECTED','Protected change'],['North','Contoso','NEW','Ambiguous name'],
 ['Iris','Atlas Metals','NEW','Sanctioned issuer'],['Delta','Contoso Ltd','LAG','Data exception'],
 ['Reed','Vale Robotics','DENIED','Access exception'],['Vista','Vale Robotics','RETRY','Wall crossing'],
 ['Lark','Contoso Ltd','NEW','New mandate']]
scenarios.forEach(([project,target,kind,label],i)=>$('scenario').add(new Option(project+' · '+label,i)))
let state,current,investigationEvent
const research=[
 ['Deal and information barriers',[
   ['TRIAGE','Changed-deal triage'],['CROSSING','Wall-crossing review'],['VERIFY','Verify company evidence']]],
 ['Restrictions',[
   ['SUGGEST','Draft restrictions'],['WHAT_IF','Preview restriction impact'],['END_CHECK','Check whether to end restrictions']]],
 ['Search and audit',[
   ['SEARCH','Search by security ID'],['AUDIT','Build audit pack'],['QUALITY','Check data quality'],['RECONCILE','Reconcile the published list']]]
]
function closeInvestigation(){
 $('consultation').hidden=true
 $('investigation').removeAttribute('src')
 investigationEvent=undefined
}
$('closeConsultation').onclick=closeInvestigation
function drawResearch(r){
 if(investigationEvent!==undefined&&investigationEvent!==(r?.deal.eventId||null))closeInvestigation()
 const root=$('mcpActions');root.replaceChildren()
 for(const [title,entries] of research){
  const heading=document.createElement('h3');heading.textContent=title;root.append(heading)
  for(const [scenario,label] of entries){
   const button=document.createElement('button');button.type='button';button.textContent=label
   button.disabled=!r&&['TRIAGE','CROSSING','VERIFY','SUGGEST','WHAT_IF','END_CHECK','QUALITY'].includes(scenario)
   button.onclick=()=>{
    const params=new URLSearchParams({embedded:'1',scenario})
    if(r)params.set('event',r.deal.eventId)
    investigationEvent=r?.deal.eventId||null
    $('consultationTitle').textContent=label
    $('investigation').src='/workbench.html?'+params.toString()
    $('consultation').hidden=false
    $('closeConsultation').focus()
   }
   root.append(button)
  }
 }
}

const names={ACCEPT_CHANGE:'Accept protected change',RESTRICT:'Publish restrictions',WATCH:'Watch only',
 END:'End restrictions',ESCALATE:'Escalate',APPROVE_WATCH:'Supervisor approval',RETURN_WATCH:'Return for review',
 ANNOUNCE:'Mark announced',REQUEST_CROSSING:'Request wall crossing',APPROVE_CROSSING:'Approve crossing',REJECT_CROSSING:'Reject crossing'}
function decide(r,action,value){
 return send('/api/deals/'+encodeURIComponent(r.deal.eventId),{action,value,actor:$('actor').value})
}
function renderDecisions(r){
 const root=$('review')
 function add(action,label,value){
  const b=menuButton(root,label||names[action],()=>{
   if(action==='REQUEST_CROSSING'){
    value=prompt('Business reason for bringing Jordan Lee over the wall')
    if(!value?.trim())return
   }
   decide(r,action,value)
  })
  if(action==='RESTRICT')b.className='primary'
 }
 if(r.status==='AMBIGUOUS')for(const c of r.steps[0].output.matches)add('SELECT',c.name,c.family)
 const options={PROTECTED:['ACCEPT_CHANGE'],REVIEW:['RESTRICT',...(r.sanctioned?[]:['WATCH'])],
  WATCHED:['RESTRICT'],RESTRICTED:r.sanctioned?[]:['END']}
 for(const action of options[r.status]||[])add(action)
 if(r.status==='SECOND_REVIEW'){
  const submitter=r.submittedBy||'A. Reyes'
  root.append('Watch only requested by '+submitter+'. ')
  if($('actor').value===submitter)root.append('Switch reviewer for an independent decision.')
  else {add('APPROVE_WATCH');add('RETURN_WATCH')}
 }
 if(['REVIEW','RESTRICTED','WATCHED'].includes(r.status)){
  if(r.stage==='Mandated')add('ANNOUNCE')
  if(!r.insider&&r.crossing!=='Pending')add('REQUEST_CROSSING')
 }
 if(r.crossing==='Pending'){
  root.append('Jordan Lee · '+r.wallReason+' · Requested by '+r.requestedBy)
  if($('actor').value!==r.requestedBy){add('APPROVE_CROSSING');add('REJECT_CROSSING')}
  else root.append('Switch reviewer to decide this request.')
 }
 if(['INCOMPLETE','PROTECTED','REVIEW','SECOND_REVIEW','AMBIGUOUS'].includes(r.status))add('ESCALATE')
}
async function load(){state=await (await fetch('/api')).json();draw()}
async function send(url,body){
 $('msg').textContent='Processing…';$('send').disabled=true
 try{
 let res=await fetch(url,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)})
 if(!res.ok)throw Error('Request failed ('+res.status+'). Refresh to check the decision.')
 let data=await res.json();let wanted=data.queued||data.deal.eventId
 for(let i=0;i<130;i++){resetFilters();current=wanted;await load();if(current===wanted&&state.runs.length){$('msg').textContent='';return}
 await new Promise(resolve=>setTimeout(resolve,500))}
 $('msg').textContent='Waiting for Kafka consumer. Refresh to check.'
 }catch(e){$('msg').textContent=e.message}finally{$('send').disabled=false}
}
$('send').onclick=()=>{let [project,target,kind]=scenarios[$('scenario').value];send('/api/deals',{eventId:crypto.randomUUID(),project,target,kind,desk:$('desk').value})}
$('refresh').onclick=load;load()
