package kr.gym;

import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 대상: BookingService — 예약·변경·취소와 종료 후 횟수 차감을 회원 잠금 안에서 처리합니다. */
@Service
class BookingService {
    private final JdbcTemplate db; private final SecurityTools crypto; private final FacilityService facility; private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired
    BookingService(JdbcTemplate db,SecurityTools crypto,FacilityService facility) { this(db,crypto,facility,Clock.systemUTC()); }
    BookingService(JdbcTemplate db,SecurityTools crypto,FacilityService facility,Clock clock) { this.db=db;this.crypto=crypto;this.facility=facility;this.clock=clock; }
    private static void role(AuthService.Actor a,String role) { if(a==null || !a.roles().contains(role))throw new ApiError(403,"ACCESS_DENIED","이 기능을 사용할 권한이 없습니다."); }
    private Instant now() { return clock.instant(); }
    private LocalDate today() { return now().atZone(CheckinRules.SEOUL).toLocalDate(); }
    private String member(AuthService.Actor a) {
        role(a,"MEMBER");return memberAccount(a.id());
    }
    private String memberAccount(String accountId) {
        var rows=db.queryForList("SELECT m.id FROM gym.members m JOIN gym.accounts a ON a.id=m.account_id WHERE a.id=?::bigint AND m.status='ACTIVE' AND a.status='ACTIVE' FOR UPDATE OF m",accountId);
        if(rows.isEmpty())throw new ApiError(409,"MEMBER_NOT_ACTIVE","승인된 회원 정보를 확인해 주세요.");
        return rows.getFirst().get("id").toString();
    }
    private List<Map<String,Object>> passes(String member) {
        return db.queryForList("SELECT * FROM gym.pt_passes WHERE member_id=?::bigint AND status='REGISTERED' ORDER BY id FOR UPDATE",member);
    }
    // 대상: summary()
    // [기능] 종료 수업 정산 후 서버 기준 잔여·현재 예약 횟수와 공개 시간대를 조회합니다.
    @Transactional public Map<String,Object> summary(AuthService.Actor actor,String month) {
        String member=member(actor);settle(member);
        YearMonth selected=parseMonth(month);
        var passRows=passes(member);
        int remaining=passRows.stream().mapToInt(p->number(p,"balance")).sum(),held=passRows.stream().mapToInt(p->number(p,"held_count")).sum();
        var assignment=assignment(member);
        String trainerId=assignment==null?"":assignment.get("trainer_id").toString();
        String trainerName=assignment==null?"담당 트레이너 미지정":crypto.decrypt((byte[])assignment.get("display_name_ciphertext"));
        var slots=new ArrayList<Map<String,Object>>();
        if(assignment!=null) {
            var rows=db.queryForList("SELECT * FROM gym.trainer_slots WHERE trainer_id=?::bigint AND status='PUBLISHED' AND starts_at>=? AND starts_at<? ORDER BY starts_at",trainerId,ts(selected.atDay(1).atStartOfDay(CheckinRules.SEOUL).toInstant()),ts(selected.plusMonths(1).atDay(1).atStartOfDay(CheckinRules.SEOUL).toInstant()));
            for(var row:rows) {
                Instant start=instant(row.get("starts_at")),end=instant(row.get("ends_at"));
                var conflicts=conflicts(member,trainerId,start,end,null);
                boolean own=conflicts.stream().anyMatch(b->b.get("member_id").toString().equals(member));
                boolean eligible=passRows.stream().anyMatch(p->number(p,"balance")>0);
                String status=!start.isAfter(now())?"past":own?"reserved":!conflicts.isEmpty()?"full":!eligible?"expired":(assignment.get("effective_until")!=null && end.isAfter(instant(assignment.get("effective_until"))))||paused(member,start,end)||!open(start,end)||!new TrainerScheduleService(db,facility).allows(trainerId,start,end)?"closed":"available";
                slots.add(Map.of("id",row.get("id").toString(),"date",local(start).toLocalDate().toString(),"time",local(start).toLocalTime().toString(),"durationMinutes",Duration.between(start,end).toMinutes(),"status",status));
            }
        }
        var bookings=db.queryForList("SELECT b.*,a.display_name_ciphertext,j.body_ciphertext AS journal FROM gym.pt_bookings b JOIN gym.trainers t ON t.id=b.trainer_id JOIN gym.accounts a ON a.id=t.account_id LEFT JOIN gym.pt_journals j ON j.booking_id=b.id AND j.status='VISIBLE' WHERE b.member_id=?::bigint ORDER BY b.starts_at DESC",member);
        var items=new ArrayList<Map<String,Object>>();
        for(var b:bookings)items.add(booking(b));
        return Map.of("bookings",items,"remaining",remaining,"held",held,"available",remaining-held,"slots",slots,"trainerName",trainerName,"registered",!passRows.isEmpty(),"today",today().toString(),"serverTime",now().toString());
    }
    private YearMonth parseMonth(String value) {
        try { var month=YearMonth.parse(value);var current=YearMonth.from(today());if(month.isBefore(current)||month.isAfter(current.plusMonths(1)))throw new IllegalArgumentException();return month; }
        catch(RuntimeException e){throw ApiError.invalid("현재 달과 다음 달만 예약할 수 있어요.");}
    }
    private Map<String,Object> assignment(String member) {
        var rows=db.queryForList("SELECT x.*,a.display_name_ciphertext FROM gym.trainer_assignments x JOIN gym.trainers t ON t.id=x.trainer_id JOIN gym.accounts a ON a.id=t.account_id WHERE x.member_id=?::bigint AND x.effective_from<=? AND (x.effective_until IS NULL OR x.effective_until>?) AND t.status='ACTIVE' AND a.status='ACTIVE'",member,ts(now()),ts(now()));
        return rows.isEmpty()?null:rows.getFirst();
    }
    private List<Map<String,Object>> conflicts(String member,String trainer,Instant start,Instant end,String ignore) {
        return db.queryForList("SELECT id,member_id FROM gym.pt_bookings WHERE status<>'CANCELLED' AND (member_id=?::bigint OR trainer_id=?::bigint) AND starts_at<? AND ends_at>? AND (?::bigint IS NULL OR id<>?::bigint)",member,trainer,ts(end),ts(start),ignore,ignore);
    }
    private boolean paused(String member,Instant start,Instant end) {
        return db.queryForObject("SELECT EXISTS(SELECT 1 FROM gym.pause_requests WHERE member_id=?::bigint AND status IN ('APPROVED','ACTIVE','ENDED') AND actual_from<=?::date AND actual_until>=?::date)",Boolean.class,member,local(end.minusNanos(1)).toLocalDate().toString(),local(start).toLocalDate().toString());
    }
    private boolean open(Instant start,Instant end) {
        try { facility.requireOpen(start);facility.requireOpen(end.minusNanos(1));return true; }catch(ApiError e){return false;}
    }
    /** 변경 명령은 AuthService.operation 트랜잭션 안에서만 호출한다. 모든 실패 검증은 기록 변경 전 수행한다. */
    AuthService.Reply create(AuthService.Actor actor,Map<String,Object> body,String key) { return reserve(actor,null,body,key); }
    AuthService.Reply move(AuthService.Actor actor,String id,Map<String,Object> body,String key) { return reserve(actor,id,body,key); }
    // 대상: reserve()
    // [기능] 회원·이용권 잠금 후 시간표와 중복 예약을 재검사하고 PT 횟수를 확보합니다.
    private AuthService.Reply reserve(AuthService.Actor actor,String id,Map<String,Object> body,String key) {
        String member=member(actor);settle(member);var passRows=passes(member);
        var old=id==null?null:owned(member,id);
        if(old!=null && (!"CONFIRMED".equals(old.get("status")) || !canChange(instant(old.get("starts_at")),now())))throw new ApiError(409,"CHANGE_DEADLINE","일정 변경은 원래 시작 24시간 전까지 가능해요.");
        if(old!=null)version(old,body);
        String slotId=AuthService.id(AuthService.text(body,"slotId",19));
        var assignment=assignment(member);
        if(assignment==null)throw new ApiError(409,"TRAINER_REQUIRED","담당 트레이너 지정이 필요해요.");
        // 같은 트레이너의 다른 회원 요청도 직렬화한다. 최종 충돌은 DB 제외 제약이 다시 검사한다.
        db.queryForList("SELECT id FROM gym.trainers WHERE id=? FOR UPDATE",assignment.get("trainer_id"));
        var slots=db.queryForList("SELECT * FROM gym.trainer_slots WHERE id=?::bigint AND trainer_id=? AND status='PUBLISHED' FOR UPDATE",slotId,assignment.get("trainer_id"));
        if(slots.isEmpty())throw new ApiError(409,"SLOT_NOT_AVAILABLE","공개된 담당 트레이너 시간을 다시 선택해 주세요.");
        var slot=slots.getFirst();Instant start=instant(slot.get("starts_at")),end=instant(slot.get("ends_at"));
        parseMonth(YearMonth.from(local(start)).toString());
        if(!start.isAfter(now()))throw new ApiError(409,"PAST_SLOT","지난 시간은 예약할 수 없어요.");
        if(assignment.get("effective_until")!=null && end.isAfter(instant(assignment.get("effective_until"))))throw new ApiError(409,"ASSIGNMENT_END","담당 트레이너 지정 기간 밖의 시간이에요.");
        if(old!=null && old.get("slot_id").toString().equals(slotId))throw ApiError.invalid("다른 시간을 선택해 주세요.");
        if(!conflicts(member,assignment.get("trainer_id").toString(),start,end,id).isEmpty())throw new ApiError(409,"SLOT_CONFLICT","이미 예약된 시간이에요. 다른 시간을 선택해 주세요.");
        if(paused(member,start,end)||!open(start,end)||!new TrainerScheduleService(db,facility).allows(assignment.get("trainer_id").toString(),start,end))throw new ApiError(409,"CLOSED_OR_PAUSED","휴회·시설 운영시간·트레이너 시간표를 확인해 주세요.");
        var pass=passRows.stream().filter(p->(old==null?number(p,"balance")>number(p,"held_count"):p.get("id").equals(old.get("pt_pass_id")))).findFirst().orElseThrow(()->new ApiError(409,"NO_PT_CREDIT","등록된 PT 이용권과 추가 예약 가능 횟수를 확인해 주세요."));
        String bookingId;
        if(old==null) {
            bookingId=db.queryForObject("INSERT INTO gym.pt_bookings(member_id,trainer_id,assignment_id,slot_id,pt_pass_id,starts_at,ends_at,status,charge_due_at,policy_version_id) VALUES(?::bigint,?,?,?,?,?,?,'CONFIRMED',?,?) RETURNING id",Long.class,member,slot.get("trainer_id"),assignment.get("id"),slot.get("id"),pass.get("id"),ts(start),ts(end),ts(end),pass.get("policy_version_id")).toString();
            db.update("INSERT INTO gym.pt_holds(booking_id,member_id,pt_pass_id,status) VALUES(?::bigint,?::bigint,?,'HELD')",bookingId,member,pass.get("id"));
            db.update("UPDATE gym.pt_passes SET held_count=held_count+1,version=version+1 WHERE id=?",pass.get("id"));
        } else {
            bookingId=id;
            db.update("UPDATE gym.pt_bookings SET trainer_id=?,assignment_id=?,slot_id=?,starts_at=?,ends_at=?,charge_due_at=?,version=version+1 WHERE id=?::bigint",slot.get("trainer_id"),assignment.get("id"),slot.get("id"),ts(start),ts(end),ts(end),id);
        }
        event(bookingId,old==null?"CREATED":"MOVED",actor.id(),key,slotId);
        new NotificationService(db,crypto).booking(bookingId,old==null?"PT_BOOKED":"PT_CHANGED","booking:"+bookingId+":"+key,notificationTime(start)+" PT 예약이 "+(old==null?"확정":"변경")+"됐어요.");
        return AuthService.Reply.ok(Map.of("booking",booking(owned(member,bookingId))));
    }
    // 대상: cancel()
    // [기능] 24시간 기준으로 취소를 판정하며 일찍 취소하면 확보분을 즉시 반환합니다.
    AuthService.Reply cancel(AuthService.Actor actor,String id,Map<String,Object> body,String key) {
        String member=member(actor);settle(member);passes(member);var old=owned(member,id);version(old,body);
        if(!"CONFIRMED".equals(old.get("status")) || !instant(old.get("starts_at")).isAfter(now()))throw new ApiError(409,"CANNOT_CANCEL","시작 전 예정된 예약만 취소할 수 있어요.");
        boolean onTime=canChange(instant(old.get("starts_at")),now());
        db.update("UPDATE gym.pt_bookings SET status='CANCELLED',cancellation_kind=?,cancelled_at=?,cancelled_by=?::bigint,version=version+1 WHERE id=?::bigint",onTime?"ON_TIME":"LATE",ts(now()),actor.id(),id);
        if(onTime) {
            db.update("UPDATE gym.pt_holds SET status='RELEASED',resolved_at=? WHERE booking_id=?::bigint AND status='HELD'",ts(now()),id);
            db.update("UPDATE gym.pt_passes SET held_count=held_count-1,version=version+1 WHERE id=?",old.get("pt_pass_id"));
        }
        event(id,onTime?"CANCELLED_ON_TIME":"CANCELLED_LATE",actor.id(),key,old.get("slot_id").toString());
        new NotificationService(db,crypto).booking(id,"PT_CANCELLED","cancel:"+id+":"+key,notificationTime(instant(old.get("starts_at")))+" PT 예약이 취소됐어요.");
        return AuthService.Reply.ok(Map.of("booking",booking(owned(member,id))));
    }
    private Map<String,Object> owned(String member,String id) {
        AuthService.id(id);
        var rows=db.queryForList("SELECT b.*,a.display_name_ciphertext FROM gym.pt_bookings b JOIN gym.trainers t ON t.id=b.trainer_id JOIN gym.accounts a ON a.id=t.account_id WHERE b.id=?::bigint AND b.member_id=?::bigint FOR UPDATE OF b",id,member);
        if(rows.isEmpty())throw new ApiError(404,"BOOKING_NOT_FOUND","본인의 예약을 찾지 못했어요.");return rows.getFirst();
    }
    private void version(Map<String,Object> row,Map<String,Object> body) { if(!(body.get("version") instanceof Number n)||(n.doubleValue()!=n.intValue() || n.intValue()!=number(row,"version")))throw new ApiError(409,"BOOKING_CHANGED","예약이 변경됐어요. 새로 불러와 주세요."); }
    private Map<String,Object> booking(Map<String,Object> b) {
        String status="CANCELLED".equals(b.get("status"))?("LATE".equals(b.get("cancellation_kind"))?"late_cancelled":"cancelled"):"ENDED".equals(b.get("status"))?"completed":"scheduled";
        var result=new LinkedHashMap<String,Object>(Map.of("id",b.get("id").toString(),"date",local(instant(b.get("starts_at"))).toLocalDate().toString(),"time",local(instant(b.get("starts_at"))).toLocalTime().toString(),"status",status,"version",number(b,"version"),"trainerName",crypto.decrypt((byte[])b.get("display_name_ciphertext")),"slotId",b.get("slot_id").toString(),"journal",(b.get("journal") instanceof byte[] bytes?crypto.decrypt(bytes):""),"charged",db.queryForObject("SELECT EXISTS(SELECT 1 FROM gym.pt_credit_entries WHERE booking_id=? AND kind='CONSUME')",Boolean.class,b.get("id"))));
        result.put("durationMinutes",(int)Duration.between(instant(b.get("starts_at")),instant(b.get("ends_at"))).toMinutes());
        return result;
    }
    private void event(String id,String type,String actor,String key,String slotId) {
        db.update("INSERT INTO gym.pt_booking_events(booking_id,event_type,actor_account_id,operation_key,after_values) VALUES(?::bigint,?,?::bigint,?,jsonb_build_object('slotId',?::text))",id,type,actor,"pt:"+id+":"+type+":"+key,slotId);
    }
    // 대상: settle()
    // [기능] 종료된 수업의 확보분을 실제 횟수 차감으로 전환하고 처리 원장을 남깁니다.
    // [정의] 예정 종료 시각 자체는 제외하고, 그 시각이 지난 수업만 차감합니다(BR-17).
    @Transactional public void settle(String member) {
        db.queryForList("SELECT id FROM gym.members WHERE id=?::bigint FOR UPDATE",member);passes(member);
        var due=db.queryForList("SELECT b.* FROM gym.pt_bookings b JOIN gym.pt_holds h ON h.booking_id=b.id WHERE b.member_id=?::bigint AND h.status='HELD' AND b.charge_due_at<? ORDER BY b.charge_due_at,b.id FOR UPDATE OF b,h",member,ts(now()));
        for(var b:due) {
            String id=b.get("id").toString();
            boolean waived=db.queryForObject("SELECT EXISTS(SELECT 1 FROM gym.pt_charge_exceptions WHERE booking_id=?::bigint AND action='WAIVE')",Boolean.class,id);
            var pass=db.queryForList("SELECT * FROM gym.pt_passes WHERE id=? FOR UPDATE",b.get("pt_pass_id")).getFirst();
            if(!waived)db.update("INSERT INTO gym.pt_credit_entries(member_id,pt_pass_id,booking_id,kind,delta,balance_before,balance_after,operation_key,reason) VALUES(?::bigint,?,?::bigint,'CONSUME',-1,?,?,?,'수업 예정 종료 후 1회 차감')",member,b.get("pt_pass_id"),id,number(pass,"balance"),number(pass,"balance")-1,"pt-consume:"+id);
            db.update("UPDATE gym.pt_passes SET balance=balance-?,held_count=held_count-1,version=version+1 WHERE id=?",waived?0:1,b.get("pt_pass_id"));
            db.update("UPDATE gym.pt_holds SET status=?,resolved_at=? WHERE booking_id=?::bigint",waived?"RELEASED":"CONSUMED",ts(now()),id);
            if("CONFIRMED".equals(b.get("status")))db.update("UPDATE gym.pt_bookings SET status='ENDED',version=version+1 WHERE id=?::bigint",id);
            event(id,waived?"CHARGE_WAIVED":"CHARGED",null,"auto",b.get("slot_id").toString());
        }
    }
    static boolean canChange(Instant starts,Instant now) { return !starts.isBefore(now.plusSeconds(86400)); }
    static int number(Map<String,Object> row,String key) { return ((Number)row.get(key)).intValue(); }
    static Instant instant(Object value) { return ((Timestamp)value).toInstant(); }
    static Timestamp ts(Instant value) { return Timestamp.from(value); }
    static LocalDate date(Object value) { return ((java.sql.Date)value).toLocalDate(); }
    // 대상: notificationTime()
    // [기능] 알림의 수업 시간은 한국 시간의 읽기 쉬운 날짜·시각으로 표시합니다.
    static String notificationTime(Instant value) { return local(value).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")); }
    static ZonedDateTime local(Instant value) { return value.atZone(CheckinRules.SEOUL); }
}
