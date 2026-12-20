package lab;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.datasource.url=jdbc:h2:mem:gold","controlroom.kafka=false"})
@org.springframework.test.context.ActiveProfiles("test")
class GoldenTest {
    @Autowired Inbox inbox;
    @Autowired Api api;
    @Autowired Tools tools;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper mapper;
    @Test void chatAndTelemetry() throws Exception {
        var http=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var spans=new java.util.concurrent.atomic.AtomicInteger();
        http.createContext("/v1/chat/completions", exchange->{
            var messages=mapper.readTree(exchange.getRequestBody()).required("messages");
            String system=messages.get(0).path("content").asText();
            boolean check=system.startsWith("CONFLICTS.")||system.startsWith("VERIFY.");
            String action=calls.incrementAndGet()==1?"registry":"FINISH";
            String content=mapper.writeValueAsString(java.util.Map.of("action",action,"note","Synthetic check","verdict",check?"FLAG":"INFO"));
            byte[] data=("""
                {"id":"fixture","object":"chat.completion","created":1,"model":"local",
                "choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant","content":%s}}]}
                """.formatted(mapper.writeValueAsString(content))).getBytes();
            exchange.getResponseHeaders().add("Content-Type","application/json");
            exchange.sendResponseHeaders(200,data.length);
            exchange.getResponseBody().write(data);
            exchange.close();
        });
        http.createContext("/v1/traces", exchange->{
            spans.addAndGet(exchange.getRequestBody().readAllBytes().length);
            exchange.sendResponseHeaders(200,-1);
            exchange.close();
        });
        http.start();
        String url="http://127.0.0.1:"+http.getAddress().getPort();
        var config=new Application();
        try(var provider=config.provider(url+"/v1/traces")){
            var flow=new Workflow(config.tracer(provider),tools,mapper,java.util.Optional.of(config.chat("local",url,"fixture")));
            var result=flow.run(event("Contoso Ltd",Deal.Kind.NEW),false,null);
            assertThat(result.path("status").asText()).as(result.toString()).isEqualTo("REVIEW");
            assertThat(result.at("/steps/0/source/parent").asText()).isEqualTo("Contoso Group");
            assertThat(result.at("/steps/1/inputFindings/IDENTITY/note").asText()).isEqualTo("Synthetic check");
            assertThat(result.at("/steps/3/inputFindings").has("CONFLICTS")).isFalse();
            assertThat(result.at("/steps/4/inputFindings/VERIFY/modelVerdict").asText()).isEqualTo("FLAG");
            assertThat(result.at("/steps/3/verified").asBoolean()).isTrue();
            assertThat(calls.get()).isEqualTo(7);
            provider.forceFlush().join(5,java.util.concurrent.TimeUnit.SECONDS);
            assertThat(spans.get()).isPositive();
        }finally{http.stop(0);}
    }
    @Test void crossRoleToolDenied(){
        assertThatThrownBy(()->tools.followUp(ResearchAgent.VERIFY,"conflicts","P1")).isInstanceOf(SecurityException.class);
        assertThatThrownBy(()->tools.followUp(ResearchAgent.IDENTITY,"coverage","P1")).isInstanceOf(SecurityException.class);
    }
    @Test void verifierStopsOnDifferentDealsEvenIfBothFlag() throws Exception {
        var findings=mapper.createObjectNode();
        findings.putObject("IDENTITY").put("family","P1");
        findings.putObject("CONFLICTS").set("facts",tools.call("conflicts","conflicts","P1"));
        var row=mapper.createObjectNode();
        var ledger=(com.fasterxml.jackson.databind.node.ObjectNode)tools.call("ledger","ledger","P1");
        ledger.putArray("engagements").add("Different advisory");
        row.set("output",ledger);
        assertThatThrownBy(()->ResearchAgent.VERIFY.evaluate(java.util.Optional.empty(),tools,row,findings,"P1"))
            .isInstanceOf(ResearchAgent.Hold.class).hasMessageContaining("disagreement");
        assertThat(findings.has("VERIFY")).isFalse();
    }
    @Test void missingOrStaleLedgerCannotClear() throws Exception {
        var primary=tools.call("conflicts","conflicts","P3");
        var ledger=(com.fasterxml.jackson.databind.node.ObjectNode)tools.call("ledger","ledger","P3");
        assertThat(ResearchAgent.agrees("P3",primary,ledger)).isTrue();
        assertThat(ResearchAgent.agrees("P3",primary,ledger.put("version",41))).isFalse();
        ledger.put("version",42).remove("controls");
        assertThat(ResearchAgent.agrees("P3",primary,ledger)).isFalse();
    }
    Deal event(String name,Deal.Kind kind){
        return new Deal(UUID.randomUUID().toString(),"Falcon",name,"Equities",kind);
    }
    @ParameterizedTest @CsvFileSource(resources="/golden.csv")
    void golden(String target,Deal.Kind kind,String status,int steps,boolean risk,String reason)throws Exception{
        var r=inbox.receive(event(target,kind));
        assertThat(r.path("status").asText()).as(r.toString()).isEqualTo(status);
        assertThat(r.path("steps").size()).isEqualTo(steps);
        assertThat(r.path("risk").asBoolean()).isEqualTo(risk);
        assertThat(r.path("reason").asText()).startsWith(reason);
        assertThat(r.path("traceId").asText()).matches("[0-9a-f]{32}").isNotEqualTo("0".repeat(32));
        if(steps==6)assertThat(r.path("steps").findValuesAsText("step"))
            .containsExactly("IDENTITY","SECURITIES","CONFLICTS","VERIFY","MONITOR","SUMMARY");
        if(kind==Deal.Kind.RETRY)assertThat(r.at("/steps/1/attempts").asInt()).isEqualTo(2);
    }
    @Test void decisions()throws Exception{
        var d=event("Contoso",Deal.Kind.PROTECTED);
        var id=d.eventId();
        var r=inbox.receive(d);
        assertThat(inbox.receive(d)).isEqualTo(r);
        assertThatThrownBy(()->inbox.review(id,"RESTRICT",null)).isInstanceOf(RuntimeException.class);
        inbox.review(id,"ACCEPT_CHANGE",null);
        inbox.review(id,"SELECT","P1");
        inbox.review(id,"REQUEST_CROSSING","Advisory work");
        assertThatThrownBy(()->inbox.decide(id,"APPROVE_CROSSING",null,"A. Reyes"))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        inbox.decide(id,"APPROVE_CROSSING",null,"M. Chen");
        inbox.review(id,"RESTRICT",null);
        assertThat(active(id).toString()).contains("CTSO-2031","Unsolicited agency");
        inbox.review(id,"END",null);
        assertThat(active(id)).isEmpty();
    }
    @SuppressWarnings("unchecked")
    private java.util.List<java.util.Map<String,Object>> active(Object eventId)throws Exception{
        var rows=(java.util.List<java.util.Map<String,Object>>)((java.util.Map<String,Object>)api.queue()).get("list");
        return rows.stream().filter(r->String.valueOf(eventId).equals(String.valueOf(r.get("EVENT_ID")))).toList();
    }
    @Test void gates()throws Exception{
        for(var kind:new Deal.Kind[]{Deal.Kind.NEW,Deal.Kind.LAG}){
            var d=event("Atlas Metals",kind);
            inbox.receive(d);
            assertThatThrownBy(()->inbox.review(d.eventId(),"WATCH",null)).isInstanceOf(RuntimeException.class);
        }
        var d=event("Contoso Ltd",Deal.Kind.NEW);
        inbox.receive(d);
        assertThat(inbox.review(d.eventId(),"WATCH",null).path("status").asText()).isEqualTo("SECOND_REVIEW");
        assertThatThrownBy(()->inbox.decide(d.eventId(),"APPROVE_WATCH",null,"A. Reyes"))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        inbox.decide(d.eventId(),"APPROVE_WATCH",null,"M. Chen");
    }
}
