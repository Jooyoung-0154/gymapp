package kr.gym;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.Authentication;
// 대상: PostController
// 소식 조회와 운영자 변경 명령을 인증·중복 요청 처리에 연결합니다.
@RestController
@RequestMapping("/api/v1")
class PostController {
    final PostService posts;final AuthService auth;
    PostController(PostService posts,AuthService auth){this.posts=posts;this.auth=auth;}
    AuthService.Actor actor(Authentication a){return a==null?null:(AuthService.Actor)a.getPrincipal();}
    @GetMapping({"/posts","/admin/posts"}) Map<String,Object> list(Authentication a,jakarta.servlet.http.HttpServletRequest r,@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="") String type,@RequestParam(defaultValue="") String before){return Map.of("data",posts.list(actor(a),r.getRequestURI().contains("/admin/"),q,type,before));}
    @GetMapping({"/posts/{id}","/admin/posts/{id}"}) Map<String,Object> detail(Authentication a,jakarta.servlet.http.HttpServletRequest r,@PathVariable String id){return Map.of("data",posts.detail(actor(a),r.getRequestURI().contains("/admin/"),id));}
    @PostMapping({"/admin/posts","/admin/posts/{id}"}) Map<String,Object> save(Authentication a,@PathVariable(required=false) String id,@RequestBody Map<String,Object> body,@RequestHeader("Idempotency-Key") String key){var who=actor(a);var reply=auth.operation("account:"+who.id(),"/admin/posts"+(id==null?"":"/"+id),key,body,()->posts.save(who,id,body));if(reply.status()>=400)throw new ApiError(reply.status(),reply.data().get("errorCode").toString(),reply.data().get("errorMessage").toString());return Map.of("data",reply.data());}
    @PostMapping({"/admin/posts/{id}/images","/admin/posts/{id}/images/{image}"}) Map<String,Object> imageChange(Authentication a,@PathVariable String id,@PathVariable(required=false) String image,@RequestBody Map<String,Object> body,@RequestHeader("Idempotency-Key") String key){var who=actor(a);var reply=auth.operation("account:"+who.id(),"/admin/posts/"+id+"/images"+(image==null?"":"/"+image),key,body,()->new PostImages(posts).change(who,id,image,body));if(reply.status()>=400)throw new ApiError(reply.status(),reply.data().get("errorCode").toString(),reply.data().get("errorMessage").toString());return Map.of("data",reply.data());}
    @GetMapping("/posts/{id}/images/{image}") org.springframework.http.ResponseEntity<byte[]> image(Authentication a,@PathVariable String id,@PathVariable String image){var file=new PostImages(posts).read(actor(a),id,image);return org.springframework.http.ResponseEntity.ok().header("Cache-Control","no-store, private").header("Vary","Cookie").header("X-Content-Type-Options","nosniff").contentType(org.springframework.http.MediaType.parseMediaType(file.mime())).body(file.bytes());}
    @ExceptionHandler(ApiError.class) org.springframework.http.ResponseEntity<?> error(ApiError e){return org.springframework.http.ResponseEntity.status(e.status).body(Map.of("error",Map.of("code",e.code,"message",e.getMessage())));}
}
