// [목적] AuthFlowTest.java 파일: 인증과 회원 관리 흐름을 검증하는 테스트입니다. 세부 조건은 각 테스트의 입력과 기대 결과를 함께 읽어 확인합니다.
package kr.gym;

import tools.jackson.databind.*;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

@SpringBootTest(properties={"gym.bootstrap=false"})
@AutoConfigureMockMvc
class AuthFlowTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired SecurityTools crypto;
    @Autowired ObjectMapper json;
    String phone,secret,password="TestOnly!Password123"; String operatorId;
    @BeforeEach void operatorFixture() {
        // [처리 흐름] 동시 요청은 별도 스레드에서 커밋하므로 tools/test-server.ps1의 폐기용 DB에서만 실행합니다.
        String database=db.queryForObject("SELECT current_database()",String.class);
        if(database==null || !database.matches("gym_test_[0-9a-f]{32}"))throw new IllegalStateException("Run tools/test-server.ps1: authentication tests require a disposable database.");
        createOperatorFixture(true);
    }
    void createOperatorFixture(boolean enrollMfa) {
        phone="010"+String.format("%08d",new java.security.SecureRandom().nextInt(100000000));
        secret=Base64.getEncoder().encodeToString(UUID.randomUUID().toString().getBytes());
        operatorId=db.queryForObject("INSERT INTO gym.accounts(phone_lookup_hmac,phone_ciphertext,display_name_ciphertext,pii_key_ref,password_hash,status) VALUES(?,?,?,'local-dev',?,'ACTIVE') RETURNING id",Long.class,
            crypto.fingerprint("phone:"+phone),crypto.encrypt(phone),crypto.encrypt("TEST 운영자"),crypto.hashPassword(password)).toString();
        db.update("INSERT INTO gym.account_roles(account_id,role,granted_by) VALUES(?::bigint,'OPERATOR',?::bigint)",operatorId,operatorId);
        if (enrollMfa) db.update("INSERT INTO gym.mfa_enrollments(account_id,secret_ciphertext,key_ref,confirmed_at) VALUES(?::bigint,?,'local-dev',now())",operatorId,crypto.encrypt(secret));
    }
    MvcResult postJson(String path,Map<String,Object> body,Cookie cookie,String key) throws Exception {
        var request=post("/api/v1"+path).with(csrf()).contentType("application/json").header("Idempotency-Key",key).content(json.writeValueAsBytes(body));
        if(cookie!=null) request.cookie(cookie);
        return mvc.perform(request).andReturn();
    }
    MvcResult postJson(String path,Map<String,Object> body,Cookie cookie) throws Exception { return postJson(path,body,cookie,UUID.randomUUID().toString()); }
    JsonNode data(MvcResult result) throws Exception { return json.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).path("data"); }
    Cookie session(MvcResult result) {
        String header=result.getResponse().getHeaders("Set-Cookie").stream().filter(h->h.startsWith("GYM_SESSION=")).findFirst().orElseThrow();
        return new Cookie("GYM_SESSION",header.split(";",2)[0].substring("GYM_SESSION=".length()));
    }
    Cookie operator() throws Exception {
        var login=postJson("/auth/login",Map.of("phone",phone,"password",password),null);
        assertThat(login.getResponse().getStatus()).isEqualTo(200);
        assertThat(data(login).path("mfaRequired").asBoolean()).isFalse();
        return session(login);
    }
    JsonNode register(Cookie admin,String memberPhone) throws Exception {
        var result=postJson("/admin/members",Map.of("name","TEST 회원","phone",memberPhone,"age14Verified",true),admin);
        assertThat(result.getResponse().getStatus()).isEqualTo(201); return data(result);
    }
    JsonNode approve(Cookie admin,JsonNode member) throws Exception {
        var result=postJson("/admin/accounts/"+member.path("accountId").asText()+"/status",Map.of("status","ACTIVE","reason","시험 승인","expectedVersion",member.path("version").asInt()),admin);
        assertThat(result.getResponse().getStatus()).isEqualTo(200);return data(result);
    }
    JsonNode code(Cookie admin,JsonNode member) throws Exception {
        var result=postJson("/admin/accounts/"+member.path("accountId").asText()+"/codes",Map.of("purpose","ACTIVATE","identityVerified",true,"reason","시험 본인확인"),admin);
        assertThat(result.getResponse().getStatus()).isEqualTo(200);return data(result);
    }
    @Test void pendingRegistrationCanBeRejected() throws Exception {
        Cookie admin=operator();
        String memberPhone="010"+String.format("%08d",new Random().nextInt(100000000));
        var member=register(admin,memberPhone);
        String accountId=member.path("accountId").asText();
        String path="/admin/accounts/"+accountId+"/status";
        var decision=postJson(path,Map.of("status","REJECTED","expectedVersion",member.path("version").asInt()),admin);
        assertThat(decision.getResponse().getStatus()).isEqualTo(200);
        var items=data(mvc.perform(get("/api/v1/admin/members").cookie(admin)).andReturn()).path("items");
        var saved=items.valueStream().filter(item->accountId.equals(item.path("accountId").asText())).findFirst().orElseThrow();
        assertThat(saved.path("status").asText()).isEqualTo("REJECTED");
        assertThat(saved.path("accountStatus").asText()).isEqualTo("REJECTED");
        var staleApproval=postJson(path,Map.of("status","ACTIVE","expectedVersion",member.path("version").asInt()),admin);
        assertThat(staleApproval.getResponse().getStatus()).isEqualTo(409);
    }
    // [목적] 실제 DB를 사용해 회원 가입·승인·닉네임·이용권 등록·본인 조회와 기간 중복 거부를 검증합니다.
    @Test void facilityMembershipRegistrationAndOwnership() throws Exception {
        Cookie admin=operator();
        String memberPhone="010"+String.format("%08d",new Random().nextInt(100000000));
        var loginBody=Map.<String,Object>of("phone",memberPhone,"password",password);
        assertThat(postJson("/auth/register",loginBody,null).getResponse().getStatus()).isEqualTo(201);
        var items=data(mvc.perform(get("/api/v1/admin/members").cookie(admin)).andReturn()).path("items");
        JsonNode member=null;
        for(var item:items) if(item.path("phone").asText().equals(memberPhone)) member=item;
        assertThat(member).isNotNull();
        String accountId=member.path("accountId").asText();
        var dates=Map.<String,Object>of("startsOn","2026-12-01","expiresOn","2026-12-31");
        String path="/admin/accounts/"+accountId+"/membership";
        assertThat(postJson(path,dates,admin).getResponse().getStatus()).isEqualTo(409);
        approve(admin,member);
        Cookie user=session(postJson("/auth/login",loginBody,null));
        assertThat(postJson("/me/nickname",Map.of("nickname","이용권검증회원"),user).getResponse().getStatus()).isEqualTo(200);
        assertThat(data(mvc.perform(get("/api/v1/me/membership").cookie(user)).andReturn()).path("registered").asBoolean()).isFalse();
        assertThat(postJson(path,dates,user).getResponse().getStatus()).isEqualTo(403);
        assertThat(postJson(path,dates,null).getResponse().getStatus()).isEqualTo(401);
        assertThat(postJson(path,Map.of("startsOn","2026-12-31","expiresOn","2026-12-01"),admin).getResponse().getStatus()).isEqualTo(422);
        String key=UUID.randomUUID().toString();
        var created=postJson(path,dates,admin,key);
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        assertThat(data(postJson(path,dates,admin,key))).isEqualTo(data(created));
        assertThat(postJson(path,dates,admin).getResponse().getStatus()).isEqualTo(409);
        var mine=mvc.perform(get("/api/v1/me/membership").param("accountId",operatorId).cookie(user)).andReturn();
        assertThat(mine.getResponse().getStatus()).isEqualTo(200);
        assertThat(data(mine).path("registered").asBoolean()).isTrue();
        assertThat(data(mine).path("startsOn").asText()).isEqualTo("2026-12-01");
        assertThat(data(mine).path("expiresOn").asText()).isEqualTo("2026-12-31");
        assertThat(data(mvc.perform(get("/api/v1/me/membership").cookie(admin)).andReturn()).path("registered").asBoolean()).isFalse();
        String otherPhone="010"+String.format("%08d",new Random().nextInt(100000000));
        var other=register(admin,otherPhone); approve(admin,other);
        var issued=code(admin,other);
        assertThat(postJson("/auth/code/consume",Map.of("challengeId",issued.path("challengeId").asText(),"code",issued.path("code").asText(),"newPassword",password),null).getResponse().getStatus()).isEqualTo(200);
        Cookie second=session(postJson("/auth/login",Map.of("phone",otherPhone,"password",password),null));
        assertThat(data(mvc.perform(get("/api/v1/me/membership").param("accountId",accountId).cookie(second)).andReturn()).path("registered").asBoolean()).isFalse();
    }
    // [목적] 가입부터 시설/PT 등록·담당 연결·시간 공개·예약/취소까지 같은 회원의 실제 API 흐름을 확인합니다.
    // [정의] 가상 회원/운영자와 날짜에 맞춘 슬롯만 사용하며 폐기용 DB 밖에서는 실행하지 않습니다.
    // [기능] 승인 전 차단, 본인 권한, 예약 시 확보/종료 후 차감 원칙, 취소 후 추가 예약을 대조합니다.
    @Test void selfRegistrationThroughMembershipAndBookingJourney() throws Exception {
        Cookie admin=operator();
        String memberPhone="010"+String.format("%08d",new java.security.SecureRandom().nextInt(100000000));
        var credentials=Map.<String,Object>of("phone",memberPhone,"password",password);
        var signup=postJson("/auth/register",credentials,null);
        assertThat(signup.getResponse().getStatus()).isEqualTo(201);
        assertThat(data(signup).path("approvalPending").asBoolean()).isTrue();
        var pendingLogin=postJson("/auth/login",credentials,null);
        assertThat(data(pendingLogin).path("approvalPending").asBoolean()).isTrue();
        assertThat(pendingLogin.getResponse().getHeaders("Set-Cookie")).noneMatch(h->h.startsWith("GYM_SESSION="));
        var found=data(mvc.perform(get("/api/v1/admin/members").param("q",memberPhone).cookie(admin)).andReturn()).path("items");
        assertThat(found.size()).isEqualTo(1);
        var member=found.get(0);String account=member.path("accountId").asText();
        var today=java.time.LocalDate.now(CheckinRules.SEOUL);
        var dates=Map.<String,Object>of("startsOn",today.toString(),"expiresOn",today.plusDays(30).toString());
        String membershipPath="/admin/accounts/"+account+"/membership";
        assertThat(postJson(membershipPath,dates,admin).getResponse().getStatus()).isEqualTo(409);
        approve(admin,member);
        var login=postJson("/auth/login",credentials,null);
        assertThat(login.getResponse().getStatus()).isEqualTo(200);Cookie user=session(login);
        assertThat(postJson("/me/nickname",Map.of("nickname","통합흐름회원"),user).getResponse().getStatus()).isEqualTo(200);
        assertThat(data(mvc.perform(get("/api/v1/me/membership").cookie(user)).andReturn()).path("registered").asBoolean()).isFalse();
        assertThat(postJson(membershipPath,dates,user).getResponse().getStatus()).isEqualTo(403);
        assertThat(postJson(membershipPath,dates,admin).getResponse().getStatus()).isEqualTo(201);
        var membership=data(mvc.perform(get("/api/v1/me/membership").cookie(user)).andReturn());
        assertThat(membership.path("registered").asBoolean()).isTrue();
        assertThat(membership.path("expiresOn").asText()).isEqualTo(today.plusDays(30).toString());

        // [처리 흐름] 별도 승인된 트레이너 계정, 운영시간, 담당 및 횟수를 실제 관리자 API로 준비합니다.
        var trainerAccount=register(admin,"010"+String.format("%08d",new java.security.SecureRandom().nextInt(100000000)));
        approve(admin,trainerAccount);
        var trainerCode=code(admin,trainerAccount);
        assertThat(postJson("/auth/code/consume",Map.of("challengeId",trainerCode.path("challengeId").asText(),"code",trainerCode.path("code").asText(),"newPassword",password),null).getResponse().getStatus()).isEqualTo(200);
        var trainerReply=postJson("/admin/pt/trainers",Map.of("accountId",trainerAccount.path("accountId").asText()),admin);
        assertThat(trainerReply.getResponse().getStatus()).isEqualTo(200);
        String trainer=data(trainerReply).path("trainerId").asText();
        var hours=new ArrayList<Map<String,Object>>();
        for(int day=1;day<=7;day++)hours.add(Map.of("weekday",day,"closed",false,"opensAt","00:00","closesAt","00:00","overnight",true));
        assertThat(postJson("/admin/facility-settings",Map.of("name","TEST 통합 시설","normalFrom",10,"crowdedFrom",20,"hours",hours),admin).getResponse().getStatus()).isEqualTo(200);
        var date=today.plusDays(2);String month=date.toString().substring(0,7);
        var noPt=data(mvc.perform(get("/api/v1/me/pt").param("month",month).cookie(user)).andReturn());
        assertThat(noPt.path("registered").asBoolean()).isFalse();
        var grant=Map.<String,Object>of("accountId",account,"trainerId",trainer,"credits",2);
        assertThat(postJson("/admin/pt/passes",grant,user).getResponse().getStatus()).isEqualTo(403);
        String grantKey=UUID.randomUUID().toString();
        var granted=postJson("/admin/pt/passes",grant,admin,grantKey);
        assertThat(granted.getResponse().getStatus()).isEqualTo(200);
        assertThat(data(postJson("/admin/pt/passes",grant,admin,grantKey))).isEqualTo(data(granted));
        var weekly=new ArrayList<Map<String,Object>>();
        for(int day=1;day<=7;day++)weekly.add(Map.of("weekday",day,"off",day!=date.getDayOfWeek().getValue(),"startsAt","11:00","endsAt","16:00","durationMinutes",60,"breaks",List.of(Map.of("startsAt","12:00","endsAt","13:00"),Map.of("startsAt","14:00","endsAt","15:00"))));
        assertThat(postJson("/admin/pt/schedule",Map.of("trainerId",trainer,"days",weekly),admin).getResponse().getStatus()).isEqualTo(200);
        var available=data(mvc.perform(get("/api/v1/me/pt").param("month",month).cookie(user)).andReturn());
        var slotIds=new ArrayList<String>();var slotTimes=new ArrayList<String>();
        for(var slot:available.path("slots"))if(slot.path("date").asText().equals(date.toString())){slotIds.add(slot.path("id").asText());slotTimes.add(slot.path("time").asText());}
        assertThat(slotTimes).containsExactly("11:00","13:00","15:00");
        assertThat(available.path("remaining").asInt()).isEqualTo(2);assertThat(available.path("held").asInt()).isZero();
        assertThat(slotIds.size()).isEqualTo(3);
        assertThat(available.path("trainerName").asText()).isEqualTo("TEST 회원");

        // [처리 흐름] 예약 두 건은 실제 차감 없이 확보하고, 기한 내 취소 후 다른 시간을 다시 예약합니다.
        String bookingKey=UUID.randomUUID().toString();
        var first=postJson("/me/bookings",Map.of("slotId",slotIds.get(0)),user,bookingKey);
        assertThat(first.getResponse().getStatus()).isEqualTo(200);
        var booking=data(first).path("booking");
        assertThat(data(postJson("/me/bookings",Map.of("slotId",slotIds.get(0)),user,bookingKey))).isEqualTo(data(first));
        assertThat(postJson("/me/bookings",Map.of("slotId",slotIds.get(1)),user).getResponse().getStatus()).isEqualTo(200);
        var full=data(mvc.perform(get("/api/v1/me/pt").param("month",month).cookie(user)).andReturn());
        assertThat(full.path("remaining").asInt()).isEqualTo(2);assertThat(full.path("held").asInt()).isEqualTo(2);
        assertThat(full.path("available").asInt()).isZero();assertThat(full.path("bookings").size()).isEqualTo(2);
        assertThat(postJson("/me/bookings",Map.of("slotId",slotIds.get(2)),user).getResponse().getStatus()).isEqualTo(409);
        var cancel=postJson("/me/bookings/"+booking.path("id").asText()+"/cancel",Map.of("version",booking.path("version").asInt()),user);
        assertThat(cancel.getResponse().getStatus()).isEqualTo(200);
        var released=data(mvc.perform(get("/api/v1/me/pt").param("month",month).cookie(user)).andReturn());
        assertThat(released.path("remaining").asInt()).isEqualTo(2);assertThat(released.path("held").asInt()).isEqualTo(1);
        assertThat(released.path("available").asInt()).isEqualTo(1);
        assertThat(postJson("/me/bookings",Map.of("slotId",slotIds.get(2)),user).getResponse().getStatus()).isEqualTo(200);
        var finalState=data(mvc.perform(get("/api/v1/me/pt").param("month",month).cookie(user)).andReturn());
        assertThat(finalState.path("remaining").asInt()).isEqualTo(2);assertThat(finalState.path("held").asInt()).isEqualTo(2);
        assertThat(finalState.path("available").asInt()).isZero();
    }
    // [목적] 휴회 신청·승인·계약 연장·예약 무차감 취소·회원 내역을 같은 API 흐름으로 확인합니다.
    // [정의] 폐기용 DB의 가상 회원과 실제 로그인 세션만 사용합니다.
    // [기능] 재전송 중복 처리, 거절 사유, 관리자 목록 정리 후 회원 이력/한도 보존까지 확인합니다.
    @Test void pauseApprovalToExtensionCancellationAndMemberHistoryJourney() throws Exception {
        Cookie admin=operator();String memberPhone="010"+String.format("%08d",new java.security.SecureRandom().nextInt(100000000));
        var member=register(admin,memberPhone);approve(admin,member);var issued=code(admin,member);
        assertThat(postJson("/auth/code/consume",Map.of("challengeId",issued.path("challengeId").asText(),"code",issued.path("code").asText(),"newPassword",password),null).getResponse().getStatus()).isEqualTo(200);
        Cookie user=session(postJson("/auth/login",Map.of("phone",memberPhone,"password",password),null));String account=member.path("accountId").asText();
        var today=java.time.LocalDate.now(CheckinRules.SEOUL);var date=today.plusDays(2);String month=date.toString().substring(0,7);
        String membershipPath="/admin/accounts/"+account+"/membership";
        var first=postJson(membershipPath,Map.of("startsOn",today.toString(),"expiresOn",today.plusDays(30).toString()),admin);
        assertThat(first.getResponse().getStatus()).isEqualTo(201);String pass=data(first).path("membershipId").asText();
        var renewal=postJson(membershipPath,Map.of("startsOn",today.plusDays(31).toString(),"expiresOn",today.plusDays(60).toString()),admin);
        assertThat(renewal.getResponse().getStatus()).isEqualTo(201);String next=data(renewal).path("membershipId").asText();
        var hours=new ArrayList<Map<String,Object>>();for(int day=1;day<=7;day++)hours.add(Map.of("weekday",day,"closed",false,"opensAt","00:00","closesAt","00:00","overnight",true));
        assertThat(postJson("/admin/facility-settings",Map.of("name","TEST 휴회 시설","normalFrom",10,"crowdedFrom",20,"hours",hours),admin).getResponse().getStatus()).isEqualTo(200);
        var trainerReply=postJson("/admin/pt/trainers",Map.of("accountId",operatorId),admin);assertThat(trainerReply.getResponse().getStatus()).isEqualTo(200);String trainer=data(trainerReply).path("trainerId").asText();
        assertThat(postJson("/admin/pt/passes",Map.of("accountId",account,"trainerId",trainer,"credits",2),admin).getResponse().getStatus()).isEqualTo(200);
        var slotIds=new ArrayList<String>();
        for(String time:List.of("11:00","13:00")) {
            var slot=postJson("/admin/pt/slots",Map.of("trainerId",trainer,"date",date.toString(),"time",time),admin);assertThat(slot.getResponse().getStatus()).isEqualTo(200);slotIds.add(data(slot).path("slotId").asText());
            assertThat(postJson("/me/bookings",Map.of("slotId",slotIds.getLast()),user).getResponse().getStatus()).isEqualTo(200);
        }
        // [처리 흐름] 대기 신청은 연장/취소하지 않고 승인 확정 시 함께 처리합니다.
        var request=Map.<String,Object>of("from",date.toString(),"until",date.plusDays(2).toString());String requestKey=UUID.randomUUID().toString();
        var submitted=postJson("/me/pauses",request,user,requestKey);assertThat(submitted.getResponse().getStatus()).isEqualTo(200);
        assertThat(data(postJson("/me/pauses",request,user,requestKey))).isEqualTo(data(submitted));String pause=data(submitted).path("id").asText();
        var pending=data(mvc.perform(get("/api/v1/me/pauses").cookie(user)).andReturn());assertThat(pending.path("requests").size()).isEqualTo(1);assertThat(pending.path("requests").get(0).path("days").asInt()).isEqualTo(3);
        assertThat(data(mvc.perform(get("/api/v1/me/membership").cookie(user)).andReturn()).path("expiresOn").asText()).isEqualTo(today.plusDays(30).toString());
        assertThat(data(mvc.perform(get("/api/v1/me/pt").param("month",month).cookie(user)).andReturn()).path("held").asInt()).isEqualTo(2);
        var decision=Map.<String,Object>of("version",1,"decision","APPROVE");String path="/admin/pauses/"+pause+"/decision";
        assertThat(postJson(path,decision,user).getResponse().getStatus()).isEqualTo(403);
        String approvalKey=UUID.randomUUID().toString();var approved=postJson(path,decision,admin,approvalKey);assertThat(approved.getResponse().getStatus()).isEqualTo(200);
        assertThat(data(approved).path("extendedDays").asInt()).isEqualTo(3);assertThat(data(approved).path("cancelledBookings").asInt()).isEqualTo(2);
        assertThat(data(postJson(path,decision,admin,approvalKey))).isEqualTo(data(approved));assertThat(postJson(path,decision,admin).getResponse().getStatus()).isEqualTo(409);
        var mine=data(mvc.perform(get("/api/v1/me/pauses").cookie(user)).andReturn());assertThat(mine.path("annualLimit").asInt()).isEqualTo(30);assertThat(mine.path("requests").get(0).path("status").asText()).isEqualTo("APPROVED");
        assertThat(data(mvc.perform(get("/api/v1/me/membership").cookie(user)).andReturn()).path("expiresOn").asText()).isEqualTo(today.plusDays(33).toString());
        assertThat(db.queryForObject("SELECT starts_on FROM gym.memberships WHERE id=?::bigint",java.sql.Date.class,next).toLocalDate()).isEqualTo(today.plusDays(34));
        assertThat(db.queryForObject("SELECT current_expires_on FROM gym.memberships WHERE id=?::bigint",java.sql.Date.class,next).toLocalDate()).isEqualTo(today.plusDays(63));
        var pt=data(mvc.perform(get("/api/v1/me/pt").param("month",month).cookie(user)).andReturn());assertThat(pt.path("remaining").asInt()).isEqualTo(2);assertThat(pt.path("held").asInt()).isZero();assertThat(pt.path("available").asInt()).isEqualTo(2);
        for(var booking:pt.path("bookings")){assertThat(booking.path("status").asText()).isEqualTo("cancelled");assertThat(booking.path("charged").asBoolean()).isFalse();}
        assertThat(postJson("/me/bookings",Map.of("slotId",slotIds.getFirst()),user).getResponse().getStatus()).isEqualTo(409);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.membership_adjustments WHERE pause_request_id=?::bigint",Integer.class,pause)).isEqualTo(2);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.notifications WHERE recipient_account_id=?::bigint AND type_code='PAUSE_RESULT'",Integer.class,account)).isEqualTo(1);
        // [처리 흐름] 거절은 기간을 늘리지 않으며 목록 정리 후에도 회원 내역과 기존 승인 한도는 남습니다.
        var rejection=postJson("/me/pauses",Map.of("from",date.plusDays(6).toString(),"until",date.plusDays(6).toString()),user);assertThat(rejection.getResponse().getStatus()).isEqualTo(200);String rejected=data(rejection).path("id").asText();
        assertThat(postJson("/admin/pauses/"+rejected+"/decision",Map.of("version",1,"decision","REJECT","reason","TEST 회원 확인 후 재신청"),admin).getResponse().getStatus()).isEqualTo(200);
        var history=data(mvc.perform(get("/api/v1/me/pauses").cookie(user)).andReturn());boolean reasonVisible=false;
        for(var item:history.path("requests"))if(item.path("id").asText().equals(rejected)){assertThat(item.path("status").asText()).isEqualTo("REJECTED");assertThat(item.path("reason").asText()).isEqualTo("TEST 회원 확인 후 재신청");reasonVisible=true;}
        assertThat(reasonVisible).isTrue();assertThat(history.path("usedDays").asInt()).isEqualTo(3);
        var cleanup=postJson("/admin/pauses/delete-processed",Map.of("targets",List.of(Map.of("id",pause,"version",2),Map.of("id",rejected,"version",2))),admin);assertThat(cleanup.getResponse().getStatus()).isEqualTo(200);
        assertThat(data(mvc.perform(get("/api/v1/admin/pauses").cookie(admin)).andReturn()).path("requests").size()).isZero();
        var preserved=data(mvc.perform(get("/api/v1/me/pauses").cookie(user)).andReturn());assertThat(preserved.path("requests").size()).isEqualTo(2);assertThat(preserved.path("usedDays").asInt()).isEqualTo(3);
        assertThat(data(mvc.perform(get("/api/v1/me/membership").cookie(user)).andReturn()).path("expiresOn").asText()).isEqualTo(today.plusDays(33).toString());
    }
    // [목적] 승인한 회원 상태와 계정 활성화 상태를 구분하여 실제 서버 버전과 함께 반환합니다.
    @Test void approvalResponsePreservesActivationRequirementAndServerVersion() throws Exception {
        Cookie admin=operator();var legacy=register(admin,"010"+String.format("%08d",new java.security.SecureRandom().nextInt(100000000)));
        var approved=approve(admin,legacy);String legacyId=legacy.path("accountId").asText();
        assertThat(approved.path("status").asText()).isEqualTo("ACTIVE");assertThat(approved.path("accountStatus").asText()).isEqualTo("PENDING");
        assertThat(approved.path("version").asInt()).isEqualTo(db.queryForObject("SELECT security_version FROM gym.accounts WHERE id=?::bigint",Integer.class,legacyId));
        assertThat(db.queryForObject("SELECT status FROM gym.accounts WHERE id=?::bigint",String.class,legacyId)).isEqualTo("PENDING");
        assertThat(db.queryForObject("SELECT status FROM gym.members WHERE account_id=?::bigint",String.class,legacyId)).isEqualTo("ACTIVE");
        String ownPhone="010"+String.format("%08d",new java.security.SecureRandom().nextInt(100000000));
        var credentials=Map.<String,Object>of("phone",ownPhone,"password",password);
        assertThat(postJson("/auth/register",credentials,null).getResponse().getStatus()).isEqualTo(201);
        var found=data(mvc.perform(get("/api/v1/admin/members").param("q",ownPhone).cookie(admin)).andReturn()).path("items");assertThat(found.size()).isEqualTo(1);
        var own=approve(admin,found.get(0));assertThat(own.path("status").asText()).isEqualTo("ACTIVE");assertThat(own.path("accountStatus").asText()).isEqualTo("ACTIVE");
        assertThat(postJson("/auth/login",credentials,null).getResponse().getStatus()).isEqualTo(200);
    }
    // [목적] PT 등록 결과를 받지 못한 뒤 같은 키로 확인하면 한 번만 충전하며, 확정 후 새 등록은 허용합니다.
    @Test void ptGrantReceiptReplayChargesOnlyOnceAndAllowsANewConfirmedIntent() throws Exception {
        Cookie admin=operator();var member=register(admin,"010"+String.format("%08d",new java.security.SecureRandom().nextInt(100000000)));approve(admin,member);var issued=code(admin,member);
        assertThat(postJson("/auth/code/consume",Map.of("challengeId",issued.path("challengeId").asText(),"code",issued.path("code").asText(),"newPassword",password),null).getResponse().getStatus()).isEqualTo(200);
        var trainer=postJson("/admin/pt/trainers",Map.of("accountId",operatorId),admin);assertThat(trainer.getResponse().getStatus()).isEqualTo(200);
        String account=member.path("accountId").asText(),key=UUID.randomUUID().toString();var body=Map.<String,Object>of("accountId",account,"trainerId",data(trainer).path("trainerId").asText(),"credits",7);
        var first=postJson("/admin/pt/passes",body,admin,key);assertThat(first.getResponse().getStatus()).isEqualTo(200);
        var replay=postJson("/admin/pt/passes",body,admin,key);assertThat(replay.getResponse().getStatus()).isEqualTo(200);assertThat(data(replay)).isEqualTo(data(first));
        Long memberId=db.queryForObject("SELECT id FROM gym.members WHERE account_id=?::bigint",Long.class,account);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.pt_passes WHERE member_id=?",Integer.class,memberId)).isEqualTo(1);
        assertThat(db.queryForObject("SELECT sum(balance) FROM gym.pt_passes WHERE member_id=?",Integer.class,memberId)).isEqualTo(7);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.pt_credit_entries WHERE member_id=? AND kind='GRANT'",Integer.class,memberId)).isEqualTo(1);
        var different=new HashMap<String,Object>(body);different.put("credits",8);assertThat(postJson("/admin/pt/passes",different,admin,key).getResponse().getStatus()).isEqualTo(409);
        assertThat(postJson("/admin/pt/passes",body,admin).getResponse().getStatus()).isEqualTo(200);
        assertThat(db.queryForObject("SELECT sum(balance) FROM gym.pt_passes WHERE member_id=?",Integer.class,memberId)).isEqualTo(14);
    }
    @Test void selfRegistrationApprovalAndNickname() throws Exception {
        String memberPhone="010"+String.format("%08d",new Random().nextInt(100000000));
        var body=Map.<String,Object>of("phone",memberPhone,"password",password);
        var registration=postJson("/auth/register",body,null);
        assertThat(registration.getResponse().getStatus()).isEqualTo(201);
        assertThat(data(registration).path("approvalPending").asBoolean()).isTrue();
        assertThat(postJson("/auth/register",body,null).getResponse().getStatus()).isEqualTo(409);
        var pending=postJson("/auth/login",body,null);
        assertThat(data(pending).path("approvalPending").asBoolean()).isTrue();
        assertThat(pending.getResponse().getHeaders("Set-Cookie")).noneMatch(h->h.startsWith("GYM_SESSION="));
        assertThat(postJson("/me/nickname",Map.of("nickname","새회원"),null).getResponse().getStatus()).isEqualTo(401);
        Cookie admin=operator();
        var members=mvc.perform(get("/api/v1/admin/members").cookie(admin)).andReturn();
        JsonNode member=null;
        for(var item:data(members).path("items"))if(item.path("phone").asText().equals(memberPhone))member=item;
        assertThat(member).isNotNull();
        var approved=postJson("/admin/accounts/"+member.path("accountId").asText()+"/status",Map.of("status","ACTIVE","expectedVersion",member.path("version").asInt()),admin);
        assertThat(approved.getResponse().getStatus()).isEqualTo(200);
        Cookie login=session(postJson("/auth/login",body,null));
        var me=data(mvc.perform(get("/api/v1/me").cookie(login)).andReturn());
        assertThat(me.path("nicknameRequired").asBoolean()).isTrue();
        assertThat(postJson("/me/nickname",Map.of("nickname","a"),login).getResponse().getStatus()).isEqualTo(422);
        var saved=postJson("/me/nickname",Map.of("nickname","운동회원"),login);
        assertThat(saved.getResponse().getStatus()).isEqualTo(200);
        assertThat(data(saved).path("nicknameRequired").asBoolean()).isFalse();
        assertThat(data(saved).path("name").asText()).isEqualTo("운동회원");
        assertThat(postJson("/me/nickname",Map.of("nickname","다른이름"),login).getResponse().getStatus()).isEqualTo(409);
    }
    @Test void registrationActivationLoginMeAndLogout() throws Exception {
        Cookie admin=operator(); JsonNode member=register(admin,"010"+String.format("%08d",new Random().nextInt(100000000)));
        approve(admin,member); JsonNode issued=code(admin,member);
        var activation=postJson("/auth/code/consume",Map.of("challengeId",issued.path("challengeId").asText(),"code",issued.path("code").asText(),"newPassword",password),null);
        assertThat(activation.getResponse().getStatus()).isEqualTo(200);
        var replay=postJson("/auth/code/consume",Map.of("challengeId",issued.path("challengeId").asText(),"code",issued.path("code").asText(),"newPassword",password),null);
        assertThat(replay.getResponse().getStatus()).isEqualTo(422);
        var login=postJson("/auth/login",Map.of("phone",member.path("phone").asText(),"password",password),null);
        assertThat(login.getResponse().getStatus()).isEqualTo(200);Cookie user=session(login);
        var me=mvc.perform(get("/api/v1/me").cookie(user)).andReturn();
        assertThat(data(me).path("name").asText()).isEqualTo("TEST 회원");
        assertThat(mvc.perform(get("/api/v1/admin/members").cookie(user)).andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(postJson("/auth/logout",Map.of(),user).getResponse().getStatus()).isEqualTo(200);
        assertThat(mvc.perform(get("/api/v1/me").cookie(user)).andReturn().getResponse().getStatus()).isEqualTo(401);
    }
    @Test void mutationRequiresCsrfAndOperatorPasswordLogin() throws Exception {
        assertThat(mvc.perform(post("/api/v1/auth/login").contentType("application/json").content("{}")).andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(postJson("/admin/members",Map.of(),null).getResponse().getStatus()).isEqualTo(401);
        // 앱 계정에는 MFA 삭제 권한이 없다. 처음부터 MFA 없는 별도 시험 계정을 만든다.
        createOperatorFixture(false);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.mfa_enrollments WHERE account_id=?::bigint",Integer.class,operatorId)).isZero();
        Cookie admin=operator();
        assertThat(mvc.perform(get("/api/v1/admin/members").cookie(admin)).andReturn().getResponse().getStatus()).isEqualTo(200);
    }
    @Test void duplicatePhoneAndIdempotencyAreEnforced() throws Exception {
        Cookie admin=operator();String memberPhone="010"+String.format("%08d",new Random().nextInt(100000000)),key=UUID.randomUUID().toString();
        var body=Map.<String,Object>of("name","TEST 재전송","phone",memberPhone,"age14Verified",true);
        var first=postJson("/admin/members",body,admin,key);var retry=postJson("/admin/members",body,admin,key);
        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        assertThat(data(first)).isEqualTo(data(retry));
        assertThat(postJson("/admin/members",Map.of("name","TEST 변경","phone",memberPhone,"age14Verified",true),admin,key).getResponse().getStatus()).isEqualTo(409);
        assertThat(postJson("/admin/members",body,admin).getResponse().getStatus()).isEqualTo(409);
    }
    @Test void fiveWrongCodesArePersistedAndExpiredCodesFail() throws Exception {
        Cookie admin=operator();JsonNode member=register(admin,"010"+String.format("%08d",new Random().nextInt(100000000)));approve(admin,member);JsonNode issued=code(admin,member);
        for(int i=0;i<5;i++) assertThat(postJson("/auth/code/consume",Map.of("challengeId",issued.path("challengeId").asText(),"code","wrong","newPassword",password),null).getResponse().getStatus()).isEqualTo(422);
        assertThat(db.queryForObject("SELECT failed_attempts FROM gym.auth_codes WHERE id=?::bigint",Integer.class,issued.path("challengeId").asText())).isEqualTo(5);
        assertThat(postJson("/auth/code/consume",Map.of("challengeId",issued.path("challengeId").asText(),"code",issued.path("code").asText(),"newPassword",password),null).getResponse().getStatus()).isEqualTo(422);
        // Preserve the exact-lifetime check while moving the fixture into the past.
        db.update("UPDATE gym.auth_codes SET failed_attempts=0,revoked_at=null,issued_at=now()-interval '25 hours',expires_at=now()-interval '1 hour' WHERE id=?::bigint",issued.path("challengeId").asText());
        assertThat(postJson("/auth/code/consume",Map.of("challengeId",issued.path("challengeId").asText(),"code",issued.path("code").asText(),"newPassword",password),null).getResponse().getStatus()).isEqualTo(422);
    }
    @Test void loginFailureLimitAndDatabasePermissions() throws Exception {
        for(int i=0;i<5;i++) assertThat(postJson("/auth/login",Map.of("phone",phone,"password","wrongPassword"),null).getResponse().getStatus()).isEqualTo(401);
        assertThat(postJson("/auth/login",Map.of("phone",phone,"password",password),null).getResponse().getStatus()).isEqualTo(429);
        assertThat(db.queryForObject("SELECT rolsuper OR rolcreatedb OR rolcreaterole FROM pg_roles WHERE rolname=current_user",Boolean.class)).isFalse();
        assertThat(db.queryForObject("SELECT has_schema_privilege(current_user,'gym_private','USAGE')",Boolean.class)).isFalse();
        assertThat(db.queryForObject("SELECT has_table_privilege(current_user,'gym.audit_events','DELETE')",Boolean.class)).isFalse();
    }
    @Test void suspensionAndIdleExpiryRevokeAccess() throws Exception {
        Cookie admin=operator();JsonNode member=register(admin,"010"+String.format("%08d",new Random().nextInt(100000000)));JsonNode approved=approve(admin,member);JsonNode issued=code(admin,member);
        postJson("/auth/code/consume",Map.of("challengeId",issued.path("challengeId").asText(),"code",issued.path("code").asText(),"newPassword",password),null);
        Cookie user=session(postJson("/auth/login",Map.of("phone",member.path("phone").asText(),"password",password),null));
        int version=db.queryForObject("SELECT security_version FROM gym.accounts WHERE id=?::bigint",Integer.class,member.path("accountId").asText());
        assertThat(postJson("/admin/accounts/"+member.path("accountId").asText()+"/status",Map.of("status","SUSPENDED","reason","시험 정지","expectedVersion",version),admin).getResponse().getStatus()).isEqualTo(200);
        assertThat(mvc.perform(get("/api/v1/me").cookie(user)).andReturn().getResponse().getStatus()).isEqualTo(401);
        db.update("UPDATE gym.account_sessions SET created_at=now()-interval '2 hours',last_seen_at=now()-interval '1 hour',expires_at=now()+interval '10 hours' WHERE account_id=?::bigint",operatorId);
        assertThat(mvc.perform(get("/api/v1/me").cookie(admin)).andReturn().getResponse().getStatus()).isEqualTo(401);
    }
    @Test void concurrentRegistrationAndActivationOnlyCommitOnce() throws Exception {
        Cookie admin=operator();String memberPhone="010"+String.format("%08d",new Random().nextInt(100000000));
        var body=Map.<String,Object>of("name","TEST 동시 등록","phone",memberPhone,"age14Verified",true);
        try(var executor=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var barrier=new java.util.concurrent.CyclicBarrier(2);
            var first=executor.submit(()->{barrier.await();return postJson("/admin/members",body,admin);});
            var second=executor.submit(()->{barrier.await();return postJson("/admin/members",body,admin);});
            var a=first.get();var b=second.get();
            assertThat(List.of(a.getResponse().getStatus(),b.getResponse().getStatus())).containsExactlyInAnyOrder(201,409);
            JsonNode member=data(a.getResponse().getStatus()==201?a:b);approve(admin,member);JsonNode issued=code(admin,member);
            var activation=Map.<String,Object>of("challengeId",issued.path("challengeId").asText(),"code",issued.path("code").asText(),"newPassword",password);
            var x=executor.submit(()->{barrier.await();return postJson("/auth/code/consume",activation,null).getResponse().getStatus();});
            var y=executor.submit(()->{barrier.await();return postJson("/auth/code/consume",activation,null).getResponse().getStatus();});
            assertThat(List.of(x.get(),y.get())).containsExactlyInAnyOrder(200,422);
        }
    }
}


