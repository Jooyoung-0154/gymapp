package kr.gym;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties={"gym.bootstrap=false","gym.pt.scheduling-enabled=false","gym.streak.scheduling-enabled=false"})
@Transactional
class MemberDeletionFlowTest {
    @Autowired JdbcTemplate db; @Autowired AuthService auth; @Autowired SecurityTools crypto; @Autowired ObjectMapper json;
    AuthService.Actor operator;String old,fresh,phone;
    String account(String name,String phone,int months) {
        return db.queryForObject("INSERT INTO gym.accounts(phone_lookup_hmac,phone_ciphertext,display_name_ciphertext,pii_key_ref,status,created_at) VALUES(?,?,?,'local-dev','PENDING',now()-make_interval(months=>?)) RETURNING id",Long.class,crypto.fingerprint("phone:"+phone),crypto.encrypt(phone),crypto.encrypt(name),months).toString();
    }
    String member(String name,int months) {
        String id=account(name,"010"+String.format("%08d",new java.security.SecureRandom().nextInt(100000000)),months);
        db.update("INSERT INTO gym.members(account_id,status) VALUES(?::bigint,'PENDING')",id);db.update("INSERT INTO gym.account_roles(account_id,role,granted_by) VALUES(?::bigint,'MEMBER',?::bigint)",id,operator.id());return id;
    }
    @BeforeEach void fixture() {
        String id=account("TEST 삭제 운영자","010"+String.format("%08d",new java.security.SecureRandom().nextInt(100000000)),0);operator=new AuthService.Actor(id,"1",List.of("OPERATOR"));
        db.update("INSERT INTO gym.account_roles(account_id,role,granted_by) VALUES(?::bigint,'OPERATOR',?::bigint)",id,id);
        old=member("TEST 삭제 대상",24);fresh=member("TEST 신규 회원",1);
        phone=crypto.decrypt(db.queryForObject("SELECT phone_ciphertext FROM gym.accounts WHERE id=?::bigint",byte[].class,old));
    }
    Map<String,Object> target(String id) {return Map.of("accountId",id,"version",1);}
    AuthService.Reply delete(List<Map<String,Object>> targets,boolean inactive) {
        var body=Map.<String,Object>of("targets",targets,"inactiveOnly",inactive,"confirmed",true);String key=UUID.randomUUID().toString();
        return auth.operation("account:"+operator.id(),"/admin/members/delete",key,body,()->auth.deleteMembers(operator,body));
    }
    @SuppressWarnings("unchecked") Map<String,Object> view(String id) {
        String before="";do {var page=auth.members(operator,before).data();for(var item:(List<Map<String,Object>>)page.get("items"))if(id.equals(item.get("accountId")))return item;before=page.get("nextCursor").toString();}while(!before.isEmpty());return Map.of();
    }
    void membership(String account,LocalDate expiry) {
        var policy=db.queryForList("SELECT id FROM gym.policy_versions LIMIT 1");
        Long policyId=policy.isEmpty()?db.queryForObject("INSERT INTO gym.policy_versions(version_name,effective_from,requirements_version,values_snapshot,changed_by,reason) VALUES(?,now(),'delete-test','{}',?::bigint,'TEST') RETURNING id",Long.class,"delete-"+UUID.randomUUID(),operator.id()):((Number)policy.getFirst().get("id")).longValue();
        db.update("INSERT INTO gym.memberships(member_id,original_starts_on,original_expires_on,starts_on,current_expires_on,status,registered_by,policy_version_id) SELECT id,?::date-30,?::date,?::date-30,?::date,'REGISTERED',?::bigint,? FROM gym.members WHERE account_id=?::bigint",expiry.toString(),expiry.toString(),expiry.toString(),expiry.toString(),operator.id(),policyId,account);
    }
    @Test void inactivityUsesLatestExpiryAndSignupFallbackIncludingOneYearBoundary() {
        var today=LocalDate.now(CheckinRules.SEOUL);assertThat(view(old)).containsEntry("inactiveYear",true);assertThat(view(fresh)).containsEntry("inactiveYear",false);
        membership(old,today.minusYears(1));assertThat(view(old)).containsEntry("inactiveYear",true);
        String renewed=member("TEST 최근 만료",24);membership(renewed,today.minusMonths(6));assertThat(view(renewed)).containsEntry("inactiveYear",false);
        String current=member("TEST 사용중",24);membership(current,today.plusDays(10));assertThat(view(current).get("deletionBlockedReason").toString()).contains("시설 이용권");
    }
    @Test void deletionErasesProfileAndCachedReceiptsRevokesSessionsAndPreservesMembershipHistory() {
        membership(old,LocalDate.now(CheckinRules.SEOUL).minusYears(2));
        db.update("INSERT INTO gym.account_sessions(account_id,token_hash,privilege,security_version,last_seen_at,expires_at) VALUES(?::bigint,?,'STANDARD',1,now(),now()+interval '30 days')",old,crypto.fingerprint(UUID.randomUUID().toString()));
        String request=UUID.randomUUID().toString();var receipt=new AuthService.Reply(201,Map.of("accountId",old,"name","TEST 삭제 대상","phone",phone),null);
        db.update("INSERT INTO gym.auth_operations(scope,path,request_key,body_hash,response_ciphertext) VALUES(?,'/admin/members',?,?,?)","account:"+operator.id(),request,crypto.fingerprint(request),crypto.encrypt(json.writeValueAsString(receipt)));
        assertThat(delete(List.of(target(old)),true).data()).containsEntry("deletedCount",1);
        var account=db.queryForMap("SELECT * FROM gym.accounts WHERE id=?::bigint",old);
        assertThat(crypto.decrypt((byte[])account.get("phone_ciphertext"))).isEmpty();assertThat(crypto.decrypt((byte[])account.get("display_name_ciphertext"))).isEqualTo("삭제된 회원");
        assertThat(account.get("status")).isEqualTo("WITHDRAWN");assertThat(account.get("password_hash")).isNull();assertThat((byte[])account.get("phone_lookup_hmac")).isNotEqualTo(crypto.fingerprint("phone:"+phone));
        assertThat(db.queryForObject("SELECT count(*) FROM gym.account_sessions WHERE account_id=?::bigint AND revoked_at IS NULL",Integer.class,old)).isZero();
        assertThat(view(old)).isEmpty();assertThat(db.queryForObject("SELECT count(*) FROM gym.memberships ms JOIN gym.members m ON m.id=ms.member_id WHERE m.account_id=?::bigint",Integer.class,old)).isEqualTo(1);
        var saved=db.queryForObject("SELECT response_ciphertext FROM gym.auth_operations WHERE request_key=?",byte[].class,request);
        assertThat(crypto.decrypt(saved)).doesNotContain(phone).contains("ACCOUNT_DELETED");
        auth.requestRegistration(Map.of("phone",phone,"password","TestOnly!Password123"));
        assertThat(db.queryForObject("SELECT id FROM gym.accounts WHERE phone_lookup_hmac=?",Long.class,crypto.fingerprint("phone:"+phone))).isNotEqualTo(Long.valueOf(old));
    }
    @Test void retryingTheSameDeletionReturnsTheSavedResult() {
        var body=Map.<String,Object>of("targets",List.of(target(old)),"inactiveOnly",true,"confirmed",true);var key=UUID.randomUUID().toString();
        var first=auth.operation("account:"+operator.id(),"/admin/members/delete",key,body,()->auth.deleteMembers(operator,body));
        var replay=auth.operation("account:"+operator.id(),"/admin/members/delete",key,body,()->auth.deleteMembers(operator,body));
        assertThat(replay.data()).isEqualTo(first.data());assertThat(replay.status()).isEqualTo(200);
    }
    @Test void aChangedBatchTargetPreventsEveryDeletion() {
        assertThat(delete(List.of(target(old),target(fresh)),true).status()).isEqualTo(409);
        assertThat(view(old)).isNotEmpty();assertThat(crypto.decrypt(db.queryForObject("SELECT phone_ciphertext FROM gym.accounts WHERE id=?::bigint",byte[].class,old))).isEqualTo(phone);
        db.update("UPDATE gym.accounts SET security_version=2 WHERE id=?::bigint",fresh);
        assertThat(delete(List.of(target(old),target(fresh)),false).status()).isEqualTo(409);assertThat(view(old)).isNotEmpty();
    }
    @Test void currentMembershipStaffAndUnconfirmedDeletionAreRejected() {
        membership(fresh,LocalDate.now(CheckinRules.SEOUL).plusDays(10));assertThat(delete(List.of(target(fresh)),false).status()).isEqualTo(409);
        db.update("INSERT INTO gym.account_roles(account_id,role,granted_by) VALUES(?::bigint,'TRAINER',?::bigint)",old,operator.id());assertThat(delete(List.of(target(old)),false).status()).isEqualTo(409);
        assertThatThrownBy(()->auth.deleteMembers(operator,Map.of("targets",List.of(target(old))))).isInstanceOf(ApiError.class);
        assertThatThrownBy(()->auth.deleteMembers(new AuthService.Actor(fresh,"1",List.of("MEMBER")),Map.of())).isInstanceOf(ApiError.class);
    }
}
