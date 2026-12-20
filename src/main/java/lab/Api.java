package lab;

import java.util.*;
import java.util.concurrent.TimeUnit;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

@RestController
class Api {
    private final Inbox inbox;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final KafkaTemplate<String,String> kafka;
    @Value("${controlroom.kafka}") boolean enabled;
    @Value("${controlroom.topic}") String topic;
    Api(Inbox inbox,JdbcTemplate db,ObjectMapper json,KafkaTemplate<String,String> kafka){
        this.inbox=inbox;this.db=db;this.json=json;this.kafka=kafka;
    }
    @Bean @ConditionalOnProperty(name="controlroom.kafka",havingValue="true")
    NewTopic events(){return TopicBuilder.name(topic).partitions(1).replicas(1).build();}
    @KafkaListener(topics="${controlroom.topic}",groupId="controlroom-research-v1",autoStartup="${controlroom.kafka}")
    public void trigger(String payload) throws Exception { inbox.receive(json.readValue(payload,Deal.class)); }

    @PostMapping("/api/deals")
    Object submit(@RequestBody Deal deal) throws Exception {
        if(!enabled)return inbox.receive(deal);
        kafka.send(topic,deal.project(),json.writeValueAsString(deal)).get(8,TimeUnit.SECONDS);
        return Map.of("queued",deal.eventId());
    }
    @PostMapping("/api/deals/{id}/preview")
    Object preview(@PathVariable String id) throws Exception {
        return inbox.preview(id);
    }
    record Decision(String action,String value,String actor){}
    record Note(String body){}
    @PostMapping("/api/deals/{id}/notes")
    void note(@PathVariable String id,@RequestBody Note note){
        if(note.body()==null||note.body().isBlank()||note.body().length()>2000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        int count=db.update("insert into case_notes(event_id,body) select event_id,? from runs where event_id=?",
            note.body().strip(),id);
        if(count==0)throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
    @GetMapping("/api/deals/{id}/activity")
    Object activity(@PathVariable String id){
        return db.queryForList("""
            select actor,action_name,logged from audit where event_id=?
            union all select 'Analyst note',body,logged from case_notes where event_id=?
            order by logged desc
            """,id,id);
    }
    @PostMapping("/api/deals/{id}")
    Object decide(@PathVariable String id,@RequestBody Decision d) throws Exception {
        return inbox.decide(id,d.action(),d.value(),d.actor());
    }
    @GetMapping("/api")
    Object queue() throws Exception {
        var results=new ArrayList<Object>();
        db.query("select created,case_no,result from runs order by created desc,case_no desc",rs->{
            try{
                var row=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(rs.getString("result"));
                row.put("received",rs.getTimestamp("created").toLocalDateTime().toString());
                row.put("reference","CR-%02d-%05d".formatted(rs.getTimestamp("created").toLocalDateTime().getYear()%100,rs.getLong("case_no")));
                results.add(row);
            }catch(java.io.IOException failure){throw new IllegalStateException(failure);}
        });
        return Map.of("transport",enabled?"Kafka":"Direct","runs",results,
            "audit",db.queryForList("select * from audit order by seq desc limit 200"),
            "list",db.queryForList("select * from distribution where ended is null order by effective desc"));
    }
}
