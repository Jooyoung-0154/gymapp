package kr.gym;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class PauseRulesTest {
    @Test void annualQuotaCountsBothEndpointsAndSplitsCalendarYears(){
        assertThat(PauseService.daysByYear(LocalDate.of(2026,12,20),LocalDate.of(2027,1,10))).containsEntry(2026,12).containsEntry(2027,10);
        assertThat(PauseService.daysByYear(LocalDate.of(2028,2,28),LocalDate.of(2028,3,1))).containsEntry(2028,3);
    }
    @Test void annualUsageSeparatesElapsedApprovedAndPendingDays(){
        var today=LocalDate.of(2026,6,15);var rows=List.<Map<String,Object>>of(Map.of("status","APPROVED","requested_from","2026-06-12","requested_until","2026-06-18"),Map.of("status","REQUESTED","requested_from","2026-07-01","requested_until","2026-07-10"),Map.of("status","REJECTED","requested_from","2026-01-01","requested_until","2026-01-30"));
        assertThat(PauseService.annualUsage(rows,today).get(2026)).containsEntry("usedDays",4).containsEntry("approvedDays",7).containsEntry("pendingDays",10).containsEntry("totalDays",17);
    }
}
