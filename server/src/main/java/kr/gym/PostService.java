package kr.gym;
import java.util.*;
import java.net.URI;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;
// 대상: PostService
// 공지·운동팁의 초안·게시·제목 검색과 변경 이력을 관리합니다.
@Service
class PostService {
    // 대상: PAGE_SIZE
    // [정의] 한 페이지는 5건이며 다음 페이지 존재 여부를 확인하려고 1건 더 조회합니다.
    private static final int PAGE_SIZE=5;
    final JdbcTemplate db; final ObjectMapper json;
    PostService(JdbcTemplate db,ObjectMapper json){this.db=db;this.json=json;}
    void access(AuthService.Actor actor,boolean admin){if(actor==null||!actor.roles().stream().anyMatch(r->admin?r.equals("OPERATOR"):Set.of("MEMBER","TRAINER","OPERATOR").contains(r)))throw new ApiError(403,"ACCESS_DENIED","게시물을 이용할 권한이 없어요.");}
    // 대상: list()
    // [기능] 일반 조회는 게시 상태만 반환하며 검색 문자는 SQL 패턴이 아닌 제목 문자열로 비교합니다.
    Map<String,Object> list(AuthService.Actor actor,boolean admin,String q,String type,String before){
        access(actor,admin);if(q.length()>200||!Set.of("","NOTICE","TIP").contains(type))throw ApiError.invalid("검색 조건을 확인해 주세요.");
        boolean cursorPinned=true;long cursor=Long.MAX_VALUE;if(!before.isBlank()){if(!before.matches("[01]:[1-9][0-9]{0,18}"))throw ApiError.invalid("페이지 정보를 확인해 주세요.");cursorPinned=before.startsWith("1:");cursor=Long.parseLong(before.substring(2));}
        var rows=db.queryForList("SELECT * FROM gym.posts WHERE deleted_at IS NULL AND (? OR status='PUBLISHED') AND (?='' OR type=?) AND position(lower(?) in lower(title))>0 AND (pinned,id)<(?,?) ORDER BY pinned DESC,id DESC LIMIT ?",admin,type,type,q.strip(),cursorPinned,cursor,PAGE_SIZE+1);
        boolean more=rows.size()>PAGE_SIZE;var page=rows.stream().limit(PAGE_SIZE).map(this::view).toList();
        return Map.of("items",page,"nextCursor",more?(Boolean.TRUE.equals(page.getLast().get("pinned"))?"1:":"0:")+page.getLast().get("id"):"");
    }
    Map<String,Object> view(Map<String,Object> row){
        var result=new LinkedHashMap<String,Object>();for(String key:List.of("id","type","title","body","status","pinned","version"))result.put(key,key.equals("id")?row.get(key).toString():row.get(key));
        result.put("date",Objects.toString(row.get("published_at"),row.get("created_at").toString()).substring(0,10));
        result.put("videoLinks",db.queryForList("SELECT https_url FROM gym.post_video_links WHERE post_id=? ORDER BY id",String.class,row.get("id")));
        result.put("images",db.queryForList("SELECT id,position FROM gym.post_images WHERE post_id=? ORDER BY position",row.get("id")).stream().map(i->Map.of("id",i.get("id").toString(),"position",i.get("position"))).toList());
        return result;
    }
    Map<String,Object> detail(AuthService.Actor actor,boolean admin,String id){access(actor,admin);var rows=db.queryForList("SELECT * FROM gym.posts WHERE id=?::bigint AND deleted_at IS NULL AND (? OR status='PUBLISHED')",AuthService.id(id),admin);if(rows.isEmpty())throw new ApiError(404,"POST_NOT_FOUND","게시된 글을 찾을 수 없어요.");return view(rows.getFirst());}
    // 대상: save()
    // [처리 흐름] AuthService.operation의 트랜잭션 안에서 잠금·버전을 검사하고 이력을 저장합니다. 업무 거절 응답도 같은 명령키로 보존합니다.
    AuthService.Reply save(AuthService.Actor actor,String id,Map<String,Object> body){
        access(actor,true);
        if(id!=null&&body.containsKey("publication")){
            var row=locked(id,body);String action=AuthService.text(body,"publication",20);
            // [처리 흐름] 삭제 확인·현재 버전을 검증한 뒤 숨김·게시 해제·이력을 같은 트랜잭션으로 기록합니다.
            if(action.equals("DELETE")){
                if(!Boolean.TRUE.equals(body.get("confirmed")))throw ApiError.invalid("삭제할 공지사항을 확인해 주세요.");
                int version=((Number)row.get("version")).intValue()+1;
                var snapshot=new LinkedHashMap<String,Object>(view(row));snapshot.put("version",version);snapshot.put("status","UNPUBLISHED");snapshot.put("deleted",true);
                db.update("UPDATE gym.posts SET deleted_at=now(),status='UNPUBLISHED',version=version+1,updated_at=now() WHERE id=?::bigint",id);
                db.update("INSERT INTO gym.post_revisions(post_id,version,snapshot,editor_account_id) VALUES(?::bigint,?,?::jsonb,?::bigint)",id,version,json.writeValueAsString(snapshot),actor.id());
                return AuthService.Reply.ok(Map.of("id",id,"deleted",true));
            }
            if("NOTICE".equals(row.get("type")))throw ApiError.invalid("공지사항은 저장하면 바로 표시돼요. 내리려면 삭제해 주세요.");
            if(!Set.of("PUBLISH","UNPUBLISH").contains(action))throw ApiError.invalid("게시 동작을 확인해 주세요.");
            db.update("UPDATE gym.posts SET status=?,published_at=CASE WHEN ?='PUBLISH' THEN COALESCE(published_at,now()) ELSE published_at END,version=version+1,updated_at=now() WHERE id=?::bigint",action.equals("PUBLISH")?"PUBLISHED":"UNPUBLISHED",action,id);
        }else{
            String type=AuthService.text(body,"type",10),title=AuthService.text(body,"title",200).strip(),content=AuthService.text(body,"body",20000).strip();boolean pinned=Boolean.TRUE.equals(body.get("pinned"));
            if(!Set.of("NOTICE","TIP").contains(type)||(pinned&&!type.equals("NOTICE")))throw ApiError.invalid("공지만 상단 고정할 수 있어요.");
            if(!(body.get("videoLinks") instanceof List<?> links)||links.size()>5)throw ApiError.invalid("영상 링크는 5개까지 등록할 수 있어요.");
            var urls=new ArrayList<String>();for(Object item:links){if(!(item instanceof String url)||url.length()>2048)throw ApiError.invalid("영상 주소를 확인해 주세요.");try{var uri=URI.create(url);if(!"https".equalsIgnoreCase(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null)throw new IllegalArgumentException();}catch(IllegalArgumentException e){throw ApiError.invalid("영상은 HTTPS 주소로 입력해 주세요.");}urls.add(url);}
            // [정의] 공지사항은 별도 게시 상태를 선택하지 않고 저장 즉시 공개합니다.
            boolean publish=type.equals("NOTICE")||Boolean.TRUE.equals(body.get("publish"));
            if(id==null)id=db.queryForObject("INSERT INTO gym.posts(type,title,body,status,pinned,author_account_id,published_at) VALUES(?,?,?,?,?,?::bigint,CASE WHEN ? THEN now() ELSE NULL END) RETURNING id",Long.class,type,title,content,publish?"PUBLISHED":"DRAFT",pinned,actor.id(),publish).toString();
            else{locked(id,body);db.update("UPDATE gym.posts SET type=?,title=?,body=?,pinned=?,status=CASE WHEN ? THEN 'PUBLISHED' ELSE status END,published_at=CASE WHEN ? THEN COALESCE(published_at,now()) ELSE published_at END,version=version+1,updated_at=now() WHERE id=?::bigint",type,title,content,pinned,publish,publish,id);}
            db.update("DELETE FROM gym.post_video_links WHERE post_id=?::bigint",id);for(String url:urls)db.update("INSERT INTO gym.post_video_links(post_id,https_url) VALUES(?::bigint,?)",id,url);
        }
        var saved=detail(actor,true,id);db.update("INSERT INTO gym.post_revisions(post_id,version,snapshot,editor_account_id) VALUES(?::bigint,?,?::jsonb,?::bigint)",id,saved.get("version"),json.writeValueAsString(saved),actor.id());
        return AuthService.Reply.ok(saved);
    }
    Map<String,Object> locked(String id,Map<String,Object> body){var rows=db.queryForList("SELECT * FROM gym.posts WHERE id=?::bigint AND deleted_at IS NULL FOR UPDATE",AuthService.id(id));if(rows.isEmpty())throw new ApiError(404,"POST_NOT_FOUND","게시물을 찾을 수 없어요.");var row=rows.getFirst();if(!(body.get("version") instanceof Number n)||n.doubleValue()!=n.intValue()||n.intValue()!=((Number)row.get("version")).intValue())throw new ApiError(409,"POST_CHANGED","글이 변경됐어요. 다시 불러와 주세요.");return row;}
}
