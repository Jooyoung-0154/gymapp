// [목적] 임시 DB의 가상 회원으로 실제 비밀번호 API·쿠키·세션·재로그인을 확인합니다.
package kr.gym;

import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

@SpringBootTest(properties="gym.bootstrap=false")
@AutoConfigureMockMvc
class PasswordChangeFlowTest {
    @Autowired MockMvc mvc; @Autowired JdbcTemplate db; @Autowired SecurityTools crypto; @Autowired ObjectMapper json;
    final String oldPassword="TestOnly!Password123",newPassword="TestOnly!Changed456";
    record Member(String id,String phone) {}
    Member user;Cookie first,second;
    @BeforeEach void setup() throws Exception {
        assertThat(db.queryForObject("SELECT current_database()",String.class)).matches("gym_test_[0-9a-f]{32}");
        user=member();first=login(user,oldPassword);second=login(user,oldPassword);
    }
    Member member(){
        String phone="010"+String.format("%08d",new java.security.SecureRandom().nextInt(100000000));
        String id=db.queryForObject("INSERT INTO gym.accounts(phone_lookup_hmac,phone_ciphertext,display_name_ciphertext,pii_key_ref,password_hash,status) VALUES(?,?,?,'local-dev',?,'ACTIVE') RETURNING id",Long.class,crypto.fingerprint("phone:"+phone),crypto.encrypt(phone),crypto.encrypt("TEST 비밀번호"),crypto.hashPassword(oldPassword)).toString();
        db.update("INSERT INTO gym.account_roles(account_id,role,granted_by) VALUES(?::bigint,'MEMBER',?::bigint)",id,id);
        db.update("INSERT INTO gym.members(account_id,status,approved_by,approved_at) VALUES(?::bigint,'ACTIVE',?::bigint,now())",id,id);
        return new Member(id,phone);
    }
    MvcResult postJson(String path,Map<String,Object> body,Cookie cookie,String key) throws Exception {
        var request=post("/api/v1"+path).with(csrf()).contentType("application/json").header("Idempotency-Key",key).content(json.writeValueAsBytes(body));
        if(cookie!=null)request.cookie(cookie);return mvc.perform(request).andReturn();
    }
    MvcResult postJson(String path,Map<String,Object> body,Cookie cookie) throws Exception{return postJson(path,body,cookie,UUID.randomUUID().toString());}
    Cookie login(Member member,String password) throws Exception {
        var result=postJson("/auth/login",Map.of("phone",member.phone(),"password",password),null);
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        String header=result.getResponse().getHeaders("Set-Cookie").stream().filter(value->value.startsWith("GYM_SESSION=")).findFirst().orElseThrow();
        return new Cookie("GYM_SESSION",header.split(";",2)[0].substring("GYM_SESSION=".length()));
    }
    int me(Cookie cookie) throws Exception{return mvc.perform(get("/api/v1/me").cookie(cookie)).andReturn().getResponse().getStatus();}
    Map<String,Object> change(String current,String next){return Map.of("currentPassword",current,"newPassword",next);}

    @Test void changeRevokesOwnSessionsAndResetCodeAndNewPasswordCanLogin() throws Exception {
        var other=member();var otherSession=login(other,oldPassword);
        Long code=db.queryForObject("INSERT INTO gym.auth_codes(account_id,purpose,code_hash,issued_by,issued_at,expires_at) VALUES(?::bigint,'PASSWORD_RESET',?,?::bigint,now(),now()+interval '15 minutes') RETURNING id",Long.class,user.id(),crypto.fingerprint(UUID.randomUUID().toString()),user.id());
        var body=new HashMap<>(change(oldPassword,newPassword));body.put("accountId",other.id());
        var result=postJson("/me/password",body,first);
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(json.readTree(result.getResponse().getContentAsString()).path("data").path("changed").asBoolean()).isTrue();
        assertThat(result.getResponse().getHeaders("Set-Cookie")).anySatisfy(value->assertThat(value).contains("GYM_SESSION=", "Max-Age=0"));
        assertThat(me(first)).isEqualTo(401);assertThat(me(second)).isEqualTo(401);assertThat(me(otherSession)).isEqualTo(200);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.account_sessions WHERE account_id=?::bigint AND revoked_at IS NULL",Integer.class,user.id())).isZero();
        assertThat(db.queryForObject("SELECT revoked_at IS NOT NULL FROM gym.auth_codes WHERE id=?",Boolean.class,code)).isTrue();
        assertThat(db.queryForObject("SELECT security_version FROM gym.accounts WHERE id=?::bigint",Integer.class,user.id())).isEqualTo(2);
        assertThat(crypto.matches(newPassword,db.queryForObject("SELECT password_hash FROM gym.accounts WHERE id=?::bigint",String.class,user.id()))).isTrue();
        assertThat(postJson("/auth/login",Map.of("phone",user.phone(),"password",oldPassword),null).getResponse().getStatus()).isEqualTo(401);
        assertThat(me(login(user,newPassword))).isEqualTo(200);assertThat(me(login(other,oldPassword))).isEqualTo(200);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.audit_events WHERE target_id=? AND action='PASSWORD_CHANGED'",Integer.class,user.id())).isEqualTo(1);
    }
    @Test void wrongPasswordDoesNotChangeAccountAndRepeatedFailuresAreLimited() throws Exception {
        var body=change("WrongOnly!Password123",newPassword);String key=UUID.randomUUID().toString();
        assertThat(postJson("/me/password",body,first,key).getResponse().getStatus()).isEqualTo(422);
        assertThat(postJson("/me/password",body,first,key).getResponse().getStatus()).isEqualTo(422);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.login_attempts WHERE account_id=?::bigint AND NOT succeeded",Integer.class,user.id())).isEqualTo(1);
        assertThat(me(first)).isEqualTo(200);assertThat(me(second)).isEqualTo(200);
        for(int i=0;i<4;i++)assertThat(postJson("/me/password",body,first).getResponse().getStatus()).isEqualTo(422);
        assertThat(postJson("/me/password",change(oldPassword,newPassword),first).getResponse().getStatus()).isEqualTo(429);
        assertThat(crypto.matches(oldPassword,db.queryForObject("SELECT password_hash FROM gym.accounts WHERE id=?::bigint",String.class,user.id()))).isTrue();
    }
    @Test void invalidNewPasswordUnauthenticatedAndForgedRequestsAreRejected() throws Exception {
        for(String invalid:List.of("short",oldPassword))assertThat(postJson("/me/password",change(oldPassword,invalid),first).getResponse().getStatus()).isEqualTo(422);
        assertThat(postJson("/me/password",change(oldPassword,newPassword),null).getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(post("/api/v1/me/password").cookie(first).contentType("application/json").header("Idempotency-Key",UUID.randomUUID().toString()).content(json.writeValueAsBytes(change(oldPassword,newPassword)))).andReturn().getResponse().getStatus()).isEqualTo(403);
        db.update("UPDATE gym.account_roles SET role='TRAINER' WHERE account_id=?::bigint AND role='MEMBER'",user.id());
        assertThat(postJson("/me/password",change(oldPassword,newPassword),first).getResponse().getStatus()).isEqualTo(403);
        assertThat(db.queryForObject("SELECT security_version FROM gym.accounts WHERE id=?::bigint",Integer.class,user.id())).isEqualTo(1);
    }
}
