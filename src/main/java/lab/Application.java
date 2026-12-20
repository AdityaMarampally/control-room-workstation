package lab;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.api.trace.Tracer;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.*;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;

@SpringBootApplication
public class Application {
    public static void main(String[] args) { SpringApplication.run(Application.class,args); }

    @Bean(destroyMethod="close")
    SdkTracerProvider provider(@Value("${OTEL_EXPORTER_OTLP_TRACES_ENDPOINT:}") String endpoint) {
        var builder = SdkTracerProvider.builder();
        if (!endpoint.isBlank()) builder.addSpanProcessor(BatchSpanProcessor.builder(
            OtlpHttpSpanExporter.builder().setEndpoint(endpoint).build()).build());
        return builder.build();
    }
    @Bean Tracer tracer(SdkTracerProvider provider) { return provider.get("controlroom.workflow"); }

    @Bean @ConditionalOnProperty(name="controlroom.model")
    ChatClient chat(@Value("${controlroom.model}") String model,
                    @Value("${controlroom.base-url:http://127.0.0.1:11434}") String url,
                    @Value("${CONTROLROOM_MODEL_KEY:local}") String key) {
        var api=OpenAiApi.builder().baseUrl(url).apiKey(key).build();
        return ChatClient.create(OpenAiChatModel.builder().openAiApi(api)
            .defaultOptions(OpenAiChatOptions.builder().model(model).temperature(0.0).maxTokens(180).build()).build());
    }
}
