package lab;

import java.util.*;
import java.time.Duration;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.*;
import io.modelcontextprotocol.server.*;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.client.*;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.*;
import io.modelcontextprotocol.json.McpJsonMapper;
import com.fasterxml.jackson.databind.*;

@Configuration
class Tools {
    enum Specialist {
        ENTITY("identity"), INSTRUMENTS("securities","coverage"), EXPOSURE("conflicts"),
        SANCTIONS("monitor"), REGISTRY("registry"), ACCESS_REVIEW("crossings"), LIFECYCLE("lifecycle");
        private final Set<String> allowed;
        Specialist(String... names){allowed=Set.of(names);}
        void check(String tool){if(!allowed.contains(tool))throw new SecurityException("Specialist tool denied");}
    }
    private final String endpoint="/research/"+UUID.randomUUID();
    private final ObjectMapper mapper;
    private final ServletWebServerApplicationContext context;
    private McpSyncClient client;
    Tools(ObjectMapper mapper, ServletWebServerApplicationContext context){
        this.mapper=mapper;
        this.context=context;
    }
    @Bean HttpServletStreamableServerTransportProvider transport(){
        return HttpServletStreamableServerTransportProvider.builder()
            .jsonMapper(McpJsonMapper.getDefault()).mcpEndpoint(endpoint).build();
    }
    @Bean ServletRegistrationBean<HttpServletStreamableServerTransportProvider> register(
        HttpServletStreamableServerTransportProvider transport){
        var bean=new ServletRegistrationBean<>(transport,endpoint);
        bean.setAsyncSupported(true);
        return bean;
    }
    static final Map<String,String> CATALOG=Map.of(
        "ledger","Independent deal and restriction register by corporate family",
        "identity","Find legal entities and verified corporate parents",
        "securities","Return securities linked to the corporate family",
        "conflicts","Compare live family deals, restrictions and source watermarks",
        "monitor","Check sanctions and abnormal volume",
        "evidence","Retrieve source attribution for review",
        "registry","Independent synthetic legal entity registry",
        "crossings","Synthetic role, assignments and prior wall crossings",
        "lifecycle","Synthetic project lifecycle and disposition evidence",
        "coverage","Independent synthetic security coverage register");
    @Bean(destroyMethod="close")
    McpSyncServer server(HttpServletStreamableServerTransportProvider transport){
        var server=McpServer.sync(transport).serverInfo("controlroom-fixtures","1.0")
            .capabilities(ServerCapabilities.builder().tools(true).build()).build();
        CATALOG.forEach((name,description)->{
            var tool=Tool.builder().name(name).description(description).inputSchema(McpJsonMapper.getDefault(),
                """
                {"type":"object","properties":{"key":{"type":"string"}},"required":["key"],"additionalProperties":false}
                """).build();
            server.addTool(McpServerFeatures.SyncToolSpecification.builder().tool(tool).callHandler((exchange,req)->{
                try{
                    var evidence=lookup(name,(String)req.arguments().get("key"));
                    return CallToolResult.builder().addTextContent(mapper.writeValueAsString(evidence)).build();
                }catch(Exception e){
                    return CallToolResult.builder().isError(true).addTextContent("Unknown reference").build();
                }
            }).build());
        });
        return server;
    }

    // Local synthetic reference systems. No access to external financial systems.
    record Company(String name,String family,String parent) {}
    static final List<Company> COMPANIES=List.of(
        new Company("Contoso Ltd","P1","Contoso Group"),new Company("Contoso Labs","P2","Beacon Holdings"),
        new Company("Vale Robotics","P3","Vale Group"),new Company("Atlas Metals","P4","Atlas Industries"));
    static Object lookup(String tool,String key){
        if(tool.equals("registry")){
            var company=COMPANIES.stream().filter(c->c.family().equals(key)).findFirst().orElseThrow();
            return Map.of("parent",key.equals("P2")?"Beacon Capital":company.parent(),"family",key);
        }
        if(tool.equals("crossings"))return switch(key){
            case "Analyst A" -> Map.of("role","Advisory","assigned",List.of("Falcon","Lark"),"pastCrossings",1);
            case "Analyst B" -> Map.of("role","Trading","assigned",List.of("Orion"),"pastCrossings",4);
            default -> Map.of("role","Unknown","assigned",List.of(),"pastCrossings",0);
        };
        if(tool.equals("lifecycle"))return switch(key){
            case "Falcon" -> Map.of("state","CLOSED","evidence","Synthetic closure notice C-41");
            case "Orion" -> Map.of("state","QUIET","evidence","Synthetic 30-day activity review");
            default -> Map.of("state","ACTIVE","evidence","Synthetic active engagement register");
        };
        if(tool.equals("coverage"))return key.equals("P2")?Map.of("instruments",List.of("BCN-EQ","BCN-2034"))
            :lookup("securities",key);
        if(tool.equals("identity")) return Map.of("matches",COMPANIES.stream()
            .filter(c->c.name().toLowerCase(Locale.ROOT).startsWith(key.toLowerCase(Locale.ROOT))).toList());
        if(tool.equals("evidence")) return Map.of("source",Objects.requireNonNull(CATALOG.get(key)));
        String family=key.split(":")[0];
        if(COMPANIES.stream().noneMatch(c->c.family().equals(family))) throw new IllegalArgumentException();
        return switch(tool){
            case "securities" -> Map.of("instruments",switch(family){
                case "P1" -> List.of("CTSO-EQ","CTSO-2031");
                case "P2" -> List.of("BCN-EQ");
                case "P3" -> List.of("VALE-29");
                default -> List.of("ATLS-EQ");
            });
            case "ledger" -> switch(family){
                case "P1" -> Map.of("family",family,"version",42,"engagements",List.of("Orion / parent advisory"),
                    "controls",List.of("CTSO-EQ / Research"));
                case "P2" -> Map.of("family",family,"version",42,"engagements",List.of("Harbor / Beacon Holdings refinancing"),
                    "controls",List.of());
                default -> Map.of("family",family,"version",42,"engagements",List.of(),"controls",List.of());
            };
            case "conflicts" -> {
                boolean stale=key.endsWith(":lag"), active=family.equals("P1")&&!stale;
                yield Map.of("sourceVersion",42,"replicaVersion",stale?41:42,
                    "relatedDeals",active?List.of("Orion / parent advisory"):
                        family.equals("P2")&&!stale?List.of("Harbor / Beacon Holdings refinancing"):List.of(),
                    "restrictions",active?List.of("CTSO-EQ / Research"):List.of());
            }
            case "monitor" -> Map.of("sanctioned",family.equals("P4"),"volumeMultiple",family.equals("P1")?3.2:1.1);
            default -> throw new IllegalArgumentException();
        };
    }
    private synchronized McpSyncClient connection(){
        if(client==null){
            String url="http://127.0.0.1:"+context.getWebServer().getPort();
            var transport=HttpClientStreamableHttpTransport.builder(url).endpoint(endpoint)
                .openConnectionOnStartup(false).build();
            var candidate=McpClient.sync(transport).requestTimeout(Duration.ofSeconds(5)).build();
            candidate.initialize();
            if(!candidate.listTools().tools().stream().map(Tool::name).toList().containsAll(CATALOG.keySet()))
                throw new IllegalStateException("Incomplete tool catalog");
            client=candidate;
        }
        return client;
    }
    JsonNode call(String role,String tool,String key) throws Exception {
        if(!role.equals(tool) && !(tool.equals("evidence") && role.equals(key)))
            throw new SecurityException("Tool denied");
        return invoke(tool,key);
    }
    JsonNode call(Specialist role,String tool,String key) throws Exception {
        role.check(tool.equals("evidence")?key:tool);
        return invoke(tool,key);
    }
    JsonNode followUp(ResearchAgent agent,String choice,String family) throws Exception {
        if(!agent.options.contains(choice))throw new SecurityException("Specialist tool denied");
        return choice.equals("SOURCE")?invoke("evidence",agent.primary):invoke(choice,family);
    }
    private JsonNode invoke(String tool,String key) throws Exception {
        var result=connection().callTool(new CallToolRequest(tool,Map.of("key",key)));
        if(Boolean.TRUE.equals(result.isError())) throw new IllegalStateException("Tool error");
        return mapper.readTree(((TextContent)result.content().getFirst()).text());
    }
    @org.springframework.context.event.EventListener(org.springframework.context.event.ContextClosedEvent.class)
    public synchronized void disconnect(){
        if(client!=null){
            client.closeGracefully();
            client=null;
        }
    }
}
