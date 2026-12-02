package kr.gym;
import java.util.*;
import java.io.*;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import org.springframework.stereotype.Service;
// 대상: PostImages
// 실제 이미지 해독·재인코딩 후 저장하고 매 조회마다 게시 권한을 확인합니다.
@Service
class PostImages {
 final PostService posts;
 PostImages(PostService posts){this.posts=posts;}
 record Verified(byte[] bytes,String mime) {}
 // 대상: verify()
 // [기능] 파일 시그니처·디코더·픽셀 수를 검사하고 재인코딩해 메타데이터를 제거합니다.
 static Verified verify(String content){
  if(content.length()>6990508)throw ApiError.invalid("이미지는 한 장당 5MB까지 첨부할 수 있어요.");
  byte[] input;try{input=Base64.getDecoder().decode(content);}catch(IllegalArgumentException e){throw ApiError.invalid("이미지 파일을 확인해 주세요.");}
  if(input.length==0||input.length>5242880)throw ApiError.invalid("이미지는 한 장당 5MB까지 첨부할 수 있어요.");
  boolean jpeg=input.length>=3&&(input[0]&255)==255&&(input[1]&255)==216&&(input[2]&255)==255;
  boolean png=input.length>=8&&Arrays.equals(Arrays.copyOf(input,8),new byte[]{(byte)137,80,78,71,13,10,26,10});
  boolean webp=input.length>=12&&new String(input,0,4,java.nio.charset.StandardCharsets.US_ASCII).equals("RIFF")&&new String(input,8,4,java.nio.charset.StandardCharsets.US_ASCII).equals("WEBP");
  if(!jpeg&&!png&&!webp)throw ApiError.invalid("JPEG·PNG·WebP 이미지만 첨부할 수 있어요.");
  try(var stream=ImageIO.createImageInputStream(new ByteArrayInputStream(input))){
   var readers=ImageIO.getImageReaders(stream);if(!readers.hasNext())throw new IOException();var reader=readers.next();
   try{reader.setInput(stream);int width=reader.getWidth(0),height=reader.getHeight(0);if(width<1||height<1||width>8192||height>8192||(long)width*height>16000000)throw ApiError.invalid("이미지는 가로·세로 8192px, 총 1600만 화소 이하로 첨부해 주세요.");
    var decoded=reader.read(0);boolean alpha=decoded.getColorModel().hasAlpha();var clean=new BufferedImage(width,height,alpha?BufferedImage.TYPE_INT_ARGB:BufferedImage.TYPE_INT_RGB);var graphics=clean.createGraphics();try{graphics.drawImage(decoded,0,0,null);}finally{graphics.dispose();}
    var output=new ByteArrayOutputStream();String format=alpha?"png":"jpeg";if(!ImageIO.write(clean,format,output))throw new IOException();if(output.size()>5242880)throw ApiError.invalid("처리 후 이미지가 5MB를 넘어요. 크기를 줄여 주세요.");return new Verified(output.toByteArray(),alpha?"image/png":"image/jpeg");
   }finally{reader.dispose();}
  }catch(IOException|RuntimeException e){if(e instanceof ApiError a)throw a;throw ApiError.invalid("이미지를 읽을 수 없어요. 정상적인 이미지 파일을 선택해 주세요.");}
 }
 // 대상: change()
 // [처리 흐름] AuthService.operation 안에서 첨부·본문 데이터·글 버전·수정 이력을 함께 확정합니다.
 AuthService.Reply change(AuthService.Actor actor,String post,String image,Map<String,Object> body){
  posts.access(actor,true);posts.locked(post,body);
  if(image==null){
   var rows=posts.db.queryForList("SELECT position FROM gym.post_images WHERE post_id=?::bigint",post);if(rows.size()>=5)throw ApiError.invalid("이미지는 글당 최대 5장까지 첨부할 수 있어요.");
   var file=verify(AuthService.text(body,"base64",6990508));int position=1;var occupied=new HashSet<Integer>();for(var row:rows)occupied.add(((Number)row.get("position")).intValue());while(occupied.contains(position))position++;
   Long id=posts.db.queryForObject("INSERT INTO gym.post_images(post_id,position,object_key,mime_type,size_bytes,verified_at) VALUES(?::bigint,?,?,?,?,now()) RETURNING id",Long.class,post,position,"db:"+UUID.randomUUID(),file.mime(),file.bytes().length);
   posts.db.update("INSERT INTO gym.post_image_data(image_id,body) VALUES(?,?)",id,file.bytes());
  }else{int deleted=posts.db.update("DELETE FROM gym.post_images WHERE id=?::bigint AND post_id=?::bigint",AuthService.id(image),post);if(deleted!=1)throw new ApiError(404,"IMAGE_NOT_FOUND","첨부 이미지를 찾을 수 없어요.");}
  posts.db.update("UPDATE gym.posts SET version=version+1,updated_at=now() WHERE id=?::bigint",post);
  var saved=posts.detail(actor,true,post);posts.db.update("INSERT INTO gym.post_revisions(post_id,version,snapshot,editor_account_id) VALUES(?::bigint,?,?::jsonb,?::bigint)",post,saved.get("version"),posts.json.writeValueAsString(saved),actor.id());return AuthService.Reply.ok(saved);
 }
 Verified read(AuthService.Actor actor,String post,String image){
  boolean admin=actor!=null&&actor.roles().contains("OPERATOR");posts.access(actor,admin);
  var rows=posts.db.queryForList("SELECT d.body,i.mime_type FROM gym.post_images i JOIN gym.post_image_data d ON d.image_id=i.id JOIN gym.posts p ON p.id=i.post_id WHERE i.post_id=?::bigint AND i.id=?::bigint AND p.deleted_at IS NULL AND (? OR p.status='PUBLISHED')",AuthService.id(post),AuthService.id(image),admin);
  if(rows.isEmpty())throw new ApiError(404,"IMAGE_NOT_FOUND","이미지를 볼 수 없어요.");return new Verified((byte[])rows.getFirst().get("body"),rows.getFirst().get("mime_type").toString());
 }
}
