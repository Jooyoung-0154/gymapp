package kr.gym;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class StreakRulesTest {
  @Test void approvedMemberRequestedPauseResetsButDeskPausePreserves() {
    assertThat(StreakService.nextCount(StreakService.pauseVerdict(true),9)).isZero();
    assertThat(StreakService.nextCount(StreakService.pauseVerdict(false),9)).isEqualTo(9);
  }
  @Test void closureDoesNotCountTowardTenAndExpiryStartsNewSegment() {
    assertThat(StreakService.nextCount("CLOSED_SKIP",9)).isEqualTo(9);
    assertThat(StreakService.nextCount("EXPIRY_RESET",9)).isZero();
  }
  @Test void tenthVisitRestartsProgressInsteadOfRollingOverlappingRewards() {
    assertThat(StreakService.nextCount("ATTEND",8)).isEqualTo(9);
    assertThat(StreakService.nextCount("ATTEND",9)).isZero();
    assertThat(StreakService.nextCount("ATTEND",0)).isEqualTo(1);
  }
}
