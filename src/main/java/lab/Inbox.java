package lab;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.*;

@Service
class Inbox {
    private final JdbcTemplate db;
    private final Workflow workflow;
    private final ObjectMapper json;
    Inbox(JdbcTemplate db,Workflow workflow,ObjectMapper json){
        this.db=db;this.workflow=workflow;this.json=json;
    }
    @Transactional(rollbackFor=Exception.class)
    public ObjectNode receive(Deal deal) throws Exception {
        String payload=json.writeValueAsString(deal);
        var existing=db.queryForList("select payload from runs where event_id=?",String.class,deal.eventId());
        if(!existing.isEmpty()){
            if(!deal.equals(json.readValue(existing.getFirst(),Deal.class))) throw conflict();
            return read(deal.eventId());
        }
        Deal baseline=null;
        if(deal.baseEventId()!=null){
            var versions=db.queryForList("select payload from runs where event_id=?",String.class,deal.baseEventId());
            if(versions.isEmpty())throw conflict();
            baseline=json.readValue(versions.getFirst(),Deal.class);
            String status=read(baseline.eventId()).path("status").asText();
            if(!baseline.project().equals(deal.project())||!Set.of("REVIEW","RESTRICTED","WATCHED","ENDED","SECOND_REVIEW").contains(status))
                throw conflict();
        }
        var result=workflow.run(deal,false,null);
        result.put("stage",deal.kind()==Deal.Kind.UPDATED?"Announced":"Mandated");
        if(deal.kind()==Deal.Kind.UPDATED)result.put("previousStage","Mandated");
        result.set("deal",json.valueToTree(deal));
        db.update("insert into runs(event_id,payload,result) values(?,?,?)",deal.eventId(),payload,result.toString());
        if(baseline!=null)db.update("insert into deal_versions values(?,?,?,?)",
            deal.eventId(),baseline.eventId(),json.writeValueAsString(baseline),payload);
        audit(deal.eventId(),"System","RECEIVED");
        return result;
    }
    ObjectNode preview(String id) throws Exception {
        var saved=read(id);
        var deal=json.treeToValue(saved.required("deal"),Deal.class);
        return workflow.run(deal,false,saved.at("/company/family").asText(null));
    }
    ObjectNode read(String id) throws Exception {
        return (ObjectNode)json.readTree(db.queryForObject("select result from runs where event_id=?",String.class,id));
    }
    void audit(String id,String actor,String action){
        db.update("insert into audit(event_id,actor,action_name) values(?,?,?)",id,actor,action);
    }
    static ResponseStatusException conflict(){return new ResponseStatusException(HttpStatus.CONFLICT);}
    @Transactional(rollbackFor=Exception.class)
    public ObjectNode review(String id,String action,String value) throws Exception {
        return decide(id,action,value,"APPROVE_WATCH".equals(action)?"M. Chen":"A. Reyes");
    }
    @Transactional(rollbackFor=Exception.class)
    public ObjectNode decide(String id,String action,String value,String reviewer) throws Exception {
        if(reviewer==null&&"APPROVE_WATCH".equals(action))throw conflict();
        String actor=reviewer==null?"A. Reyes":reviewer;
        if(!Set.of("A. Reyes","M. Chen").contains(actor))throw conflict();
        var rows=db.queryForList("select payload from runs where event_id=? for update",String.class,id);
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var deal=json.readValue(rows.getFirst(),Deal.class);
        var r=read(id);
        String status=r.path("status").asText();
        switch(action){
            case "ACCEPT_CHANGE","SELECT" -> {
                boolean change=action.equals("ACCEPT_CHANGE");
                if(!status.equals(change?"PROTECTED":"AMBIGUOUS"))throw conflict();
                if(!change){
                    boolean valid=false;
                    for(var c:r.at("/steps/0/output/matches")) if(c.path("family").asText().equals(value))valid=true;
                    if(!valid)throw conflict();
                }
                var prior=r;
                r=workflow.run(deal,true,change?null:value);
                r.set("deal",prior.get("deal"));
                r.set("priorTrace",prior);
                r.put("stage",prior.path("stage").asText("Mandated"));
            }
            case "ANNOUNCE" -> {
                if(!Set.of("REVIEW","WATCHED","RESTRICTED").contains(status)
                   ||!r.path("stage").asText("Mandated").equals("Mandated"))throw conflict();
                r.put("previousStage","Mandated").put("stage","Announced");
            }
            case "REQUEST_CROSSING" -> {
                if(!Set.of("REVIEW","WATCHED","RESTRICTED").contains(status)||r.has("insider")
                    ||"Pending".equals(r.path("crossing").asText())||value==null||value.isBlank()||value.length()>300)throw conflict();
                r.put("crossing","Pending").put("requestedBy",actor).put("wallReason",value.strip())
                    .put("candidate","Jordan Lee").put("requestedAt",java.time.Instant.now().toString());
            }
            case "APPROVE_CROSSING","REJECT_CROSSING" -> {
                if(!"Pending".equals(r.path("crossing").asText())||actor.equals(r.path("requestedBy").asText()))throw conflict();
                boolean approved=action.equals("APPROVE_CROSSING");
                r.put("crossing",approved?"Approved":"Rejected").put("reviewedBy",actor)
                    .put("reviewedAt",java.time.Instant.now().toString());
                if(approved)r.put("insider",r.path("candidate").asText());
            }
            case "RESTRICT" -> {
                if(!Set.of("REVIEW","WATCHED").contains(status))throw conflict();
                for(var sec:r.required("instruments"))
                    db.update("insert into distribution values(?,?,?,?,?,CURRENT_DATE,null)",id,sec.asText(),deal.desk(),
                        "Principal trading",r.path("sanctioned").asBoolean()?"None":"Unsolicited agency");
                r.put("status","RESTRICTED");
            }
            case "END" -> {
                if(!status.equals("RESTRICTED")||r.path("sanctioned").asBoolean())throw conflict();
                db.update("update distribution set ended=CURRENT_DATE where event_id=? and ended is null",id);
                r.put("status","ENDED").put("previousStage",r.path("stage").asText("Mandated")).put("stage","Closed");
            }
            case "WATCH" -> {
                if(!status.equals("REVIEW")||r.path("sanctioned").asBoolean())throw conflict();
                r.put("status",r.path("risk").asBoolean()?"SECOND_REVIEW":"WATCHED");
                if(r.path("risk").asBoolean())r.put("submittedBy",actor);
            }
            case "APPROVE_WATCH","RETURN_WATCH" -> {
                if(!status.equals("SECOND_REVIEW")||r.path("sanctioned").asBoolean()
                    ||actor.equals(r.path("submittedBy").asText("A. Reyes")))throw conflict();
                r.put("status",action.equals("APPROVE_WATCH")?"WATCHED":"REVIEW");
                r.put("secondReviewer",actor);
            }
            case "ESCALATE" -> {
                if(!Set.of("PROTECTED","REVIEW","INCOMPLETE","SECOND_REVIEW","AMBIGUOUS").contains(status))throw conflict();
                r.put("status","ESCALATED");
            }
            default -> throw conflict();
        }
        if("WATCHED".equals(r.path("status").asText())&&!r.has("watchedAt"))
            r.put("watchedAt",java.time.LocalDateTime.now().toString());
        db.update("update runs set result=? where event_id=?",r.toString(),id);
        audit(id,actor,action);
        if(Set.of("RESTRICT","END").contains(action)){
            db.update("insert into publication_history(snapshot) values(?)",
                json.writeValueAsString(db.queryForList("select * from distribution where ended is null order by event_id,security_id,desk")));
        }
        return r;
    }
}
