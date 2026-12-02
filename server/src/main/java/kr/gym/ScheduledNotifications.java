package kr.gym;

import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

// 대상: ScheduledNotifications
// 시점이 도래한 예약·시설 만료 작업을 최신 원본과 대조한 뒤 알림함으로 확정합니다.
@Service
class ScheduledNotifications {
    // 대상: db
    // [정의] 60초 주기 실행의 지연 여유는 90초입니다. 기동 전 도래했거나 오래 지난 예정은 소급하지 않습니다.
    private final JdbcTemplate db;private final SecurityTools crypto;private final TransactionTemplate transactions;
    private final Clock clock;private final Instant startedAt;
    @Autowired ScheduledNotifications(JdbcTemplate db,SecurityTools crypto,TransactionTemplate transactions){this(db,crypto,transactions,Clock.systemUTC(),Instant.now());}
    ScheduledNotifications(JdbcTemplate db,SecurityTools crypto,TransactionTemplate transactions,Clock clock,Instant startedAt){this.db=db;this.crypto=crypto;this.transactions=transactions;this.clock=clock;this.startedAt=startedAt;}
    int run(){
        Instant now=clock.instant(),oldest=now.minusSeconds(90),since=startedAt.isAfter(oldest)?startedAt:oldest;
        // [기능] 다른 서버가 아직 처리할 수 있는 최근 작업은 기동 시각만으로 폐기하지 않습니다.
        db.update("UPDATE gym.notification_jobs SET status='EXPIRED' WHERE status='PENDING' AND dedupe_key LIKE 'auto:%' AND scheduled_at<?",Timestamp.from(oldest));
        var candidates=db.queryForList("SELECT j.id,j.booking_id,j.membership_id,COALESCE(b.member_id,p.member_id) member_id,b.trainer_id FROM gym.notification_jobs j LEFT JOIN gym.pt_bookings b ON b.id=j.booking_id LEFT JOIN gym.memberships p ON p.id=j.membership_id WHERE j.status='PENDING' AND j.dedupe_key LIKE 'auto:%' AND j.scheduled_at>=? AND j.scheduled_at<=? ORDER BY j.scheduled_at,j.id",Timestamp.from(since),Timestamp.from(now));
        int count=0;
        for(var candidate:candidates){
            try{if(Boolean.TRUE.equals(transactions.execute(status->materialize(candidate))))count++;}
            catch(RuntimeException failure){org.slf4j.LoggerFactory.getLogger(ScheduledNotifications.class).error("Scheduled notification job {} failed ({})",candidate.get("id"),failure.getClass().getSimpleName());}
        }
        return count;
    }
    // 대상: materialize()
    // [처리 흐름] 회원 → 트레이너 → 원본 → 작업 순서로 잠가 예약·휴회·보상 변경과 발송의 순서를 확정합니다.
    private boolean materialize(Map<String,Object> candidate){
        db.queryForList("SELECT id FROM gym.members WHERE id=? FOR UPDATE",candidate.get("member_id"));
        boolean booking=candidate.get("booking_id")!=null;
        if(booking)db.queryForList("SELECT id FROM gym.trainers WHERE id=? FOR UPDATE",candidate.get("trainer_id"));
        var sources=db.queryForList(booking?"SELECT * FROM gym.pt_bookings WHERE id=? FOR UPDATE":"SELECT * FROM gym.memberships WHERE id=? FOR UPDATE",candidate.get(booking?"booking_id":"membership_id"));
        var jobs=db.queryForList("SELECT * FROM gym.notification_jobs WHERE id=? FOR UPDATE",candidate.get("id"));
        if(jobs.isEmpty())return false;var job=jobs.getFirst();if(!"PENDING".equals(job.get("status")))return false;
        Instant now=clock.instant(),due=BookingService.instant(job.get("scheduled_at"));
        if(due.isBefore(startedAt)||due.isBefore(now.minusSeconds(90))||due.isAfter(now))return false;
        String message=sources.isEmpty()?null:booking?bookingMessage(job,sources.getFirst(),now):facilityMessage(job,sources.getFirst());
        if(message==null){db.update("UPDATE gym.notification_jobs SET status='CANCELLED' WHERE id=?",job.get("id"));return false;}
        int inserted=db.update("INSERT INTO gym.notifications(job_id,recipient_account_id,type_code,dedupe_key,body_ciphertext,key_ref,visible_at,purge_after) VALUES(?,?,?,? ,?,'local-dev',?,?) ON CONFLICT DO NOTHING",job.get("id"),job.get("recipient_account_id"),job.get("type_code"),"scheduled:"+job.get("dedupe_key"),crypto.encrypt(message),Timestamp.from(now),Timestamp.from(now.plus(Duration.ofDays(90))));
        db.update("UPDATE gym.notification_jobs SET status='MATERIALIZED' WHERE id=?",job.get("id"));
        return inserted==1;
    }
    private boolean activeRecipient(Map<String,Object> job){return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM gym.accounts WHERE id=? AND status='ACTIVE')",Boolean.class,job.get("recipient_account_id")));}
    private boolean sameVersion(Map<String,Object> job,Map<String,Object> source){return ((Number)job.get("source_version")).intValue()==((Number)source.get("version")).intValue();}
    // 대상: bookingMessage()
    // [기능] 예약 상태·현재 시간·원본 버전·실제 수신자·트레이너 활성 상태를 발송 직전에 다시 검사합니다.
    private String bookingMessage(Map<String,Object> job,Map<String,Object> booking,Instant now){
        Instant start=BookingService.instant(booking.get("starts_at")),due=BookingService.instant(job.get("scheduled_at"));
        if(!"PT_REMINDER".equals(job.get("type_code"))||!"CONFIRMED".equals(booking.get("status"))||!sameVersion(job,booking)||!start.isAfter(now)||!activeRecipient(job))return null;
        int hours=start.minus(Duration.ofHours(25)).equals(due)?25:start.minus(Duration.ofHours(1)).equals(due)?1:0;if(hours==0)return null;
        boolean recipient=Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM gym.members m JOIN gym.trainers t ON t.id=? WHERE m.id=? AND m.status='ACTIVE' AND t.status='ACTIVE' AND (m.account_id=? OR t.account_id=?))",Boolean.class,booking.get("trainer_id"),booking.get("member_id"),job.get("recipient_account_id"),job.get("recipient_account_id")));
        return recipient?hours+"시간 전 알림 · "+BookingService.notificationTime(start)+" PT 수업이 예정돼 있어요.":null;
    }
    // 대상: facilityMessage()
    // [기능] 휴회·보상으로 달라진 만료일과 연속 갱신을 확인해 이전 계약의 만료 경고를 막습니다.
    private String facilityMessage(Map<String,Object> job,Map<String,Object> pass){
        if(!"FACILITY_EXPIRY".equals(job.get("type_code"))||!"REGISTERED".equals(pass.get("status"))||!sameVersion(job,pass)||!activeRecipient(job))return null;
        LocalDate expiry=LocalDate.parse(pass.get("current_expires_on").toString());Instant due=BookingService.instant(job.get("scheduled_at"));
        int days=expiry.minusDays(7).atTime(9,0).atZone(CheckinRules.SEOUL).toInstant().equals(due)?7:expiry.minusDays(1).atTime(9,0).atZone(CheckinRules.SEOUL).toInstant().equals(due)?1:0;if(days==0)return null;
        boolean eligible=Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM gym.members m WHERE m.id=? AND m.status='ACTIVE' AND m.account_id=?) AND NOT EXISTS(SELECT 1 FROM gym.memberships p WHERE p.member_id=? AND p.id<>? AND p.status='REGISTERED' AND p.starts_on<=?::date+1 AND p.current_expires_on>?::date)",Boolean.class,pass.get("member_id"),job.get("recipient_account_id"),pass.get("member_id"),pass.get("id"),expiry.toString(),expiry.toString()));
        return eligible?"시설 이용권이 "+expiry+"에 만료돼요. ("+days+"일 전 안내)":null;
    }
}
