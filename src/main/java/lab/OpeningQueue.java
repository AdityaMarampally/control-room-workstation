package lab;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@ConditionalOnProperty(name="controlroom.seed",havingValue="true",matchIfMissing=true)
class OpeningQueue implements ApplicationRunner {
    private final Inbox inbox;
    private final JdbcTemplate db;

    OpeningQueue(Inbox inbox,JdbcTemplate db){
        this.inbox=inbox;
        this.db=db;
    }

    @Override
    @Transactional(rollbackFor=Exception.class)
    public void run(ApplicationArguments args) throws Exception {
        if(db.queryForObject("select count(*) from runs",Long.class)>0)return;
        open("Falcon","Contoso Ltd","Equities",Deal.Kind.NEW,
            "The deal team confirmed the parent this morning. Keep both the equity and the 2031 bond in scope.");
        inbox.review("initial-Falcon","RESTRICT",null);
        open("Orion","Vale Robotics","Research",Deal.Kind.UPDATED,
            "The announcement is out. I checked the issuer against the release and kept the bond on watch.");
        inbox.review("initial-Orion","WATCH",null);
        open("Lark","Contoso Labs","Fixed income",Deal.Kind.PROTECTED,
            "The banker changed the target after the mandate was signed. Please confirm the legal name before accepting.");
        open("North","Contoso","Equities",Deal.Kind.NEW,
            "The engagement letter only says Contoso. I asked the team which entity signed.");
        open("Iris","Atlas Metals","Research",Deal.Kind.NEW,
            "The issuer came back on the sanctions check. I sent the match to Compliance for confirmation.");
        open("Delta","Contoso Ltd","Equities",Deal.Kind.LAG,
            "I can see an advisory deal in the source register that hasn't reached this screen yet. Hold clearance.");
        open("Reed","Vale Robotics","Research",Deal.Kind.DENIED,
            "The company lookup was denied. I asked the data owner to check my access.");
        open("Vista","Vale Robotics","Equities",Deal.Kind.RETRY,
            "The block team needs Jordan on the call at noon. Please check the request before sharing the terms.");
        inbox.review("initial-Vista","REQUEST_CROSSING","Coordinate the block allocation with the sales desk");
        open("Titan","Contoso Labs","Fixed income",Deal.Kind.NEW,
            "Harbor is a separate refinancing. I proposed watch only and would like a second read on the overlap.");
        inbox.review("initial-Titan","WATCH",null);
    }

    private void open(String name,String target,String desk,Deal.Kind kind,String note)throws Exception{
        String id="initial-"+name;
        inbox.receive(new Deal(id,name,target,desk,kind));
        db.update("insert into case_notes(event_id,body) values(?,?)",id,note);
    }
}
