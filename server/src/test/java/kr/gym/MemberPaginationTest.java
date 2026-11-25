package kr.gym;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class MemberPaginationTest {
  JdbcTemplate db=mock(JdbcTemplate.class);
  SecurityTools crypto=mock(SecurityTools.class);
  AuthService service=new AuthService(db,crypto,mock(TransactionTemplate.class),new ObjectMapper());
  AuthService.Actor operator=new AuthService.Actor("1","1",List.of("OPERATOR"));
  @Test void firstPageReturnsCursorAndNextPageIncludesOlderMember() {
    when(crypto.decrypt(any())).thenReturn("TEST");
    var rows=new ArrayList<Map<String,Object>>();
    for(long id=105;id>=5;id--) rows.add(Map.of("account_id",id,"member_id",id,"phone_ciphertext",new byte[0],"display_name_ciphertext",new byte[0],"account_status","ACTIVE","status","ACTIVE","security_version",1));
    doReturn(rows).when(db).queryForList(anyString(),(Object)isNull(),(Object)isNull());
    doReturn(List.of(rows.getLast())).when(db).queryForList(anyString(),(Object)eq("6"),(Object)eq("6"));
    var first=service.members(operator,"");
    assertThat((List<?>)first.data().get("items")).hasSize(100);
    assertThat(first.data().get("nextCursor")).isEqualTo("6");
    var next=service.members(operator,"6");
    assertThat((List<?>)next.data().get("items")).hasSize(1);
    assertThat(next.data().get("nextCursor")).isEqualTo("");

    when(crypto.decrypt(any())).thenAnswer(call ->
      call.getArgument(0) == rows.getLast().get("phone_ciphertext") ? "01012345678" : "TEST");
    var firstSearch=service.members(operator,"","010-1234");
    assertThat((List<?>)firstSearch.data().get("items")).isEmpty();
    assertThat(firstSearch.data().get("nextCursor")).isEqualTo("6");
    var nextSearch=service.members(operator,"6","010-1234");
    assertThat((List<?>)nextSearch.data().get("items")).hasSize(1);
    assertThat((List<?>)service.members(operator,"6","test").data().get("items")).hasSize(1);
  }
  @Test void memberRoleCannotFetchAdministratorPages() {
    assertThatThrownBy(()->service.members(new AuthService.Actor("1","1",List.of("MEMBER")),"")).isInstanceOf(ApiError.class);
    verifyNoInteractions(db);
  }
}
