package lab;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.beans.factory.annotation.Autowired;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import static org.awaitility.Awaitility.await;

@EmbeddedKafka(partitions=1,topics="controlroom.deals",bootstrapServersProperty="spring.kafka.bootstrap-servers",
    brokerProperties={"listeners=PLAINTEXT://127.0.0.1:0"})
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.datasource.url=jdbc:h2:mem:kafka","controlroom.kafka=true","logging.level.root=WARN"})
@org.springframework.test.annotation.DirtiesContext
@org.springframework.test.context.ActiveProfiles("test")
class KafkaTest {
    @Autowired Api api;
    @Autowired Inbox inbox;
    @Test void consumes()throws Exception{
        api.submit(new Deal("k1","Falcon","Contoso Ltd","Research",Deal.Kind.NEW));
        await().atMost(Duration.ofSeconds(35)).ignoreExceptions().until(()->
            inbox.read("k1").path("status").asText().equals("REVIEW"));
    }
}
