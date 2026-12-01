package kr.gym;

import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

// [목적] 10번째 QR 출석이 보상·시설 만료일·회원 알림함까지 같은 흐름으로 반영되는지 확인합니다.
// [정의] 기존 QR 시험의 임시 DB/가상 회원/운영자 세션을 재사용하고 이용기간만 10일로 설정합니다.
class CheckinRewardFlowTest extends CheckinFlowTest {
    @Override LocalDate membershipStart() { return LocalDate.now(CheckinRules.SEOUL).minusDays(9); }

    // [기능] 원본 QR 재시도·새 QR 중복 입장·보상 재조회가 이용일과 알림을 중복 생성하지 않아야 합니다.
    @Test void tenthQrAttendanceExtendsMembershipAndNotifiesExactlyOnce() throws Exception {
        LocalDate today=LocalDate.now(CheckinRules.SEOUL);
        Long member=db.queryForObject("SELECT id FROM gym.members WHERE account_id=?::bigint",Long.class,accountId);
        Long pass=db.queryForObject("SELECT id FROM gym.memberships WHERE member_id=?",Long.class,member);
        String operator=auth.authenticate(admin.getValue()).id();
        // [처리 흐름] 과거 9일의 가상 출석을 준비하고 실제 QR API로 오늘의 10번째 출석을 확정합니다.
        for(int offset=9;offset>=1;offset--) {
            LocalDate day=today.minusDays(offset);Instant moment=day.atTime(10,0).atZone(CheckinRules.SEOUL).toInstant();
            Long window=db.queryForObject("INSERT INTO gym.occupancy_windows(member_id,starts_at,ends_at,status) VALUES(?,?,?,'VALID') RETURNING id",Long.class,member,Timestamp.from(moment),Timestamp.from(moment.plusSeconds(7200)));
            db.update("INSERT INTO gym.visits(member_id,occupancy_window_id,checked_in_at,attendance_date,admission_kind,membership_id,reward_eligible,status,source,recorded_by,reason) VALUES(?,?,?,?::date,'FACILITY',?,true,'VALID','MANUAL',?::bigint,'TEST ONLY historical fixture')",member,window,Timestamp.from(moment),day.toString(),pass,operator);
        }
        var progress=data(mvc.perform(get("/api/v1/me/streak").cookie(user)).andReturn());
        assertThat(progress.path("streakDays").asInt()).isEqualTo(9);
        assertThat(progress.path("cumulativeRewardDays").asInt()).isZero();
        assertThat(db.queryForObject("SELECT current_expires_on FROM gym.memberships WHERE id=?",java.sql.Date.class,pass).toLocalDate()).isEqualTo(today);
        var qr=data(postJson("/me/qr",Map.of(),user));
        var scan=Map.of("deviceId",deviceId,"qrToken",qr.path("token").asText());
        String key=UUID.randomUUID().toString();
        var accepted=postJson("/admin/checkins",scan,admin,key);
        assertThat(accepted.getResponse().getStatus()).isEqualTo(200);
        assertThat(data(accepted).path("accepted").asBoolean()).isTrue();
        assertThat(data(accepted).path("duplicate").asBoolean()).isFalse();
        // 조회 API로 보상을 새로 계산하기 전에 입장 처리 자체가 보상을 확정했는지 대조합니다.
        assertThat(db.queryForObject("SELECT count(*) FROM gym.reward_awards WHERE member_id=? AND status='APPLIED'",Integer.class,member)).isEqualTo(1);
        assertThat(db.queryForObject("SELECT current_expires_on FROM gym.memberships WHERE id=?",java.sql.Date.class,pass).toLocalDate()).isEqualTo(today.plusDays(1));
        var membership=data(mvc.perform(get("/api/v1/me/membership").cookie(user)).andReturn());
        assertThat(membership.path("expiresOn").asText()).isEqualTo(today.plusDays(1).toString());
        var reward=data(mvc.perform(get("/api/v1/me/streak").cookie(user)).andReturn());
        assertThat(reward.path("streakDays").asInt()).isZero();
        assertThat(reward.path("cumulativeRewardDays").asInt()).isEqualTo(1);
        assertThat(reward.path("rewardedToday").asBoolean()).isTrue();
        var inboxReply=mvc.perform(get("/api/v1/me/notifications").cookie(user)).andReturn();
        assertThat(inboxReply.getResponse().getStatus()).isEqualTo(200);
        int rewardAlerts=0;
        for(var item:data(inboxReply).path("items"))if(item.path("type").asText().equals("REWARD")) {
            rewardAlerts++;assertThat(item.path("body").asText()).isEqualTo("10일 연속 출석으로 이용일 1일이 추가됐어요.");
        }
        assertThat(rewardAlerts).isEqualTo(1);
        assertThat(data(postJson("/admin/checkins",scan,admin,key))).isEqualTo(data(accepted));
        assertThat(postJson("/admin/checkins",scan,admin).getResponse().getStatus()).isEqualTo(409);
        var next=data(postJson("/me/qr",Map.of(),user));
        var duplicate=postJson("/admin/checkins",Map.of("deviceId",deviceId,"qrToken",next.path("token").asText()),admin);
        assertThat(duplicate.getResponse().getStatus()).isEqualTo(200);
        assertThat(data(duplicate).path("duplicate").asBoolean()).isTrue();
        for(int repeat=0;repeat<2;repeat++) {
            var again=data(mvc.perform(get("/api/v1/me/streak").cookie(user)).andReturn());
            assertThat(again.path("cumulativeRewardDays").asInt()).isEqualTo(1);
            assertThat(data(mvc.perform(get("/api/v1/me/membership").cookie(user)).andReturn()).path("expiresOn").asText()).isEqualTo(today.plusDays(1).toString());
        }
        assertThat(db.queryForObject("SELECT count(*) FROM gym.reward_awards WHERE member_id=?",Integer.class,member)).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.membership_adjustments WHERE member_id=? AND kind='REWARD'",Integer.class,member)).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notifications WHERE recipient_account_id=?::bigint AND type_code='REWARD'",Integer.class,accountId)).isEqualTo(1);
        assertThat(occupancy().path("people").asInt()).isEqualTo(1);
    }
}
