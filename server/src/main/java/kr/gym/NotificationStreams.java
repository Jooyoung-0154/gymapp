package kr.gym;

import java.io.IOException;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import jakarta.annotation.*;
import org.postgresql.PGConnection;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

// 대상: NotificationStreams
// DB 커밋 신호를 로그인한 수신자의 SSE 연결에만 전달하고 끊긴 연결을 정리합니다.
@Service
class NotificationStreams {
    // 대상: db
    // [정의] 서버당 LISTEN 연결 하나를 사용합니다. 각 회원 연결에는 알림 본문 대신 변경 신호만 보냅니다.
    private final JdbcTemplate db;
    private final String url,user,password;
    private final ConcurrentHashMap<String,Client> clients=new ConcurrentHashMap<>();
    private final ExecutorService writers=Executors.newVirtualThreadPerTaskExecutor();
    private volatile boolean running=true,ready=false;
    private volatile Connection listening;
    private Thread listener;
    private static final class Client {
        final AuthService.Actor actor;final SseEmitter emitter=new SseEmitter(30*60*1000L);
        final AtomicBoolean sending=new AtomicBoolean(),changed=new AtomicBoolean();
        final String id=UUID.randomUUID().toString();
        Client(AuthService.Actor actor){this.actor=actor;}
    }
    NotificationStreams(JdbcTemplate db,@Value("${spring.datasource.url}") String url,@Value("${spring.datasource.username}") String user,@Value("${spring.datasource.password}") String password){this.db=db;this.url=url;this.user=user;this.password=password;}
    @PostConstruct void start(){listener=Thread.ofVirtual().name("notification-listen").start(this::listen);}
    // 대상: listen()
    // [처리 흐름] NOTIFY는 트랜잭션 커밋 이후 도착합니다. 롤백된 업무는 화면에 알리지 않습니다.
    private void listen(){
        while(running){
            try(Connection connection=DriverManager.getConnection(url,user,password)){
                listening=connection;
                try(var statement=connection.createStatement()){statement.execute("LISTEN gym_inbox_changed");}
                ready=true;
                var pg=connection.unwrap(PGConnection.class);
                while(running){var signals=pg.getNotifications(1000);if(signals!=null)for(var signal:signals)changed(signal.getParameter());}
            }catch(SQLException failure){
                ready=false;clients.values().forEach(this::close);
                if(running)try{Thread.sleep(2000);}catch(InterruptedException stopped){Thread.currentThread().interrupt();break;}
            }finally{ready=false;listening=null;}
        }
    }
    SseEmitter open(AuthService.Actor actor) throws IOException {
        if(!ready)throw new ApiError(503,"STREAM_UNAVAILABLE","실시간 알림 연결을 다시 시도하고 있어요.");
        var client=new Client(actor);
        synchronized(clients){
            if(clients.size()>=1000||clients.values().stream().filter(c->c.actor.id().equals(actor.id())).count()>=8)throw new ApiError(429,"STREAM_LIMIT","열린 알림 화면이 많아요. 다른 화면을 닫아 주세요.");
            clients.put(client.id,client);
        }
        client.emitter.onCompletion(()->clients.remove(client.id));
        client.emitter.onTimeout(()->close(client));
        client.emitter.onError(error->clients.remove(client.id));
        try{client.emitter.send(SseEmitter.event().name("connected").data("{}"));}
        catch(IOException failure){clients.remove(client.id);throw failure;}
        return client.emitter;
    }
    void changed(String account){clients.values().stream().filter(c->c.actor.id().equals(account)).forEach(c->send(c,true));}
    // 대상: heartbeat()
    // [기능] heartbeat는 목록 조회가 아닙니다. 연결 확인과 세션 재검사만 수행하고 만료된 연결은 종료합니다.
    @Scheduled(fixedDelayString="${gym.notifications.heartbeat-ms:15000}")
    void heartbeat(){clients.values().forEach(c->send(c,false));}
    private boolean valid(Client client){
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM gym.account_sessions s JOIN gym.accounts a ON a.id=s.account_id WHERE s.id=?::bigint AND s.account_id=?::bigint AND a.status='ACTIVE' AND s.revoked_at IS NULL AND s.security_version=a.security_version AND s.expires_at>now() AND s.last_seen_at>now()-CASE WHEN s.privilege='OPERATOR' THEN interval '30 minutes' ELSE interval '7 days' END)",Boolean.class,client.actor.sessionId(),client.actor.id()));
    }
    // 대상: send()
    // [처리 흐름] 느린 연결이 다른 회원 전송을 막지 않게 분리합니다. 연속 변경은 합치되 전송 중 새 변경은 다시 보냅니다.
    private void send(Client client,boolean change){
        if(change)client.changed.set(true);
        if(!clients.containsKey(client.id)||!client.sending.compareAndSet(false,true))return;
        writers.execute(()->{
            try{
                do{
                    boolean updated=client.changed.getAndSet(false);
                    if(!valid(client)){client.emitter.send(SseEmitter.event().name("auth-expired").data("{}"));close(client);return;}
                    if(updated)client.emitter.send(SseEmitter.event().name("changed").data("{}"));
                    else client.emitter.send(SseEmitter.event().comment("heartbeat"));
                }while(client.changed.get()&&clients.containsKey(client.id));
            }catch(IOException|IllegalStateException disconnected){clients.remove(client.id);}
            catch(RuntimeException unavailable){close(client);}
            finally{client.sending.set(false);if(client.changed.get()&&clients.containsKey(client.id))send(client,true);}
        });
    }
    private void close(Client client){clients.remove(client.id);client.emitter.complete();}
    @PreDestroy @org.springframework.context.event.EventListener(org.springframework.context.event.ContextClosedEvent.class)
    void stop(){if(!running)return;running=false;ready=false;clients.values().forEach(this::close);if(listener!=null)listener.interrupt();try{if(listening!=null)listening.close();}catch(SQLException ignored){}writers.shutdownNow();}
}
