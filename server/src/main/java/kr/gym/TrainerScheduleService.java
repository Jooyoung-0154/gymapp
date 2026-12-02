package kr.gym;

import java.time.*;
import java.util.*;
import tools.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 대상: TrainerScheduleService
// 주간 시간표와 날짜별 예외로 예약 가능한 30분·60분 수업을 생성합니다.
@Service
class TrainerScheduleService {
    private final JdbcTemplate db; private final FacilityService facility;
    TrainerScheduleService(JdbcTemplate db,FacilityService facility) {this.db=db;this.facility=facility;}
    private static final ObjectMapper JSON=new ObjectMapper();
    // 대상: Break
    // [정의] 시간은 자정부터 지난 분이며 end는 포함하지 않습니다. 24:00은 1440입니다.
    record Break(int start,int end) {}
    // 대상: Day
    // [정의] weekday는 월요일 1~일요일 7, duration은 한 수업의 30분·60분 단위입니다.
    record Day(int weekday,boolean off,int start,int end,int duration,List<Break> breaks) {
        Day(int weekday,boolean off,int start,int end,int duration,Integer bs,Integer be) {this(weekday,off,start,end,duration,bs==null?List.of():List.of(new Break(bs,be)));}
    }
    private Day fromRow(Map<String,Object> row,int weekday) {
        var breaks=new ArrayList<Break>();
        if(row.get("breaks")!=null)for(var item:JSON.readTree(row.get("breaks").toString()))breaks.add(new Break(item.path("start").asInt(),item.path("end").asInt()));
        return new Day(weekday,(Boolean)row.get("day_off"),((Number)row.get("start_minute")).intValue(),((Number)row.get("end_minute")).intValue(),((Number)row.get("duration_minutes")).intValue(),breaks);
    }
    private Map<String,Object> view(Day day) {
        var first=day.breaks().isEmpty()?null:day.breaks().getFirst();
        return Map.of("weekday",day.weekday(),"off",day.off(),"startsAt",time(day.start()),"endsAt",time(day.end()),"durationMinutes",day.duration(),"breaks",day.breaks().stream().map(b->Map.of("startsAt",time(b.start()),"endsAt",time(b.end()))).toList(),"breakEnabled",first!=null,"breakStartsAt",first==null?"12:00":time(first.start()),"breakEndsAt",first==null?"13:00":time(first.end()));
    }
    private String breakJson(Day day) {return "["+String.join(",",day.breaks().stream().map(b->"{\"start\":"+b.start()+",\"end\":"+b.end()+"}").toList())+"]";}

    private void operator(AuthService.Actor actor) {
        if(actor==null||!actor.roles().contains("OPERATOR"))throw new ApiError(403,"ACCESS_DENIED","운영자만 시간표를 설정할 수 있어요.");
    }
    private void trainer(String id,boolean lock) {
        if(db.queryForList("SELECT t.id FROM gym.trainers t JOIN gym.accounts a ON a.id=t.account_id WHERE t.id=?::bigint AND t.status='ACTIVE' AND a.status='ACTIVE'"+(lock?" FOR UPDATE OF t":""),AuthService.id(id)).isEmpty())throw ApiError.invalid("활성 트레이너를 선택해 주세요.");
    }
    // 대상: settings()
    // [기능] 저장된 요일 설정을 읽고 미설정 요일에는 저장 전 기본 입력안을 반환합니다.
    Map<String,Object> settings(AuthService.Actor actor,String id) {
        operator(actor);trainer(id,false);
        var rows=db.queryForList("SELECT * FROM gym.trainer_weekly_schedule WHERE trainer_id=?::bigint ORDER BY weekday",id);
        var days=new ArrayList<Map<String,Object>>();
        for(int weekday=1;weekday<=7;weekday++) {
            int w=weekday;var row=rows.stream().filter(r->((Number)r.get("weekday")).intValue()==w).findFirst().orElse(null);
            days.add(view(row==null?new Day(weekday,weekday>=6,540,1080,60,List.of()):fromRow(row,weekday)));
        }
        return Map.of("days",days,"saved",!rows.isEmpty());
    }
    AuthService.Reply save(AuthService.Actor actor,Map<String,Object> body) {
        operator(actor);String id=AuthService.id(AuthService.text(body,"trainerId",19));
        var days=parse(body);trainer(id,true);
        for(var day:days)db.update("INSERT INTO gym.trainer_weekly_schedule(trainer_id,weekday,day_off,start_minute,end_minute,duration_minutes,break_start_minute,break_end_minute,breaks,changed_by) VALUES(?::bigint,?,?,?,?,?,?,?,?::jsonb,?::bigint) ON CONFLICT(trainer_id,weekday) DO UPDATE SET day_off=EXCLUDED.day_off,start_minute=EXCLUDED.start_minute,end_minute=EXCLUDED.end_minute,duration_minutes=EXCLUDED.duration_minutes,break_start_minute=EXCLUDED.break_start_minute,break_end_minute=EXCLUDED.break_end_minute,breaks=EXCLUDED.breaks,changed_by=EXCLUDED.changed_by,updated_at=now()",id,day.weekday(),day.off(),day.start(),day.end(),day.duration(),day.breaks().isEmpty()?null:day.breaks().getFirst().start(),day.breaks().isEmpty()?null:day.breaks().getFirst().end(),breakJson(day),actor.id());
        int count=generate(id,actor.id(),days,Instant.now());
        return AuthService.Reply.ok(Map.of("published",count));
    }
    // 대상: parse()
    // [기능] 7개 요일의 중복과 누락, 수업 단위를 검사합니다.
    static List<Day> parse(Map<String,Object> body) {
        if(!(body.get("days") instanceof List<?> input)||input.size()!=7)throw ApiError.invalid("월요일부터 일요일까지 설정해 주세요.");
        var days=new ArrayList<Day>();var seen=new HashSet<Integer>();
        for(Object value:input) {
            if(!(value instanceof Map<?,?> row))throw ApiError.invalid("요일 설정을 확인해 주세요.");
            int weekday=integer(row.get("weekday")),duration=integer(row.get("durationMinutes"));
            if(weekday<1||weekday>7||!seen.add(weekday)||(duration!=30&&duration!=60)||!(row.get("off") instanceof Boolean))throw ApiError.invalid("요일과 수업 단위를 확인해 주세요.");
            days.add(parseDay(row,weekday));
        }
        return days;
    }
    // 대상: parseDay()
    // [기능] break time을 정렬하고 근무 범위와 시간 겹침을 검사합니다.
    private static Day parseDay(Map<?,?> row,int weekday) {
        int duration=integer(row.get("durationMinutes"));
        if((duration!=30&&duration!=60)||!(row.get("off") instanceof Boolean))throw ApiError.invalid("수업 단위와 휴무 여부를 확인해 주세요.");
        boolean off=Boolean.TRUE.equals(row.get("off"));
        int start=off?540:minute(row.get("startsAt"),false),end=off?1080:minute(row.get("endsAt"),true);
        var breaks=new ArrayList<Break>();
        if(!off) {
            if(end-start<duration)throw ApiError.invalid("종료 시간은 시작 시간보다 수업 단위 이상 늦어야 해요.");
            if(row.get("breaks") instanceof List<?> input) {
                if(input.size()>24)throw ApiError.invalid("break time은 하루 최대 24개까지 설정해 주세요.");
                for(var item:input) {
                    if(!(item instanceof Map<?,?> b))throw ApiError.invalid("break time을 확인해 주세요.");
                    breaks.add(new Break(minute(b.get("startsAt"),false),minute(b.get("endsAt"),true)));
                }
            } else if(row.containsKey("breaks"))throw ApiError.invalid("break time 목록을 확인해 주세요.");
            else if(Boolean.TRUE.equals(row.get("breakEnabled")))breaks.add(new Break(minute(row.get("breakStartsAt"),false),minute(row.get("breakEndsAt"),true)));
            breaks.sort(Comparator.comparingInt(Break::start));
            int previous=start;
            for(var b:breaks) {
                if(b.start()<start||b.end()>end||b.end()<=b.start()||b.start()<previous)throw ApiError.invalid("break time은 근무시간 안에서 서로 겹치지 않게 입력해 주세요.");
                previous=b.end();
            }
        }
        return new Day(weekday,off,start,end,duration,breaks);
    }
    private LocalDate date(String value) {
        try {var result=LocalDate.parse(value);var today=LocalDate.now(CheckinRules.SEOUL);if(result.isBefore(today)||!result.isBefore(YearMonth.from(today).plusMonths(2).atDay(1)))throw new IllegalArgumentException();return result;}
        catch(RuntimeException invalid){throw ApiError.invalid("오늘부터 다음 달까지의 날짜를 선택해 주세요.");}
    }
    Map<String,Object> dates(AuthService.Actor actor,String id,String month) {
        operator(actor);trainer(id,false);
        YearMonth selected;
        try {selected=YearMonth.parse(month);var current=YearMonth.now(CheckinRules.SEOUL);if(selected.isBefore(current)||selected.isAfter(current.plusMonths(1)))throw new IllegalArgumentException();}
        catch(RuntimeException invalid){throw ApiError.invalid("현재 달 또는 다음 달을 선택해 주세요.");}
        var rows=db.queryForList("SELECT * FROM gym.trainer_date_schedule WHERE trainer_id=?::bigint AND schedule_date>=?::date AND schedule_date<?::date ORDER BY schedule_date",id,selected.atDay(1).toString(),selected.plusMonths(1).atDay(1).toString());
        return Map.of("overrides",rows.stream().map(row->{var date=LocalDate.parse(row.get("schedule_date").toString());return Map.of("date",date.toString(),"day",view(fromRow(row,date.getDayOfWeek().getValue())));}).toList());
    }
    // 대상: saveDate()
    // [기능] 특정 날짜의 예외를 저장하거나 삭제하고 공개 시간대를 다시 계산합니다.
    AuthService.Reply saveDate(AuthService.Actor actor,Map<String,Object> body) {
        operator(actor);String id=AuthService.id(AuthService.text(body,"trainerId",19));var date=date(AuthService.text(body,"date",10));trainer(id,true);
        var weekly=db.queryForList("SELECT * FROM gym.trainer_weekly_schedule WHERE trainer_id=?::bigint ORDER BY weekday",id);
        if(weekly.size()!=7)throw new ApiError(409,"WEEKLY_SCHEDULE_REQUIRED","기본 시간표를 먼저 저장해 주세요.");
        if(Boolean.TRUE.equals(body.get("reset")))db.update("DELETE FROM gym.trainer_date_schedule WHERE trainer_id=?::bigint AND schedule_date=?::date",id,date.toString());
        else {
            if(!(body.get("day") instanceof Map<?,?> row))throw ApiError.invalid("날짜별 설정을 확인해 주세요.");
            var day=parseDay(row,date.getDayOfWeek().getValue());
            db.update("INSERT INTO gym.trainer_date_schedule(trainer_id,schedule_date,day_off,start_minute,end_minute,duration_minutes,breaks,changed_by) VALUES(?::bigint,?::date,?,?,?,?,?::jsonb,?::bigint) ON CONFLICT(trainer_id,schedule_date) DO UPDATE SET day_off=EXCLUDED.day_off,start_minute=EXCLUDED.start_minute,end_minute=EXCLUDED.end_minute,duration_minutes=EXCLUDED.duration_minutes,breaks=EXCLUDED.breaks,changed_by=EXCLUDED.changed_by,updated_at=now()",id,date.toString(),day.off(),day.start(),day.end(),day.duration(),breakJson(day),actor.id());
        }
        var days=weekly.stream().map(row->fromRow(row,((Number)row.get("weekday")).intValue())).toList();
        return AuthService.Reply.ok(Map.of("published",generate(id,actor.id(),days,Instant.now())));
    }
    private static int integer(Object value) {if(!(value instanceof Number n)||n.doubleValue()!=n.intValue())throw ApiError.invalid("시간표 숫자를 확인해 주세요.");return n.intValue();}
    private static int minute(Object value,boolean end) {
        if(!(value instanceof String text)||!text.matches("(?:[01][0-9]|2[0-3]):(?:00|30)|24:00"))throw ApiError.invalid("시간은 09:00처럼 00분·30분 단위로 입력해 주세요.");
        int result=Integer.parseInt(text.substring(0,2))*60+Integer.parseInt(text.substring(3));
        if(result==1440&&!end)throw ApiError.invalid("시작 시간은 24:00보다 빨라야 해요.");return result;
    }
    private static String time(int minute) {return String.format("%02d:%02d",minute/60,minute%60);}
    // 대상: intervals()
    // [기능] break time과 겹치는 수업을 건너뛰고 휴게 종료부터 다시 시간대를 만듭니다.
    static List<int[]> intervals(Day day) {
        var result=new ArrayList<int[]>();if(day.off())return result;
        int cursor=day.start();
        while(cursor+day.duration()<=day.end()) {
            int from=cursor,until=cursor+day.duration();var overlap=day.breaks().stream().filter(b->from<b.end()&&until>b.start()).findFirst();
            if(overlap.isPresent()) {cursor=overlap.get().end();continue;}
            result.add(new int[]{cursor,cursor+day.duration()});cursor+=day.duration();
        }
        return result;
    }
    // 대상: allows()
    // [기능] 예약 순간에 날짜 예외와 주간 설정을 재검사해 오래된 화면의 예약도 막습니다.
    boolean allows(String trainer,Instant start,Instant end) {
        var local=start.atZone(CheckinRules.SEOUL);
        var rows=db.queryForList("SELECT * FROM gym.trainer_date_schedule WHERE trainer_id=?::bigint AND schedule_date=?::date",trainer,local.toLocalDate().toString());
        if(rows.isEmpty())rows=db.queryForList("SELECT * FROM gym.trainer_weekly_schedule WHERE trainer_id=?::bigint AND weekday=?",trainer,local.getDayOfWeek().getValue());
        if(rows.isEmpty())return true;
        var day=fromRow(rows.getFirst(),local.getDayOfWeek().getValue());
        int minute=local.getHour()*60+local.getMinute();
        return intervals(day).stream().anyMatch(range->range[0]==minute&&Duration.between(start,end).toMinutes()==range[1]-range[0]);
    }
    // 대상: generate()
    // [기능] 예약 원본은 보존한 채 미래 슬롯의 공개 상태만 현재 시간표에 맞춥니다.
    private int generate(String id,String actor,List<Day> days,Instant now) {
        LocalDate today=now.atZone(CheckinRules.SEOUL).toLocalDate(),until=YearMonth.from(today).plusMonths(2).atDay(1);
        db.update("UPDATE gym.trainer_slots s SET status='WITHDRAWN' WHERE trainer_id=?::bigint AND starts_at>? AND starts_at<?",id,BookingService.ts(now),BookingService.ts(until.atStartOfDay(CheckinRules.SEOUL).toInstant()));
        var overrides=new HashMap<LocalDate,Day>();
        for(var row:db.queryForList("SELECT * FROM gym.trainer_date_schedule WHERE trainer_id=?::bigint AND schedule_date>=?::date AND schedule_date<?::date",id,today.toString(),until.toString())) {
            var date=LocalDate.parse(row.get("schedule_date").toString());overrides.put(date,fromRow(row,date.getDayOfWeek().getValue()));
        }
        int published=0;
        for(LocalDate date=today;date.isBefore(until);date=date.plusDays(1)) {
            int weekday=date.getDayOfWeek().getValue();var day=overrides.getOrDefault(date,days.stream().filter(d->d.weekday()==weekday).findFirst().orElseThrow());
            for(var range:intervals(day)) {
                Instant start=date.atStartOfDay(CheckinRules.SEOUL).plusMinutes(range[0]).toInstant(),end=date.atStartOfDay(CheckinRules.SEOUL).plusMinutes(range[1]).toInstant();
                if(!start.isAfter(now))continue;
                try {facility.requireOpen(start);facility.requireOpen(end.minusNanos(1));}catch(ApiError closed){continue;}
                db.update("INSERT INTO gym.trainer_slots(trainer_id,starts_at,ends_at,status,created_by) VALUES(?::bigint,?,?,'PUBLISHED',?::bigint) ON CONFLICT(trainer_id,starts_at,ends_at) DO UPDATE SET status='PUBLISHED'",id,BookingService.ts(start),BookingService.ts(end),actor);
                published++;
            }
        }
        return published;
    }
    // 대상: refreshAll()
    // [기능] 활성 트레이너의 저장된 시간표로 현재 달과 다음 달의 공개 시간을 갱신합니다.
    @Transactional public void refreshAll() {
        for(var row:db.queryForList("SELECT DISTINCT trainer_id FROM gym.trainer_weekly_schedule ORDER BY trainer_id")) {
            String id=row.get("trainer_id").toString();
            if(db.queryForList("SELECT t.id FROM gym.trainers t JOIN gym.accounts a ON a.id=t.account_id WHERE t.id=?::bigint AND t.status='ACTIVE' AND a.status='ACTIVE' FOR UPDATE OF t",id).isEmpty())continue;
            var rows=db.queryForList("SELECT * FROM gym.trainer_weekly_schedule WHERE trainer_id=?::bigint ORDER BY weekday",id);
            var days=rows.stream().map(r->fromRow(r,((Number)r.get("weekday")).intValue())).toList();
            generate(id,rows.getFirst().get("changed_by").toString(),days,Instant.now());
        }
    }
}
