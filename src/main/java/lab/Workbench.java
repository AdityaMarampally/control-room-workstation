package lab;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.opentelemetry.api.trace.*;
import io.opentelemetry.context.Context;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static lab.Tools.Specialist.*;
import org.springframework.transaction.annotation.Transactional;

@RestController
class Workbench {
    enum Case { TRIAGE, SUGGEST, CROSSING, END_CHECK, SEARCH, AUDIT, QUALITY, VERIFY, WHAT_IF, RECONCILE }
    record Request(Case scenario,String eventId,String target,String person,String desk,String query,
                   LocalDate date,String dealType,boolean lag) {}
    record Job(String name,Tools.Specialist role,String tool,String key) {}
    private final Tools tools;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Tracer tracer;
    private final Workflow workflow;

    Workbench(Tools tools,JdbcTemplate db,ObjectMapper json,Tracer tracer,Workflow workflow){
        this.tools=tools;this.db=db;this.json=json;this.tracer=tracer;this.workflow=workflow;
    }

    @PostMapping("/api/workbench")
    @Transactional(rollbackFor=Exception.class)
    public ObjectNode run(@RequestBody Request request) throws Exception {
        if(request.scenario()==null)throw bad("Choose a workflow");
        var span=tracer.spanBuilder("controlroom.workbench."+request.scenario()).startSpan();
        var result=json.createObjectNode().put("scenario",request.scenario().name())
            .put("traceId",span.getSpanContext().getTraceId()).put("status","COMPLETE");
        result.putArray("evidence");
        try(var scope=span.makeCurrent()){
            switch(request.scenario()){
                case TRIAGE -> triage(request,result);
                case SUGGEST,WHAT_IF -> proposal(request,result);
                case CROSSING -> crossing(request,result);
                case END_CHECK -> endCheck(request,result);
                case SEARCH -> search(request,result);
                case AUDIT,RECONCILE -> audit(request,result);
                case QUALITY,VERIFY -> verify(request,result);
            }
            if(Set.of(Case.TRIAGE,Case.SUGGEST,Case.CROSSING,Case.END_CHECK).contains(request.scenario())
                && result.path("status").asText().equals("COMPLETE")){
                String id=UUID.randomUUID().toString();
                result.put("reviewId",id);
                db.update("insert into workbench_reviews(id,event_id,scenario,assessment) values(?,?,?,?)",
                    id,request.eventId(),request.scenario().name(),result.toString());
            }
            return result;
        }finally{span.end();}
    }

    record Review(String decision) {}
    @PostMapping("/api/workbench/{id}")
    @Transactional(rollbackFor=Exception.class)
    public ObjectNode review(@PathVariable String id,@RequestBody Review review)throws Exception{
        if(!"APPROVE".equals(review.decision())&&!"REJECT".equals(review.decision()))
            throw bad("Choose APPROVE or REJECT");
        int count=db.update("""
            update workbench_reviews set decision=?,decided=current_timestamp where id=? and decision='PENDING'
            """,review.decision(),id);
        if(count!=1)throw new ResponseStatusException(HttpStatus.CONFLICT,"Assessment is unavailable or already decided");
        return (ObjectNode)json.readTree(db.queryForObject("select assessment from workbench_reviews where id=?",String.class,id));
    }

    @GetMapping("/api/workbench/reviews")
    public List<Map<String,Object>> reviews(){
        return db.queryForList("select id,event_id,scenario,decision,decided from workbench_reviews order by decided desc nulls last limit 25");
    }

    private void triage(Request request,ObjectNode result)throws Exception{
        var deal=deal(request);
        if(!deal.path("kind").asText().equals("PROTECTED"))throw bad("Select a protected event");
        var versions=db.queryForList("select * from deal_versions where event_id=?",request.eventId());
        if(versions.isEmpty()){hold(result,"This protected event has no recorded prior version");return;}
        var version=versions.getFirst();
        var baseline=json.readTree(String.valueOf(version.get("BEFORE_PAYLOAD")));
        var proposal=json.readTree(String.valueOf(version.get("AFTER_PAYLOAD")));
        String oldTarget=baseline.path("target").asText();
        String newTarget=proposal.path("target").asText();
        result.set("change",json.valueToTree(Map.of("field","target","before",oldTarget,"after",newTarget,
            "beforeEventId",baseline.path("eventId").asText(),"afterEventId",proposal.path("eventId").asText())));
        var before=identity(oldTarget,result);
        var after=identity(newTarget,result);
        if(before==null||after==null)return;
        String family=after.path("family").asText();
        String beforeFamily=before.path("family").asText();
        var checks=parallel(result,new Job("Current instruments",INSTRUMENTS,"securities",beforeFamily),
            new Job("Proposed instruments",INSTRUMENTS,"securities",family),
            new Job("Proposed exposure",EXPOSURE,"conflicts",family+(request.lag()?":lag":"")),
            new Job("Baseline exposure",EXPOSURE,"conflicts",beforeFamily));
        if(checks.stream().anyMatch(Objects::isNull)||!fresh(checks.get(2),result)||!fresh(checks.get(3),result))return;
        result.set("addedSecurities",json.valueToTree(subtract(checks.get(1).get("instruments"),checks.get(0).get("instruments"))));
        result.set("removedSecurities",json.valueToTree(subtract(checks.get(0).get("instruments"),checks.get(1).get("instruments"))));
        result.set("publishedRowsForDeal",active(baseline.path("eventId").asText()));
        result.set("relatedDeals",checks.get(2).get("relatedDeals"));
        result.set("newRelatedDeals",json.valueToTree(subtract(checks.get(2).get("relatedDeals"),checks.get(3).get("relatedDeals"))));
        result.set("relatedRestrictions",checks.get(2).get("restrictions"));
        result.put("summary","Review the proposed target change before applying it.");
    }

    private static List<String> subtract(JsonNode left,JsonNode right){
        var ids=new ArrayList<String>();
        left.forEach(x->ids.add(x.asText()));
        right.forEach(x->ids.remove(x.asText()));
        return ids;
    }

    private void proposal(Request request,ObjectNode result)throws Exception{
        var deal=deal(request);
        String desk=desk(request,deal);
        String type=Objects.requireNonNullElse(request.dealType(),"Acquisition");
        if(!Set.of("Acquisition","Offering").contains(type))throw bad("Choose a supported deal type");
        var company=identity(deal.path("target").asText(),result);
        if(company==null)return;
        String family=company.path("family").asText();
        var checks=parallel(result,new Job("Security scope",INSTRUMENTS,"securities",family),
            new Job("Sanctions check",SANCTIONS,"monitor",family),
            new Job("Existing restrictions",EXPOSURE,"conflicts",family+(request.lag()?":lag":"")));
        if(checks.stream().anyMatch(Objects::isNull)||!fresh(checks.get(2),result))return;
        boolean sanctioned=checks.get(1).path("sanctioned").asBoolean();
        var start=date(request);
        var draft=result.putArray("draft");
        for(var security:checks.getFirst().path("instruments")){
            var row=draft.addObject().put("security",security.asText()).put("desk",desk)
                .put("activity",sanctioned?"All activities":type.equals("Offering")?"Research":"Principal trading")
                .put("effective",start.toString()).put("permitted",sanctioned?"None":"Unsolicited agency");
            if(sanctioned)row.putNull("reviewBy");else row.put("reviewBy",start.plusDays(30).toString());
        }
        result.set("currentDeskRows",json.valueToTree(db.queryForList(
            "select * from distribution where desk=? and ended is null order by security_id",desk)));
        result.put("summary",request.scenario()==Case.WHAT_IF?"Preview of who and what would be affected. Nothing was published."
            :"Draft generated using fictional policy. Review the desk, activity, dates, and permitted trades before approval.");
        result.put("sanctioned",sanctioned);
    }

    private void crossing(Request request,ObjectNode result)throws Exception{
        var deal=deal(request);
        String person=require(request.person(),"Person");
        var check=lookup(new Job("Role, assignments and history",ACCESS_REVIEW,"crossings",person));
        evidence(result,check);
        var facts=check.path("output");
        if(!facts.has("role")||facts.path("role").asText().equals("Unknown")){
            hold(result,"Missing role or assignment evidence");return;
        }
        var flags=result.putArray("flags");
        if(!facts.path("role").asText().equals("Advisory"))flags.add("Role requires additional review");
        boolean assigned=false;
        for(var project:facts.path("assigned"))if(project.asText().equals(deal.path("project").asText()))assigned=true;
        if(!assigned)flags.add("No current assignment to this deal");
        if(facts.path("pastCrossings").asInt()>=3)flags.add("Multiple past crossings");
        result.put("summary","A reviewer must decide whether to grant access.");
    }

    private void endCheck(Request request,ObjectNode result)throws Exception{
        var deal=deal(request);
        String id=deal.path("eventId").asText();
        var company=identity(deal.path("target").asText(),result);
        if(company==null)return;
        var checks=parallel(result,new Job("Closure and inactivity",LIFECYCLE,"lifecycle",deal.path("project").asText()),
            new Job("Sanctions check",SANCTIONS,"monitor",company.path("family").asText()));
        if(checks.stream().anyMatch(Objects::isNull))return;
        var rows=active(id);
        result.set("activeRestrictions",rows);
        String state=checks.getFirst().path("state").asText();
        result.put("summary",rows.isEmpty()?"No active restrictions for this event":
            checks.get(1).path("sanctioned").asBoolean()?"Retain. Sanctions require separate handling.":
            state.equals("CLOSED")?"Candidate to end. Confirm the closure and scope.":
            state.equals("QUIET")?"Candidate for watch-only review. Quiet activity alone does not end restrictions.":
            "Retain. The engagement is active.");
    }

    private void verify(Request request,ObjectNode result)throws Exception{
        var entity=identity(require(request.target(),"Company"),result);
        if(entity==null)return;
        String family=entity.path("family").asText();
        var checks=parallel(result,new Job("Independent parent verification",REGISTRY,"registry",family),
            new Job("Instrument coverage",INSTRUMENTS,"securities",family),
            new Job("Source reconciliation",EXPOSURE,"conflicts",family+(request.lag()?":lag":"")),
            new Job("Expected instruments",INSTRUMENTS,"coverage",family));
        if(checks.stream().anyMatch(Objects::isNull))return;
        var flags=result.putArray("flags");
        if(!checks.getFirst().path("parent").equals(entity.path("parent")))flags.add("Corporate registries disagree on parent");
        var missing=subtract(checks.get(3).path("instruments"),checks.get(1).path("instruments"));
        if(!missing.isEmpty())flags.add("Missing securities: "+String.join(", ",missing));
        if(!fresh(checks.get(2),result))flags.add("Related-deal replica is stale");
        if(!flags.isEmpty())hold(result,"Reconcile evidence before relying on the result");
        else result.put("summary","Sources agree on parent, coverage, and freshness");
    }

    private void search(Request request,ObjectNode result)throws Exception{
        String question=require(request.query(),"Question").toUpperCase(Locale.ROOT);
        var known=db.queryForList("select distinct security_id from distribution",String.class);
        var ids=new LinkedHashSet<>(known);
        ids.addAll(List.of("CTSO-EQ","CTSO-2031","BCN-EQ","VALE-29","ATLS-EQ"));
        var matches=ids.stream().filter(id->java.util.regex.Pattern.compile(
            "(?<![A-Z0-9-])"+java.util.regex.Pattern.quote(id)+"(?![A-Z0-9-])").matcher(question).find()).toList();
        if(matches.size()!=1)throw bad("Name exactly one security, such as CTSO-EQ");
        String security=matches.getFirst();
        String desk=desk(request,null);
        Timestamp cutoff=cutoff(request);
        var rows=approved(cutoff).stream().filter(x->security.equals(x.get("SECURITY_ID"))&&desk.equals(x.get("DESK"))).toList();
        result.set("matchingRestrictions",json.valueToTree(rows));
        result.set("changeHistory",json.valueToTree(db.queryForList("""
            select distinct a.seq,a.event_id,a.actor,a.action_name,a.logged from audit a
            join distribution d on a.event_id=d.event_id
            where d.security_id=? and d.desk=? and a.logged<? and a.action_name in ('RESTRICT','END')
            order by a.seq
            """,security,desk,cutoff)));
        result.put("summary",rows.isEmpty()?"No approved restriction in this lab for that security, desk and date":
            "Approved restriction found. The rows show the activity, permitted trades, and source event.");
    }

    private void audit(Request request,ObjectNode result)throws Exception{
        Timestamp cutoff=cutoff(request);
        var expected=approved(cutoff);
        var history=db.queryForList("select captured,snapshot from publication_history where captured<? order by revision desc limit 1",
            cutoff);
        var published=history.isEmpty()?null:json.readTree(String.valueOf(history.getFirst().get("SNAPSHOT")));
        result.set("approvedRows",json.valueToTree(expected));
        result.set("changeHistory",json.valueToTree(db.queryForList(
            "select * from audit where logged<? and action_name in ('RESTRICT','END') order by seq",cutoff)));
        if(published==null){
            hold(result,"No historical publication snapshot for this date");return;
        }
        if(request.lag()&&!published.isEmpty()){
            ((com.fasterxml.jackson.databind.node.ArrayNode)published).remove(0);
            result.put("syntheticDrift",true);
        }
        result.set("publishedRows",published);
        var differences=result.putArray("differences");
        var publishedRows=new ArrayList<JsonNode>();
        published.forEach(publishedRows::add);
        var approvedRows=expected.stream().map(json::<JsonNode>valueToTree).toList();
        approvedRows.stream().filter(x->!publishedRows.contains(x))
            .forEach(x->differences.addObject().put("finding","Approved row missing or different").set("row",x));
        publishedRows.stream().filter(x->!approvedRows.contains(x))
            .forEach(x->differences.addObject().put("finding","Unexpected or different published row").set("row",x));
        if(!differences.isEmpty())hold(result,"Published snapshot differs from approved state");
        else result.put("summary","Published snapshot matches approved state as of "+date(request));
    }

    private List<Map<String,Object>> approved(Timestamp cutoff){
        return db.queryForList("""
            select d.event_id,d.security_id,d.desk,d.activity,d.permitted,d.effective,
                cast(null as date) as ended
            from distribution d
            where exists(select 1 from audit a where a.event_id=d.event_id and a.action_name='RESTRICT' and a.logged<?)
            and not exists(select 1 from audit a where a.event_id=d.event_id and a.action_name='END' and a.logged<?)
            order by d.event_id,d.security_id,d.desk
            """,cutoff,cutoff);
    }

    private JsonNode deal(Request request)throws Exception{
        var rows=db.queryForList("select payload from runs where event_id=?",String.class,require(request.eventId(),"Event"));
        if(rows.isEmpty())throw bad("Select a deal from the queue");
        return json.readTree(rows.getFirst());
    }

    private JsonNode active(String id){
        return json.valueToTree(db.queryForList("select * from distribution where event_id=? and ended is null",id));
    }

    private JsonNode identity(String target,ObjectNode result){
        var row=lookup(new Job("Entity resolution",ENTITY,"identity",target));
        evidence(result,row);
        var matches=row.path("output").path("matches");
        if(matches.size()!=1){hold(result,"Resolve the company identity before continuing");return null;}
        return matches.get(0);
    }

    private List<JsonNode> parallel(ObjectNode result,Job... jobs){
        var context=Context.current();
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()){
            var futures=Arrays.stream(jobs).map(job->CompletableFuture.supplyAsync(()->{
                try(var scope=context.makeCurrent()){return lookup(job);}
            },executor)).toList();
            return futures.stream().map(future->{
                var row=future.join();evidence(result,row);return row.get("output");
            }).toList();
        }
    }

    private ObjectNode lookup(Job job){
        var span=tracer.spanBuilder("workbench."+job.tool()).startSpan();
        var row=json.createObjectNode().put("specialist",job.name()).put("tool",job.tool())
            .put("role",job.role().name()).put("key",job.key()).put("span",span.getSpanContext().getSpanId());
        try(var scope=span.makeCurrent()){
            var output=tools.call(job.role(),job.tool(),job.key());
            row.set("output",output);
            workflow.assess(job.name(),row,output,()->tools.call(job.role(),"evidence",job.tool()));
        }catch(Exception e){
            row.remove("output");
            row.put("failure",e instanceof SecurityException?"Specialist tool denied":"Specialist needs review");
            span.setStatus(StatusCode.ERROR);
        }finally{span.end();}
        return row;
    }

    private static boolean fresh(JsonNode source,ObjectNode result){
        if(source.has("sourceVersion")&&source.path("sourceVersion").equals(source.path("replicaVersion")))return true;
        hold(result,"Source watermark and replica watermark differ");return false;
    }
    private static void evidence(ObjectNode result,ObjectNode row){
        result.withArray("evidence").add(row);
        if(row.has("failure"))hold(result,"Specialist evidence incomplete");
    }
    private static void hold(ObjectNode result,String reason){result.put("status","INCOMPLETE").put("summary",reason);}
    private static String require(String value,String name){
        if(value==null||value.isBlank()||value.length()>200)throw bad("Enter "+name);
        return value.strip();
    }
    private static String desk(Request request,JsonNode deal){
        if(request.desk()!=null&&!request.desk().isBlank())return require(request.desk(),"Desk");
        if(deal!=null)return deal.path("desk").asText();
        throw bad("Choose a desk");
    }
    private static LocalDate date(Request request){return Objects.requireNonNullElseGet(request.date(),LocalDate::now);}
    private static Timestamp cutoff(Request request){return Timestamp.valueOf(date(request).plusDays(1).atStartOfDay());}
    private static ResponseStatusException bad(String message){return new ResponseStatusException(HttpStatus.BAD_REQUEST,message);}
}
