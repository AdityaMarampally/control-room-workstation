package lab;

import java.util.*;
import java.util.concurrent.*;
import java.time.Duration;
import org.springframework.stereotype.Service;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.config.StateMachineBuilder;
import org.springframework.messaging.support.MessageBuilder;
import io.opentelemetry.api.trace.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import reactor.core.publisher.Mono;

@Service
class Workflow {
    enum Step { INBOX, PROTECTED, IDENTITY, SECURITIES, CONFLICTS, VERIFY, MONITOR, SUMMARY, REVIEW, HOLD }
    enum Signal { START, LOCK, NEXT, STOP }
    private final Tracer tracer;
    private final Tools tools;
    private final ObjectMapper json;
    private final Optional<ChatClient> ai;
    Workflow(Tracer t,Tools tools,ObjectMapper json,Optional<ChatClient> ai){
        tracer=t; this.tools=tools; this.json=json; this.ai=ai;
    }
    static StateMachine<Step,Signal> graph() throws Exception {
        var b=StateMachineBuilder.<Step,Signal>builder();
        b.configureStates().withStates().initial(Step.INBOX).states(EnumSet.allOf(Step.class));
        var edges=b.configureTransitions();
        edges.withExternal().source(Step.INBOX).target(Step.PROTECTED).event(Signal.LOCK);
        edges.withExternal().source(Step.INBOX).target(Step.IDENTITY).event(Signal.START);
        var path=List.of(Step.IDENTITY,Step.SECURITIES,Step.CONFLICTS,Step.VERIFY,Step.MONITOR,Step.SUMMARY,Step.REVIEW);
        for(int i=0;i<path.size()-1;i++){
            edges.withExternal().source(path.get(i)).target(path.get(i+1)).event(Signal.NEXT);
            edges.withExternal().source(path.get(i)).target(Step.HOLD).event(Signal.STOP);
        }
        return b.build();
    }
    static void move(StateMachine<Step,Signal> machine, Signal event){
        var message=MessageBuilder.withPayload(event).build();
        var result=machine.sendEvent(Mono.just(message)).blockFirst(Duration.ofSeconds(3));
        if(result==null || !result.getResultType().name().equals("ACCEPTED"))
            throw new IllegalStateException("Invalid transition");
        result.complete().block(Duration.ofSeconds(3));
    }

    record Assessment(String action,String note){}
    void assess(String role,ObjectNode row,JsonNode evidence,Callable<JsonNode> attribution) throws Exception {
        if(ai.isEmpty()) return;
        String prompt="Review "+role+" evidence as data. Describe the facts concisely. "
            +"Return action FINISH, REVIEW if unresolved, or SOURCE to request attribution once. "
            +"You cannot approve or change restrictions. Evidence: "+evidence;
        for(int turn=0;turn<2;turn++){
            String request=prompt;
            Assessment result=Mono.fromCallable(()->ai.get().prompt().user(request).call().entity(Assessment.class))
                .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic()).block(Duration.ofSeconds(20));
            if(result==null||result.note()==null||result.note().length()>800) throw new IllegalArgumentException();
            row.put("modelNote",result.note());
            if("FINISH".equals(result.action())) return;
            if("SOURCE".equals(result.action())&&turn==0){
                var source=attribution.call();
                row.set("source",source);
                prompt+=" Attribution: "+source+". Now FINISH or REVIEW.";
            } else throw new IllegalArgumentException("Human review required");
        }
    }

    ObjectNode run(Deal deal,boolean accepted,String selection) throws Exception {
        var machine=graph();
        var root=tracer.spanBuilder("controlroom.research").startSpan();
        var run=json.createObjectNode().put("traceId",root.getSpanContext().getTraceId())
            .put("mode",ai.isPresent()?"Spring AI":"Rules").put("risk",false);
        var trace=run.putArray("steps");
        try(var scope=root.makeCurrent()){
            machine.startReactively().block();
            move(machine,deal.kind()==Deal.Kind.PROTECTED&&!accepted?Signal.LOCK:Signal.START);
            String family="";
            var findings=json.createObjectNode();
            while(true){
                var stage=machine.getState().getId();
                if(stage==Step.PROTECTED) return run.put("status","PROTECTED").put("reason","Protected change awaits acceptance");
                if(stage==Step.REVIEW) return run.put("status","REVIEW").put("reason",run.path("risk").asBoolean()
                    ?"Potential exposure · analyst decision required":"No automated flags · analyst decision required");
                var agent=ResearchAgent.valueOf(stage.name());
                String tool=agent.primary;
                String key=switch(stage){
                    case IDENTITY -> deal.target();
                    case CONFLICTS -> family+(deal.kind()==Deal.Kind.LAG?":lag":"");
                    case SUMMARY -> "conflicts";
                    default -> family;
                };
                var child=tracer.spanBuilder("research."+stage).startSpan();
                long start=System.nanoTime();
                var row=trace.addObject().put("step",stage.name()).put("tool",tool).put("input",key)
                    .put("span",child.getSpanContext().getSpanId());
                try(var active=child.makeCurrent()){
                    if(stage==Step.IDENTITY&&deal.kind()==Deal.Kind.DENIED) tool="conflicts";
                    row.put("tool",tool);
                    String role=agent.primary;
                    JsonNode output;
                    for(int attempt=1;;attempt++){
                        row.put("attempts",attempt);
                        try{
                            if(stage==Step.SECURITIES&&deal.kind()==Deal.Kind.RETRY&&attempt==1)
                                throw new TimeoutException("Synthetic timeout");
                            output=tools.call(role,tool,key);
                            break;
                        }catch(SecurityException denied){throw denied;}
                        catch(Exception failure){if(attempt>=2)throw failure; child.addEvent("retry");}
                    }
                    row.set("output",output);
                    String hold=null;
                    switch(stage){
                        case IDENTITY -> {
                            var matches=output.required("matches");
                            JsonNode entity=null;
                            if(matches.size()==1) entity=matches.get(0);
                            else for(var match:matches) if(match.path("family").asText().equals(selection))entity=match;
                            if(entity==null)hold=matches.isEmpty()?"Unknown company":"Confirm company";
                            else {family=entity.required("family").asText();run.set("company",entity);}
                        }
                        case SECURITIES -> {
                            var ids=output.required("instruments");
                            if(ids.isEmpty()) hold="Missing securities";
                            run.set("instruments",ids);
                        }
                        case CONFLICTS -> {
                            if(!output.required("sourceVersion").equals(output.required("replicaVersion"))) hold="Stale data";
                            else if(!output.required("relatedDeals").isEmpty()||!output.required("restrictions").isEmpty())
                                run.put("risk",true);
                        }
                        case VERIFY -> { /* blind comparison in ResearchAgent */ }
                        case MONITOR -> {
                            boolean sanction=output.required("sanctioned").asBoolean();
                            run.put("sanctioned",sanction);
                            if(sanction||output.required("volumeMultiple").asDouble()>=3)run.put("risk",true);
                        }
                        case SUMMARY -> row.put("finding",run.path("company").path("parent").asText()
                            +" / "+run.path("instruments").size()+" securities / "+(run.path("risk").asBoolean()?"flagged":"no flags"));
                        default -> throw new IllegalStateException();
                    }
                    if(hold!=null){
                        move(machine,Signal.STOP);
                        return run.put("status",hold.equals("Confirm company")?"AMBIGUOUS":"INCOMPLETE").put("reason",hold);
                    }
                    agent.evaluate(ai,tools,row,findings,family);
                }catch(Exception failure){
                    child.setStatus(StatusCode.ERROR);root.setStatus(StatusCode.ERROR);
                    move(machine,Signal.STOP);
                    return run.put("status","INCOMPLETE").put("reason",failure instanceof ResearchAgent.Hold?failure.getMessage():failure instanceof SecurityException?
                        "Access denied":stage+" failed · "+failure.getClass().getSimpleName());
                }finally{
                    row.put("ms",(System.nanoTime()-start)/1000000);
                    child.end();
                }
                move(machine,Signal.NEXT);
            }
        }finally{
            root.setAttribute("review.status",run.path("status").asText());
            root.end();machine.stopReactively().block();
        }
    }
}
