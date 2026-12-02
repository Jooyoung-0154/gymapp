package kr.gym;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.core.type.TypeReference;

// 대상: AdminDeletionService
// 운영자에게 탈퇴/파기 접수의 최소 처리 현황만 조회해 줍니다.
class AdminDeletionService {
    private final JdbcTemplate db; private final ObjectMapper json;
    AdminDeletionService(JdbcTemplate db,ObjectMapper json){this.db=db;this.json=json;}
    private void operator(AuthService.Actor actor){
        if(actor==null||!actor.roles().contains("OPERATOR"))throw new ApiError(403,"ACCESS_DENIED","운영자만 탈퇴 처리 현황을 조회할 수 있어요.");
    }
    private long number(String value){
        try{return Long.parseLong(AuthService.id(value));}catch(NumberFormatException e){throw ApiError.invalid("접수번호를 확인해 주세요.");}
    }
    // 대상: list()
    // [처리 흐름] 웹 계정은 전용 읽기 함수만 호출하고 비공개 대장/암호문에는 직접 접근하지 않습니다.
    Map<String,Object> list(AuthService.Actor actor,String before,boolean openOnly){
        operator(actor);return query(actor,before.isBlank()?Long.MAX_VALUE:number(before),openOnly,null);
    }
    Map<String,Object> detail(AuthService.Actor actor,String id){
        operator(actor);var result=query(actor,Long.MAX_VALUE,false,number(id));
        var items=(List<?>)result.get("items");
        if(items.isEmpty())throw new ApiError(404,"DELETION_REQUEST_NOT_FOUND","탈퇴 접수를 찾을 수 없어요.");
        @SuppressWarnings("unchecked") var item=(Map<String,Object>)items.getFirst();return item;
    }
    private Map<String,Object> query(AuthService.Actor actor,long before,boolean openOnly,Long request){
        String value=db.queryForObject("SELECT gym.admin_deletion_status(?::bigint,?::bigint,?,?::bigint)::text",String.class,actor.id(),before,openOnly,request);
        return json.readValue(value,new TypeReference<Map<String,Object>>(){});
    }
}
