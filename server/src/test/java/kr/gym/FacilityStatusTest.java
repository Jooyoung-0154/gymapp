package kr.gym;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class FacilityStatusTest {
    final JdbcTemplate db=mock(JdbcTemplate.class);
    final FacilityService service=new FacilityService(db);
    final AuthService.Actor member=new AuthService.Actor("1","1",List.of("MEMBER"));
    final Instant now=Instant.parse("2026-11-25T15:30:00Z");
    @Test void weeklyHolidayUsesTheServerSeoulDate() {
        when(db.queryForList(contains("FROM gym.gym_settings"))).thenReturn(List.of(Map.of("name","TEST 시설")));
        when(db.queryForList(contains("calendar_overrides"),anyString())).thenReturn(List.of());
        when(db.queryForList(contains("weekly_opening_hours"),eq(4),eq("2026-11-26"),eq("2026-11-26"))).thenReturn(List.of(Map.of("is_closed",true)));
        assertThat(service.memberStatus(member,now).data()).containsEntry("date","2026-11-26").containsEntry("closed",true).containsEntry("kind","REGULAR");
        verify(db).queryForList(contains("weekly_opening_hours"),eq(4),eq("2026-11-26"),eq("2026-11-26"));
    }
    @Test void specialOpeningOverridesWeeklyHolidayAndSpecialClosingHasPriority() {
        for(String kind:List.of("CUSTOM_OPEN","CLOSED")) {
            reset(db);
            when(db.queryForList(contains("calendar_overrides"),anyString())).thenReturn(List.of(Map.of("kind",kind)));
            assertThat(service.memberStatus(member,now).data()).containsEntry("closed",kind.equals("CLOSED")).containsEntry("configured",true);
            verify(db,never()).queryForList(contains("weekly_opening_hours"),anyInt(),anyString(),anyString());
        }
    }
    @Test void missingConfigurationAndNormalOpeningDoNotInventAHoliday() {
        assertThat(service.memberStatus(member,now).data()).containsEntry("closed",false).containsEntry("configured",false);
        when(db.queryForList(contains("weekly_opening_hours"),anyInt(),anyString(),anyString())).thenReturn(List.of(Map.of("is_closed",false)));
        assertThat(service.memberStatus(member,now).data()).containsEntry("closed",false).containsEntry("kind","OPEN");
    }
    @Test void onlyMembersCanReadTheMemberStatus() {
        assertThatThrownBy(()->service.memberStatus(new AuthService.Actor("2","1",List.of("OPERATOR")),now)).isInstanceOf(ApiError.class);
        verifyNoInteractions(db);
    }
}
