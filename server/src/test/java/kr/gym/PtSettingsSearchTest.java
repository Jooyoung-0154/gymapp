package kr.gym;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class PtSettingsSearchTest {
    @Test void settingsLoadsTrainersWithoutSendingAccountDirectory() {
        var db=mock(JdbcTemplate.class);var crypto=mock(SecurityTools.class);
        byte[] name={1},phone={2};
        when(crypto.decrypt(name)).thenReturn("TEST 회원");when(crypto.decrypt(phone)).thenReturn("01000000000");
        when(db.queryForList(contains("FROM gym.accounts"))).thenReturn(List.of(Map.of("id",1L,"display_name_ciphertext",name,"phone_ciphertext",phone,"pt_remaining",7L)));
        when(db.queryForList(contains("FROM gym.trainers"))).thenReturn(List.of(Map.of("id",2L,"display_name_ciphertext",name,"phone_ciphertext",phone,"pt_remaining",7L)));
        var result=new PtAdminService(db,crypto,mock(FacilityService.class)).settings(new AuthService.Actor("1","1",List.of("OPERATOR")));
        assertThat((List<?>)result.get("accounts")).isEmpty();
        for(String key:List.of("trainers")) {
            var person=(Map<?,?>)((List<?>)result.get(key)).getFirst();
            assertThat(person.get("phone")).isEqualTo("01000000000");assertThat(person.get("name")).isEqualTo("TEST 회원");
        }
        var sql=ArgumentCaptor.forClass(String.class);verify(db).queryForList(sql.capture());
        assertThat(sql.getAllValues()).allMatch(value->!value.contains("LIMIT 200"));
    }
    @Test void serverSearchMatchesNameAndPartialFormattedPhoneAndRestrictsMembers() {
        var db=mock(JdbcTemplate.class);var crypto=mock(SecurityTools.class);
        byte[] name={1},phone={2};
        when(crypto.decrypt(name)).thenReturn("홍길동");when(crypto.decrypt(phone)).thenReturn("010-1234-5678");
        when(db.queryForList(anyString())).thenReturn(List.of(Map.of("id",1L,"display_name_ciphertext",name,"phone_ciphertext",phone,"pt_remaining",7L)));
        var service=new PtAdminService(db,crypto,mock(FacilityService.class));
        var operator=new AuthService.Actor("1","1",List.of("OPERATOR"));
        for(String query:List.of("길동","1234","010 1234-5678")) {
            var people=(List<?>)service.searchPeople(operator,"member",query).get("people");
            assertThat(people).hasSize(1);
            assertThat(((Map<?,?>)people.getFirst()).get("ptRemaining")).isEqualTo(7L);
        }
        assertThat((List<?>)service.searchPeople(operator,"account","없는이름").get("people")).isEmpty();
        var sql=ArgumentCaptor.forClass(String.class);verify(db,times(4)).queryForList(sql.capture());
        assertThat(sql.getAllValues().getFirst()).contains("m.status='ACTIVE'");
        assertThat(sql.getAllValues().getLast()).doesNotContain("m.status='ACTIVE'");
    }
    @Test void emptySearchDoesNotReadDirectoryAndNonOperatorsCannotSearch() {
        var db=mock(JdbcTemplate.class);var service=new PtAdminService(db,mock(SecurityTools.class),mock(FacilityService.class));
        var operator=new AuthService.Actor("1","1",List.of("OPERATOR"));
        assertThat((List<?>)service.searchPeople(operator,"member","  ").get("people")).isEmpty();
        assertThatThrownBy(()->service.searchPeople(new AuthService.Actor("2","1",List.of("MEMBER")),"account","홍")).isInstanceOf(ApiError.class);
        verifyNoInteractions(db);
    }
    @Test void broadSearchReturnsAtMostFiftyResultsAndSignalsMore() {
        var db=mock(JdbcTemplate.class);var crypto=mock(SecurityTools.class);byte[] name={1},phone={2};
        when(crypto.decrypt(name)).thenReturn("검색 회원");when(crypto.decrypt(phone)).thenReturn("01000000000");
        var rows=new ArrayList<Map<String,Object>>();
        for(long id=1;id<=60;id++)rows.add(Map.of("id",id,"display_name_ciphertext",name,"phone_ciphertext",phone));
        when(db.queryForList(anyString())).thenReturn(rows);
        var result=new PtAdminService(db,crypto,mock(FacilityService.class)).searchPeople(new AuthService.Actor("1","1",List.of("OPERATOR")),"account","검색");
        assertThat((List<?>)result.get("people")).hasSize(50);assertThat(result).containsEntry("hasMore",true);
    }
    @Test void memberCannotReadAccountPhoneDirectory() {
        var db=mock(JdbcTemplate.class);
        var service=new PtAdminService(db,mock(SecurityTools.class),mock(FacilityService.class));
        assertThatThrownBy(()->service.settings(new AuthService.Actor("1","1",List.of("MEMBER")))).isInstanceOf(ApiError.class);
        verifyNoInteractions(db);
    }
}
