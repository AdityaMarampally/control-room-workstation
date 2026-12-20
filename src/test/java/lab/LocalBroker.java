package lab;

import org.springframework.kafka.test.EmbeddedKafkaZKBroker;
import java.util.concurrent.CountDownLatch;

/** Disposable loopback broker for the interactive lab. Never packaged in the application. */
public class LocalBroker {
    public static void main(String[] args) throws Exception {
        var broker = new EmbeddedKafkaZKBroker(1, false, 1, "controlroom.deals");
        broker.brokerProperty("listeners","PLAINTEXT://127.0.0.1:19092");
        broker.brokerProperty("advertised.listeners","PLAINTEXT://127.0.0.1:19092");
        broker.kafkaPorts(19092);
        broker.afterPropertiesSet();
        Runtime.getRuntime().addShutdownHook(new Thread(broker::destroy));
        System.out.println("Broker ready on 127.0.0.1:19092");
        new CountDownLatch(1).await();
    }
}
