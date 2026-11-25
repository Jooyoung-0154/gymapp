package kr.gym;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

class PauseService {
    final JdbcTemplate db;final SecurityTools crypto;
    PauseService(JdbcTemplate db,SecurityTools crypto){this.db=db;this.crypto=crypto;}
    private LocalDate today(){return LocalDate.now(CheckinRules.SEOUL);}
    private void role(AuthService.Actor actor,String role){if(actor==null||!actor.roles().contains(role))throw new ApiError(403,"ACCESS_DENIED","이 기능을 사용할 권한이 없어요.");}
    private String member(String account){
        var rows=db.queryForList("SELECT m.id FROM gym.accounts a JOIN gym.members m ON m.account_id=a.id WHERE a.id=?::bigint AND a.status='ACTIVE' AND m.status='ACTIVE' FOR UPDATE OF a,m",account);
        if(rows.isEmpty())throw new ApiError(409,"MEMBER_NOT_ACTIVE","승인된 회원만 휴회를 신청할 수 있어요.");return rows.getFirst().get("id").toString();
    }
    static Map<Integer,Integer> daysByYear(LocalDate from,LocalDate until){
        var result=new TreeMap<Integer,Integer>();for(var day=from;!day.isAfter(until);day=day.plusDays(1))result.merge(day.getYear(),1,Integer::sum);return result;
    }
    private List<Map<String,Object>> requests(String member){return db.queryForList("SELECT * FROM gym.pause_requests WHERE member_id=?::bigint ORDER BY requested_at DESC",member);}
    private Map<String,Object> view(Map<String,Object> row){
        var result=new LinkedHashMap<String,Object>();for(String key:List.of("id","member_id","membership_id"))result.put(key.equals("member_id")?"memberId":key.equals("membership_id")?"membershipId":key,row.get(key).toString());
        result.put("from",row.get("requested_from").toString());result.put("until",row.get("requested_until").toString());result.put("days",ChronoUnit.DAYS.between(date(row.get("requested_from")),date(row.get("requested_until")))+1);result.put("version",row.get("version"));
        String status=row.get("status").toString();if(List.of("APPROVED","ACTIVE").contains(status)){if(date(row.get("actual_until")).isBefore(today()))status="ENDED";else if(!date(row.get("actual_from")).isAfter(today()))status="ACTIVE";}
        result.put("status",status);result.put("reason",Objects.toString(row.get("decision_reason"),""));return result;
    }
    Map<String,Object> summary(AuthService.Actor actor){
        role(actor,"MEMBER");String member=member(actor.id());var rows=requests(member);var usage=new TreeMap<Integer,Integer>();
        for(var row:rows)if(!List.of("CANCELLED","REJECTED").contains(row.get("status")))daysByYear(date(row.get("requested_from")),date(row.get("requested_until"))).forEach((year,n)->usage.merge(year,n,Integer::sum));
        return Map.of("today",today().toString(),"annualLimit",30,"usedDays",usage.getOrDefault(today().getYear(),0),"usageByYear",usage,"requests",rows.stream().map(this::view).toList());
    }
    private void quota(String member,LocalDate from,LocalDate until,String ignore){
        var used=new TreeMap<Integer,Integer>();
        for(var row:requests(member))if(!row.get("id").toString().equals(ignore)&&!List.of("CANCELLED","REJECTED").contains(row.get("status"))) {
            var a=date(row.get("requested_from"));var b=date(row.get("requested_until"));
            if(!a.isAfter(until)&&!b.isBefore(from))throw new ApiError(409,"PAUSE_OVERLAP","기존 휴회 신청과 기간이 겹쳐요.");
            daysByYear(a,b).forEach((year,n)->used.merge(year,n,Integer::sum));
        }
        for(var entry:daysByYear(from,until).entrySet())if(used.getOrDefault(entry.getKey(),0)+entry.getValue()>30)throw new ApiError(409,"PAUSE_ANNUAL_LIMIT",entry.getKey()+"년 휴회는 최대 30일까지 신청할 수 있어요. 대기 중인 신청도 포함해요.");
    }
    AuthService.Reply request(AuthService.Actor actor,Map<String,Object> body){
        role(actor,"MEMBER");String member=member(actor.id());LocalDate from,until;
        try{from=LocalDate.parse(AuthService.text(body,"from",10));until=LocalDate.parse(AuthService.text(body,"until",10));}catch(RuntimeException e){throw ApiError.invalid("휴회 날짜를 확인해 주세요.");}
        if(!from.isAfter(today())||until.isBefore(from)||ChronoUnit.DAYS.between(from,until)>=30||until.getYear()>2100)throw ApiError.invalid("내일부터 시작하는 1~30일의 휴회 기간을 선택해 주세요.");
        quota(member,from,until,"");
        var passes=db.queryForList("SELECT * FROM gym.memberships WHERE member_id=?::bigint AND status='REGISTERED' AND starts_on<=?::date AND current_expires_on>=?::date ORDER BY starts_on FOR UPDATE",member,from.toString(),from.toString());
        if(passes.isEmpty())throw ApiError.invalid("휴회 시작일에 유효한 시설 이용권이 필요해요.");
        db.queryForList("SELECT pg_advisory_xact_lock(hashtextextended('pause-policy',0))");
        var policies=db.queryForList("SELECT id FROM gym.pause_policy_versions WHERE effective_from<=now() AND (effective_until IS NULL OR effective_until>now())");
        if(policies.isEmpty()){db.update("INSERT INTO gym.pause_policy_versions(effective_from,min_days,max_days,max_requests_per_contract,changed_by,reason) VALUES(now(),1,30,365,?::bigint,'연간 30일 회원 신청')",actor.id());policies=db.queryForList("SELECT id FROM gym.pause_policy_versions WHERE effective_from<=now() AND (effective_until IS NULL OR effective_until>now())");}
        Long id=db.queryForObject("INSERT INTO gym.pause_requests(membership_id,member_id,pause_policy_id,policy_snapshot,requested_from,requested_until,status,requested_by) VALUES(?,?::bigint,?,'{\"annualLimit\":30,\"calendarYear\":true,\"memberRequested\":true}',?::date,?::date,'REQUESTED',?::bigint) RETURNING id",Long.class,passes.getFirst().get("id"),member,policies.getFirst().get("id"),from.toString(),until.toString(),actor.id());return AuthService.Reply.ok(Map.of("id",id.toString()));
    }
    AuthService.Reply cancel(AuthService.Actor actor,String id,Map<String,Object> body){
        role(actor,"MEMBER");String member=member(actor.id());var row=locked(id,member,body);
        db.update("UPDATE gym.pause_requests SET status='CANCELLED',version=version+1 WHERE id=?::bigint",id);return AuthService.Reply.ok(Map.of("id",id,"status","CANCELLED"));
    }
    private Map<String,Object> locked(String id,String member,Map<String,Object> body){
        var rows=db.queryForList("SELECT * FROM gym.pause_requests WHERE id=?::bigint AND member_id=?::bigint FOR UPDATE",AuthService.id(id),member);
        if(rows.isEmpty())throw new ApiError(404,"PAUSE_NOT_FOUND","휴회 신청을 찾을 수 없어요.");var row=rows.getFirst();
        if(!"REQUESTED".equals(row.get("status"))||!(body.get("version") instanceof Number version)||version.intValue()!=((Number)row.get("version")).intValue())throw new ApiError(409,"PAUSE_CHANGED","이미 처리되거나 변경된 신청이에요. 다시 불러와 주세요.");return row;
    }
    Map<String,Object> admin(AuthService.Actor actor){
        role(actor,"OPERATOR");var rows=db.queryForList("SELECT p.*,a.display_name_ciphertext,a.phone_ciphertext FROM gym.pause_requests p JOIN gym.members m ON m.id=p.member_id JOIN gym.accounts a ON a.id=m.account_id WHERE a.status<>'WITHDRAWN' ORDER BY CASE WHEN p.status='REQUESTED' THEN 0 ELSE 1 END,p.requested_at DESC");
        return Map.of("requests",rows.stream().map(row->{var item=view(row);item.put("name",crypto.decrypt((byte[])row.get("display_name_ciphertext")));item.put("phone",crypto.decrypt((byte[])row.get("phone_ciphertext")));return item;}).toList());
    }
    AuthService.Reply decide(AuthService.Actor actor,String id,Map<String,Object> body){
        role(actor,"OPERATOR");var target=db.queryForList("SELECT m.account_id FROM gym.pause_requests p JOIN gym.members m ON m.id=p.member_id WHERE p.id=?::bigint",AuthService.id(id));if(target.isEmpty())throw new ApiError(404,"PAUSE_NOT_FOUND","신청을 찾을 수 없어요.");
        String member=member(target.getFirst().get("account_id").toString());var row=locked(id,member,body);
        String decision=AuthService.text(body,"decision",10),reason=Objects.toString(body.get("reason"),"").strip();if(reason.length()>500||!List.of("APPROVE","REJECT").contains(decision))throw ApiError.invalid("승인 또는 거절을 선택해 주세요.");
        if(decision.equals("REJECT")){db.update("UPDATE gym.pause_requests SET status='REJECTED',decided_by=?::bigint,decided_at=now(),decision_reason=?,version=version+1 WHERE id=?::bigint",actor.id(),reason.isEmpty()?"운영자 거절":reason,id);return AuthService.Reply.ok(Map.of("id",id,"status","REJECTED"));}
        var from=date(row.get("requested_from"));var until=date(row.get("requested_until"));if(!from.isAfter(today()))throw ApiError.invalid("시작일이 지난 신청은 승인할 수 없어요. 거절 후 다시 신청해 주세요.");quota(member,from,until,id);
        var passes=db.queryForList("SELECT * FROM gym.memberships WHERE member_id=?::bigint AND status='REGISTERED' ORDER BY starts_on FOR UPDATE",member);
        var pass=passes.stream().filter(p->p.get("id").equals(row.get("membership_id"))).findFirst().orElseThrow(()->ApiError.invalid("해당 이용권이 변경됐어요."));
        if(date(pass.get("starts_on")).isAfter(from)||date(pass.get("current_expires_on")).isBefore(from))throw ApiError.invalid("휴회 시작일의 이용권을 확인해 주세요.");
        int count=(int)ChronoUnit.DAYS.between(from,until)+1;
        db.execute("SET CONSTRAINTS gym.memberships_no_overlap DEFERRED");
        var previousEnd=date(pass.get("current_expires_on")).plusDays(count);boolean after=false;
        for(var next:passes){if(next.get("id").equals(pass.get("id"))){after=true;continue;}if(!after)continue;var start=date(next.get("starts_on"));if(start.isAfter(previousEnd))break;int shift=(int)ChronoUnit.DAYS.between(start,previousEnd)+1;adjust(next,member,id,actor.id(),"RENEWAL_SHIFT",shift,shift);previousEnd=date(next.get("current_expires_on")).plusDays(shift);}
        adjust(pass,member,id,actor.id(),"PAUSE",0,count);
        db.update("UPDATE gym.pause_requests SET status='APPROVED',approved_from=requested_from,approved_until=requested_until,actual_from=requested_from,actual_until=requested_until,decided_by=?::bigint,decided_at=now(),decision_reason=?,version=version+1 WHERE id=?::bigint",actor.id(),reason,id);
        db.queryForList("SELECT id FROM gym.pt_passes WHERE member_id=?::bigint ORDER BY id FOR UPDATE",member);
        var bookings=db.queryForList("SELECT b.* FROM gym.pt_bookings b JOIN gym.pt_holds h ON h.booking_id=b.id WHERE b.member_id=?::bigint AND h.status='HELD' AND b.starts_at<? AND b.ends_at>? FOR UPDATE OF b,h",member,BookingService.ts(until.plusDays(1).atStartOfDay(CheckinRules.SEOUL).toInstant()),BookingService.ts(from.atStartOfDay(CheckinRules.SEOUL).toInstant()));
        for(var b:bookings){db.update("UPDATE gym.pt_holds SET status='RELEASED',resolved_at=now() WHERE booking_id=? AND status='HELD'",b.get("id"));db.update("UPDATE gym.pt_passes SET held_count=held_count-1,version=version+1 WHERE id=?",b.get("pt_pass_id"));db.update("UPDATE gym.pt_bookings SET status='CANCELLED',cancellation_kind='PAUSE',cancelled_at=now(),cancelled_by=?::bigint,version=version+1 WHERE id=?",actor.id(),b.get("id"));db.update("INSERT INTO gym.pt_booking_events(booking_id,event_type,actor_account_id,operation_key,reason,after_values) VALUES(?,'CANCELLED_PAUSE',?::bigint,?,'휴회 승인','{}')",b.get("id"),actor.id(),"pause:"+id+":booking:"+b.get("id"));}
        return AuthService.Reply.ok(Map.of("id",id,"status","APPROVED","extendedDays",count,"cancelledBookings",bookings.size()));
    }
    private void adjust(Map<String,Object> pass,String member,String pause,String actor,String kind,int startShift,int endShift){
        var start=date(pass.get("starts_on"));var end=date(pass.get("current_expires_on"));
        db.update("INSERT INTO gym.membership_adjustments(membership_id,member_id,kind,before_starts_on,after_starts_on,before_expires_on,after_expires_on,pause_request_id,actor_account_id,policy_version_id,operation_key,reason) VALUES(?,?::bigint,?,?::date,?::date,?::date,?::date,?::bigint,?::bigint,?,?,?)",pass.get("id"),member,kind,start.toString(),start.plusDays(startShift).toString(),end.toString(),end.plusDays(endShift).toString(),pause,actor,pass.get("policy_version_id"),"pause:"+pause+":membership:"+pass.get("id"),"회원 휴회 승인 기간 반영");
        db.update("UPDATE gym.memberships SET starts_on=?::date,current_expires_on=?::date,version=version+1 WHERE id=?",start.plusDays(startShift).toString(),end.plusDays(endShift).toString(),pass.get("id"));
    }
    private static LocalDate date(Object value){return LocalDate.parse(value.toString());}
}
