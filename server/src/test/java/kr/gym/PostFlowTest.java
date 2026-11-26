// [목적] 게시물 공개 범위·버전 충돌·수정 이력과 검색·링크 검증을 실제 DB에서 확인합니다.
package kr.gym;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;
@SpringBootTest(properties="gym.bootstrap=false")
@Transactional
class PostFlowTest {
 @Autowired AuthService auth;
 @Autowired PostService posts;@Autowired JdbcTemplate db;@Autowired SecurityTools crypto;
 AuthService.Actor operator,member;
 @BeforeEach void fixture(){String id=db.queryForObject("INSERT INTO gym.accounts(phone_lookup_hmac,phone_ciphertext,display_name_ciphertext,pii_key_ref,password_hash,status) VALUES(?,?,?,'test',?,'ACTIVE') RETURNING id",Long.class,crypto.fingerprint(UUID.randomUUID().toString()),crypto.encrypt("01000000000"),crypto.encrypt("TEST 소식"),crypto.hashPassword("TestOnly!Password123")).toString();operator=new AuthService.Actor(id,"1",List.of("OPERATOR"));member=new AuthService.Actor(id,"2",List.of("MEMBER"));}
 Map<String,Object> body(){return new HashMap<>(Map.of("type","NOTICE","title","TEST 공지","body","운영 안내 <script>텍스트</script>","pinned",true,"videoLinks",List.of("https://example.com/video")));}
 @Test void noticeSaveIsImmediatelyVisibleAndCannotBeUnpublished(){
  var saved=posts.save(operator,null,body()).data();String id=saved.get("id").toString();assertThat(posts.detail(member,false,id)).containsEntry("status","PUBLISHED").containsEntry("title","TEST 공지");
  assertThatThrownBy(()->posts.save(operator,id,Map.of("publication","UNPUBLISH","version",1))).isInstanceOf(ApiError.class);
  var edit=body();edit.put("version",1);edit.put("body","수정 후 바로 표시");posts.save(operator,id,edit);assertThat(posts.detail(member,false,id)).containsEntry("body","수정 후 바로 표시").containsEntry("status","PUBLISHED");
  assertThat(db.queryForObject("SELECT count(*) FROM gym.post_revisions WHERE post_id=?::bigint",Integer.class,id)).isEqualTo(2);
 }
 @Test void deletingNoticeHidesListsDetailsAndImagesAndRejectsStaleEdits(){
  String id=posts.save(operator,null,body()).data().get("id").toString();var images=new PostImages(posts);
  var attached=images.change(operator,id,null,Map.of("version",1,"base64",png())).data();String image=((Map<?,?>)((List<?>)attached.get("images")).getFirst()).get("id").toString();
  var result=posts.save(operator,id,Map.of("publication","DELETE","confirmed",true,"version",2));assertThat(result.data()).containsEntry("deleted",true);
  assertThat((List<?>)posts.list(operator,true,"TEST 공지","NOTICE","").get("items")).isEmpty();assertThat((List<?>)posts.list(member,false,"TEST 공지","NOTICE","").get("items")).isEmpty();
  assertThatThrownBy(()->posts.detail(operator,true,id)).isInstanceOf(ApiError.class);assertThatThrownBy(()->posts.detail(member,false,id)).isInstanceOf(ApiError.class);
  assertThatThrownBy(()->images.read(operator,id,image)).isInstanceOf(ApiError.class);assertThatThrownBy(()->images.read(member,id,image)).isInstanceOf(ApiError.class);
  assertThatThrownBy(()->posts.save(operator,id,Map.of("publication","PUBLISH","version",4))).isInstanceOf(ApiError.class);assertThatThrownBy(()->images.change(operator,id,null,Map.of("version",4,"base64",png()))).isInstanceOf(ApiError.class);
  assertThat(db.queryForObject("SELECT count(*) FROM gym.post_revisions WHERE post_id=?::bigint",Integer.class,id)).isEqualTo(3);
 }
 @Test void deletionRequiresOperatorConfirmationAndCurrentVersionAndReplaysSafely(){
  String id=posts.save(operator,null,body()).data().get("id").toString();var command=Map.<String,Object>of("publication","DELETE","confirmed",true,"version",1);
  assertThatThrownBy(()->posts.save(member,id,command)).isInstanceOf(ApiError.class);
  assertThatThrownBy(()->posts.save(operator,id,Map.of("publication","DELETE","version",1))).isInstanceOf(ApiError.class);
  assertThatThrownBy(()->posts.save(operator,id,Map.of("publication","DELETE","confirmed",true,"version",0))).isInstanceOf(ApiError.class);
  String key=UUID.randomUUID().toString();var first=auth.operation("notice-delete-test",id,key,command,()->posts.save(operator,id,command));var again=auth.operation("notice-delete-test",id,key,command,()->posts.save(operator,id,command));
  assertThat(first.status()).isEqualTo(200);assertThat(again.data()).isEqualTo(first.data());assertThat(db.queryForObject("SELECT count(*) FROM gym.post_revisions WHERE post_id=?::bigint",Integer.class,id)).isEqualTo(2);
 }
 @Test void memberCannotWriteAndStaleVersionCannotOverwrite(){
  assertThatThrownBy(()->posts.save(member,null,body())).isInstanceOf(ApiError.class);
  var saved=posts.save(operator,null,body()).data();var edit=body();edit.put("version",0);assertThatThrownBy(()->posts.save(operator,saved.get("id").toString(),edit)).isInstanceOf(ApiError.class);
  assertThat(posts.detail(operator,true,saved.get("id").toString())).containsEntry("version",1);
 }
 @Test void unsafeLinksAndPinnedTipsAreRejectedBeforeInsertion(){var input=body();input.put("videoLinks",List.of("javascript:alert(1)"));assertThatThrownBy(()->posts.save(operator,null,input)).isInstanceOf(ApiError.class);input.put("videoLinks",List.of());input.put("type","TIP");assertThatThrownBy(()->posts.save(operator,null,input)).isInstanceOf(ApiError.class);}
 @Test void titleSearchAndPublishedScopeAreApplied(){posts.save(operator,null,body());assertThat((List<?>)posts.list(member,false,"TEST","NOTICE","").get("items")).hasSize(1);assertThat((List<?>)posts.list(member,false,"%","","").get("items")).isEmpty();}

 String png(){try{var out=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2,2,java.awt.image.BufferedImage.TYPE_INT_ARGB),"png",out);return Base64.getEncoder().encodeToString(out.toByteArray());}catch(Exception e){throw new IllegalStateException(e);}}
 @Test void imageAccessFollowsPublicationAndDeletionRemovesBytes(){
  var input=body();input.put("type","TIP");input.put("pinned",false);var images=new PostImages(posts);String id=posts.save(operator,null,input).data().get("id").toString();
  assertThatThrownBy(()->images.change(member,id,null,Map.of("version",1,"base64",png()))).isInstanceOf(ApiError.class);
  var added=images.change(operator,id,null,Map.of("version",1,"base64",png())).data();String image=((Map<?,?>)((List<?>)added.get("images")).getFirst()).get("id").toString();
  assertThat(images.read(operator,id,image).mime()).isEqualTo("image/png");assertThatThrownBy(()->images.read(member,id,image)).isInstanceOf(ApiError.class);
  posts.save(operator,id,Map.of("publication","PUBLISH","version",2));assertThat(images.read(member,id,image).bytes()).isNotEmpty();
  posts.save(operator,id,Map.of("publication","UNPUBLISH","version",3));assertThatThrownBy(()->images.read(member,id,image)).isInstanceOf(ApiError.class);
  assertThatThrownBy(()->images.change(operator,id,image,Map.of("version",3))).isInstanceOf(ApiError.class);
  images.change(operator,id,image,Map.of("version",4));assertThatThrownBy(()->images.read(operator,id,image)).isInstanceOf(ApiError.class);
  assertThat(db.queryForObject("SELECT count(*) FROM gym.post_image_data WHERE image_id=?::bigint",Integer.class,image)).isZero();
 }
 @Test void sixthImageIsRejectedAndDeletedPositionCanBeReused(){
  var images=new PostImages(posts);String id=posts.save(operator,null,body()).data().get("id").toString();Map<String,Object> result=null;
  for(int version=1;version<=5;version++)result=images.change(operator,id,null,Map.of("version",version,"base64",png())).data();
  assertThatThrownBy(()->images.change(operator,id,null,Map.of("version",6,"base64",png()))).isInstanceOf(ApiError.class);
  String first=((Map<?,?>)((List<?>)result.get("images")).getFirst()).get("id").toString();images.change(operator,id,first,Map.of("version",6));
  assertThat((List<?>)images.change(operator,id,null,Map.of("version",7,"base64",png())).data().get("images")).hasSize(5);
 }
 @Test void forgedTruncatedOversizedImagesAreRejected(){
  for(String value:List.of(Base64.getEncoder().encodeToString("<svg/>".getBytes()),"not-base64!",Base64.getEncoder().encodeToString(new byte[]{(byte)137,80,78,71,13,10,26,10}),"A".repeat(6990509)))assertThatThrownBy(()->PostImages.verify(value)).isInstanceOf(ApiError.class);
  assertThat(javax.imageio.ImageIO.getImageReadersByFormatName("WebP").hasNext()).isTrue();
 }
 @Test void imageMutationRetryDoesNotAttachTwice(){var images=new PostImages(posts);String id=posts.save(operator,null,body()).data().get("id").toString();var input=Map.<String,Object>of("version",1,"base64",png());String key=UUID.randomUUID().toString();
  var first=auth.operation("image-test",id,key,input,()->images.change(operator,id,null,input));var again=auth.operation("image-test",id,key,input,()->images.change(operator,id,null,input));assertThat(again.data()).isEqualTo(first.data());assertThat((List<?>)posts.detail(operator,true,id).get("images")).hasSize(1);
 }
}
