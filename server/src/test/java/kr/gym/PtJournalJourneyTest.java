package kr.gym;

import jakarta.servlet.http.Cookie;
import tools.jackson.databind.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

// [목적] 종료 차감과 트레이너 일지 작성·회원 조회가 같은 수업으로 연결되는지 확인합니다.
// [정의] 폐기용 DB의 가상 예약과 제어 시계를 쓰며 실제 서버 시각이나 회원을 변경하지 않습니다.
@AutoConfigureMockMvc
class PtJournalJourneyTest extends BookingFlowTest {
    @Autowired MockMvc mvc; @Autowired ObjectMapper json;
    final String password="TestOnly!Password123";
    MvcResult postJson(String path,Map<String,Object> body,Cookie cookie,String key) throws Exception {
        return mvc.perform(post("/api/v1"+path).with(csrf()).cookie(cookie).header("Idempotency-Key",key).contentType("application/json").content(json.writeValueAsBytes(body))).andReturn();
    }
    JsonNode data(MvcResult result) throws Exception {return json.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).path("data");}
    Cookie login(String account,String role) throws Exception {
        String phone="010"+String.format("%08d",new java.security.SecureRandom().nextInt(100000000));
        db.update("UPDATE gym.accounts SET phone_lookup_hmac=?,phone_ciphertext=? WHERE id=?::bigint",crypto.fingerprint("phone:"+phone),crypto.encrypt(phone),account);
        db.update("INSERT INTO gym.account_roles(account_id,role,granted_by) VALUES(?::bigint,?,?::bigint) ON CONFLICT DO NOTHING",account,role,operator.id());
        var login=mvc.perform(post("/api/v1/auth/login").with(csrf()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType("application/json").content(json.writeValueAsBytes(Map.of("phone",phone,"password",password)))).andReturn();
        assertThat(login.getResponse().getStatus()).isEqualTo(200);
        String header=login.getResponse().getHeaders("Set-Cookie").stream().filter(h->h.startsWith("GYM_SESSION=")).findFirst().orElseThrow();
        return new Cookie("GYM_SESSION",header.split(";",2)[0].substring(12));
    }
    JsonNode getData(String path,Cookie cookie) throws Exception {
        var result=mvc.perform(get("/api/v1"+path).cookie(cookie)).andReturn();assertThat(result.getResponse().getStatus()).isEqualTo(200);return data(result);
    }
    // [기능] 차감·일지·수정 이력·알림의 중복 방지와 타인 계정의 접근 차단을 함께 확인합니다.
    @Test void endedLessonChargesOnceThenAuthorWritesAndMemberReadsJournal() throws Exception {
        String writerAccount=db.queryForObject("SELECT account_id FROM gym.trainers WHERE id=?::bigint",Long.class,trainer).toString();
        String anotherAccount=account("TEST 다른 트레이너");admin.trainer(operator,Map.of("accountId",anotherAccount));
        Cookie writer=login(writerAccount,"TRAINER"),another=login(anotherAccount,"TRAINER"),memberCookie=login(user.id(),"MEMBER"),otherCookie=login(other.id(),"MEMBER");
        Instant start=Instant.now().atZone(CheckinRules.SEOUL).withMinute(0).withSecond(0).withNano(0).minusHours(2).toInstant(),end=start.plusSeconds(3600);
        Long historicalSlot=db.queryForObject("INSERT INTO gym.trainer_slots(trainer_id,starts_at,ends_at,status,created_by) VALUES(?::bigint,?,?,'PUBLISHED',?::bigint) RETURNING id",Long.class,trainer,BookingService.ts(start),BookingService.ts(end),operator.id());
        // [처리 흐름] 이미 예약되어 1회 확보된 과거 수업을 합성 자료로 준비하고 종료 전/후 정산을 호출합니다.
        Long booking=db.queryForObject("INSERT INTO gym.pt_bookings(member_id,trainer_id,assignment_id,slot_id,pt_pass_id,starts_at,ends_at,status,charge_due_at,policy_version_id) SELECT p.member_id,?::bigint,a.id,?,p.id,?,?,'CONFIRMED',?,p.policy_version_id FROM gym.pt_passes p JOIN gym.trainer_assignments a ON a.member_id=p.member_id WHERE p.member_id=?::bigint RETURNING id",Long.class,trainer,historicalSlot,BookingService.ts(start),BookingService.ts(end),BookingService.ts(end),member);
        db.update("INSERT INTO gym.pt_holds(booking_id,member_id,pt_pass_id,status) SELECT id,member_id,pt_pass_id,'HELD' FROM gym.pt_bookings WHERE id=?",booking);
        db.update("UPDATE gym.pt_passes SET held_count=held_count+1 WHERE member_id=?::bigint",member);
        var beforeEnd=new BookingService(db,crypto,facility,Clock.fixed(end.minusSeconds(1),ZoneOffset.UTC));
        beforeEnd.settle(member);assertThat(balance()).isEqualTo(2);assertThat(held()).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.pt_credit_entries WHERE booking_id=? AND kind='CONSUME'",Integer.class,booking)).isZero();
        var afterEnd=new BookingService(db,crypto,facility,Clock.fixed(end.plusSeconds(1),ZoneOffset.UTC));
        afterEnd.settle(member);afterEnd.settle(member);
        assertThat(balance()).isEqualTo(1);assertThat(held()).isZero();
        assertThat(db.queryForObject("SELECT status FROM gym.pt_bookings WHERE id=?",String.class,booking)).isEqualTo("ENDED");
        assertThat(db.queryForObject("SELECT status FROM gym.pt_holds WHERE booking_id=?",String.class,booking)).isEqualTo("CONSUMED");
        assertThat(db.queryForObject("SELECT count(*) FROM gym.pt_credit_entries WHERE booking_id=? AND kind='CONSUME'",Integer.class,booking)).isEqualTo(1);
        var lessons=getData("/trainer/lessons",writer).path("lessons");assertThat(lessons.size()).isEqualTo(1);
        assertThat(lessons.get(0).path("id").asText()).isEqualTo(booking.toString());
        assertThat(lessons.get(0).path("editable").asBoolean()).isTrue();
        assertThat(getData("/trainer/lessons",another).path("lessons").size()).isZero();
        String path="/trainer/lessons/"+booking+"/journal";
        var body=Map.<String,Object>of("body","TEST 스쿼트 3세트 · 자세 교정","attended",true,"version",0);
        assertThat(postJson(path,body,another,UUID.randomUUID().toString()).getResponse().getStatus()).isEqualTo(404);
        assertThat(postJson(path,body,memberCookie,UUID.randomUUID().toString()).getResponse().getStatus()).isEqualTo(403);
        String key=UUID.randomUUID().toString();var saved=postJson(path,body,writer,key);
        assertThat(saved.getResponse().getStatus()).isEqualTo(200);assertThat(data(saved).path("version").asInt()).isEqualTo(1);
        assertThat(data(postJson(path,body,writer,key))).isEqualTo(data(saved));
        assertThat(postJson(path,body,writer,UUID.randomUUID().toString()).getResponse().getStatus()).isEqualTo(409);
        var updated=postJson(path,Map.of("body","TEST 수정: 스쿼트 4세트 · 자세 개선","attended",true,"version",1),writer,UUID.randomUUID().toString());
        assertThat(updated.getResponse().getStatus()).isEqualTo(200);assertThat(data(updated).path("version").asInt()).isEqualTo(2);
        String month=YearMonth.now(CheckinRules.SEOUL).toString();
        var mine=getData("/me/pt?month="+month,memberCookie);assertThat(mine.path("remaining").asInt()).isEqualTo(1);assertThat(mine.path("held").asInt()).isZero();
        var lesson=mine.path("bookings").get(0);assertThat(lesson.path("id").asText()).isEqualTo(booking.toString());
        assertThat(lesson.path("status").asText()).isEqualTo("completed");assertThat(lesson.path("charged").asBoolean()).isTrue();
        assertThat(lesson.path("journal").asText()).isEqualTo("TEST 수정: 스쿼트 4세트 · 자세 개선");
        assertThat(getData("/me/pt?month="+month,otherCookie).path("bookings").size()).isZero();
        assertThat(db.queryForObject("SELECT count(*) FROM gym.pt_journals WHERE booking_id=?",Integer.class,booking)).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.pt_journal_revisions WHERE journal_id=?::bigint",Integer.class,data(saved).path("journalId").asText())).isEqualTo(2);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notifications WHERE recipient_account_id=?::bigint AND type_code='JOURNAL'",Integer.class,user.id())).isEqualTo(1);
        assertThat(balance()).isEqualTo(1);assertThat(held()).isZero();
    }
}
