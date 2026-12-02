package kr.gym;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
// 대상: NotificationJobs
// 1분마다 예정 알림 생성 작업을 실행합니다. 테스트·임시 환경에서는 별도 설정으로 끕니다.
@Component
@ConditionalOnProperty(name="gym.notifications.scheduling-enabled",havingValue="true",matchIfMissing=true)
class NotificationJobs {
    private final ScheduledNotifications notifications;
    NotificationJobs(ScheduledNotifications notifications){this.notifications=notifications;}
    // 대상: generate()
    // [처리 흐름] 스케줄 실행 실패는 로그로 남기고 다음 실행에서 미확정 작업을 다시 검사합니다.
    @Scheduled(fixedDelay=60000,initialDelay=15000)
    void generate(){try{notifications.run();}catch(RuntimeException failure){org.slf4j.LoggerFactory.getLogger(NotificationJobs.class).error("Scheduled notification scan failed ({})",failure.getClass().getSimpleName());}}
}
