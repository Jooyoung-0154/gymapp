package kr.gym;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** 대상: PtAdminService — 운영자의 트레이너 등록·담당 배정·PT 횟수·시간표 설정을 처리합니다. */
@Service
class PtAdminService {
    private final JdbcTemplate db; private final SecurityTools crypto; private final FacilityService facility;
    PtAdminService(JdbcTemplate db,SecurityTools crypto,FacilityService facility) { this.db=db;this.crypto=crypto;this.facility=facility; }
    private void operator(AuthService.Actor actor) { if(actor==null||!actor.roles().contains("OPERATOR"))throw new ApiError(403,"ACCESS_DENIED","운영자만 설정할 수 있어요."); }
    Map<String,Object> settings(AuthService.Actor actor) {
        operator(actor);
        var trainers=db.queryForList("SELECT t.id,a.display_name_ciphertext,a.phone_ciphertext FROM gym.trainers t JOIN gym.accounts a ON a.id=t.account_id WHERE t.status='ACTIVE' AND a.status='ACTIVE' ORDER BY t.id");
        return Map.of("accounts",List.of(),"trainers",trainers.stream().map(a->Map.of("id",a.get("id").toString(),"name",crypto.decrypt((byte[])a.get("display_name_ciphertext")),"phone",crypto.decrypt((byte[])a.get("phone_ciphertext")))).toList());
    }
    // 대상: searchPeople()
    // [기능] 개인정보는 암호화 상태로 보관하고 검색 비교는 서버에서만 수행합니다.
    Map<String,Object> searchPeople(AuthService.Actor actor,String kind,String query) {
        operator(actor);
        if(!Set.of("member","account").contains(kind))throw ApiError.invalid("검색 대상을 확인해 주세요.");
        String text=query.strip().toLowerCase(Locale.ROOT);
        if(text.length()>100)throw ApiError.invalid("검색어는 100자 이내로 입력해 주세요.");
        if(text.isEmpty())return Map.of("people",List.of(),"hasMore",false);
        String digits=text.replaceAll("[\\s()\\-]", "");
        boolean phoneQuery=digits.matches("[0-9]+");
        String sql="SELECT a.id,a.display_name_ciphertext,a.phone_ciphertext,COALESCE((SELECT SUM(p.balance) FROM gym.pt_passes p JOIN gym.members m ON m.id=p.member_id WHERE m.account_id=a.id AND p.status='REGISTERED'),0) AS pt_remaining FROM gym.accounts a WHERE a.status='ACTIVE'";
        if(kind.equals("member"))sql+=" AND EXISTS(SELECT 1 FROM gym.members m WHERE m.account_id=a.id AND m.status='ACTIVE')";
        sql+=" ORDER BY a.id DESC";
        // Names and phone numbers are encrypted at rest; matching happens only on the server.
        var matches=new ArrayList<Map<String,Object>>();
        for(var row:db.queryForList(sql)) {
            String name=crypto.decrypt((byte[])row.get("display_name_ciphertext")),phone=crypto.decrypt((byte[])row.get("phone_ciphertext"));
            if(name.toLowerCase(Locale.ROOT).contains(text)||(phoneQuery&&phone.replaceAll("[^0-9]", "").contains(digits))) {
                matches.add(Map.of("id",row.get("id").toString(),"name",name,"phone",phone,"ptRemaining",row.getOrDefault("pt_remaining",0)));
                if(matches.size()>50)break;
            }
        }
        return Map.of("people",matches.stream().limit(50).toList(),"hasMore",matches.size()>50);
    }
    AuthService.Reply trainer(AuthService.Actor actor,Map<String,Object> body) {
        operator(actor);String account=AuthService.id(AuthService.text(body,"accountId",19));
        var accounts=db.queryForList("SELECT id FROM gym.accounts WHERE id=?::bigint AND status='ACTIVE' FOR UPDATE",account);
        if(accounts.isEmpty())throw ApiError.invalid("활성 계정을 선택해 주세요.");
        if(!db.queryForList("SELECT id FROM gym.trainers WHERE account_id=?::bigint",account).isEmpty())throw new ApiError(409,"TRAINER_EXISTS","이미 등록된 트레이너예요.");
        Long id=db.queryForObject("INSERT INTO gym.trainers(account_id,status) VALUES(?::bigint,'ACTIVE') RETURNING id",Long.class,account);
        db.update("INSERT INTO gym.account_roles(account_id,role,granted_by) VALUES(?::bigint,'TRAINER',?::bigint) ON CONFLICT DO NOTHING",account,actor.id());
        return AuthService.Reply.ok(Map.of("trainerId",id.toString()));
    }
    // 대상: register()
    // [기능] PT 횟수와 부여 원장을 저장하며 미지정 회원에게만 최초 담당을 연결합니다.
    AuthService.Reply register(AuthService.Actor actor,Map<String,Object> body,String key) {
        operator(actor);String account=AuthService.id(AuthService.text(body,"accountId",19)),trainer=AuthService.id(AuthService.text(body,"trainerId",19));
        if(!(body.get("credits") instanceof Number n)||n.doubleValue()!=n.intValue()||n.intValue()<1||n.intValue()>1000)throw ApiError.invalid("PT 횟수는 1~1000회로 입력해 주세요.");
        var members=db.queryForList("SELECT m.id FROM gym.members m JOIN gym.accounts a ON a.id=m.account_id WHERE a.id=?::bigint AND a.status='ACTIVE' AND m.status='ACTIVE' FOR UPDATE OF m",account);
        if(members.isEmpty())throw ApiError.invalid("승인된 회원을 선택해 주세요.");String member=members.getFirst().get("id").toString();
        if(db.queryForList("SELECT t.id FROM gym.trainers t JOIN gym.accounts a ON a.id=t.account_id WHERE t.id=?::bigint AND t.status='ACTIVE' AND a.status='ACTIVE' FOR UPDATE OF t",trainer).isEmpty())throw ApiError.invalid("활성 트레이너를 선택해 주세요.");
        var assignment=db.queryForList("SELECT trainer_id FROM gym.trainer_assignments WHERE member_id=?::bigint AND effective_from<=clock_timestamp() AND (effective_until IS NULL OR effective_until>clock_timestamp())",member);
        if(!assignment.isEmpty()&&!assignment.getFirst().get("trainer_id").toString().equals(trainer))throw new ApiError(409,"ASSIGNMENT_EXISTS","담당 트레이너 연결·변경 버튼으로 먼저 변경한 뒤 횟수를 등록해 주세요.");
        db.queryForList("SELECT pg_advisory_xact_lock(hashtextextended('membership-policy',0))");
        var policies=db.queryForList("SELECT id FROM gym.policy_versions WHERE effective_from<=now() AND (effective_until IS NULL OR effective_until>now())");
        if(policies.isEmpty()) {
            db.update("INSERT INTO gym.policy_versions(version_name,effective_from,requirements_version,values_snapshot,changed_by,reason) VALUES(?,now(),'pt-booking-1','{\"durationMinutes\":60,\"cancelHours\":24}',?::bigint,'PT 예약 기본 정책')","pt-"+UUID.randomUUID(),actor.id());
            policies=db.queryForList("SELECT id FROM gym.policy_versions WHERE effective_from<=now() AND (effective_until IS NULL OR effective_until>now())");
        }
        Long id=db.queryForObject("INSERT INTO gym.pt_passes(member_id,balance,held_count,status,registered_by,policy_version_id) VALUES(?::bigint,?,0,'REGISTERED',?::bigint,?) RETURNING id",Long.class,member,n.intValue(),actor.id(),policies.getFirst().get("id"));
        db.update("INSERT INTO gym.pt_credit_entries(member_id,pt_pass_id,kind,delta,balance_before,balance_after,actor_account_id,operation_key,reason) VALUES(?::bigint,?,'GRANT',?,0,?,?::bigint,?,'운영자 PT 이용권 등록')",member,id,n.intValue(),n.intValue(),actor.id(),"pt-grant:"+key);
        if(assignment.isEmpty())db.update("INSERT INTO gym.trainer_assignments(member_id,trainer_id,effective_from,changed_by,reason) VALUES(?::bigint,?::bigint,now(),?::bigint,'PT 이용권 담당 지정')",member,trainer,actor.id());
        return AuthService.Reply.ok(Map.of("ptPassId",id.toString()));
    }
    // 대상: assignment()
    // [기능] 현재 유효한 담당 배정을 조회하며 미지정이면 빈 식별자를 반환합니다.
    Map<String,Object> assignment(AuthService.Actor actor,String account){
        operator(actor);AuthService.id(account);
        var rows=db.queryForList("SELECT t.id trainer_id,x.id assignment_id,a.display_name_ciphertext FROM gym.trainer_assignments x JOIN gym.members m ON m.id=x.member_id JOIN gym.trainers t ON t.id=x.trainer_id JOIN gym.accounts a ON a.id=t.account_id WHERE m.account_id=?::bigint AND x.effective_from<=clock_timestamp() AND (x.effective_until IS NULL OR x.effective_until>clock_timestamp())",account);
        if(rows.isEmpty())return Map.of("assignmentId","","trainerId","","trainerName","미지정");var row=rows.getFirst();return Map.of("assignmentId",row.get("assignment_id").toString(),"trainerId",row.get("trainer_id").toString(),"trainerName",crypto.decrypt((byte[])row.get("display_name_ciphertext")));
    }
    // 대상: assign()
    // [기능] 조회 당시 배정 ID를 재검사하고 기존 배정을 종료한 뒤 새 담당 이력을 저장합니다.
    AuthService.Reply assign(AuthService.Actor actor,Map<String,Object> body){
        operator(actor);String account=AuthService.id(AuthService.text(body,"accountId",19)),trainer=AuthService.id(AuthService.text(body,"trainerId",19));
        if(!(body.get("expectedAssignmentId") instanceof String expected))throw ApiError.invalid("현재 담당 정보를 먼저 불러와 주세요.");
        var members=db.queryForList("SELECT m.id FROM gym.members m JOIN gym.accounts a ON a.id=m.account_id WHERE a.id=?::bigint AND a.status='ACTIVE' AND m.status='ACTIVE' FOR UPDATE OF m",account);if(members.isEmpty())throw ApiError.invalid("활성 회원을 선택해 주세요.");String member=members.getFirst().get("id").toString();
        if(db.queryForList("SELECT t.id FROM gym.trainers t JOIN gym.accounts a ON a.id=t.account_id WHERE t.id=?::bigint AND t.status='ACTIVE' AND a.status='ACTIVE' FOR UPDATE OF t",trainer).isEmpty())throw ApiError.invalid("활성 트레이너를 선택해 주세요.");
        var current=assignment(actor,account);if(!expected.equals(current.get("assignmentId")))throw new ApiError(409,"ASSIGNMENT_CHANGED","담당 정보가 변경됐어요. 회원을 다시 선택해 주세요.");
        if(trainer.equals(current.get("trainerId")))return AuthService.Reply.ok(current);
        if(!db.queryForList("SELECT id FROM gym.trainer_assignments WHERE member_id=?::bigint AND effective_from>clock_timestamp()",member).isEmpty())throw new ApiError(409,"FUTURE_ASSIGNMENT","예약된 담당 변경이 있어 먼저 정리해야 해요.");
        var now=BookingService.ts(Instant.now());
        if(!expected.isEmpty())db.update("UPDATE gym.trainer_assignments SET effective_until=? WHERE id=?::bigint",now,expected);
        Long id=db.queryForObject("INSERT INTO gym.trainer_assignments(member_id,trainer_id,effective_from,changed_by,reason) VALUES(?::bigint,?::bigint,?,?::bigint,'운영자 담당 트레이너 연결·변경') RETURNING id",Long.class,member,trainer,now,actor.id());
        new NotificationService(db,crypto).member(member,"TRAINER_CHANGED","assignment:"+id,"담당 트레이너가 연결·변경됐어요. 마이페이지에서 확인해 주세요.");
        return AuthService.Reply.ok(Map.of("assignmentId",id.toString(),"trainerId",trainer));
    }
    Map<String,Object> schedule(AuthService.Actor actor,String trainerId) {return new TrainerScheduleService(db,facility).settings(actor,trainerId);}
    AuthService.Reply saveSchedule(AuthService.Actor actor,Map<String,Object> body) {return new TrainerScheduleService(db,facility).save(actor,body);}
    Map<String,Object> scheduleDates(AuthService.Actor actor,String id,String month) {return new TrainerScheduleService(db,facility).dates(actor,id,month);}
    AuthService.Reply saveScheduleDate(AuthService.Actor actor,Map<String,Object> body) {return new TrainerScheduleService(db,facility).saveDate(actor,body);}
    AuthService.Reply publish(AuthService.Actor actor,Map<String,Object> body) {
        operator(actor);String trainer=AuthService.id(AuthService.text(body,"trainerId",19));LocalDate date=day(body,"date");
        Instant start;
        try { String value=AuthService.text(body,"time",5);if(!value.matches("[0-9]{2}:(00|30)"))throw new IllegalArgumentException();start=date.atTime(LocalTime.parse(value)).atZone(CheckinRules.SEOUL).toInstant(); }
        catch(RuntimeException e){throw ApiError.invalid("시작 시간은 00분 또는 30분으로 입력해 주세요.");}
        Instant end=start.plusSeconds(3600);YearMonth month=YearMonth.from(date),current=YearMonth.now(CheckinRules.SEOUL);
        if(!start.isAfter(Instant.now())||month.isBefore(current)||month.isAfter(current.plusMonths(1)))throw ApiError.invalid("현재 달·다음 달의 미래 시간을 공개해 주세요.");
        facility.requireOpen(start);facility.requireOpen(end.minusNanos(1));
        if(db.queryForList("SELECT id FROM gym.trainers WHERE id=?::bigint AND status='ACTIVE' FOR UPDATE",trainer).isEmpty())throw ApiError.invalid("트레이너를 확인해 주세요.");
        if(!db.queryForList("SELECT id FROM gym.trainer_slots WHERE trainer_id=?::bigint AND starts_at=?",trainer,BookingService.ts(start)).isEmpty())throw new ApiError(409,"SLOT_EXISTS","이미 등록된 시간이에요.");
        Long id=db.queryForObject("INSERT INTO gym.trainer_slots(trainer_id,starts_at,ends_at,status,created_by) VALUES(?::bigint,?,?,'PUBLISHED',?::bigint) RETURNING id",Long.class,trainer,BookingService.ts(start),BookingService.ts(end),actor.id());
        return AuthService.Reply.ok(Map.of("slotId",id.toString()));
    }
    private LocalDate day(Map<String,Object> body,String key) { try {String value=AuthService.text(body,key,10);if(!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))throw new IllegalArgumentException();return LocalDate.parse(value);}catch(RuntimeException e){throw ApiError.invalid("날짜를 YYYY-MM-DD로 입력해 주세요.");} }
}
