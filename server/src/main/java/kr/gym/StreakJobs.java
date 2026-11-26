// [목적] 회원별 출석 집계를 주기적으로 실행하고 실패한 회원을 기록합니다.
package kr.gym;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;

/** 자정 판정 및 서버 중단 기간의 미처리 일자를 재시작 후 따라잡는다. */
@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="gym.streak.scheduling-enabled",havingValue="true",matchIfMissing=true)
class StreakJobs {
    private final JdbcTemplate db; private final StreakService streak;
    StreakJobs(JdbcTemplate db,StreakService streak) { this.db=db; this.streak=streak; }
    @Scheduled(cron="0 0 0 * * *",zone="Asia/Seoul")
    public void midnight() { catchUp(); }
    @Scheduled(fixedDelay=60000,initialDelay=60000)
    public void catchUp() {
        var ids=db.queryForList("SELECT m.id FROM gym.members m JOIN gym.accounts a ON a.id=m.account_id WHERE m.status='ACTIVE' AND a.status='ACTIVE' AND EXISTS(SELECT 1 FROM gym.memberships p WHERE p.member_id=m.id AND p.status='REGISTERED')",Long.class);
        for(Long id:ids) try { streak.reconcile(id.toString()); }
        catch(RuntimeException e) { org.slf4j.LoggerFactory.getLogger(StreakJobs.class).error("Streak reconciliation failed for member {} ({})",id,e.getClass().getSimpleName()); }
    }
}
