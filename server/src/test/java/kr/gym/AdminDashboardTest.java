package kr.gym;

import jakarta.servlet.http.Cookie;
import tools.jackson.databind.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.*;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

// [목적] 운영 현황의 실제 권한·합계·경계·목록 제한을 합성 자료가 있는 폐기용 DB에서 확인합니다.
@SpringBootTest(properties={"gym.bootstrap=false"})
@AutoConfigureMockMvc
@Transactional
class AdminDashboardTest {
 @Autowired MockMvc mvc;@Autowired JdbcTemplate db;@Autowired SecurityTools crypto;@Autowired ObjectMapper json;@Autowired AuthService auth;
 record Person(String account,Long member,String phone){}
 final String password="TestOnly!Password123";Person operator;Cookie admin;AuthService.Actor actor;LocalDate today;Long policy;
 Person account(String name,String role,String status){
  String phone="010"+String.format("%08d",new java.security.SecureRandom().nextInt(100000000));
  Long account=db.queryForObject("INSERT INTO gym.accounts(phone_lookup_hmac,phone_ciphertext,display_name_ciphertext,pii_key_ref,password_hash,status) VALUES(?,?,?,'local-dev',?,?) RETURNING id",Long.class,crypto.fingerprint("phone:"+phone),crypto.encrypt(phone),crypto.encrypt(name),crypto.hashPassword(password),status);
  db.update("INSERT INTO gym.account_roles(account_id,role,granted_by) VALUES(?,?,?)",account,role,account);
  Long member=role.equals("MEMBER")?db.queryForObject("INSERT INTO gym.members(account_id,status,approved_by,approved_at) VALUES(?,?,CASE WHEN ?='ACTIVE' THEN ?::bigint END,CASE WHEN ?='ACTIVE' THEN now() END) RETURNING id",Long.class,account,status,status,operator.account(),status):null;
  return new Person(account.toString(),member,phone);
 }
 Cookie login(Person person) throws Exception {
  var result=mvc.perform(post("/api/v1/auth/login").with(csrf()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType("application/json").content(json.writeValueAsBytes(Map.of("phone",person.phone(),"password",password)))).andReturn();
  assertThat(result.getResponse().getStatus()).isEqualTo(200);
  String header=result.getResponse().getHeaders("Set-Cookie").stream().filter(h->h.startsWith("GYM_SESSION=")).findFirst().orElseThrow();return new Cookie("GYM_SESSION",header.split(";",2)[0].substring(12));
 }
 @BeforeEach void fixture() throws Exception {
  assertThat(db.queryForObject("SELECT current_database()",String.class)).matches("gym_test_[0-9a-f]{32}");today=LocalDate.now(CheckinRules.SEOUL);operator=account("TEST 운영자","OPERATOR","ACTIVE");admin=login(operator);actor=auth.authenticate(admin.getValue());
  policy=db.queryForObject("INSERT INTO gym.policy_versions(version_name,effective_from,requirements_version,values_snapshot,changed_by,reason) VALUES(?,now(),'TEST','{}',?::bigint,'TEST') RETURNING id",Long.class,UUID.randomUUID().toString(),operator.account());
 }
 JsonNode dashboard() throws Exception {
  var result=mvc.perform(get("/api/v1/admin/dashboard").cookie(admin)).andReturn();assertThat(result.getResponse().getStatus()).isEqualTo(200);return json.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).path("data");
 }
 Long pass(Person person,LocalDate start,LocalDate end){
  return db.queryForObject("INSERT INTO gym.memberships(member_id,original_starts_on,original_expires_on,starts_on,current_expires_on,status,registered_by,policy_version_id) VALUES(?,?::date,?::date,?::date,?::date,'REGISTERED',?::bigint,?) RETURNING id",Long.class,person.member(),start.toString(),end.toString(),start.toString(),end.toString(),operator.account(),policy);
 }
 Long credits(Person person,int remaining,int held){return db.queryForObject("INSERT INTO gym.pt_passes(member_id,balance,held_count,status,registered_by,policy_version_id) VALUES(?,?,?,'REGISTERED',?::bigint,?) RETURNING id",Long.class,person.member(),remaining,held,operator.account(),policy);}
 List<String> ids(JsonNode list){var values=new ArrayList<String>();for(var item:list)values.add(item.path("accountId").asText());return values;}
 @Test void onlyActiveOperatorsCanReadAndAnEmptyDashboardContainsNoExamples() throws Exception {
  assertThat(mvc.perform(get("/api/v1/admin/dashboard")).andReturn().getResponse().getStatus()).isEqualTo(401);
  Person member=account("TEST 회원","MEMBER","ACTIVE"),trainer=account("TEST 트레이너","TRAINER","ACTIVE");
  for(Person denied:List.of(member,trainer))assertThat(mvc.perform(get("/api/v1/admin/dashboard").cookie(login(denied))).andReturn().getResponse().getStatus()).isEqualTo(403);
  assertThatThrownBy(()->auth.adminDashboard(new AuthService.Actor(member.account(),"1",List.of("MEMBER")))).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.status).isEqualTo(403));
  var result=dashboard();for(var count:result.path("counts"))assertThat(count.asLong()).isZero();
  assertThat(result.path("expiringMembers").size()).isZero();assertThat(result.path("lowPtMembers").size()).isZero();assertThat(result.path("lessons").size()).isZero();
  assertThat(result.toString()).doesNotContain("password","Ciphertext","token","journal");
  db.update("UPDATE gym.accounts SET status='SUSPENDED' WHERE id=?::bigint",operator.account());
  assertThat(mvc.perform(get("/api/v1/admin/dashboard").cookie(admin)).andReturn().getResponse().getStatus()).isEqualTo(401);
 }
 @Test void expiryChainsCreditTotalsAndBoundedPreviewsUseActualMembers() throws Exception {
  var expiring=new ArrayList<Person>();for(int i=0;i<10;i++){var member=account("TEST 만료 "+i,"MEMBER","ACTIVE");pass(member,today.minusDays(30),today.plusDays(i%8));expiring.add(member);}
  var renewed=account("TEST 갱신됨","MEMBER","ACTIVE");pass(renewed,today.minusDays(30),today.plusDays(1));pass(renewed,today.plusDays(2),today.plusDays(3));pass(renewed,today.plusDays(4),today.plusDays(40));
  var gap=account("TEST 공백 계약","MEMBER","ACTIVE");pass(gap,today.minusDays(30),today.plusDays(1));pass(gap,today.plusDays(3),today.plusDays(40));
  var shortChain=account("TEST 짧은 연속 계약","MEMBER","ACTIVE");pass(shortChain,today.minusDays(30),today.plusDays(1));pass(shortChain,today.plusDays(2),today.plusDays(3));
  var future=account("TEST 미래만","MEMBER","ACTIVE");pass(future,today.plusDays(1),today.plusDays(5));
  var expired=account("TEST 지난 만료","MEMBER","ACTIVE");pass(expired,today.minusDays(30),today.minusDays(1));
  var outside=account("TEST 8일 후","MEMBER","ACTIVE");pass(outside,today.minusDays(30),today.plusDays(8));
  var suspended=account("TEST 정지","MEMBER","SUSPENDED");pass(suspended,today.minusDays(30),today.plusDays(1));credits(suspended,1,0);
  var withdrawn=account("TEST 탈퇴","MEMBER","WITHDRAWN");pass(withdrawn,today.minusDays(30),today.plusDays(1));credits(withdrawn,1,0);
  var low=new ArrayList<Person>();for(int i=0;i<10;i++){var member=account("TEST PT "+i,"MEMBER","ACTIVE");credits(member,i%4,0);low.add(member);}
  var combined=account("TEST 합산 3회","MEMBER","ACTIVE");credits(combined,1,1);credits(combined,2,1);
  var high=account("TEST 합산 4회","MEMBER","ACTIVE");credits(high,2,0);credits(high,2,0);
  var cancelled=account("TEST 취소 이용권","MEMBER","ACTIVE");Long removed=credits(cancelled,1,0);db.update("UPDATE gym.pt_passes SET status='CANCELLED' WHERE id=?",removed);
  var before=db.queryForObject("SELECT count(*) FROM gym.membership_adjustments",Long.class);
  var result=dashboard();assertThat(result.path("counts").path("expiring").asInt()).isEqualTo(12);assertThat(result.path("counts").path("lowPt").asInt()).isEqualTo(11);
  assertThat(result.path("expiringMembers").size()).isEqualTo(8);assertThat(result.path("lowPtMembers").size()).isEqualTo(8);
  assertThat(ids(result.path("expiringMembers"))).contains(gap.account(),shortChain.account()).doesNotContain(renewed.account(),future.account(),expired.account(),outside.account(),suspended.account(),withdrawn.account());
  for(var item:result.path("expiringMembers"))if(item.path("accountId").asText().equals(shortChain.account()))assertThat(item.path("expiresOn").asText()).isEqualTo(today.plusDays(3).toString());
  assertThat(ids(result.path("lowPtMembers"))).doesNotContain(high.account(),cancelled.account(),suspended.account(),withdrawn.account());
  // 합계가 3회이고 2회가 확보된 회원을 별도 결과에서 직접 확인합니다(미리보기 순서가 뒤일 수 있음).
  for(var person:low)db.update("UPDATE gym.pt_passes SET status='CANCELLED' WHERE member_id=?",person.member());
  var only=dashboard().path("lowPtMembers");assertThat(only.size()).isEqualTo(1);assertThat(only.get(0).path("remaining").asInt()).isEqualTo(3);assertThat(only.get(0).path("held").asInt()).isEqualTo(2);assertThat(only.get(0).path("available").asInt()).isEqualTo(1);
  assertThat(db.queryForObject("SELECT count(*) FROM gym.membership_adjustments",Long.class)).isEqualTo(before);
 }
 @Test void koreanDatesDeduplicateAttendanceAndExcludeCancelledOrOtherDayLessons() throws Exception {
  var member=account("TEST 오늘 회원","MEMBER","ACTIVE");Long pass=pass(member,today.minusDays(30),today.plusDays(30));Long pt=credits(member,20,0);
  for(int hour:List.of(8,10)){
   Instant at=today.atTime(hour,0).atZone(CheckinRules.SEOUL).toInstant();Long window=db.queryForObject("INSERT INTO gym.occupancy_windows(member_id,starts_at,ends_at,status) VALUES(?,?,?,'VALID') RETURNING id",Long.class,member.member(),Timestamp.from(at),Timestamp.from(at.plusSeconds(7200)));
   db.update("INSERT INTO gym.visits(member_id,occupancy_window_id,checked_in_at,attendance_date,admission_kind,membership_id,reward_eligible,status,source,recorded_by,reason) VALUES(?,?,?,?::date,'FACILITY',?,true,'VALID','MANUAL',?::bigint,'TEST')",member.member(),window,Timestamp.from(at),today.toString(),pass,operator.account());
  }
  account("TEST 가입 대기","MEMBER","PENDING");account("TEST 거절","MEMBER","REJECTED");
  auth.requestPause(new AuthService.Actor(member.account(),"1",List.of("MEMBER")),Map.of("from",today.plusDays(2).toString(),"until",today.plusDays(3).toString()));
  Person writer=account("TEST 수업 트레이너","TRAINER","ACTIVE");Long trainer=db.queryForObject("INSERT INTO gym.trainers(account_id,status) VALUES(?::bigint,'ACTIVE') RETURNING id",Long.class,writer.account());
  Long assignment=db.queryForObject("INSERT INTO gym.trainer_assignments(member_id,trainer_id,effective_from,changed_by,reason) VALUES(?,?,now()-interval '3 days',?::bigint,'TEST') RETURNING id",Long.class,member.member(),trainer,operator.account());
  var times=new ArrayList<Instant>();for(int hour=0;hour<10;hour++)times.add(today.atTime(hour,0).atZone(CheckinRules.SEOUL).toInstant());times.add(today.minusDays(1).atTime(23,0).atZone(CheckinRules.SEOUL).toInstant());times.add(today.plusDays(1).atStartOfDay(CheckinRules.SEOUL).toInstant());
  for(var at:times){Long slot=db.queryForObject("INSERT INTO gym.trainer_slots(trainer_id,starts_at,ends_at,status,created_by) VALUES(?,?,?,'PUBLISHED',?::bigint) RETURNING id",Long.class,trainer,Timestamp.from(at),Timestamp.from(at.plusSeconds(3600)),operator.account());db.update("INSERT INTO gym.pt_bookings(member_id,trainer_id,assignment_id,slot_id,pt_pass_id,starts_at,ends_at,status,charge_due_at,policy_version_id) VALUES(?,?,?,?,?,?,?,'CONFIRMED',?,?)",member.member(),trainer,assignment,slot,pt,Timestamp.from(at),Timestamp.from(at.plusSeconds(3600)),Timestamp.from(at.plusSeconds(3600)),policy);}
  Instant cancelledAt=today.atTime(15,0).atZone(CheckinRules.SEOUL).toInstant();Long cancelledSlot=db.queryForObject("INSERT INTO gym.trainer_slots(trainer_id,starts_at,ends_at,status,created_by) VALUES(?,?,?,'PUBLISHED',?::bigint) RETURNING id",Long.class,trainer,Timestamp.from(cancelledAt),Timestamp.from(cancelledAt.plusSeconds(3600)),operator.account());
  db.update("INSERT INTO gym.pt_bookings(member_id,trainer_id,assignment_id,slot_id,pt_pass_id,starts_at,ends_at,status,charge_due_at,policy_version_id,cancelled_at,cancellation_kind) VALUES(?,?,?,?,?,?,?,'CANCELLED',?,?,now(),'ON_TIME')",member.member(),trainer,assignment,cancelledSlot,pt,Timestamp.from(cancelledAt),Timestamp.from(cancelledAt.plusSeconds(3600)),Timestamp.from(cancelledAt.plusSeconds(3600)),policy);
  var result=dashboard();assertThat(result.path("today").asText()).isEqualTo(today.toString());assertThat(result.path("counts").path("attendance").asInt()).isEqualTo(1);assertThat(result.path("counts").path("approvals").asInt()).isEqualTo(1);assertThat(result.path("counts").path("pauses").asInt()).isEqualTo(1);assertThat(result.path("counts").path("lessons").asInt()).isEqualTo(10);assertThat(result.path("lessons").size()).isEqualTo(8);
  for(var lesson:result.path("lessons"))assertThat(Instant.parse(lesson.path("startsAt").asText()).atZone(CheckinRules.SEOUL).toLocalDate()).isEqualTo(today);
  assertThat(db.queryForObject("SELECT count(*) FROM gym.pt_bookings WHERE status='ENDED'",Integer.class)).isZero();assertThat(db.queryForObject("SELECT count(*) FROM gym.pt_credit_entries WHERE kind='CONSUME'",Integer.class)).isZero();
 }
}
