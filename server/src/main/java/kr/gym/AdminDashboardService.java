package kr.gym;

import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

// 대상: AdminDashboardService
// 운영자 첫 화면에 실제 출석·수업·대기·이용권 현황만 읽어 제공합니다.
class AdminDashboardService {
    private final JdbcTemplate db;
    private final SecurityTools crypto;
    // 대상: LIMIT
    // [정의] 오늘~7일 후 만료 예정, 전체 잔여 PT 3회 이하, 미리보기 각 8건을 사용합니다.
    private static final int LIMIT=8;
    private static final String EXPIRING="""
        WITH RECURSIVE coverage AS (
          SELECT p.member_id,p.current_expires_on expires_on
          FROM gym.memberships p JOIN gym.members m ON m.id=p.member_id JOIN gym.accounts a ON a.id=m.account_id
          WHERE p.status='REGISTERED' AND m.status='ACTIVE' AND a.status='ACTIVE' AND p.starts_on<=?::date AND p.current_expires_on>=?::date
          UNION
          SELECT c.member_id,p.current_expires_on FROM coverage c JOIN gym.memberships p ON p.member_id=c.member_id
          WHERE p.status='REGISTERED' AND p.starts_on=c.expires_on+1 AND p.current_expires_on>c.expires_on
        ), expiry AS (SELECT member_id,max(expires_on) expires_on FROM coverage GROUP BY member_id)
        """;
    private static final String LOW_PT="""
        WITH credits AS (
          SELECT p.member_id,sum(p.balance)::int remaining,sum(p.held_count)::int held
          FROM gym.pt_passes p JOIN gym.members m ON m.id=p.member_id JOIN gym.accounts a ON a.id=m.account_id
          WHERE p.status='REGISTERED' AND m.status='ACTIVE' AND a.status='ACTIVE'
          GROUP BY p.member_id HAVING sum(p.balance)<=3
        )
        """;
    AdminDashboardService(JdbcTemplate db,SecurityTools crypto){this.db=db;this.crypto=crypto;}
    // 대상: summary()
    // [처리 흐름] 같은 한국 날짜/조회 시각과 읽기 트랜잭션 안에서 합계와 제한된 목록을 계산합니다.
    Map<String,Object> summary(AuthService.Actor actor){
        if(actor==null||!actor.roles().contains("OPERATOR"))throw new ApiError(403,"ACCESS_DENIED","운영자만 운영 현황을 확인할 수 있어요.");
        Instant now=Instant.now();LocalDate today=now.atZone(CheckinRules.SEOUL).toLocalDate();String day=today.toString(),until=today.plusDays(7).toString();
        Timestamp from=Timestamp.from(today.atStartOfDay(CheckinRules.SEOUL).toInstant()),to=Timestamp.from(today.plusDays(1).atStartOfDay(CheckinRules.SEOUL).toInstant());
        var counts=new LinkedHashMap<String,Object>();
        counts.put("attendance",db.queryForObject("SELECT count(DISTINCT v.member_id) FROM gym.visits v JOIN gym.members m ON m.id=v.member_id JOIN gym.accounts a ON a.id=m.account_id WHERE v.status='VALID' AND v.attendance_date=?::date AND a.status<>'WITHDRAWN'",Long.class,day));
        var lessons=db.queryForMap("SELECT count(*) total,count(*) FILTER(WHERE b.status='CONFIRMED' AND b.starts_at>=?) upcoming FROM gym.pt_bookings b JOIN gym.members m ON m.id=b.member_id JOIN gym.accounts a ON a.id=m.account_id WHERE b.status IN ('CONFIRMED','ENDED') AND b.starts_at>=? AND b.starts_at<? AND a.status<>'WITHDRAWN'",Timestamp.from(now),from,to);
        counts.put("lessons",lessons.get("total"));counts.put("upcomingLessons",lessons.get("upcoming"));
        counts.put("approvals",db.queryForObject("SELECT count(*) FROM gym.members m JOIN gym.accounts a ON a.id=m.account_id WHERE m.status='PENDING' AND a.status='PENDING'",Long.class));
        counts.put("pauses",db.queryForObject("SELECT count(*) FROM gym.pause_requests p JOIN gym.members m ON m.id=p.member_id JOIN gym.accounts a ON a.id=m.account_id WHERE p.status='REQUESTED' AND a.status<>'WITHDRAWN'",Long.class));
        counts.put("expiring",db.queryForObject(EXPIRING+"SELECT count(*) FROM expiry WHERE expires_on<=?::date",Long.class,day,day,until));
        counts.put("lowPt",db.queryForObject(LOW_PT+"SELECT count(*) FROM credits",Long.class));
        var expiry=db.queryForList(EXPIRING+"SELECT a.id account_id,a.display_name_ciphertext,a.phone_ciphertext,e.expires_on FROM expiry e JOIN gym.members m ON m.id=e.member_id JOIN gym.accounts a ON a.id=m.account_id WHERE e.expires_on<=?::date ORDER BY e.expires_on,a.id LIMIT ?",day,day,until,LIMIT).stream().map(row->{
            var result=person(row);result.put("expiresOn",row.get("expires_on").toString());return result;
        }).toList();
        var credits=db.queryForList(LOW_PT+"SELECT a.id account_id,a.display_name_ciphertext,a.phone_ciphertext,c.remaining,c.held FROM credits c JOIN gym.members m ON m.id=c.member_id JOIN gym.accounts a ON a.id=m.account_id ORDER BY c.remaining,a.id LIMIT ?",LIMIT).stream().map(row->{
            var result=person(row);int remaining=((Number)row.get("remaining")).intValue(),held=((Number)row.get("held")).intValue();result.put("remaining",remaining);result.put("held",held);result.put("available",remaining-held);return result;
        }).toList();
        var schedule=db.queryForList("SELECT b.id,b.starts_at,b.ends_at,a.id account_id,a.display_name_ciphertext,a.phone_ciphertext,tname.display_name_ciphertext trainer_name FROM gym.pt_bookings b JOIN gym.members m ON m.id=b.member_id JOIN gym.accounts a ON a.id=m.account_id JOIN gym.trainers t ON t.id=b.trainer_id JOIN gym.accounts tname ON tname.id=t.account_id WHERE b.status IN ('CONFIRMED','ENDED') AND b.starts_at>=? AND b.starts_at<? AND a.status<>'WITHDRAWN' ORDER BY CASE WHEN b.ends_at>? THEN 0 ELSE 1 END,b.starts_at,b.id LIMIT ?",from,to,Timestamp.from(now),LIMIT).stream().map(row->{
            var result=person(row);Instant start=((Timestamp)row.get("starts_at")).toInstant(),end=((Timestamp)row.get("ends_at")).toInstant();
            result.put("id",row.get("id").toString());result.put("startsAt",start.toString());result.put("endsAt",end.toString());result.put("trainerName",crypto.decrypt((byte[])row.get("trainer_name")));result.put("status",!end.isAfter(now)?"ENDED":start.isAfter(now)?"UPCOMING":"IN_PROGRESS");return result;
        }).toList();
        return Map.of("today",day,"asOf",now.toString(),"expiryUntil",until,"lowPtThreshold",3,"previewLimit",LIMIT,"counts",counts,"expiringMembers",expiry,"lowPtMembers",credits,"lessons",schedule);
    }
    // 대상: person()
    // [기능] 화면에서 필요한 회원 이름·전화번호만 반환하며 인증 정보와 일지 원문은 포함하지 않습니다.
    private Map<String,Object> person(Map<String,Object> row){
        var result=new LinkedHashMap<String,Object>();result.put("accountId",row.get("account_id").toString());result.put("name",crypto.decrypt((byte[])row.get("display_name_ciphertext")));result.put("phone",crypto.decrypt((byte[])row.get("phone_ciphertext")));return result;
    }
}
