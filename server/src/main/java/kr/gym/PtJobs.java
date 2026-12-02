package kr.gym;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;
// 대상: PtJobs
// 정기적으로 종료 수업을 정산하고 앞으로 공개할 수업 시간을 갱신합니다.
@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="gym.pt.scheduling-enabled",havingValue="true",matchIfMissing=true)
class PtJobs {
  private final JdbcTemplate db; private final BookingService bookings; private final TrainerScheduleService schedules;
  PtJobs(JdbcTemplate db,BookingService bookings,TrainerScheduleService schedules) { this.db=db;this.bookings=bookings;this.schedules=schedules; }
  @Scheduled(fixedDelay=3600000,initialDelay=15000)
  public void refreshSchedules() {try {schedules.refreshAll();}catch(RuntimeException e){org.slf4j.LoggerFactory.getLogger(PtJobs.class).error("Weekly PT timetable refresh failed ({})",e.getClass().getSimpleName());}}
  @Scheduled(fixedDelay=60000,initialDelay=60000)
  public void settleDue() {
    var members=db.queryForList("SELECT DISTINCT b.member_id FROM gym.pt_bookings b JOIN gym.pt_holds h ON h.booking_id=b.id WHERE h.status='HELD' AND b.charge_due_at<now()",Long.class);
    for(Long member:members)try { bookings.settle(member.toString()); }
    catch(RuntimeException e) { org.slf4j.LoggerFactory.getLogger(PtJobs.class).error("PT settlement failed for member {} ({})",member,e.getClass().getSimpleName()); }
  }
}
