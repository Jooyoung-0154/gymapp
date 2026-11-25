package kr.gym;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;

/** 실제 DB용 시험. fixture·원장·운영시간은 각 시험 끝에 롤백된다. */
@SpringBootTest(properties={"gym.bootstrap=false","gym.pt.scheduling-enabled=false","gym.streak.scheduling-enabled=false"})
@Transactional
class BookingFlowTest {
    @Autowired JdbcTemplate db; @Autowired SecurityTools crypto; @Autowired FacilityService facility;
    @Autowired PtAdminService admin; @Autowired AuthService auth;
    BookingService service; AuthService.Actor operator,user,other;
    String trainer,slot1,slot2,member; LocalDate date; Instant clock;
    String account(String name) {
        return db.queryForObject("INSERT INTO gym.accounts(phone_lookup_hmac,phone_ciphertext,display_name_ciphertext,pii_key_ref,password_hash,status) VALUES(?,?,?,'local-dev',?,'ACTIVE') RETURNING id",Long.class,crypto.fingerprint(UUID.randomUUID().toString()),crypto.encrypt("01000000000"),crypto.encrypt(name),crypto.hashPassword("TestOnly!Password123")).toString();
    }
    AuthService.Actor member(String name) {
        String account=account(name);
        db.update("INSERT INTO gym.members(account_id,status,approved_by,approved_at) VALUES(?::bigint,'ACTIVE',?::bigint,now())",account,operator.id());
        return new AuthService.Actor(account,"1",List.of("MEMBER"));
    }
    @BeforeEach void fixture() {
        operator=new AuthService.Actor(account("TEST PT 운영자"),"1",List.of("OPERATOR"));
        user=member("TEST PT 회원");other=member("TEST PT 다른 회원");
        member=db.queryForObject("SELECT id FROM gym.members WHERE account_id=?::bigint",Long.class,user.id()).toString();
        var hours=new ArrayList<Map<String,Object>>();for(int i=1;i<=7;i++)hours.add(Map.of("weekday",i,"closed",false,"opensAt","00:00","closesAt","00:00","overnight",true));
        facility.saveSettings(operator,Map.of("name","TEST PT 시설","normalFrom",10,"crowdedFrom",20,"hours",hours));
        trainer=admin.trainer(operator,Map.of("accountId",account("TEST PT 트레이너"))).data().get("trainerId").toString();
        LocalDate today=LocalDate.now(CheckinRules.SEOUL);date=today.plusDays(2);clock=Instant.now();service=new BookingService(db,crypto,facility,Clock.fixed(clock,ZoneOffset.UTC));
        admin.register(operator,Map.of("accountId",user.id(),"trainerId",trainer,"credits",2),UUID.randomUUID().toString());
        slot1=admin.publish(operator,Map.of("trainerId",trainer,"date",date.toString(),"time","11:00")).data().get("slotId").toString();
        slot2=admin.publish(operator,Map.of("trainerId",trainer,"date",date.toString(),"time","13:00")).data().get("slotId").toString();
    }
    @SuppressWarnings("unchecked") Map<String,Object> item(AuthService.Reply reply) { return (Map<String,Object>)reply.data().get("booking"); }
    Map<String,Object> create(String slot) { return item(service.create(user,Map.of("slotId",slot),UUID.randomUUID().toString())); }
    int held() { return db.queryForObject("SELECT held_count FROM gym.pt_passes WHERE member_id=?::bigint",Integer.class,member); }
    int balance() { return db.queryForObject("SELECT balance FROM gym.pt_passes WHERE member_id=?::bigint",Integer.class,member); }
    @Test void creditsCanBeRegisteredAndToppedUpWithoutDatesOrFacilityMembership() {
        admin.register(operator,Map.of("accountId",user.id(),"trainerId",trainer,"credits",3),UUID.randomUUID().toString());
        assertThat(db.queryForObject("SELECT count(*) FROM gym.pt_passes WHERE member_id=?::bigint AND starts_on IS NULL AND original_expires_on IS NULL AND current_expires_on IS NULL",Integer.class,member)).isEqualTo(2);
        assertThat(service.summary(user,YearMonth.from(date).toString())).containsEntry("registered",true).containsEntry("available",5).doesNotContainKey("expiresOn");
        var search=(List<?>)admin.searchPeople(operator,"member","TEST PT 회원").get("people");
        assertThat(search).hasSize(1);
        assertThat(((Number)((Map<?,?>)search.getFirst()).get("ptRemaining")).intValue()).isEqualTo(5);
        create(slot1);create(slot2);
        assertThat(service.summary(user,YearMonth.from(date).toString())).containsEntry("remaining",5).containsEntry("held",2).containsEntry("available",3);
    }
    @Test void weeklyTimetableSupportsHalfHourAndPreservesExistingBookingsOnDayOff() {
        create(slot1);
        var days=new ArrayList<Map<String,Object>>();
        for(int w=1;w<=7;w++)days.add(new HashMap<>(Map.of("weekday",w,"off",w!=date.getDayOfWeek().getValue(),"startsAt","11:00","endsAt","14:00","durationMinutes",30,"breakEnabled",true,"breakStartsAt","12:00","breakEndsAt","13:00")));
        var body=Map.<String,Object>of("trainerId",trainer,"days",days);
        admin.saveSchedule(operator,body);
        assertThat(db.queryForObject("SELECT status FROM gym.trainer_slots WHERE id=?::bigint",String.class,slot1)).isEqualTo("WITHDRAWN");
        assertThat(db.queryForObject("SELECT count(*) FROM gym.trainer_slots WHERE trainer_id=?::bigint AND status='PUBLISHED' AND starts_at>=? AND starts_at<?",Integer.class,trainer,BookingService.ts(date.atTime(12,0).atZone(CheckinRules.SEOUL).toInstant()),BookingService.ts(date.atTime(13,0).atZone(CheckinRules.SEOUL).toInstant()))).isZero();
        String halfSlot=db.queryForObject("SELECT id FROM gym.trainer_slots WHERE trainer_id=?::bigint AND starts_at=? AND status='PUBLISHED'",Long.class,trainer,BookingService.ts(date.atTime(13,0).atZone(CheckinRules.SEOUL).toInstant())).toString();
        var halfHour=create(halfSlot);
        assertThat(((Number)halfHour.get("durationMinutes")).intValue()).isEqualTo(30);
        Instant start=date.atTime(13,0).atZone(CheckinRules.SEOUL).toInstant();
        var justBeforeEnd=new BookingService(db,crypto,facility,Clock.fixed(start.plusSeconds(1799),ZoneOffset.UTC));
        justBeforeEnd.settle(member);assertThat(balance()).isEqualTo(1);assertThat(held()).isEqualTo(1);
        var ended=new BookingService(db,crypto,facility,Clock.fixed(start.plusSeconds(1800),ZoneOffset.UTC));
        ended.settle(member);assertThat(balance()).isZero();assertThat(held()).isZero();
        days.forEach(day->day.put("off",true));admin.saveSchedule(operator,body);
        assertThat(db.queryForObject("SELECT status FROM gym.pt_bookings WHERE id=?::bigint",String.class,halfHour.get("id"))).isEqualTo("ENDED");
        assertThat((List<?>)admin.schedule(operator,trainer).get("days")).hasSize(7);
        assertThatThrownBy(()->admin.saveSchedule(user,body)).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.status).isEqualTo(403));
    }
    @Test void cancelledPreservedBookingCannotBeRebookedOnNewDayOff() {
        var first=create(slot1);var days=new ArrayList<Map<String,Object>>();
        for(int w=1;w<=7;w++)days.add(Map.of("weekday",w,"off",true,"startsAt","09:00","endsAt","18:00","durationMinutes",60,"breakEnabled",false));
        admin.saveSchedule(operator,Map.of("trainerId",trainer,"days",days));
        assertThat(db.queryForObject("SELECT status FROM gym.pt_bookings WHERE id=?::bigint",String.class,first.get("id"))).isEqualTo("CONFIRMED");
        service.cancel(user,first.get("id").toString(),Map.of("version",1),UUID.randomUUID().toString());
        assertThatThrownBy(()->create(slot1)).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isIn("CLOSED_OR_PAUSED","SLOT_NOT_AVAILABLE"));
        assertThat(held()).isZero();assertThat(balance()).isEqualTo(2);
    }
    @Test void dateOverrideWithMultipleBreaksSurvivesWeeklySaveAndCanBeReset() {
        var days=new ArrayList<Map<String,Object>>();
        for(int w=1;w<=7;w++)days.add(Map.of("weekday",w,"off",false,"startsAt","11:00","endsAt","14:00","durationMinutes",60,"breaks",List.of()));
        var weekly=Map.<String,Object>of("trainerId",trainer,"days",days);admin.saveSchedule(operator,weekly);
        var special=Map.<String,Object>of("off",false,"startsAt","11:00","endsAt","14:00","durationMinutes",30,"breaks",List.of(Map.of("startsAt","11:30","endsAt","12:00"),Map.of("startsAt","12:30","endsAt","13:00")));
        var body=Map.<String,Object>of("trainerId",trainer,"date",date.toString(),"day",special);admin.saveScheduleDate(operator,body);
        var overrides=(List<?>)admin.scheduleDates(operator,trainer,YearMonth.from(date).toString()).get("overrides");assertThat(overrides).hasSize(1);
        var saved=(Map<?,?>)((Map<?,?>)overrides.getFirst()).get("day");assertThat((List<?>)saved.get("breaks")).hasSize(2);
        admin.saveSchedule(operator,weekly);
        Instant noon=date.atTime(12,0).atZone(CheckinRules.SEOUL).toInstant();
        String slot=db.queryForObject("SELECT id FROM gym.trainer_slots WHERE trainer_id=?::bigint AND starts_at=? AND status='PUBLISHED'",Long.class,trainer,BookingService.ts(noon)).toString();
        var booking=create(slot);assertThat(((Number)booking.get("durationMinutes")).intValue()).isEqualTo(30);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.trainer_slots WHERE trainer_id=?::bigint AND starts_at=? AND status='PUBLISHED'",Integer.class,trainer,BookingService.ts(noon.plusSeconds(1800)))).isZero();
        admin.saveScheduleDate(operator,Map.of("trainerId",trainer,"date",date.toString(),"reset",true));
        assertThat((List<?>)admin.scheduleDates(operator,trainer,YearMonth.from(date).toString()).get("overrides")).isEmpty();
        assertThat(db.queryForObject("SELECT status FROM gym.pt_bookings WHERE id=?::bigint",String.class,booking.get("id"))).isEqualTo("CONFIRMED");
        service.cancel(user,booking.get("id").toString(),Map.of("version",1),UUID.randomUUID().toString());
        String restored=db.queryForObject("SELECT id FROM gym.trainer_slots WHERE trainer_id=?::bigint AND starts_at=? AND status='PUBLISHED'",Long.class,trainer,BookingService.ts(noon)).toString();
        assertThat(((Number)create(restored).get("durationMinutes")).intValue()).isEqualTo(60);
    }
    @Test void pauseApprovalExtendsFacilityShiftsRenewalAndCancelsPtWithoutCharging() {
        var today=LocalDate.now(CheckinRules.SEOUL);String pass=auth.registerMembership(operator,user.id(),Map.of("startsOn",today.toString(),"expiresOn",today.plusDays(30).toString())).data().get("membershipId").toString();
        String renewal=auth.registerMembership(operator,user.id(),Map.of("startsOn",today.plusDays(31).toString(),"expiresOn",today.plusDays(60).toString())).data().get("membershipId").toString();
        create(slot1);create(slot2);
        var body=Map.<String,Object>of("from",date.toString(),"until",date.plusDays(2).toString());String key=UUID.randomUUID().toString();
        var result=auth.operation("account:"+user.id(),"/me/pauses",key,body,()->auth.requestPause(user,body));String pause=result.data().get("id").toString();
        assertThat(auth.pauses(user)).containsEntry("usedDays",3);
        var decision=Map.<String,Object>of("version",1,"decision","APPROVE");String approvalKey=UUID.randomUUID().toString();
        var approved=auth.operation("account:"+operator.id(),"/admin/pauses/"+pause+"/decision",approvalKey,decision,()->auth.decidePause(operator,pause,decision));
        var replay=auth.operation("account:"+operator.id(),"/admin/pauses/"+pause+"/decision",approvalKey,decision,()->auth.decidePause(operator,pause,decision));assertThat(replay.data()).isEqualTo(approved.data());
        assertThat(approved.data()).containsEntry("extendedDays",3).containsEntry("cancelledBookings",2);assertThat(held()).isZero();assertThat(balance()).isEqualTo(2);
        assertThat(db.queryForObject("SELECT current_expires_on FROM gym.memberships WHERE id=?::bigint",java.sql.Date.class,pass).toLocalDate()).isEqualTo(today.plusDays(33));
        assertThat(db.queryForObject("SELECT starts_on FROM gym.memberships WHERE id=?::bigint",java.sql.Date.class,renewal).toLocalDate()).isEqualTo(today.plusDays(34));
        assertThatThrownBy(()->create(slot1)).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isEqualTo("CLOSED_OR_PAUSED"));
        assertThatThrownBy(()->auth.decidePause(operator,pause,decision)).isInstanceOf(ApiError.class);
    }
    @Test void annualPauseLimitIncludesPendingAndCancellationReleasesTheQuota() {
        var today=LocalDate.now(CheckinRules.SEOUL);var first=today.plusYears(1).withDayOfYear(1);
        auth.registerMembership(operator,user.id(),Map.of("startsOn",today.toString(),"expiresOn",first.plusDays(90).toString()));
        var requested=auth.requestPause(user,Map.of("from",first.toString(),"until",first.plusDays(29).toString()));String id=requested.data().get("id").toString();
        assertThatThrownBy(()->auth.requestPause(user,Map.of("from",first.plusDays(30).toString(),"until",first.plusDays(30).toString()))).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isEqualTo("PAUSE_ANNUAL_LIMIT"));
        assertThatThrownBy(()->auth.cancelPause(other,id,Map.of("version",1))).isInstanceOf(ApiError.class);
        auth.cancelPause(user,id,Map.of("version",1));
        assertThat(auth.requestPause(user,Map.of("from",first.plusDays(30).toString(),"until",first.plusDays(30).toString())).status()).isEqualTo(200);
        assertThatThrownBy(()->auth.requestPause(user,Map.of("from",today.toString(),"until",today.toString()))).isInstanceOf(ApiError.class);
    }
    @Test void createHoldsAndIdempotentReplayDoesNotHoldAgain() {
        String key=UUID.randomUUID().toString();var body=Map.<String,Object>of("slotId",slot1);
        var first=auth.operation("account:"+user.id(),"/me/bookings",key,body,()->service.create(user,body,key));
        var again=auth.operation("account:"+user.id(),"/me/bookings",key,body,()->service.create(user,body,key));
        assertThat(first.data()).isEqualTo(again.data());assertThat(held()).isEqualTo(1);assertThat(balance()).isEqualTo(2);
    }
    @Test void consecutiveBookingsAndFailedChangeKeepOriginalAndHold() {
        var first=create(slot1);create(slot2);assertThat(held()).isEqualTo(2);
        assertThatThrownBy(()->service.move(user,first.get("id").toString(),Map.of("slotId",slot2,"version",1),UUID.randomUUID().toString())).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isEqualTo("SLOT_CONFLICT"));
        assertThat(db.queryForObject("SELECT slot_id FROM gym.pt_bookings WHERE id=?::bigint",Long.class,first.get("id"))).isEqualTo(Long.valueOf(slot1));assertThat(held()).isEqualTo(2);
    }
    @Test void successfulChangeUsesSameHoldAndOnTimeCancelReleasesIt() {
        var first=create(slot1);String id=first.get("id").toString();
        service.move(user,id,Map.of("slotId",slot2,"version",1),UUID.randomUUID().toString());assertThat(held()).isEqualTo(1);
        service.cancel(user,id,Map.of("version",2),UUID.randomUUID().toString());assertThat(held()).isZero();assertThat(balance()).isEqualTo(2);
    }
    @Test void lateCancellationChargesOnlyAfterOriginalEndAndOnlyOnce() {
        var first=create(slot1);Instant start=date.atTime(11,0).atZone(CheckinRules.SEOUL).toInstant();
        var late=new BookingService(db,crypto,facility,Clock.fixed(start.minusSeconds(60),ZoneOffset.UTC));
        late.cancel(user,first.get("id").toString(),Map.of("version",1),UUID.randomUUID().toString());assertThat(held()).isEqualTo(1);assertThat(balance()).isEqualTo(2);
        var ended=new BookingService(db,crypto,facility,Clock.fixed(start.plusSeconds(3600),ZoneOffset.UTC));
        ended.settle(member);ended.settle(member);assertThat(held()).isZero();assertThat(balance()).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM gym.pt_credit_entries WHERE booking_id=?::bigint AND kind='CONSUME'",Integer.class,first.get("id"))).isEqualTo(1);
    }
    @Test void otherMemberCannotReadOrCancelThisBooking() {
        var first=create(slot1);
        assertThatThrownBy(()->service.cancel(other,first.get("id").toString(),Map.of("version",1),UUID.randomUUID().toString())).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isEqualTo("BOOKING_NOT_FOUND"));
        assertThat((List<?>)service.summary(other,YearMonth.from(date).toString()).get("bookings")).isEmpty();
    }
    @Test void lastCreditAndOccupiedTrainerAreEnforcedForDifferentMembers() {
        db.update("UPDATE gym.pt_passes SET balance=1 WHERE member_id=?::bigint",member);create(slot1);
        assertThatThrownBy(()->create(slot2)).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isEqualTo("NO_PT_CREDIT"));
        var today=LocalDate.now(CheckinRules.SEOUL);
        admin.register(operator,Map.of("accountId",other.id(),"trainerId",trainer,"credits",1),UUID.randomUUID().toString());
        assertThatThrownBy(()->service.create(other,Map.of("slotId",slot1),UUID.randomUUID().toString())).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isEqualTo("SLOT_CONFLICT"));
    }
    @Test void legacyDatesDoNotLimitCreditsAndStaleVersionsAreRejected() {
        var first=create(slot1);
        assertThatThrownBy(()->service.move(user,first.get("id").toString(),Map.of("slotId",slot2,"version",0),UUID.randomUUID().toString())).isInstanceOfSatisfying(ApiError.class,e->assertThat(e.code).isEqualTo("BOOKING_CHANGED"));
        db.update("UPDATE gym.pt_passes SET starts_on=current_date-2,original_expires_on=current_date-1,current_expires_on=current_date-1 WHERE member_id=?::bigint",member);
        create(slot2);
        assertThat(held()).isEqualTo(2);
        assertThat(service.summary(user,YearMonth.from(date).toString())).containsEntry("registered",true).containsEntry("remaining",2);
    }
}
