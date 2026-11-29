package kr.gym;

import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties={"gym.bootstrap=false","gym.streak.scheduling-enabled=false"})
@Transactional
class StreakFlowTest {
    @Autowired JdbcTemplate db; @Autowired SecurityTools crypto; @Autowired NotificationService notifications;
    String member,account; Long pass,policy;
    final LocalDate start=LocalDate.of(2025,11,10);
    @BeforeEach void fixture() {
        account=db.queryForObject("INSERT INTO gym.accounts(phone_lookup_hmac,phone_ciphertext,display_name_ciphertext,pii_key_ref,password_hash,status) VALUES(?,?,?,'local-dev',?,'ACTIVE') RETURNING id",Long.class,crypto.fingerprint(UUID.randomUUID().toString()),crypto.encrypt("01000000000"),crypto.encrypt("TEST 개근"),crypto.hashPassword("TestOnly!Password123")).toString();
        member=db.queryForObject("INSERT INTO gym.members(account_id,status,approved_by,approved_at) VALUES(?::bigint,'ACTIVE',?::bigint,now()) RETURNING id",Long.class,account,account).toString();
        var policies=db.queryForList("SELECT id FROM gym.policy_versions ORDER BY id LIMIT 1",Long.class);
        policy=policies.isEmpty()?db.queryForObject("INSERT INTO gym.policy_versions(version_name,effective_from,requirements_version,values_snapshot,changed_by,reason) VALUES(?,now(),'test','{}',?::bigint,'TEST') RETURNING id",Long.class,UUID.randomUUID().toString(),account):policies.getFirst();
        pass=pass(start,start.plusDays(9),null);
        for(int day=1;day<=7;day++) db.update("INSERT INTO gym.weekly_opening_hours(iso_weekday,effective_from,effective_until,is_closed,opens_at,closes_at,closing_day_offset,changed_by) VALUES(?,'2025-11-01','2025-12-01',false,'00:00','00:00',1,?::bigint)",day,account);
    }
    Long pass(LocalDate from,LocalDate until,Long previous) {
        return db.queryForObject("INSERT INTO gym.memberships(member_id,previous_membership_id,original_starts_on,original_expires_on,starts_on,current_expires_on,status,registered_by,policy_version_id) VALUES(?::bigint,?,?::date,?::date,?::date,?::date,'REGISTERED',?::bigint,?) RETURNING id",Long.class,member,previous,from.toString(),until.toString(),from.toString(),until.toString(),account,policy);
    }
    void visit(int offset,boolean eligible) {
        LocalDate day=start.plusDays(offset); Instant time=day.atTime(10,0).atZone(CheckinRules.SEOUL).toInstant();
        Long window=db.queryForObject("INSERT INTO gym.occupancy_windows(member_id,starts_at,ends_at,status) VALUES(?::bigint,?,?,'VALID') RETURNING id",Long.class,member,Timestamp.from(time),Timestamp.from(time.plusSeconds(7200)));
        db.update("INSERT INTO gym.visits(member_id,occupancy_window_id,checked_in_at,attendance_date,admission_kind,membership_id,reward_eligible,status,source,recorded_by,reason) VALUES(?::bigint,?,?,?::date,'FACILITY',?,?,'VALID','MANUAL',?::bigint,'TEST')",member,window,Timestamp.from(time),day.toString(),pass,eligible,account);
    }
    Map<String,Object> run(int today) { return new StreakService(db,Clock.fixed(start.plusDays(today).atTime(12,0).atZone(CheckinRules.SEOUL).toInstant(),CheckinRules.SEOUL),notifications).reconcile(member); }
    @Test void tenthVisitExtendsLastValidDayOnlyOnceAndMovesRenewal() {
        Long next=pass(start.plusDays(10),start.plusDays(39),pass);
        for(int i=0;i<10;i++)visit(i,true);
        var result=run(9);assertThat(result.get("cumulativeRewardDays")).isEqualTo(1);assertThat(result.get("streakDays")).isEqualTo(0);assertThat(result.get("rewardedToday")).isEqualTo(true);
        assertThat(db.queryForObject("SELECT current_expires_on FROM gym.memberships WHERE id=?",java.sql.Date.class,pass).toLocalDate()).isEqualTo(start.plusDays(10));
        assertThat(db.queryForObject("SELECT starts_on FROM gym.memberships WHERE id=?",java.sql.Date.class,next).toLocalDate()).isEqualTo(start.plusDays(11));
        assertThat(run(9).get("cumulativeRewardDays")).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.membership_adjustments WHERE member_id=?::bigint",Integer.class,member)).isEqualTo(2);
        // [기능] 연속 갱신 계약을 이동하거나 같은 날 재집계해도 보상 알림은 본인에게 한 건만 남깁니다.
        var alerts=db.queryForList("SELECT body_ciphertext FROM gym.notifications WHERE recipient_account_id=?::bigint AND type_code='REWARD'",account);
        assertThat(alerts).hasSize(1);
        assertThat(crypto.decrypt((byte[])alerts.getFirst().get("body_ciphertext"))).isEqualTo("10일 연속 출석으로 이용일 1일이 추가됐어요.");
    }
    @Test void todayWithoutVisitIsNotAbsentButYesterdayIs() {
        for(int i=0;i<3;i++)visit(i,true);
        assertThat(run(3).get("streakDays")).isEqualTo(3);
        assertThat(run(4).get("streakDays")).isEqualTo(0);
    }
    @Test void nonEligibleVisitsDoNotEarnFacilityRewards() {
        for(int i=0;i<10;i++)visit(i,false);
        assertThat(run(9).get("cumulativeRewardDays")).isEqualTo(0);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notifications WHERE recipient_account_id=?::bigint AND type_code='REWARD'",Integer.class,account)).isZero();
    }
    @Test void twentyVisitsEarnTwoNonOverlappingRewards() {
        db.update("UPDATE gym.memberships SET current_expires_on='2025-12-10' WHERE id=?",pass);
        for(int i=0;i<20;i++)visit(i,true);
        assertThat(run(19).get("cumulativeRewardDays")).isEqualTo(2);
        assertThat(run(19).get("streakDays")).isEqualTo(0);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notifications WHERE recipient_account_id=?::bigint AND type_code='REWARD'",Integer.class,account)).isEqualTo(2);
    }
    // [기능] 실제 10일 보상 지급 경로가 시설 만료 예정도 새 날짜로 교체하는지 검증합니다.
    @Test void immediateRewardExtensionReschedulesFutureExpiryNotifications() {
        var expiry=LocalDate.now(CheckinRules.SEOUL).plusDays(30);
        db.update("UPDATE gym.memberships SET current_expires_on=?::date,version=version+1 WHERE id=?",expiry.toString(),pass);
        for(int i=0;i<10;i++)visit(i,true);
        assertThat(run(9).get("cumulativeRewardDays")).isEqualTo(1);
        assertThat(db.queryForObject("SELECT current_expires_on FROM gym.memberships WHERE id=?",java.sql.Date.class,pass).toLocalDate()).isEqualTo(expiry.plusDays(1));
        assertThat(db.queryForList("SELECT scheduled_at FROM gym.notification_jobs WHERE membership_id=? AND status='PENDING' ORDER BY scheduled_at",pass).stream().map(r->BookingService.instant(r.get("scheduled_at"))).toList()).containsExactly(expiry.minusDays(6).atTime(9,0).atZone(CheckinRules.SEOUL).toInstant(),expiry.atTime(9,0).atZone(CheckinRules.SEOUL).toInstant());
    }
    @Test void holidayPreservesProgressButDoesNotAddAttendance() {
        db.update("UPDATE gym.weekly_opening_hours SET is_closed=true,opens_at=null,closes_at=null,closing_day_offset=0 WHERE iso_weekday=4 AND effective_from='2025-11-01'");
        visit(0,true);visit(1,true);visit(2,true);visit(4,true);
        assertThat(run(4).get("streakDays")).isEqualTo(4);
    }
    @Test void monthBoundaryDoesNotResetProgress() {
        db.update("UPDATE gym.memberships SET starts_on='2025-11-28',current_expires_on='2025-12-10' WHERE id=?",pass);
        for(int i=18;i<23;i++)visit(i,true);
        assertThat(run(22).get("streakDays")).isEqualTo(5);
    }
    @Test void unknownPastHoursArePendingRatherThanAbsence() {
        db.update("UPDATE gym.weekly_opening_hours SET effective_until='2025-11-10' WHERE effective_from='2025-11-01'");
        assertThat(run(1).get("status")).isEqualTo("pending");
    }
    @Test void lateManualAttendanceRequiresReviewRatherThanSilentlyChangingFinalizedProgress() {
        visit(0,true); assertThat(run(2).get("streakDays")).isEqualTo(0);
        visit(1,true); assertThat(run(2).get("status")).isEqualTo("pending");
    }
    @Test void futureMembershipDoesNotCountAsAbsence() {
        assertThat(run(-1).get("streakDays")).isEqualTo(0);
    }
}

