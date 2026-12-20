package lab;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import java.time.LocalDate;
import java.util.UUID;
import static lab.Workbench.Case.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.datasource.url=jdbc:h2:mem:gold","controlroom.kafka=false"})
@ActiveProfiles("test")
class WorkbenchTest {
    @Autowired Workbench workbench;
    @Autowired Inbox inbox;
    @Autowired Tools tools;

    @ParameterizedTest(name="{0}")
    @CsvFileSource(resources="/workbench-golden.csv")
    void scenario(Workbench.Case type,String status,boolean lag)throws Exception{
        String falcon=create("Falcon","Contoso Ltd",Deal.Kind.NEW);
        String event=type==TRIAGE?version(falcon):falcon;
        if(java.util.Set.of(END_CHECK,SEARCH,AUDIT,RECONCILE).contains(type))
            inbox.review(falcon,"RESTRICT",null);
        String company=type==QUALITY?"Contoso Labs":"Contoso Ltd";
        var result=run(type,event,company,lag);
        assertThat(result.path("status").asText()).as(result.toString()).isEqualTo(status);
        switch(type){
            case TRIAGE -> {
                assertThat(result.at("/change/beforeEventId").asText()).isEqualTo(falcon);
                assertThat(result.at("/change/afterEventId").asText()).isEqualTo(event);
                assertThat(result.path("addedSecurities").toString()).contains("BCN-EQ");
                assertThat(result.path("removedSecurities").toString()).contains("CTSO-EQ","CTSO-2031");
                assertThat(result.path("newRelatedDeals").toString()).contains("Harbor");
                assertThat(result.path("evidence").size()).isEqualTo(6);
                assertThat(run(TRIAGE,event,"Ignored form input",true).path("status").asText()).isEqualTo("INCOMPLETE");
            }
            case SUGGEST -> {
                assertThat(result.at("/draft/0/activity").asText()).isEqualTo("Research");
                String review=result.path("reviewId").asText();
                workbench.review(review,new Workbench.Review("APPROVE"));
                assertThat(workbench.reviews().toString()).contains(review,"APPROVE");
                assertThatThrownBy(()->workbench.review(review,new Workbench.Review("REJECT")))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
            }
            case CROSSING -> assertThat(result.path("flags").size()).isEqualTo(3);
            case END_CHECK -> assertThat(result.path("summary").asText()).contains("Candidate to end");
            case SEARCH -> {
                assertThat(result.path("matchingRestrictions").toString()).contains(falcon);
                inbox.review(falcon,"END",null);
                assertThat(run(SEARCH,null,null,false).path("matchingRestrictions").toString()).doesNotContain(falcon);
            }
            case AUDIT -> {
                assertThat(result.path("differences").size()).isZero();
                assertThat(result.path("changeHistory").toString()).contains(falcon);
            }
            case RECONCILE -> assertThat(result.path("differences").size()).isPositive();
            case QUALITY -> assertThat(result.path("flags").toString()).contains("disagree","BCN-2034","stale");
            case VERIFY -> assertThat(result.path("flags").size()).isZero();
            case WHAT_IF -> {
                assertThat(result.path("draft").size()).isPositive();
                assertThat(result.has("reviewId")).isFalse();
            }
        }
    }

    @Test void rejectsOutOfScopeToolAndAttribution()throws Exception {
        assertThatThrownBy(()->tools.call(Tools.Specialist.ENTITY,"conflicts","P1")).isInstanceOf(SecurityException.class);
        assertThatThrownBy(()->tools.call(Tools.Specialist.ENTITY,"evidence","conflicts")).isInstanceOf(SecurityException.class);
        assertThat(tools.call(Tools.Specialist.ENTITY,"evidence","identity").has("source")).isTrue();
    }
    @Test void legacyEventDoesNotFabricateBaseline() throws Exception {
        var id=create("Lark","Contoso Ltd",Deal.Kind.PROTECTED);
        var result=run(TRIAGE,id,"Contoso Labs",false);
        assertThat(result.path("status").asText()).isEqualTo("INCOMPLETE");
        assertThat(result.path("summary").asText()).contains("no recorded prior version");
    }

    private String version(String base)throws Exception{
        var id=UUID.randomUUID().toString();
        inbox.receive(new Deal(id,"Falcon","Contoso Labs","Equities",Deal.Kind.PROTECTED,base));
        return id;
    }
    private String create(String project,String target,Deal.Kind kind)throws Exception{
        var id=UUID.randomUUID().toString();
        inbox.receive(new Deal(id,project,target,"Equities",kind));
        return id;
    }
    private com.fasterxml.jackson.databind.JsonNode run(Workbench.Case type,String id,String target,boolean lag)throws Exception {
        return workbench.run(new Workbench.Request(type,id,target,"Analyst B","Equities",
            "Is CTSO-EQ restricted?",LocalDate.now(),"Offering",lag));
    }
}
