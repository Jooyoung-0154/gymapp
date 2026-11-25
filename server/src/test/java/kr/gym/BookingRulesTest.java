package kr.gym;
import java.time.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class BookingRulesTest {
    @Test void exact24HoursAllowsChangeAndOneNanosecondLaterDoesNot() {
        Instant start=Instant.parse("2026-12-02T03:00:00Z");
        assertThat(BookingService.canChange(start,start.minusSeconds(86400))).isTrue();
        assertThat(BookingService.canChange(start,start.minusSeconds(86400).plusNanos(1))).isFalse();
    }
}
