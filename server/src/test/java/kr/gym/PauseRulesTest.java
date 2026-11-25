package kr.gym;
import java.time.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class PauseRulesTest {
    @Test void annualQuotaCountsBothEndpointsAndSplitsCalendarYears(){
        assertThat(PauseService.daysByYear(LocalDate.of(2026,12,20),LocalDate.of(2027,1,10))).containsEntry(2026,12).containsEntry(2027,10);
        assertThat(PauseService.daysByYear(LocalDate.of(2028,2,28),LocalDate.of(2028,3,1))).containsEntry(2028,3);
    }
}
