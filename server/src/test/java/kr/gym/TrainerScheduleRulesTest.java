package kr.gym;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class TrainerScheduleRulesTest {
    Map<String,Object> day(int weekday,boolean off) {return new HashMap<>(Map.of("weekday",weekday,"off",off,"startsAt","09:00","endsAt","18:00","durationMinutes",60,"breakEnabled",false,"breakStartsAt","12:00","breakEndsAt","13:00"));}
    Map<String,Object> body() {var days=new ArrayList<Map<String,Object>>();for(int d=1;d<=7;d++)days.add(day(d,d>=6));return Map.of("days",days);}
    @Test void thirtyMinuteAndHourLessonsExcludeBreaksAndDaysOff() {
        var hourly=new TrainerScheduleService.Day(1,false,540,1080,60,720,780);
        assertThat(TrainerScheduleService.intervals(hourly)).hasSize(8).allMatch(range->range[1]<=720||range[0]>=780);
        assertThat(TrainerScheduleService.intervals(new TrainerScheduleService.Day(1,false,540,1080,30,720,780))).hasSize(16);
        assertThat(TrainerScheduleService.intervals(new TrainerScheduleService.Day(7,true,540,1080,60,null,null))).isEmpty();
    }
    @Test void lessonNeverCrossesBreakAndRestartsAtBreakEnd() {
        var slots=TrainerScheduleService.intervals(new TrainerScheduleService.Day(1,false,540,900,60,690,750));
        assertThat(slots).hasSize(4);assertThat(slots.get(2)).containsExactly(750,810);
        assertThat(slots).allMatch(range->range[1]<=690||range[0]>=750);
    }
    @Test void multipleBreaksExcludeEveryOverlappingLesson() {
        var day=new TrainerScheduleService.Day(1,false,540,1080,30,List.of(new TrainerScheduleService.Break(720,780),new TrainerScheduleService.Break(900,930)));
        assertThat(TrainerScheduleService.intervals(day)).hasSize(15).allMatch(range->(range[1]<=720||range[0]>=780)&&(range[1]<=900||range[0]>=930));
    }
    @SuppressWarnings("unchecked") @Test void overlappingBreaksAreRejectedAndUnsortedBreaksAreNormalized() {
        var body=body();var first=((List<Map<String,Object>>)body.get("days")).getFirst();
        first.put("breaks",List.of(Map.of("startsAt","15:00","endsAt","15:30"),Map.of("startsAt","12:00","endsAt","13:00")));
        assertThat(TrainerScheduleService.parse(body).getFirst().breaks().getFirst().start()).isEqualTo(720);
        first.put("breaks",List.of(Map.of("startsAt","12:00","endsAt","13:00"),Map.of("startsAt","12:30","endsAt","13:30")));
        assertThatThrownBy(()->TrainerScheduleService.parse(body)).isInstanceOf(ApiError.class);
    }
    @SuppressWarnings("unchecked") @Test void invalidDaysDurationsAndBreaksAreRejected() {
        var body=body();var days=(List<Map<String,Object>>)body.get("days");
        assertThat(TrainerScheduleService.parse(body)).hasSize(7);
        days.getFirst().put("durationMinutes",45);assertThatThrownBy(()->TrainerScheduleService.parse(body)).isInstanceOf(ApiError.class);
        days.getFirst().put("durationMinutes",30);days.getFirst().put("breakEnabled",true);days.getFirst().put("breakEndsAt","19:00");assertThatThrownBy(()->TrainerScheduleService.parse(body)).isInstanceOf(ApiError.class);
        days.getFirst().put("breakEnabled",false);days.getFirst().put("endsAt","08:00");assertThatThrownBy(()->TrainerScheduleService.parse(body)).isInstanceOf(ApiError.class);
        days.getFirst().put("endsAt","24:00");assertThat(TrainerScheduleService.parse(body).getFirst().end()).isEqualTo(1440);
        days.getFirst().put("startsAt","09:15");assertThatThrownBy(()->TrainerScheduleService.parse(body)).isInstanceOf(ApiError.class);
        days.getFirst().put("startsAt","09:00");days.getLast().put("weekday",1);assertThatThrownBy(()->TrainerScheduleService.parse(body)).isInstanceOf(ApiError.class);
    }
}
