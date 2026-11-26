// [목적] 본인 알림 범위·읽음·중복 방지·수신 설정 보존과 충돌을 실제 DB에서 검증합니다.
package kr.gym;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;
@SpringBootTest(properties="gym.bootstrap=false")
@Transactional
class NotificationFlowTest {
 @Autowired NotificationService service;@Autowired SecurityTools crypto;@Autowired JdbcTemplate db;
 AuthService.Actor user,other;String member;
 String account(){return db.queryForObject("INSERT INTO gym.accounts(phone_lookup_hmac,phone_ciphertext,display_name_ciphertext,pii_key_ref,password_hash,status) VALUES(?,?,?,'test',?,'ACTIVE') RETURNING id",Long.class,crypto.fingerprint(UUID.randomUUID().toString()),crypto.encrypt("01000000000"),crypto.encrypt("TEST 알림"),crypto.hashPassword("TestOnly!Password123")).toString();}
 @BeforeEach void fixture(){user=new AuthService.Actor(account(),"1",List.of("MEMBER"));other=new AuthService.Actor(account(),"2",List.of("MEMBER"));member=db.queryForObject("INSERT INTO gym.members(account_id,status,approved_by,approved_at) VALUES(?::bigint,'ACTIVE',?::bigint,now()) RETURNING id",Long.class,user.id(),other.id()).toString();}
 @Test void dedupeAndOwnershipAndReadArePersistent(){service.member(member,"JOURNAL","test-event","TEST 일지 등록");service.member(member,"JOURNAL","test-event","TEST 일지 등록");var inbox=service.inbox(user,"");assertThat((List<?>)inbox.get("items")).hasSize(1);assertThat(inbox.get("unread")).isEqualTo(1L);assertThat((List<?>)service.inbox(other,"").get("items")).isEmpty();String id=((Map<?,?>)((List<?>)inbox.get("items")).getFirst()).get("id").toString();assertThatThrownBy(()->service.read(other,id)).isInstanceOf(ApiError.class);service.read(user,id);service.read(user,id);assertThat(service.inbox(user,"").get("unread")).isEqualTo(0L);}
 @Test void pushDisabledKeepsInboxAndStaleSettingsCannotOverwrite(){var settings=new LinkedHashMap<String,Boolean>();NotificationService.GROUPS.keySet().forEach(k->settings.put(k,false));service.savePreferences(user,Map.of("settings",settings,"version",0));assertThat(((Map<?,?>)service.preferences(user).get("settings")).get("journal")).isEqualTo(false);assertThatThrownBy(()->service.savePreferences(user,Map.of("settings",settings,"version",0))).isInstanceOf(ApiError.class);service.member(member,"JOURNAL","push-off-test","TEST 알림함 유지");assertThat((List<?>)service.inbox(user,"").get("items")).hasSize(1);}
 @Test void futureAndExpiredNotificationsAreHidden(){service.member(member,"JOURNAL","expiry-test","TEST");db.update("UPDATE gym.notifications SET visible_at=now()+interval '1 day',purge_after=now()+interval '90 days' WHERE recipient_account_id=?::bigint",user.id());assertThat((List<?>)service.inbox(user,"").get("items")).isEmpty();db.update("UPDATE gym.notifications SET visible_at=now()-interval '91 days',purge_after=now()-interval '1 day' WHERE recipient_account_id=?::bigint",user.id());assertThat((List<?>)service.inbox(user,"").get("items")).isEmpty();assertThat(service.inbox(user,"").get("unread")).isEqualTo(0L);}
}
