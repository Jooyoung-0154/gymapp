// [목적] 실제 입장·휴무·휴회에 따라 연속 출석과 보상 이용일을 계산합니다.
package kr.gym;

import java.sql.Date;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 한국 날짜별 판정·보상·기간 조정을 회원 잠금 안에서 함께 확정한다. */
@Service
class StreakService {
    private final JdbcTemplate db;
    private final Clock clock;
    private final NotificationService notifications;
    @org.springframework.beans.factory.annotation.Autowired
    StreakService(JdbcTemplate db, NotificationService notifications) { this(db, Clock.system(CheckinRules.SEOUL), notifications); }
    StreakService(JdbcTemplate db, Clock clock, NotificationService notifications) { this.db=db; this.clock=clock; this.notifications=notifications; }

    @Transactional
    public Map<String,Object> summary(AuthService.Actor actor) {
        if (!actor.roles().contains("MEMBER")) throw new ApiError(403,"ACCESS_DENIED","회원만 출석 보상을 확인할 수 있어요.");
        var rows=db.queryForList("SELECT id FROM gym.members WHERE account_id=?::bigint AND status='ACTIVE'",actor.id());
        if(rows.isEmpty()) throw new ApiError(404,"MEMBER_NOT_FOUND","회원 정보를 찾지 못했어요.");
        return reconcile(rows.getFirst().get("id").toString());
    }

    @Transactional
    public Map<String,Object> reconcile(String memberId) {
        // 입장 처리와 같은 회원 행을 잠가 다른 QR·자동 집계·조회 간 중복 지급을 막는다.
        db.queryForList("SELECT id FROM gym.members WHERE id=?::bigint FOR UPDATE",memberId);
        db.update("INSERT INTO gym.streak_states(member_id) VALUES(?::bigint) ON CONFLICT DO NOTHING",memberId);
        var state=db.queryForList("SELECT * FROM gym.streak_states WHERE member_id=?::bigint FOR UPDATE",memberId).getFirst();
        int count=((Number)state.get("count_days")).intValue();
        LocalDate today=LocalDate.now(clock), last=date(state.get("last_evaluated_on"));
        Date firstValue=db.queryForObject("SELECT min(starts_on) FROM gym.memberships WHERE member_id=?::bigint AND status='REGISTERED'",Date.class,memberId);
        LocalDate first=firstValue==null?null:firstValue.toLocalDate();
        // 소급 정정은 기존 보상을 자동 회수하거나 새 보상으로 덮어쓰지 않는다.
        boolean pending=db.queryForObject("SELECT EXISTS(SELECT 1 FROM gym.current_streak_evaluations e WHERE e.member_id=?::bigint AND ((e.verdict='ATTEND') <> EXISTS(SELECT 1 FROM gym.visits v WHERE v.member_id=e.member_id AND v.attendance_date=e.business_date AND v.status='VALID' AND v.reward_eligible))) OR EXISTS(SELECT 1 FROM gym.current_streak_evaluations e JOIN gym.calendar_overrides o ON o.business_date=e.business_date WHERE e.member_id=?::bigint AND o.updated_at>e.evaluated_at) OR EXISTS(SELECT 1 FROM gym.current_streak_evaluations e JOIN gym.pause_requests p ON p.member_id=e.member_id AND e.business_date BETWEEN p.actual_from AND p.actual_until WHERE e.member_id=?::bigint AND p.status IN ('APPROVED','ACTIVE','ENDED') AND p.decided_at>e.evaluated_at)",Boolean.class,memberId,memberId,memberId);

        if(first!=null && !pending) for(LocalDate day=last==null?first:last.plusDays(1); !day.isAfter(today); day=day.plusDays(1)) {
            var passes=db.queryForList("SELECT * FROM gym.memberships WHERE member_id=?::bigint AND status='REGISTERED' AND starts_on<=?::date AND current_expires_on>=?::date ORDER BY starts_on FOR UPDATE",memberId,day.toString(),day.toString());
            var pauses=db.queryForList("SELECT requested_by FROM gym.pause_requests WHERE member_id=?::bigint AND status IN ('APPROVED','ACTIVE','ENDED') AND actual_from<=?::date AND actual_until>=?::date",memberId,day.toString(),day.toString());
            String accountId=db.queryForObject("SELECT account_id FROM gym.members WHERE id=?::bigint",Long.class,memberId).toString();
            boolean memberPause=!pauses.isEmpty() && pauses.getFirst().get("requested_by").toString().equals(accountId);
            var visits=db.queryForList("SELECT membership_id FROM gym.visits WHERE member_id=?::bigint AND attendance_date=?::date AND status='VALID' AND reward_eligible ORDER BY id LIMIT 1",memberId,day.toString());
            String verdict; int after=count;
            if(!pauses.isEmpty()) { verdict=pauseVerdict(memberPause); }
            else if(passes.isEmpty()) { verdict="EXPIRY_RESET"; }
            else if(!visits.isEmpty()) { verdict="ATTEND"; }
            else {
                // 당일 미입장은 결석이 아니다. 자정을 지난 날짜만 결석으로 확정한다.
                if(day.equals(today)) break;
                Boolean closed=closed(day);
                if(closed==null) { pending=true; break; } // 과거 운영 설정이 없으면 결석으로 추측하지 않는다.
                verdict=closed?"CLOSED_SKIP":"ABSENT";
            }
            after=nextCount(verdict,count);
            // 오늘의 휴회·기간 상태도 아직 바뀔 수 있으므로 출석 이외 당일 판정은 내일 확정한다.
            if(day.equals(today) && !verdict.equals("ATTEND")) break;
            Object policy=passes.isEmpty()?db.queryForObject("SELECT policy_version_id FROM gym.memberships WHERE member_id=?::bigint ORDER BY starts_on LIMIT 1",Long.class,memberId):passes.getFirst().get("policy_version_id");
            String operation="streak-v1:"+memberId+":"+day;
            Long evaluation=db.queryForObject("INSERT INTO gym.streak_evaluations(member_id,business_date,revision,verdict,count_before,count_after,policy_version_id,evidence,operation_key) VALUES(?::bigint,?::date,1,?,?,?,?,?::jsonb,?) RETURNING id",Long.class,memberId,day.toString(),verdict,count,after,policy,"{\"policy\":\"ten-days-member-pause-resets-v1\"}",operation);
            if(verdict.equals("ATTEND") && count==9) award(memberId,passes.getFirst(),evaluation,operation);
            db.update("UPDATE gym.streak_states SET count_days=?,last_evaluated_on=?::date,last_attended_on=CASE WHEN ? THEN ?::date ELSE last_attended_on END,version=version+1 WHERE member_id=?::bigint",after,day.toString(),verdict.equals("ATTEND"),day.toString(),memberId);
            count=after; last=day;
        }
        int rewards=db.queryForObject("SELECT COALESCE(sum(reward_days),0) FROM gym.reward_awards WHERE member_id=?::bigint AND status IN ('APPLIED','CLOSED_USED')",Integer.class,memberId);
        boolean rewardedToday=db.queryForObject("SELECT EXISTS(SELECT 1 FROM gym.reward_awards a JOIN gym.streak_evaluations e ON e.id=a.evaluation_id WHERE a.member_id=?::bigint AND e.business_date=?::date AND a.status IN ('APPLIED','CLOSED_USED'))",Boolean.class,memberId,today.toString());
        return Map.of("streakDays",count,"daysUntilReward",10-count,"cumulativeRewardDays",rewards,"rewardedToday",rewardedToday,"status",pending?"pending":"ready","today",today.toString());
    }

    private Boolean closed(LocalDate day) {
        var special=db.queryForList("SELECT kind FROM gym.calendar_overrides WHERE business_date=?::date",day.toString());
        if(!special.isEmpty() && "CLOSED".equals(special.getFirst().get("kind"))) return true;
        Instant from=day.atStartOfDay(CheckinRules.SEOUL).toInstant(),until=day.plusDays(1).atStartOfDay(CheckinRules.SEOUL).toInstant();
        boolean custom=db.queryForObject("SELECT EXISTS(SELECT 1 FROM gym.calendar_open_intervals WHERE business_date IN (?::date,?::date) AND starts_at<? AND ends_at>? AND EXISTS(SELECT 1 FROM gym.calendar_overrides o WHERE o.business_date=calendar_open_intervals.business_date AND o.kind='CUSTOM_OPEN'))",Boolean.class,day.toString(),day.minusDays(1).toString(),java.sql.Timestamp.from(until),java.sql.Timestamp.from(from));
        if(custom)return false;
        if(!special.isEmpty())return true;
        var hours=db.queryForList("SELECT is_closed FROM gym.weekly_opening_hours WHERE iso_weekday=? AND effective_from<=?::date AND (effective_until IS NULL OR effective_until>?::date)",day.getDayOfWeek().getValue(),day.toString(),day.toString());
        if(hours.isEmpty())return null;
        if(!Boolean.TRUE.equals(hours.getFirst().get("is_closed")))return false;
        LocalDate previous=day.minusDays(1);
        boolean previousOverride=db.queryForObject("SELECT EXISTS(SELECT 1 FROM gym.calendar_overrides WHERE business_date=?::date)",Boolean.class,previous.toString());
        if(previousOverride)return true;
        boolean overnight=db.queryForObject("SELECT EXISTS(SELECT 1 FROM gym.weekly_opening_hours WHERE iso_weekday=? AND effective_from<=?::date AND (effective_until IS NULL OR effective_until>?::date) AND NOT is_closed AND closing_day_offset=1 AND closes_at>'00:00'::time)",Boolean.class,previous.getDayOfWeek().getValue(),previous.toString(),previous.toString());
        return !overnight;
    }

    // [기능] 10일 출석 보상·이용권 연장·본인 알림을 같은 트랜잭션으로 저장합니다.
    private void award(String memberId,Map<String,Object> pass,Long evaluation,String operation) {
        // 갱신 계약도 같은 일수만큼 밀어 중복 기간을 만들지 않는다. 같은 트랜잭션의 끝에서 겹침을 검사한다.
        db.execute("SET CONSTRAINTS gym.memberships_no_overlap DEFERRED");
        LocalDate before=date(pass.get("current_expires_on"));
        Long id=db.queryForObject("INSERT INTO gym.reward_awards(member_id,membership_id,evaluation_id,entitlement_key,status,awarded_at) VALUES(?::bigint,?,?,?,'APPLIED',?) RETURNING id",Long.class,memberId,pass.get("id"),evaluation,operation,java.sql.Timestamp.from(clock.instant()));
        var later=db.queryForList("SELECT * FROM gym.memberships WHERE member_id=?::bigint AND status='REGISTERED' AND starts_on>?::date ORDER BY starts_on FOR UPDATE",memberId,before.toString());
        var chain=new ArrayList<Map<String,Object>>(); LocalDate expected=before.plusDays(1);
        for(var next:later) { if(!date(next.get("starts_on")).equals(expected))break; chain.add(next);expected=date(next.get("current_expires_on")).plusDays(1); }
        Collections.reverse(chain);
        for(var next:chain) {
            adjustment(next,memberId,"RENEWAL_SHIFT",null,operation+":shift:"+next.get("id"),1);
            db.update("UPDATE gym.memberships SET starts_on=starts_on+1,current_expires_on=current_expires_on+1,version=version+1 WHERE id=?",next.get("id"));
        }
        adjustment(pass,memberId,"REWARD",id,operation+":extend",0);
        db.update("UPDATE gym.memberships SET current_expires_on=current_expires_on+1,version=version+1 WHERE id=?",pass.get("id"));
        // [정의] 보상 지급 ID를 사건 키로 사용해 서로 다른 보상은 구분하고 동일 보상 알림은 중복 저장하지 않습니다.
        // [처리 흐름] 저장 실패 시 보상·연장도 함께 취소되며, 커밋 뒤 기존 DB 트리거가 SSE 변경 신호를 전달합니다.
        notifications.member(memberId,"REWARD","reward-awarded:"+id,"10일 연속 출석으로 이용일 1일이 추가됐어요.");
    }
    private void adjustment(Map<String,Object> pass,String memberId,String kind,Long award,String operation,int shift) {
        LocalDate start=date(pass.get("starts_on")),end=date(pass.get("current_expires_on"));
        db.update("INSERT INTO gym.membership_adjustments(membership_id,member_id,kind,before_starts_on,after_starts_on,before_expires_on,after_expires_on,reward_award_id,policy_version_id,operation_key,reason) VALUES(?,?::bigint,?,?::date,?::date,?::date,?::date,?,?,?,?)",pass.get("id"),memberId,kind,start.toString(),start.plusDays(shift).toString(),end.toString(),end.plusDays(1).toString(),award,pass.get("policy_version_id"),operation,kind.equals("REWARD")?"10일 연속 출석 보상":"개근 보상에 따른 후속 이용권 기간 이동");
    }
    static String pauseVerdict(boolean memberRequested) { return memberRequested?"ABSENT":"PAUSE_SKIP"; }
    static int nextCount(String verdict,int before) {
        return switch(verdict) { case "ATTEND" -> (before+1)%10; case "ABSENT","EXPIRY_RESET" -> 0; case "CLOSED_SKIP","PAUSE_SKIP","INACTIVE_SKIP" -> before; default -> throw new IllegalArgumentException("Unresolved verdict"); };
    }
    private static LocalDate date(Object value) { return value==null?null:((Date)value).toLocalDate(); }
}
