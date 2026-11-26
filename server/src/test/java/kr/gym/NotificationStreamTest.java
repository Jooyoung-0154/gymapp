// [목적] 실제 HTTP SSE·DB 트리거로 커밋/롤백·본인 범위·읽음 전파·세션 회수를 검증합니다.
package kr.gym;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties="gym.bootstrap=false")
class NotificationStreamTest {
 @LocalServerPort int port;
 @Autowired JdbcTemplate db;@Autowired SecurityTools crypto;@Autowired NotificationService notifications;
 @Autowired NotificationStreams streams;@Autowired TransactionTemplate tx;
 ExecutorService readers;
 HttpClient http;String account,member,token,session,otherToken,otherMember;
 final List<Channel> opened=new ArrayList<>();
 String[] fixture(){
  String a=db.queryForObject("INSERT INTO gym.accounts(phone_lookup_hmac,phone_ciphertext,display_name_ciphertext,pii_key_ref,password_hash,status) VALUES(?,?,?,'local-dev',?,'ACTIVE') RETURNING id",Long.class,crypto.fingerprint(UUID.randomUUID().toString()),crypto.encrypt("01000000000"),crypto.encrypt("TEST SSE"),crypto.hashPassword("TestOnly!Password123")).toString();
  db.update("INSERT INTO gym.account_roles(account_id,role,granted_by) VALUES(?::bigint,'MEMBER',?::bigint)",a,a);
  String m=db.queryForObject("INSERT INTO gym.members(account_id,status,approved_by,approved_at) VALUES(?::bigint,'ACTIVE',?::bigint,now()) RETURNING id",Long.class,a,a).toString();
  String t=crypto.randomToken();String s=db.queryForObject("INSERT INTO gym.account_sessions(account_id,token_hash,privilege,security_version,last_seen_at,expires_at) VALUES(?::bigint,?,'STANDARD',1,now(),now()+interval '30 days') RETURNING id",Long.class,a,crypto.fingerprint("session:"+t)).toString();
  return new String[]{a,m,t,s};
 }
 @BeforeEach void setup(){
  assertThat(db.queryForObject("SELECT current_database()",String.class)).matches("gym_test_[0-9a-f]{32}");
  readers=Executors.newVirtualThreadPerTaskExecutor();
  http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();var one=fixture();account=one[0];member=one[1];token=one[2];session=one[3];var two=fixture();otherToken=two[2];otherMember=two[1];
 }
 @AfterEach void cleanup() throws Exception {for(var c:opened)c.close();http.shutdownNow();readers.shutdownNow();}
 URI uri(){return URI.create("http://127.0.0.1:"+port+"/api/v1/me/notifications/stream");}
 final class Channel implements AutoCloseable {
  final InputStream input;final BufferedReader reader;
  Channel(InputStream input){this.input=input;reader=new BufferedReader(new InputStreamReader(input,StandardCharsets.UTF_8));}
  String next() throws IOException {String event="";for(String line;(line=reader.readLine())!=null;){if(line.startsWith("event:"))event=line.substring(6).trim();if(line.isEmpty()&&!event.isEmpty())return event;}return "closed";}
  Future<String> waiting(){return readers.submit(this::next);}
  public void close() throws IOException {input.close();}
 }
 Channel connect(String cookie) throws Exception {
  var response=http.send(HttpRequest.newBuilder(uri()).header("Cookie","GYM_SESSION="+cookie).header("Accept","text/event-stream").build(),HttpResponse.BodyHandlers.ofInputStream());
  assertThat(response.statusCode()).isEqualTo(200);assertThat(response.headers().firstValue("content-type").orElse("")).startsWith("text/event-stream");
  var channel=new Channel(response.body());opened.add(channel);assertThat(channel.waiting().get(3,TimeUnit.SECONDS)).isEqualTo("connected");return channel;
 }
 @Test void unauthenticatedConnectionIsRejected() throws Exception {
  var response=http.send(HttpRequest.newBuilder(uri()).build(),HttpResponse.BodyHandlers.ofString());assertThat(response.statusCode()).isEqualTo(401);
 }
 @Test void committedChangesAndReadReachOnlyRecipientAndReconnectCanLoadUnread() throws Exception {
  var one=connect(token);var two=connect(otherToken);var first=one.waiting();var unrelated=two.waiting();
  tx.executeWithoutResult(status->{notifications.member(member,"JOURNAL","sse-commit-"+member,"TEST");assertThatThrownBy(()->first.get(250,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);});
  assertThat(first.get(3,TimeUnit.SECONDS)).isEqualTo("changed");assertThatThrownBy(()->unrelated.get(250,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
  String id=db.queryForObject("SELECT id FROM gym.notifications WHERE recipient_account_id=?::bigint",Long.class,account).toString();var read=one.waiting();notifications.read(new AuthService.Actor(account,session,List.of("MEMBER")),id);assertThat(read.get(3,TimeUnit.SECONDS)).isEqualTo("changed");
  one.close();notifications.member(member,"JOURNAL","sse-offline-"+member,"TEST offline");connect(token);
  assertThat(notifications.inbox(new AuthService.Actor(account,session,List.of("MEMBER")),"").get("unread")).isEqualTo(1L);
  notifications.member(otherMember,"JOURNAL","sse-other-"+otherMember,"TEST");assertThat(unrelated.get(3,TimeUnit.SECONDS)).isEqualTo("changed");
 }
 // [기능] 시설 만료 예정 계획 → 시점 도래 물질화 → 실제 HTTP SSE 신호까지 연결해 검증합니다.
 @Test void generatedExpiryNotificationIsDeliveredOverExistingSseConnection() throws Exception {
  var policies=db.queryForList("SELECT id FROM gym.policy_versions ORDER BY id LIMIT 1",Long.class);
  Long policy=policies.isEmpty()?db.queryForObject("INSERT INTO gym.policy_versions(version_name,effective_from,requirements_version,values_snapshot,changed_by,reason) VALUES(?,now(),'test','{}',?::bigint,'TEST SSE expiry') RETURNING id",Long.class,UUID.randomUUID().toString(),account):policies.getFirst();
  var today=java.time.LocalDate.now(CheckinRules.SEOUL);var expiry=today.plusDays(8);
  Long pass=db.queryForObject("INSERT INTO gym.memberships(member_id,original_starts_on,original_expires_on,starts_on,current_expires_on,status,registered_by,policy_version_id) VALUES(?::bigint,?::date,?::date,?::date,?::date,'REGISTERED',?::bigint,?) RETURNING id",Long.class,member,today.toString(),expiry.toString(),today.toString(),expiry.toString(),account,policy);
  var channel=connect(token);var arriving=channel.waiting();var due=expiry.minusDays(7).atTime(9,0).atZone(CheckinRules.SEOUL).toInstant();
  var scheduler=new ScheduledNotifications(db,crypto,tx,java.time.Clock.fixed(due,java.time.ZoneOffset.UTC),java.time.Instant.now());
  assertThat(scheduler.run()).isGreaterThanOrEqualTo(1);assertThat(arriving.get(3,TimeUnit.SECONDS)).isEqualTo("changed");
  assertThat(db.queryForObject("SELECT count(*) FROM gym.notifications n JOIN gym.notification_jobs j ON j.id=n.job_id WHERE j.membership_id=? AND n.type_code='FACILITY_EXPIRY'",Integer.class,pass)).isEqualTo(1);
 }
 @Test void rollbackDoesNotPublishAndRevokedSessionIsDisconnected() throws Exception {
  var one=connect(token);var pending=one.waiting();
  tx.executeWithoutResult(status->{notifications.member(member,"JOURNAL","sse-rollback-"+member,"TEST");status.setRollbackOnly();});
  assertThatThrownBy(()->pending.get(300,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
  db.update("UPDATE gym.account_sessions SET revoked_at=now() WHERE id=?::bigint",session);streams.heartbeat();
  assertThat(pending.get(3,TimeUnit.SECONDS)).isEqualTo("auth-expired");
  assertThat(db.queryForObject("SELECT count(*) FROM gym.notifications WHERE recipient_account_id=?::bigint",Long.class,account)).isZero();
 }
}
