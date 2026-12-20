package lab;

import java.util.*;

public record Deal(String eventId,String project,String target,String desk,Kind kind,String baseEventId) {
    public enum Kind { NEW, UPDATED, PROTECTED, LAG, DENIED, RETRY }
    public Deal(String eventId,String project,String target,String desk,Kind kind){
        this(eventId,project,target,desk,kind,null);
    }
    public Deal {
        for(String field:new String[]{eventId,project,target,desk})
            if(field==null||field.isBlank()||!field.matches("[a-zA-Z0-9 ._-]{1,75}"))
                throw new IllegalArgumentException("Invalid event field");
        Objects.requireNonNull(kind);
        if(baseEventId!=null&&(kind!=Kind.PROTECTED||baseEventId.equals(eventId)
            ||!baseEventId.matches("[a-zA-Z0-9 ._-]{1,75}")))throw new IllegalArgumentException("Invalid base event");
    }
}
