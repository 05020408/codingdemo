package cn.review;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cn.review.common.ApiException;
import cn.review.chat.ReaderAiClient;
import cn.review.question.QuizWorker;
import cn.review.material.*;
import cn.review.question.QuestionBank;
import com.fasterxml.jackson.databind.*;
import db.migration.V10__merge_slide_notes;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.flywaydb.core.api.migration.Context;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.*;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(
    properties = {
      "app.jobs.enabled=false",
      "app.material.storage-root=${java.io.tmpdir}/zhijian-material-integration"
    })
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MaterialIntegrationTest {
  @Autowired cn.review.summary.ChapterRecommendations chapterRecommendations;
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper json;
  @Autowired JdbcTemplate db;
  @Autowired MaterialPipeline pipeline;
  @Autowired MaterialStorage storage;
  @Autowired QuestionBank questionBank;
  @Autowired QuizWorker quizzes;
  @MockitoBean ReaderAiClient quizAi;
  @MockitoBean PreviewConverter converter;

  record Client(MockHttpSession session, String header, String token) {}

  String key() {
    return UUID.randomUUID().toString();
  }

  JsonNode data(MvcResult result) throws Exception {
    return json.readTree(result.getResponse().getContentAsByteArray()).path("data");
  }

  MockHttpServletRequestBuilder as(Client c, MockHttpServletRequestBuilder req) {
    return req.session(c.session()).header(c.header(), c.token());
  }

  MockHttpServletRequestBuilder body(MockHttpServletRequestBuilder req, Object body)
      throws Exception {
    return req.contentType("application/json").content(json.writeValueAsBytes(body));
  }

  Client login() throws Exception {
    var res = mvc.perform(get("/api/auth/csrf")).andReturn();
    var csrf = data(res);
    var c =
        new Client(
            (MockHttpSession) res.getRequest().getSession(),
            csrf.path("headerName").asText(),
            csrf.path("token").asText());
    String name = "m" + key().replace("-", "").substring(0, 20), pw = "MaterialTests_2026";
    mvc.perform(
            as(
                c,
                body(
                    post("/api/auth/register"),
                    Map.of("username", name, "password", pw, "displayName", "课件测试"))))
        .andExpect(status().isCreated());
    mvc.perform(as(c, body(post("/api/auth/login"), Map.of("username", name, "password", pw))))
        .andExpect(status().isOk());
    csrf = data(mvc.perform(get("/api/auth/csrf").session(c.session())).andReturn());
    return new Client(c.session(), csrf.path("headerName").asText(), csrf.path("token").asText());
  }

  String course(Client c) throws Exception {
    return data(mvc.perform(
                as(c, body(post("/api/courses"), Map.of("name", "课件测试课程")))
                    .header("Idempotency-Key", key()))
            .andExpect(status().isCreated())
            .andReturn())
        .path("id")
        .asText();
  }

  JsonNode upload(Client c, String course, byte[] file, String key) throws Exception {
    return data(
        mvc.perform(
                multipart("/api/courses/" + course + "/materials")
                    .file(
                        new MockMultipartFile("file", "样例.pptx", "application/octet-stream", file))
                    .session(c.session())
                    .header(c.header(), c.token())
                    .header("Idempotency-Key", key))
            .andExpect(status().isAccepted())
            .andReturn());
  }

  JsonNode meta(Client c, String id) throws Exception {
    return data(
        mvc.perform(get("/api/materials/" + id).session(c.session()))
            .andExpect(status().isOk())
            .andReturn());
  }

  JsonNode slides(Client c, String id) throws Exception {
    return data(mvc.perform(get("/api/materials/" + id + "/slides").session(c.session()))
            .andExpect(status().isOk())
            .andReturn())
        .path("items");
  }

  void drain() {
    for (int i = 0; i < 100 && pipeline.runOne(); i++) {}
  }

  void previewSuccess() throws Exception {
    doAnswer(
            inv -> {
              Path work = inv.getArgument(1);
              List<PptTextExtractor.SlideText> slides = inv.getArgument(2);
              java.util.function.IntConsumer progress = inv.getArgument(3);
              artifacts(work, slides);
              for (var s : slides) progress.accept(s.pageNumber());
              return null;
            })
        .when(converter)
        .convert(any(), any(), anyList(), any());
  }

  void artifacts(Path work, List<PptTextExtractor.SlideText> slides) throws Exception {
    Files.createDirectories(work);
    Files.writeString(
        work.resolve("preview.pdf"), "fixture-only PDF; real conversion has a separate test");
    for (var s : slides) {
      Files.write(work.resolve("page-" + s.pageNumber() + ".png"), new byte[] {1});
      Files.write(work.resolve("thumb-" + s.pageNumber() + ".png"), new byte[] {1});
    }
  }

  JsonNode retry(Client c, String id, long version, String stage, String key) throws Exception {
    return data(
        mvc.perform(
                as(
                        c,
                        body(
                            post("/api/materials/" + id + "/processing-retries"),
                            Map.of("stage", stage, "expectedVersion", version)))
                    .header("Idempotency-Key", key))
            .andExpect(status().isAccepted())
            .andReturn());
  }

  @Test
  void uploadReadProgressPrivacyAndPurge() throws Exception {
    previewSuccess();
    Client c = login(), other = login();
    String course = course(c), uploadKey = key();
    byte[] file = MaterialFixtures.deck(true);
    var result = upload(c, course, file, uploadKey);
    String id = result.path("materialId").asText();
    assertThat(upload(c, course, file, uploadKey).path("materialId").asText()).isEqualTo(id);
    assertThat(
            db.queryForObject(
                "SELECT COUNT(*) FROM materials WHERE course_id=?", Integer.class, course))
        .isEqualTo(1);
    assertThat(meta(c, id).at("/capabilities/canReadPreview").asBoolean()).isFalse();
    var stable = slides(c, id);
    drain();
    var ready = meta(c, id);
    assertThat(ready.at("/stages/TEXT/status").asText()).isEqualTo("SUCCEEDED");
    assertThat(ready.at("/stages/PREVIEW/status").asText()).isEqualTo("SUCCEEDED");
    var pages = slides(c, id);
    assertThat(pages.size()).isEqualTo(4);
    assertThat(pages.get(1).path("isHidden").asBoolean()).isTrue();
    assertThat(pages.get(2).path("text").asText()).isBlank();
    assertThat(pages.get(0).path("id")).isEqualTo(stable.get(0).path("id"));
    for (String url :
        List.of(
            "/api/materials/" + id,
            "/api/materials/" + id + "/slides",
            "/api/slides/" + pages.get(0).path("id").asText(),
            ready.path("originalDownloadUrl").asText(),
            pages.get(0).path("previewUrl").asText(),
            "/api/jobs/" + result.at("/jobs/0/jobId").asText()))
      mvc.perform(get(url).session(other.session())).andExpect(status().isNotFound());
    mvc.perform(get(ready.path("originalDownloadUrl").asText()).session(c.session()))
        .andExpect(status().isOk())
        .andExpect(content().bytes(file));
    mvc.perform(
            as(c, body(put("/api/materials/" + id + "/reading-progress"), Map.of("lastPageNo", 4))))
        .andExpect(status().isOk());
    mvc.perform(get("/api/materials/" + id + "/reading-progress").session(c.session()))
        .andExpect(jsonPath("$.data.lastPageNo").value(4));
    mvc.perform(
            as(c, body(put("/api/materials/" + id + "/reading-progress"), Map.of("lastPageNo", 5))))
        .andExpect(status().isBadRequest());
    String deleteKey = key();
    var deletion =
        data(
            mvc.perform(
                    as(
                        c,
                        delete("/api/materials/" + id)
                            .param("expectedVersion", "1")
                            .header("Idempotency-Key", deleteKey)))
                .andExpect(status().isAccepted())
                .andReturn());
    mvc.perform(get(ready.path("originalDownloadUrl").asText()).session(c.session()))
        .andExpect(status().isNotFound());
    drain();
    assertThat(storage.resolve(storage.materialKey(course, id))).doesNotExist();
    assertThat(
            db.queryForObject("SELECT COUNT(*) FROM slides WHERE material_id=?", Integer.class, id))
        .isZero();
    mvc.perform(get("/api/jobs/" + deletion.path("id").asText()).session(c.session()))
        .andExpect(jsonPath("$.data.status").value("SUCCEEDED"));
    mvc.perform(
            as(
                c,
                delete("/api/materials/" + id)
                    .param("expectedVersion", "1")
                    .header("Idempotency-Key", deleteKey)))
        .andExpect(status().isAccepted());
    mvc.perform(
            multipart("/api/courses/" + course + "/materials")
                .file(new MockMultipartFile("file", "样例.pptx", "application/octet-stream", file))
                .session(c.session())
                .header(c.header(), c.token())
                .header("Idempotency-Key", uploadKey))
        .andExpect(status().isNotFound());
  }

  @Test
  void markdownNotesMigrateSaveOneDocumentAndSurviveOnlyMaterialDeletion() throws Exception {
    previewSuccess();
    Client c = login(), other = login();
    String course = course(c), unrelated = course(c);
    String material = upload(c, course, MaterialFixtures.deck(true), key()).path("materialId").asText();
    String list = "/api/courses/" + course + "/notes";
    String endpoint = list + "/" + material;
    mvc.perform(get(endpoint).session(c.session())).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.version").value(0));
    mvc.perform(get(list).session(c.session())).andExpect(jsonPath("$.data.total").value(0));
    mvc.perform(get(endpoint + "/download").session(c.session())).andExpect(status().isNotFound());
    drain();

    var pages = slides(c, material);
    String owner = db.queryForObject("SELECT owner_id FROM courses WHERE id=?", String.class, course);
    String firstBody = "第 1 页原始正文\n<标签> " + Character.toString(96).repeat(3);
    String secondBody = "第 3 页原始正文";
    for (int page : List.of(1, 3)) {
      db.update("""
          INSERT INTO notes(id,owner_id,course_id,title,body,source_material_id,source_slide_id,
                            source_material_name,source_page_no,created_at)
          VALUES(?,?,?,'已有笔记',?,?,?,'样例.pptx',?,TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(3)))
          """, key(), owner, course, page == 1 ? firstBody : secondBody, material,
          pages.get(page - 1).path("id").asText(), page, page);
    }
    try (var connection = db.getDataSource().getConnection()) {
      Context migration = mock(Context.class);
      when(migration.getConnection()).thenReturn(connection);
      new V10__merge_slide_notes().migrate(migration);
    }
    String merged = data(mvc.perform(get(endpoint).session(c.session()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value(1))
        .andReturn()).path("markdown").asText();
    assertThat(merged).containsSubsequence("[第 1 页](#page-1)", firstBody, "[第 3 页](#page-3)", secondBody);
    String markdown = merged + "\n\n# 小结\n[第 2 页](#page-2)\n";
    var input = Map.of("markdown", markdown, "expectedVersion", 1);
    mvc.perform(as(c, body(put("/api/courses/" + unrelated + "/notes/" + material), input)))
        .andExpect(status().isNotFound());
    mvc.perform(as(other, body(put(endpoint), input))).andExpect(status().isNotFound());
    mvc.perform(get(list).session(other.session())).andExpect(status().isNotFound());
    mvc.perform(get(endpoint + "/download").session(other.session())).andExpect(status().isNotFound());
    for (int attempt = 0; attempt < 2; attempt++) {
      mvc.perform(as(c, body(put(endpoint), input))).andExpect(status().isOk())
          .andExpect(jsonPath("$.data.version").value(2));
    }
    mvc.perform(as(c, body(put(endpoint), Map.of("markdown", "旧窗口的修改", "expectedVersion", 1))))
        .andExpect(status().isConflict());
    mvc.perform(get(list).session(c.session())).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.total").value(1))
        .andExpect(jsonPath("$.data.items[0].materialId").value(material));
    mvc.perform(get(endpoint).session(c.session()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.markdown").value(markdown))
        .andExpect(jsonPath("$.data.pageCount").value(4))
        .andExpect(jsonPath("$.data.sourceStatus").value("AVAILABLE"));

    mvc.perform(as(c, delete("/api/materials/" + material).param("expectedVersion", "1")
            .header("Idempotency-Key", key())))
        .andExpect(status().isAccepted());
    mvc.perform(as(c, body(put(endpoint), input))).andExpect(status().isConflict());
    drain();
    mvc.perform(get(endpoint).session(c.session()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.materialName").value("样例.pptx"))
        .andExpect(jsonPath("$.data.sourceStatus").value("DELETED"));
    mvc.perform(get(endpoint + "/download").session(c.session())).andExpect(status().isOk())
        .andExpect(content().bytes(markdown.getBytes(java.nio.charset.StandardCharsets.UTF_8)));

    mvc.perform(as(c, delete("/api/courses/" + course).param("expectedVersion", "1")
            .header("Idempotency-Key", key())))
        .andExpect(status().isAccepted());
    mvc.perform(get(endpoint).session(c.session())).andExpect(status().isNotFound());
    drain();
    assertThat(db.queryForObject("SELECT COUNT(*) FROM material_notes WHERE course_id=?", Integer.class, course))
        .isZero();
    assertThat(db.queryForObject("SELECT COUNT(*) FROM notes WHERE course_id=?", Integer.class, course))
        .isZero();
  }

  @Test
  void searchAndDeleteNotesAreCourseScopedAndOldEditorsCannotRestoreDeletedText() throws Exception {
    Client c = login(), other = login();
    String course = course(c), unrelated = course(c);
    String material = upload(c, course, MaterialFixtures.deck(false), key()).path("materialId").asText();
    String list = "/api/courses/" + course + "/notes", endpoint = list + "/" + material;
    String markdown = "[zhijian-note-focus-tcp]: #focus\n\n# 传输层\nTCP 三次握手：SYN、SYN-ACK、ACK\n完成率 100%";
    mvc.perform(as(c, body(put(endpoint), Map.of("markdown", markdown, "expectedVersion", 0))))
        .andExpect(status().isOk());
    for (String term : List.of("三次握手", "tcp")) {
      mvc.perform(get(list).session(c.session()).param("q", term)).andExpect(status().isOk())
          .andExpect(jsonPath("$.data.total").value(1))
          .andExpect(jsonPath("$.data.items[0].snippet").value("TCP 三次握手：SYN、SYN-ACK、ACK"));
    }
    mvc.perform(get(list).session(c.session()).param("q", "样例")).andExpect(jsonPath("$.data.total").value(1));
    mvc.perform(get(list).session(c.session()).param("q", "_")).andExpect(jsonPath("$.data.total").value(0));
    mvc.perform(get(list).session(c.session()).param("q", "zhijian-note")).andExpect(jsonPath("$.data.total").value(0));
    mvc.perform(get(list).session(c.session()).param("q", "%"))
        .andExpect(jsonPath("$.data.items[0].snippet").value("完成率 100%"));
    mvc.perform(get("/api/courses/" + unrelated + "/notes").param("q", "TCP").session(c.session()))
        .andExpect(jsonPath("$.data.total").value(0));
    mvc.perform(as(other, delete(endpoint).param("expectedVersion", "1"))).andExpect(status().isNotFound());
    mvc.perform(as(c, delete(endpoint).param("expectedVersion", "2"))).andExpect(status().isConflict());
    for (int i = 0; i < 2; i++) {
      mvc.perform(as(c, delete(endpoint).param("expectedVersion", "1"))).andExpect(status().isNoContent());
    }
    mvc.perform(get(list).session(c.session())).andExpect(jsonPath("$.data.total").value(0));
    mvc.perform(get(endpoint + "/download").session(c.session())).andExpect(status().isNotFound());
    mvc.perform(as(c, body(put(endpoint), Map.of("markdown", markdown, "expectedVersion", 1))))
        .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOTE_DELETED"));
    mvc.perform(get(endpoint).session(c.session())).andExpect(jsonPath("$.data.markdown").value(""))
        .andExpect(jsonPath("$.data.version").value(2));
    mvc.perform(as(c, body(put(endpoint), Map.of("markdown", "重新记笔记", "expectedVersion", 2))))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value(3));
    mvc.perform(as(c, delete(endpoint).param("expectedVersion", "1"))).andExpect(status().isConflict());
    mvc.perform(get(list).session(c.session()).param("q", "三次握手")).andExpect(jsonPath("$.data.total").value(0));
    drain();
  }

  @Test
  void wordImportRequiresConfirmationAndReplaysAtomically() throws Exception {
    Client c=login(), other=login();
    String course=course(c), root="/api/courses/"+course, base=root+"/question-imports/";
    byte[] docx;
    try (var word = new org.apache.poi.xwpf.usermodel.XWPFDocument(); var out=new java.io.ByteArrayOutputStream()) {
      for(String t:List.of("第一章练习","1. 哪个协议提供可靠传输？","A. TCP  B. UDP","答案：A","解析：TCP 使用确认与重传。","2. 解释窗口。"))
        word.createParagraph().createRun().setText(t);
      word.write(out);docx=out.toByteArray();
    }
    var file=new MockMultipartFile("file","计网练习.docx","application/octet-stream",docx);
    mvc.perform(as(other,multipart(base+"preview").file(file))).andExpect(status().isNotFound());
    var view=data(mvc.perform(as(c,multipart(base+"preview").file(file))).andExpect(status().isOk()).andReturn());
    var fragments=view.path("fragments");
    assertThat(fragments.size()).isEqualTo(3);
    assertThat(fragments.get(0).path("recognized").asBoolean()).isFalse();
    assertThat(fragments.get(1).at("/body/answer").asText()).isEqualTo("A");
    assertThat(fragments.get(1).at("/body/options").size()).isEqualTo(2);
    assertThat(fragments.get(2).at("/body/answer").asText()).isEmpty();
    mvc.perform(get(root+"/questions").session(c.session())).andExpect(jsonPath("$.data.total").value(0));
    String endpoint=base+key()+"/confirm";
    var body1=json.treeToValue(fragments.get(1).path("body"),QuestionBank.Body.class);
    var one=Map.of("fragment",1,"kind","SINGLE","body",body1);
    var two=Map.of("fragment",2,"kind","SHORT","body",new QuestionBank.Body("修正后的窗口题",List.of(),"",""));
    var bad=Map.of("fragment",99,"kind","SHORT","body",body1);
    var digest=view.path("digest").asText();
    mvc.perform(as(c,multipart(endpoint).file(file).file(importPart(digest,List.of(one,bad))))).andExpect(status().isBadRequest());
    mvc.perform(get(root+"/questions").session(c.session())).andExpect(jsonPath("$.data.total").value(0));
    mvc.perform(as(c,multipart(endpoint).file(file).file(importPart("changed",List.of(one,two))))).andExpect(status().isConflict());
    var part=importPart(digest,List.of(one,two));
    mvc.perform(as(other,multipart(endpoint).file(file).file(part))).andExpect(status().isNotFound());
    for(int i=0;i<2;i++) mvc.perform(as(c,multipart(endpoint).file(file).file(part)))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.count").value(2));
    mvc.perform(as(c,multipart(endpoint).file(file).file(importPart(digest,List.of(one))))).andExpect(status().isConflict());
    var listing=data(mvc.perform(get(root+"/questions").param("origin","UPLOAD").session(c.session()))
        .andExpect(jsonPath("$.data.total").value(2)).andReturn());
    for(JsonNode item:listing.path("items")) {
      var d=data(mvc.perform(get(root+"/questions/"+item.path("id").asText()).session(c.session())).andReturn());
      assertThat(d.path("fileName").asText()).isEqualTo("计网练习.docx");
      if(item.path("kind").asText().equals("SHORT")) {
        assertThat(d.at("/body/stem").asText()).isEqualTo("修正后的窗口题");
        assertThat(d.at("/body/answer").asText()).isEmpty();
        assertThat(d.path("filePosition").asText()).contains("第 6 段");
      }
    }
    mvc.perform(as(c,multipart(base+"preview").file(file)))
        .andExpect(jsonPath("$.data.existingFragments.length()").value(1))
        .andExpect(jsonPath("$.data.existingFragments[0]").value(1));
    var normalized = Map.of("fragment",2,"kind","SHORT","body",
        new QuestionBank.Body("　修正后的窗口题　",List.of(),"另一种答案",""));
    mvc.perform(as(c,multipart(base+key()+"/confirm").file(file).file(importPart(digest,List.of(one,normalized)))))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.count").value(0))
        .andExpect(jsonPath("$.data.skipped").value(2));
    mvc.perform(as(c,body(post(base+"duplicates"),List.of(normalized))))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data[0]").value(0));
    var override = Map.of("fragment",1,"kind","SINGLE","body",body1,"keepDuplicate",true);
    mvc.perform(as(c,multipart(base+key()+"/confirm").file(file).file(importPart(digest,List.of(override,one)))))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.count").value(1))
        .andExpect(jsonPath("$.data.skipped").value(1));
    mvc.perform(get(root+"/questions").session(c.session())).andExpect(jsonPath("$.data.total").value(3));
  }

  MockMultipartFile importPart(String digest,List<?> items) throws Exception {
    return new MockMultipartFile("confirmation","confirmation.json","application/json",
        json.writeValueAsBytes(Map.of("digest",digest,"items",items)));
  }

  @Test
  void courseBankSharesThreeSourcesAndPreservesQuestionVersions() throws Exception {
    previewSuccess();
    Client c = login(), other = login();
    String course = course(c), unrelated = course(c);
    String owner = db.queryForObject("SELECT owner_id FROM courses WHERE id=?", String.class, course);
    String material = upload(c, course, MaterialFixtures.deck(true), key()).path("materialId").asText();
    drain();
    String slide = slides(c, material).get(1).path("id").asText();
    String focus = data(mvc.perform(as(c, body(post("/api/courses/" + course + "/focuses"),
        Map.of("content","TCP 三次握手"))).header("Idempotency-Key",key())).andReturn()).path("id").asText();
    mvc.perform(as(c, body(put("/api/focuses/" + focus + "/matches/" + slide),
        Map.of("decision","CONFIRMED","expectedFocusVersion",1)))).andExpect(status().isOk());
    var options = List.of(new QuestionBank.Option("syn","SYN"), new QuestionBank.Option("ack","ACK"));
    var body = new QuestionBank.Body("TCP 建立连接时的第一个报文标志是什么？",options,"syn","客户端先发送 SYN。");
    String endpoint = "/api/courses/" + course + "/questions";
    var ppt = new QuestionBank.Source(QuestionBank.Origin.MATERIAL,key(),null,List.of(slide),null,null);
    String id = questionBank.publish(owner,course,QuestionBank.Kind.SINGLE,body,ppt);
    assertThat(questionBank.publish(owner,course,QuestionBank.Kind.SINGLE,body,ppt)).isEqualTo(id);
    assertThatThrownBy(() -> questionBank.publish(owner,unrelated,QuestionBank.Kind.SINGLE,body,ppt))
        .isInstanceOf(ApiException.class);
    var shortBody = new QuestionBank.Body("为什么需要第三次握手？",List.of(),"确认双方的收发能力。","");
    String focusQuestion = questionBank.publish(owner,course,QuestionBank.Kind.SHORT,shortBody,
        new QuestionBank.Source(QuestionBank.Origin.FOCUS,key(),focus,List.of(slide),null,null));
    String imported = questionBank.publish(owner,course,QuestionBank.Kind.SHORT,
        new QuestionBank.Body("解释滑动窗口。",List.of(),"",""),
        new QuestionBank.Source(QuestionBank.Origin.UPLOAD,key(),null,List.of(),"模拟练习.pdf","第 2 页 · 第 3 题"));
    mvc.perform(get(endpoint).session(c.session()).param("size","1")).andExpect(jsonPath("$.data.total").value(3))
        .andExpect(jsonPath("$.data.items.length()").value(1)).andExpect(jsonPath("$.data.items[0].answer").doesNotExist());
    mvc.perform(get(endpoint).session(c.session()).param("material",material)).andExpect(jsonPath("$.data.total").value(2));
    mvc.perform(get(endpoint).session(c.session()).param("focus",focus).param("origin","FOCUS").param("material",material))
        .andExpect(jsonPath("$.data.items[0].id").value(focusQuestion)).andExpect(jsonPath("$.data.total").value(1));
    mvc.perform(get(endpoint + "/" + imported).session(c.session())).andExpect(jsonPath("$.data.fileName").value("模拟练习.pdf"))
        .andExpect(jsonPath("$.data.filePosition").value("第 2 页 · 第 3 题")).andExpect(jsonPath("$.data.body.answer").value(""));
    String url = endpoint + "/" + id;
    mvc.perform(get(url).session(other.session())).andExpect(status().isNotFound());
    mvc.perform(get("/api/courses/" + unrelated + "/questions/" + id).session(c.session())).andExpect(status().isNotFound());
    mvc.perform(get(url).session(c.session())).andExpect(jsonPath("$.data.pages[0].pageNo").value(2))
        .andExpect(jsonPath("$.data.pages[0].available").value(true));
    var invalid = new QuestionBank.Body("改题",options,"missing","");
    mvc.perform(as(c,body(put(url),new QuestionBank.Edit(1,invalid)))).andExpect(status().isBadRequest());
    var edit = new QuestionBank.Edit(1,new QuestionBank.Body("TCP 的确认标志是什么？",options,"ack",""));
    for (int i=0;i<2;i++) mvc.perform(as(c,body(put(url),edit))).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.item.version").value(2));
    mvc.perform(as(c,body(put(url),new QuestionBank.Edit(1,body)))).andExpect(status().isConflict());
    mvc.perform(as(c,delete(url).param("expectedVersion","1"))).andExpect(status().isConflict());
    mvc.perform(as(c,delete(url).param("expectedVersion","2"))).andExpect(status().isNoContent());
    assertThat(questionBank.publish(owner,course,QuestionBank.Kind.SINGLE,body,ppt)).isEqualTo(id);
    mvc.perform(get(url).session(c.session())).andExpect(status().isNotFound());
    assertThat(db.queryForList("SELECT answer FROM question_versions WHERE question_id=? ORDER BY version",String.class,id))
        .containsExactly("syn","ack");
    assertThat(db.queryForObject("SELECT stem FROM question_versions WHERE question_id=? AND version=1",String.class,id))
        .isEqualTo(body.stem());
    mvc.perform(as(c,body(put(endpoint+"/"+focusQuestion+"/favorite"),Map.of("favorite",true)))).andExpect(status().isOk());
    String root = "/api/courses/" + course, history = root + "/short-practices/" + key();
    mvc.perform(as(c, body(put(history), Map.of("favoritesOnly", true, "count", 1)))).andExpect(status().isOk());
    mvc.perform(as(c, body(put(history + "/items/1/submit"), Map.of("text", "核对双方收发能力", "expectedVersion", 0))))
        .andExpect(status().isOk());
    mvc.perform(as(c, body(put(history + "/items/1/rating"), Map.of("rating", "PARTIAL")))).andExpect(status().isOk());

    mvc.perform(as(c,delete("/api/materials/" + material).param("expectedVersion","1").header("Idempotency-Key",key())))
        .andExpect(status().isAccepted());
    drain();
    mvc.perform(as(c,body(put("/api/courses/"+course+"/short-practices/"+key()),Map.of("favoritesOnly",true,"count",5))))
        .andExpect(jsonPath("$.data.items.length()").value(1)).andExpect(jsonPath("$.data.items[0].questionId").value(focusQuestion));
    mvc.perform(get(history).session(c.session())).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[0].feedback.pages[0].available").value(false))
        .andExpect(jsonPath("$.data.items[0].feedback.pages[0].materialName").value("样例.pptx"))
        .andExpect(jsonPath("$.data.items[0].feedback.pages[0].pageNo").value(2))
        .andExpect(jsonPath("$.data.items[0].favorite").value(true))
        .andExpect(jsonPath("$.data.items[0].outcome").value("RATED"));
    mvc.perform(get(root + "/mistakes").session(c.session())).andExpect(jsonPath("$.data.total").value(1));
    mvc.perform(get(root + "/progress").session(c.session()))
        .andExpect(jsonPath("$.data.focus.confirmed").value(0)).andExpect(jsonPath("$.data.focus.total").value(1))
        .andExpect(jsonPath("$.data.practice.shortRated").value(1));
    mvc.perform(get(endpoint + "/" + focusQuestion).session(c.session())).andExpect(jsonPath("$.data.pages[0].available").value(false))
        .andExpect(jsonPath("$.data.pages[0].materialName").value("样例.pptx"));
    mvc.perform(as(c,delete("/api/courses/" + course).param("expectedVersion","1").header("Idempotency-Key",key())))
        .andExpect(status().isAccepted());
    drain();
    assertThat(db.queryForObject("SELECT COUNT(*) FROM question_versions WHERE question_id=?",Integer.class,id)).isZero();
    for (String path : List.of(history, endpoint, root + "/progress", root + "/mistakes", root + "/notes")) {
      mvc.perform(get(path).session(c.session())).andExpect(status().isNotFound());
    }
    assertThat(db.queryForObject("SELECT COUNT(*) FROM question_mistakes WHERE question_id=?", Integer.class, focusQuestion)).isZero();
    assertThat(db.queryForObject("SELECT COUNT(*) FROM practice_items WHERE course_id=?", Integer.class, course)).isZero();
    mvc.perform(get("/api/courses/" + unrelated + "/progress").session(c.session())).andExpect(status().isOk());

  }

  @Test
  void materialQuizSamplesTheWholeDeckAndPublishesOnceBeforePreview() throws Exception {
    Client c = login(), other = login();
    String course = course(c), root = "/api/courses/" + course;
    when(quizAi.available()).thenReturn(true);
    byte[] file = MaterialFixtures.deck(true, 36);
    String uploadKey = key(), id = upload(c, course, file, uploadKey).path("materialId").asText();
    assertThat(upload(c, course, file, uploadKey).path("materialId").asText()).isEqualTo(id);
    doThrow(new ApiException(422, "PREVIEW_FAILED", "预览失败")).when(converter).convert(any(),any(),anyList(),any());
    drain();
    JsonNode initial = meta(c,id);
    var stage = initial.at("/stages/QUESTION_GENERATION");
    assertThat(stage.path("status").asText()).isEqualTo("QUEUED");
    assertThat(initial.at("/capabilities/canReadPreview").asBoolean()).isFalse();
    String job = stage.path("jobId").asText(), endpoint = root+"/materials/"+id+"/question-generation";
    var batch = Map.of("previousJobId",job);
    mvc.perform(as(other,body(post(endpoint),batch)).header("Idempotency-Key",key())).andExpect(status().isNotFound());
    when(quizAi.complete(anyString(),eq(course),anyString(),eq("MATERIAL_QUIZ"),anyString(),any(),any(),any()))
        .thenAnswer(call -> {
          JsonNode pages = json.valueToTree((Object)call.getArgument(5));
          pages = pages.path("pages");
          assertThat(pages.size()).isEqualTo(12);
          assertThat(pages.get(0).path("pageNo").asInt()).isBetween(1,4);
          assertThat(pages.get(11).path("pageNo").asInt()).isBetween(33,36);
          for (var page : pages) assertThat(page.path("pageNo").asInt()).isNotEqualTo(3);
          var items = new ArrayList<Map<String,Object>>();
          for (int index : List.of(1,11)) {
            var page = pages.get(index);
            String label = "PAGE " + page.path("pageNo").asInt();
            items.add(Map.of("kind","SHORT","stem","解释 " + label,"options",List.of(),"answer",label,
                "explanation","见原文","slideId",page.path("slideId").asText(),"quote",label));
          }
          var forged = new HashMap<>(items.get(0));
          forged.put("quote","原文没有这句话"); items.add(forged);
          ReaderAiClient.Validator<?> validator = call.getArgument(7);
          return validator.validate(json.writeValueAsString(Map.of("questions",items)));
        });
    assertThat(quizzes.runOne(QuestionBank.Origin.MATERIAL)).isTrue();
    var published = meta(c,id).at("/stages/QUESTION_GENERATION");
    assertThat(published.path("status").asText()).isEqualTo("SUCCEEDED");
    assertThat(published.path("resultMessage").asText()).contains("2 道简答","1 道未通过");
    String questions = root + "/questions";
    JsonNode list = data(mvc.perform(get(questions).param("material",id).param("origin","MATERIAL").session(c.session()))
        .andExpect(jsonPath("$.data.total").value(2)).andReturn());
    String detail = questions + "/" + list.path("items").get(0).path("id").asText();
    mvc.perform(get(detail).session(c.session())).andExpect(jsonPath("$.data.pages[0].available").value(false));
    previewSuccess();
    retry(c,id,meta(c,id).path("version").asLong(),"PREVIEW",key()); drain();
    mvc.perform(get(detail).session(c.session())).andExpect(jsonPath("$.data.pages[0].available").value(true));
    assertThat(meta(c,id).at("/stages/QUESTION_GENERATION/jobId").asText()).isEqualTo(job);
    String idem = key();
    var receipt = data(mvc.perform(as(c,body(post(endpoint),batch)).header("Idempotency-Key",idem))
        .andExpect(status().isAccepted()).andReturn());
    mvc.perform(as(c,body(post(endpoint),batch)).header("Idempotency-Key",idem))
        .andExpect(jsonPath("$.data.jobId").value(receipt.path("jobId").asText()));
    mvc.perform(as(c,body(post(endpoint),batch)).header("Idempotency-Key",key())).andExpect(status().isConflict());
    quizzes.runOne(QuestionBank.Origin.MATERIAL);
    assertThat(meta(c,id).at("/stages/QUESTION_GENERATION/resultMessage").asText()).contains("跳过 2 道重复题");
    mvc.perform(get(questions).param("material",id).session(c.session())).andExpect(jsonPath("$.data.total").value(2));
    assertThat(db.queryForObject("SELECT COUNT(*) FROM async_jobs WHERE target_id=? AND type='MATERIAL_QUIZ'",Integer.class,id)).isEqualTo(2);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(value = QuestionBank.Origin.class, names = {"FOCUS", "MATERIAL"})
  void courseDeletionDiscardsAnInFlightQuiz(QuestionBank.Origin origin) throws Exception {
    Client student = login();
    String course = course(student), root = "/api/courses/" + course;
    boolean materialQuiz = origin == QuestionBank.Origin.MATERIAL;
    when(quizAi.available()).thenReturn(materialQuiz);
    previewSuccess();
    String material = upload(student, course, MaterialFixtures.deck(true), key()).path("materialId").asText();
    drain();
    String job;
    if (materialQuiz) {
      job = meta(student, material).at("/stages/QUESTION_GENERATION/jobId").asText();
    } else {
      when(quizAi.available()).thenReturn(true);
      when(quizAi.canRequest(anyString(), eq(1))).thenReturn(true);
      String focus = data(mvc.perform(as(student, body(post(root + "/focuses"), Map.of("content", "页标识")))
          .header("Idempotency-Key", key())).andExpect(status().isCreated()).andReturn()).path("id").asText();
      String page = slides(student, material).get(0).path("id").asText();
      mvc.perform(as(student, body(put("/api/focuses/" + focus + "/matches/" + page),
          Map.of("decision", "CONFIRMED", "expectedFocusVersion", 1)))).andExpect(status().isOk());
      job = data(mvc.perform(as(student, body(post(root + "/focuses/" + focus + "/question-generation"),
          Map.of("single", 0, "shortCount", 1, "contentRevision", 1))).header("Idempotency-Key", key()))
          .andExpect(status().isAccepted()).andReturn()).path("jobId").asText();
    }

    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    when(quizAi.complete(anyString(), eq(course), eq(job), eq(origin.name() + "_QUIZ"), anyString(), any(), any(), any()))
        .thenAnswer(call -> {
          JsonNode payload = json.valueToTree((Object) call.getArgument(5));
          JsonNode page = payload.path("pages").get(0);
          var question = Map.of("kind", "SHORT", "stem", "这页的标识是什么？", "options", List.of(),
              "answer", "见原页", "explanation", "参照标识", "slideId", page.path("slideId").asText(),
              "quote", page.path("text").asText().trim().substring(0, 4));
          ReaderAiClient.Validator<?> validator = call.getArgument(7);
          Object validBatch = validator.validate(json.writeValueAsString(Map.of("questions", List.of(question))));
          entered.countDown();
          assertThat(release.await(25, TimeUnit.SECONDS)).isTrue();
          return validBatch;
        });
    var executor = Executors.newSingleThreadExecutor();
    try {
      var running = executor.submit(() -> quizzes.runOne(origin));
      assertThat(entered.await(20, TimeUnit.SECONDS)).isTrue();
      mvc.perform(as(student, delete(root).param("expectedVersion", "1").header("Idempotency-Key", key())))
          .andExpect(status().isAccepted());
      for (String path : List.of(root + "/questions", root + "/progress", "/api/jobs/" + job)) {
        mvc.perform(get(path).session(student.session())).andExpect(status().isNotFound());
      }
      drain();
      assertThat(db.queryForObject("SELECT status FROM courses WHERE id=?", String.class, course)).isEqualTo("DELETED");
      release.countDown();
      assertThat(running.get(15, TimeUnit.SECONDS)).isTrue();
      assertThat(db.queryForObject("SELECT status FROM async_jobs WHERE id=?", String.class, job)).isEqualTo("CANCELLED");
      assertThat(db.queryForObject("SELECT outcome FROM job_attempts WHERE job_id=?", String.class, job)).isEqualTo("CANCELLED");
      assertThat(db.queryForObject("SELECT COUNT(*) FROM questions WHERE course_id=?", Integer.class, course)).isZero();
    } finally {
      release.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void oldDecksOptInAndQuizFailureKeepsPreviewReadable() throws Exception {
    Client c = login();
    String course = course(c), id = upload(c,course,MaterialFixtures.deck(true),key()).path("materialId").asText();
    db.update("UPDATE material_stages SET status='NOT_APPLICABLE' WHERE material_id=? AND stage='QUESTION_GENERATION'",id);
    previewSuccess(); drain();
    assertThat(meta(c,id).at("/stages/QUESTION_GENERATION/status").asText()).isEqualTo("NOT_APPLICABLE");
    when(quizAi.available()).thenReturn(true);
    when(quizAi.canRequest(anyString(),eq(1))).thenReturn(true);
    doThrow(new ApiException(502,"AI_OUTPUT_TRUNCATED","内容未完成")).when(quizAi)
        .complete(anyString(),eq(course),anyString(),anyString(),anyString(),any(),any(),any());
    String endpoint="/api/courses/"+course+"/materials/"+id+"/question-generation";
    String job=data(mvc.perform(as(c,body(post(endpoint),Map.of())).header("Idempotency-Key",key()))
        .andExpect(status().isAccepted()).andReturn()).path("jobId").asText();
    quizzes.runOne(QuestionBank.Origin.MATERIAL);
    JsonNode failed = meta(c,id);
    assertThat(failed.at("/capabilities/canReadPreview").asBoolean()).isTrue();
    assertThat(failed.at("/stages/QUESTION_GENERATION/error/code").asText()).isEqualTo("AI_OUTPUT_TRUNCATED");
    verify(quizAi,times(1)).complete(anyString(),eq(course),eq(job),eq("MATERIAL_QUIZ_REPAIR"),anyString(),any(),any(),any());
    String retryJob = data(mvc.perform(as(c,body(post(endpoint),Map.of("previousJobId",job))).header("Idempotency-Key",key()))
        .andExpect(status().isAccepted()).andReturn()).path("jobId").asText();
    // Model a worker stopping after claiming the retry. Recovery must not contact the provider again.
    db.update("UPDATE async_jobs SET status='RUNNING',lease_token=id,lease_until=TIMESTAMPADD(MINUTE,-1,NOW(3)) WHERE id=?",retryJob);
    db.update("UPDATE material_stages SET status='RUNNING' WHERE job_id=?",retryJob);
    assertThat(quizzes.runOne(QuestionBank.Origin.MATERIAL)).isFalse();
    verify(quizAi,never()).complete(anyString(),eq(course),eq(retryJob),anyString(),anyString(),any(),any(),any());
    assertThat(meta(c,id).at("/stages/QUESTION_GENERATION/error/code").asText()).isEqualTo("WORKER_INTERRUPTED");
  }

  @Test
  void focusQuizPublishesOnlyValidatedNewQuestionsAndReplaysBatch() throws Exception {
    previewSuccess();
    Client c=login(), stranger=login();
    String course=course(c), root="/api/courses/"+course;
    String material=upload(c,course,MaterialFixtures.deck(true),key()).path("materialId").asText();
    drain();
    String slide=slides(c,material).get(0).path("id").asText();
    String focus=data(mvc.perform(as(c,body(post(root+"/focuses"),Map.of("content","测试页标识")))
        .header("Idempotency-Key",key())).andReturn()).path("id").asText();
    String endpoint=root+"/focuses/"+focus+"/question-generation", key=key();
    var input=Map.of("single",1,"shortCount",2,"contentRevision",1);
    when(quizAi.available()).thenReturn(true);
    when(quizAi.canRequest(anyString(),eq(1))).thenReturn(true);
    mvc.perform(as(c,body(post(endpoint),input)).header("Idempotency-Key",key)).andExpect(status().isUnprocessableEntity());
    mvc.perform(as(c,body(put("/api/focuses/"+focus+"/matches/"+slide),Map.of("decision","CONFIRMED","expectedFocusVersion",1))))
        .andExpect(status().isOk());
    mvc.perform(as(stranger,body(post(endpoint),input)).header("Idempotency-Key",key)).andExpect(status().isNotFound());
    var options=List.of(new QuestionBank.Option("A","甲"),new QuestionBank.Option("B","乙"),new QuestionBank.Option("C","丙"),new QuestionBank.Option("D","丁"));
    var single=Map.of("kind","SINGLE","stem","选一个标识","options",options,"answer","A","explanation","见原文","slideId",slide,"quote","PAGE 1");
    var written=Map.of("kind","SHORT","stem","说明页标识","options",List.of(),"answer","PAGE 1","explanation","见原文","slideId",slide,"quote","PAGE 1");
    var fake=new HashMap<String,Object>(written); fake.put("slideId",key());
    var badAnswer=new HashMap<String,Object>(single);badAnswer.put("answer","E");
    var forgedQuote=new HashMap<String,Object>(written);forgedQuote.put("quote","原页没有这句话");
    var response=json.writeValueAsString(Map.of("questions",List.of(single,written,written,fake,badAnswer,forgedQuote)));
    when(quizAi.complete(anyString(),eq(course),anyString(),anyString(),anyString(),any(),any(),any())).thenAnswer(call->{
      ReaderAiClient.Validator<?> validator=call.getArgument(7);
      return validator.validate(response);
    });
    String job=data(mvc.perform(as(c,body(post(endpoint),input)).header("Idempotency-Key",key)).andExpect(status().isAccepted()).andReturn()).path("jobId").asText();
    mvc.perform(as(c,body(post(endpoint),input)).header("Idempotency-Key",key())).andExpect(status().isConflict());
    assertThat(quizzes.runOne(QuestionBank.Origin.FOCUS)).isTrue();
    mvc.perform(as(c,body(post(endpoint),input)).header("Idempotency-Key",key)).andExpect(jsonPath("$.data.jobId").value(job));
    mvc.perform(get(endpoint).session(c.session())).andExpect(jsonPath("$.data.questionCount").value(2))
        .andExpect(jsonPath("$.data.latest.added").value(2)).andExpect(jsonPath("$.data.latest.state").value("SUCCEEDED"));
    mvc.perform(as(c,body(put(root+"/short-practices/"+key()),Map.of("count",1,"focus",focus)))).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[0].stem").value("说明页标识"));
    mvc.perform(as(c,body(put(root+"/single-practices/"+key()),Map.of("count",1,"focus",focus)))).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[0].stem").value("选一个标识"));
    mvc.perform(as(c,body(post(endpoint),input)).header("Idempotency-Key",key())).andExpect(status().isAccepted());
    quizzes.runOne(QuestionBank.Origin.FOCUS);
    mvc.perform(get(endpoint).session(c.session())).andExpect(jsonPath("$.data.latest.added").value(0))
        .andExpect(jsonPath("$.data.questionCount").value(2));
    // A truncated response is repaired at most once; no part of either response is published.
    doThrow(new ApiException(502,"AI_OUTPUT_TRUNCATED","内容未完成")).when(quizAi)
        .complete(anyString(),eq(course),anyString(),anyString(),anyString(),any(),any(),any());
    mvc.perform(as(c,body(post(endpoint),input)).header("Idempotency-Key",key())).andExpect(status().isAccepted());
    quizzes.runOne(QuestionBank.Origin.FOCUS);
    verify(quizAi,times(1)).complete(anyString(),eq(course),anyString(),eq("FOCUS_QUIZ_REPAIR"),anyString(),any(),any(),any());
    mvc.perform(get(endpoint).session(c.session())).andExpect(jsonPath("$.data.latest.state").value("FAILED")).andExpect(jsonPath("$.data.questionCount").value(2));
    // Simulate the student excluding the source while the provider is answering.
    doAnswer(call->{
      db.update("UPDATE focus_slide_links SET decision='REJECTED' WHERE focus_id=? AND slide_id=?",focus,slide);
      ReaderAiClient.Validator<?> validator=call.getArgument(7);
      return validator.validate(response);
    }).when(quizAi).complete(anyString(),eq(course),anyString(),anyString(),anyString(),any(),any(),any());
    mvc.perform(as(c,body(post(endpoint),input)).header("Idempotency-Key",key())).andExpect(status().isAccepted());
    quizzes.runOne(QuestionBank.Origin.FOCUS);
    mvc.perform(get(endpoint).session(c.session())).andExpect(jsonPath("$.data.latest.state").value("FAILED"))
        .andExpect(jsonPath("$.data.latest.message").value("课件或关联页已变化，请核对来源后重新生成")).andExpect(jsonPath("$.data.questionCount").value(2));
  }

  @Test
  void singlePracticePinsVersionsHidesAnswersAndGradesReplaysOnce() throws Exception {
    previewSuccess();
    Client c=login(), other=login();
    String course=course(c), owner=db.queryForObject("SELECT owner_id FROM courses WHERE id=?",String.class,course);
    String material=upload(c,course,MaterialFixtures.deck(true),key()).path("materialId").asText();
    drain();
    String slide=slides(c,material).get(1).path("id").asText();
    var options=List.of(new QuestionBank.Option("opt-x","SYN"),new QuestionBank.Option("opt-y","ACK"));
    var original=new QuestionBank.Body("TCP 首次握手使用哪个标志？",options,"opt-x","第一步发送 SYN。");
    var source=new QuestionBank.Source(QuestionBank.Origin.MATERIAL,key(),null,List.of(slide),null,null);
    String q=questionBank.publish(owner,course,QuestionBank.Kind.SINGLE,original,source);
    var upload=new QuestionBank.Source(QuestionBank.Origin.UPLOAD,key(),null,List.of(),"练习.pdf","第 1 题");
    questionBank.publish(owner,course,QuestionBank.Kind.SINGLE,new QuestionBank.Body("无答案",options,"",""),upload);
    questionBank.publish(owner,course,QuestionBank.Kind.SHORT,new QuestionBank.Body("简答",List.of(),"",""),
        new QuestionBank.Source(QuestionBank.Origin.UPLOAD,key(),null,List.of(),"练习.pdf","第 2 题"));
    String base="/api/courses/"+course+"/single-practices",url=base+"/"+key(),item=url+"/items/1";
    var start=Map.of("count",10,"origin","MATERIAL","material",material);
    var first=data(mvc.perform(as(c,body(put(url),start))).andExpect(status().isOk()).andReturn());
    assertThat(first.path("items").size()).isEqualTo(1);
    assertThat(first.at("/items/0").has("feedback")).isFalse();
    assertThat(first.toString()).doesNotContain("第一步发送 SYN。","correctId","explanation","selectedId");
    mvc.perform(as(c,body(put(url),start))).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[0].options[0].id").value(first.at("/items/0/options/0/id").asText()));
    mvc.perform(as(c,body(put(url),Map.of("count",1)))).andExpect(status().isConflict());
    mvc.perform(get(url).session(other.session())).andExpect(status().isNotFound());
    mvc.perform(as(other,body(put(item),Map.of("optionId","opt-y")))).andExpect(status().isNotFound());
    mvc.perform(as(c,body(put(item),Map.of("optionId","not-an-option")))).andExpect(status().isBadRequest());
    questionBank.edit(owner,course,q,new QuestionBank.Edit(1,new QuestionBank.Body("更改后的题干",options,"opt-y","新解析")));
    questionBank.delete(owner,course,q,2);
    for(int i=0;i<2;i++) {
      mvc.perform(as(c,body(put(item),Map.of("optionId","opt-y")))).andExpect(status().isOk())
          .andExpect(jsonPath("$.data.finished").value(true)).andExpect(jsonPath("$.data.score.graded").value(1))
          .andExpect(jsonPath("$.data.score.percent").value(0)).andExpect(jsonPath("$.data.items[0].version").value(1))
          .andExpect(jsonPath("$.data.items[0].stem").value(original.stem())).andExpect(jsonPath("$.data.items[0].outcome").value("INCORRECT"))
          .andExpect(jsonPath("$.data.items[0].feedback.correctId").value("opt-x"))
          .andExpect(jsonPath("$.data.items[0].feedback.explanation").value(original.explanation()))
          .andExpect(jsonPath("$.data.items[0].feedback.pages[0].pageNo").value(2));
    }
    mvc.perform(as(c,body(put(item),Map.of("optionId","opt-x")))).andExpect(status().isConflict());
    mvc.perform(as(c,body(put(base+"/"+key()),start))).andExpect(status().isUnprocessableEntity());
    mvc.perform(get(base).session(c.session())).andExpect(jsonPath("$.data.length()").value(1));
    String unknown=base+"/"+key();
    mvc.perform(as(c,body(put(unknown),Map.of("count",10)))).andExpect(jsonPath("$.data.items.length()").value(1));
    mvc.perform(as(c,body(put(unknown+"/items/1"),Map.of("optionId","opt-y")))).andExpect(jsonPath("$.data.score.ungraded").value(1))
        .andExpect(jsonPath("$.data.score.graded").value(0)).andExpect(jsonPath("$.data.score.percent").isEmpty());
    mvc.perform(get("/api/courses/"+course+"/progress").session(c.session()))
        .andExpect(jsonPath("$.data.practice.graded").value(1)).andExpect(jsonPath("$.data.practice.correct").value(0))
        .andExpect(jsonPath("$.data.practice.ungraded").value(1));
    mvc.perform(as(c,delete("/api/courses/"+course).param("expectedVersion","1").header("Idempotency-Key",key()))).andExpect(status().isAccepted());
    drain();
    assertThat(db.queryForObject("SELECT COUNT(*) FROM practice_items WHERE course_id=?",Integer.class,course)).isZero();
  }

  @Test
  void chapterRecommendationsPublishOnceWithoutResettingMastery() throws Exception {
    Client student=login(), stranger=login();
    String course=course(student), base="/api/courses/"+course;
    String material=upload(student,course,MaterialFixtures.deck(true),key()).path("materialId").asText();
    String chapter=db.queryForObject("SELECT chapter_id FROM materials WHERE id=?",String.class,material);
    String endpoint=base+"/chapters/"+chapter+"/recommendations", version=key();
    String markdown="## 复习清单\n\n- 求网络地址\n- 求广播地址\n\n## 例题\n\n按位与得到网络地址。";
    db.update("""
        INSERT INTO material_summary_versions(id,material_id,version_no,origin,status,base_head_version,source_fingerprint,source_snapshot,total_pages,empty_pages,markdown)
        VALUES(?,?,1,'USER','SUCCEEDED',0,REPEAT('0',64),JSON_ARRAY(),1,0,?)
        """,version,material,markdown);
    db.update("INSERT INTO material_summaries(material_id,current_version_id) VALUES(?,?)",material,version);
    mvc.perform(get(endpoint).session(stranger.session())).andExpect(status().isNotFound());
    var initial=data(mvc.perform(get(endpoint).session(student.session())).andExpect(status().isOk()).andReturn());
    assertThat(initial.path("checklist").size()).isEqualTo(2);
    when(quizAi.complete(anyString(),eq(course),isNull(),eq("CHAPTER_FOCUS"),anyString(),any(),any(),any()))
        .thenAnswer(call->((ReaderAiClient.Validator<?>)call.getArgument(7)).validate("{\"items\":[{\"text\":\"计算地址块的两个端点\",\"refs\":[0,1]}]}"));
    var ideas=data(mvc.perform(as(student,post(endpoint+"/generate"))).andExpect(status().isOk()).andReturn());
    mvc.perform(as(student,post(endpoint+"/generate"))).andExpect(jsonPath("$.data.cached").value(true));
    verify(quizAi,times(1)).complete(anyString(),eq(course),isNull(),eq("CHAPTER_FOCUS"),anyString(),any(),any(),any());
    mvc.perform(get(base+"/progress").session(student.session())).andExpect(jsonPath("$.data.focus.total").value(1));
    var selected=Map.of("snapshot",ideas.path("snapshot").asText(),"refined",true,"keys",List.of(ideas.at("/recommendations/0/key").asText()));
    mvc.perform(as(student,body(post(endpoint+"/apply"),selected))).andExpect(jsonPath("$.data").value(0));
    var focus=data(mvc.perform(get(base+"/chapters").session(student.session())).andReturn()).at("/chapters/0/focuses/0");
    assertThat(focus.path("sources").size()).isEqualTo(2);
    assertThat(focus.path("creationOrigin").asText()).isEqualTo("SUMMARY");
    mvc.perform(as(student,body(patch("/api/focuses/"+focus.path("id").asText()),Map.of("masteryStatus","MASTERED","expectedVersion",1))))
        .andExpect(status().isOk());
    mvc.perform(as(student,body(post(endpoint+"/apply"),selected))).andExpect(jsonPath("$.data").value(0));
    var raw=Map.of("snapshot",initial.path("snapshot").asText(),"refined",false,"keys",List.of(initial.at("/checklist/0/key").asText()));
    mvc.perform(as(student,body(post(endpoint+"/apply"),raw))).andExpect(jsonPath("$.data").value(1));
    // An older installation can have a cached batch with only some recommendations already added.
    db.update("""
        UPDATE chapter_recommendations SET published=FALSE,
        suggestions=JSON_ARRAY_APPEND(suggestions,'$',JSON_OBJECT('text','区分两类地址','refs',JSON_ARRAY(1)))
        WHERE chapter_id=?
        """,chapter);
    chapterRecommendations.publishExistingRecommendations();
    chapterRecommendations.publishExistingRecommendations();
    mvc.perform(get(base+"/progress").session(student.session())).andExpect(jsonPath("$.data.focus.total").value(3))
        .andExpect(jsonPath("$.data.focus.mastered").value(1));
    String extra=db.queryForObject("SELECT id FROM focus_items WHERE course_id=? AND content='区分两类地址'",String.class,course);
    mvc.perform(as(student,delete("/api/focuses/"+extra+"?expectedVersion=1")).header("Idempotency-Key",key()))
        .andExpect(status().is2xxSuccessful());
    mvc.perform(as(student,post(endpoint+"/generate"))).andExpect(status().isOk());
    mvc.perform(get(base+"/progress").session(student.session())).andExpect(jsonPath("$.data.focus.total").value(2));
    db.update("UPDATE material_summaries SET current_version_id=NULL WHERE material_id=?",material);
    mvc.perform(as(student,body(post(endpoint+"/apply"),raw))).andExpect(status().isConflict());
    String revision=key();
    db.update("""
        INSERT INTO material_summary_versions(id,material_id,version_no,origin,status,base_head_version,source_fingerprint,source_snapshot,total_pages,empty_pages,markdown)
        VALUES(?,?,2,'USER','SUCCEEDED',0,REPEAT('0',64),JSON_ARRAY(),1,0,?)
        """,revision,material,markdown);
    db.update("UPDATE material_summaries SET current_version_id=? WHERE material_id=?",revision,material);
    var manual=data(mvc.perform(as(student,body(post(base+"/focuses"),Map.of("content","手写的地址块端点","chapterId",chapter)))
        .header("Idempotency-Key",key())).andExpect(status().isCreated()).andReturn());
    assertThat(manual.path("creationOrigin").asText()).isEqualTo("MANUAL");
    String reply=json.writeValueAsString(Map.of("items",List.of(
        Map.of("target",focus.path("id").asText(),"text","确定地址块的起止地址","refs",List.of(0)),
        Map.of("target",manual.path("id").asText(),"text","手写的地址块端点","refs",List.of(1)))));
    doAnswer(call->((ReaderAiClient.Validator<?>)call.getArgument(7)).validate(reply))
        .when(quizAi).complete(anyString(),eq(course),isNull(),eq("CHAPTER_FOCUS"),anyString(),any(),any(),any());
    mvc.perform(as(student,post(endpoint+"/generate"))).andExpect(status().isOk());
    assertThat(db.queryForObject("SELECT COUNT(*) FROM chapter_focus_sources WHERE version_id=? AND focus_id=?",
        Integer.class,revision,focus.path("id").asText())).isEqualTo(1);
    assertThat(db.queryForObject("SELECT COUNT(*) FROM chapter_focus_sources WHERE version_id=? AND focus_id=?",
        Integer.class,revision,manual.path("id").asText())).isEqualTo(1);
    mvc.perform(get("/api/focuses/"+manual.path("id").asText()).session(student.session()))
        .andExpect(jsonPath("$.data.creationOrigin").value("MANUAL"));
    mvc.perform(get(base+"/progress").session(student.session())).andExpect(jsonPath("$.data.focus.total").value(3));
    mvc.perform(get(base+"/progress").session(student.session())).andExpect(jsonPath("$.data.focus.mastered").value(1));
  }

  @Test
  void detailedChapterFocusResumesBatchesAndPublishesMoreThanEightAtOnce() throws Exception {
    Client student=login();
    String course=course(student), base="/api/courses/"+course;
    String material=upload(student,course,MaterialFixtures.deck(true),key()).path("materialId").asText();
    String chapter=db.queryForObject("SELECT chapter_id FROM materials WHERE id=?",String.class,material);
    String endpoint=base+"/chapters/"+chapter+"/recommendations/generate?step=true", version=key();
    String markdown="## 主题甲\n"+"资料".repeat(4100)+"\n## 主题乙\n"+"资料".repeat(4100);
    db.update("""
        INSERT INTO material_summary_versions(id,material_id,version_no,origin,status,base_head_version,source_fingerprint,source_snapshot,total_pages,empty_pages,markdown)
        VALUES(?,?,1,'USER','SUCCEEDED',0,REPEAT('0',64),JSON_ARRAY(),1,0,?)
        """,version,material,markdown);
    db.update("INSERT INTO material_summaries(material_id,current_version_id) VALUES(?,?)",material,version);
    when(quizAi.complete(anyString(),eq(course),isNull(),eq("CHAPTER_FOCUS"),anyString(),any(),any(),any()))
        .thenAnswer(call->{
          var validator=(ReaderAiClient.Validator<?>)call.getArgument(7);
          var source=json.valueToTree(call.getArgument(5,Object.class)).at("/sources/0/id");
          var items=new java.util.ArrayList<Object>();
          for(int n=0;n<5;n++) items.add(Map.of("text","学习目标"+source+"-"+n,"refs",List.of(source.asInt()),
              "topic","分组","goal","掌握要求","check","自测任务"));
          return validator.validate(json.writeValueAsString(Map.of("items",items)));
        });
    mvc.perform(as(student,post(endpoint))).andExpect(jsonPath("$.data.completed").value(1)).andExpect(jsonPath("$.data.cached").value(false));
    mvc.perform(get(base+"/progress").session(student.session())).andExpect(jsonPath("$.data.focus.total").value(0));
    mvc.perform(as(student,post(endpoint))).andExpect(jsonPath("$.data.cached").value(true));
    mvc.perform(as(student,post(endpoint))).andExpect(jsonPath("$.data.cached").value(true));
    mvc.perform(get(base+"/progress").session(student.session())).andExpect(jsonPath("$.data.focus.total").value(10));
    mvc.perform(get(base+"/chapters").session(student.session())).andExpect(jsonPath("$.data.chapters[0].focuses[0].selfCheck").value("自测任务"));
    verify(quizAi,times(2)).complete(anyString(),eq(course),isNull(),eq("CHAPTER_FOCUS"),anyString(),any(),any(),any());
  }

  @Test
  void chapterTreePreservesFocusWhenMovingAndChecksCourseOwnership() throws Exception {
    Client student=login(), stranger=login();
    String course=course(student), root="/api/courses/"+course, tree=root+"/chapters";
    String first=key(), second=key();
    for (String chapter : List.of(first,second))
      mvc.perform(as(student,body(put(tree+"/"+chapter),Map.of("title",chapter)))).andExpect(status().isOk());
    mvc.perform(get(tree).session(stranger.session())).andExpect(status().isNotFound());
    String id=data(mvc.perform(as(student,body(post(root+"/focuses"),Map.of("content","子网掩码","chapterId",first)))
        .header("Idempotency-Key",key())).andExpect(status().isCreated()).andReturn()).path("id").asText();
    mvc.perform(as(student,body(patch("/api/focuses/"+id),Map.of("masteryStatus","MASTERED","expectedVersion",1))))
        .andExpect(status().isOk());
    var move=put(tree+"/"+second+"/focuses/"+id);
    mvc.perform(as(student,body(move,Map.of("expectedVersion",1)))).andExpect(status().isConflict());
    mvc.perform(as(student,body(put(tree+"/"+second+"/focuses/"+id),Map.of("expectedVersion",2)))).andExpect(status().isOk());
    mvc.perform(get(tree).session(student.session())).andExpect(jsonPath("$.data.chapters[0].focuses").isEmpty())
        .andExpect(jsonPath("$.data.chapters[1].focuses[0].mastery").value("MASTERED"))
        .andExpect(jsonPath("$.data.unassigned").isEmpty());
    mvc.perform(get(root+"/progress").session(student.session())).andExpect(jsonPath("$.data.focus.total").value(1))
        .andExpect(jsonPath("$.data.focus.mastered").value(1));
    mvc.perform(as(student,body(put(tree+"/order"),Map.of("previous",List.of(first,second),"next",List.of(second,first)))))
        .andExpect(status().isOk());
    mvc.perform(get(tree).session(student.session())).andExpect(jsonPath("$.data.chapters[0].id").value(second));
  }

  @Test
  void chapterUploadsGroupByNumberAndAllowMaterialReassignment() throws Exception {
    Client student=login();
    String course=course(student), root="/api/courses/"+course, tree=root+"/chapters";
    byte[] deck=MaterialFixtures.deck(true);
    List<String> ids=new ArrayList<>();
    for(String name:List.of("计网-第十章 路由.pptx","第2章 子网（上）.pptx","第二章 子网（下）.pptx","补充材料.pptx")) {
      ids.add(data(mvc.perform(multipart(root+"/materials").file(new MockMultipartFile("file",name,"application/octet-stream",deck))
          .session(student.session()).header(student.header(),student.token()).header("Idempotency-Key",key()))
          .andExpect(status().isAccepted()).andReturn()).path("materialId").asText());
    }
    var chapters=data(mvc.perform(get(tree).session(student.session())).andReturn()).path("chapters");
    assertThat(chapters.size()).isEqualTo(3);
    assertThat(chapters.get(0).path("title").asText()).isEqualTo("第 2 章 · 子网");
    assertThat(chapters.get(0).path("materials").size()).isEqualTo(2);
    assertThat(chapters.get(2).path("title").asText()).isEqualTo("补充材料");
    String first=chapters.get(0).path("id").asText(), last=chapters.get(2).path("id").asText();
    mvc.perform(as(student,body(put(tree+"/"+first+"/materials/"+ids.get(3)),Map.of("previousChapterId",last)))).andExpect(status().isOk());
    mvc.perform(as(student,body(put(tree+"/"+first+"/title"),Map.of("title","IP 子网","expectedTitle","第 2 章 · 子网")))).andExpect(status().isOk());
    mvc.perform(get(tree).session(student.session())).andExpect(jsonPath("$.data.chapters[0].materials.length()").value(3))
        .andExpect(jsonPath("$.data.chapters[0].title").value("IP 子网"));
  }

  @Test
  void courseProgressCountsCurrentLocationsAndKeepsMasteryIndependent() throws Exception {
    previewSuccess();
    Client student = login(), other = login();
    String course = course(student), root = "/api/courses/" + course, progress = root + "/progress";
    mvc.perform(get(progress).session(other.session())).andExpect(status().isNotFound());
    mvc.perform(get(progress).session(student.session())).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.focus.total").value(0))
        .andExpect(jsonPath("$.data.practice.graded").value(0));

    String material = upload(student, course, MaterialFixtures.deck(true), key()).path("materialId").asText();
    drain();
    var pages = slides(student, material);
    String id = data(mvc.perform(as(student, body(post(root + "/focuses"), Map.of("content", "页标识")))
        .header("Idempotency-Key", key())).andExpect(status().isCreated()).andReturn()).path("id").asText();
    String focus = "/api/focuses/" + id;
    for (int i = 0; i < 2; i++) {
      mvc.perform(as(student, body(put(focus + "/matches/" + pages.get(i).path("id").asText()),
          Map.of("decision", "CONFIRMED", "expectedFocusVersion", i + 1)))).andExpect(status().isOk());
    }
    mvc.perform(as(student, body(put("/api/materials/" + material + "/reading-progress"),
        Map.of("lastPageNo", 2)))).andExpect(status().isOk());
    String owner = db.queryForObject("SELECT owner_id FROM courses WHERE id=?", String.class, course);
    var options = List.of(new QuestionBank.Option("A", "甲"), new QuestionBank.Option("B", "乙"));
    var source = new QuestionBank.Source(QuestionBank.Origin.UPLOAD, key(), null, List.of(), "自测.pdf", "第 1 题");
    questionBank.publish(owner, course, QuestionBank.Kind.SINGLE, new QuestionBank.Body("选甲", options, "A", ""), source);
    String run = root + "/single-practices/" + key();
    mvc.perform(as(student, body(put(run), Map.of("count", 1)))).andExpect(status().isOk());
    for (int i = 0; i < 2; i++) {
      mvc.perform(as(student, body(put(run + "/items/1"), Map.of("optionId", "A")))).andExpect(status().isOk());
    }
    mvc.perform(get(progress).session(student.session()))
        .andExpect(jsonPath("$.data.focus.confirmed").value(1))
        .andExpect(jsonPath("$.data.focus.total").value(1))
        .andExpect(jsonPath("$.data.focus.mastered").value(0))
        .andExpect(jsonPath("$.data.practice.correct").value(1))
        .andExpect(jsonPath("$.data.practice.graded").value(1));

    db.update("UPDATE focus_slide_links SET decision='CANDIDATE' WHERE focus_id=?", id);
    mvc.perform(get(progress).session(student.session()))
        .andExpect(jsonPath("$.data.focus.confirmed").value(0))
        .andExpect(jsonPath("$.data.focus.candidateOnly").value(1));
    mvc.perform(as(student, body(patch(focus), Map.of("masteryStatus", "MASTERED",
        "content", "调整后的重点", "expectedVersion", 3)))).andExpect(status().isOk());
    mvc.perform(get(progress).session(student.session()))
        .andExpect(jsonPath("$.data.focus.candidateOnly").value(0))
        .andExpect(jsonPath("$.data.focus.mastered").value(1));
    String otherCourse = course(student);
    mvc.perform(get("/api/courses/" + otherCourse + "/progress").session(student.session()))
        .andExpect(jsonPath("$.data.focus.total").value(0))
        .andExpect(jsonPath("$.data.practice.graded").value(0));
  }

  @Test
  void favoritesArePrivateIdempotentAndIndependentFromMistakes() throws Exception {
    Client c=login(), stranger=login();
    String course=course(c), unrelated=course(c), root="/api/courses/"+course, list=root+"/questions";
    String owner=db.queryForObject("SELECT owner_id FROM courses WHERE id=?",String.class,course);
    var options=List.of(new QuestionBank.Option("a","TCP"),new QuestionBank.Option("b","UDP"));
    String q=questionBank.publish(owner,course,QuestionBank.Kind.SINGLE,new QuestionBank.Body("协议",options,"a","旧答案"),
        new QuestionBank.Source(QuestionBank.Origin.UPLOAD,key(),null,List.of(),"练习.docx","第 1 段"));
    questionBank.publish(owner,course,QuestionBank.Kind.SINGLE,new QuestionBank.Body("范围外",options,"a",""),
        new QuestionBank.Source(QuestionBank.Origin.UPLOAD,key(),null,List.of(),"练习.docx","第 2 段"));
    String flag=list+"/"+q+"/favorite", run=root+"/single-practices/"+key();
    var yes=Map.of("favorite",true); var no=Map.of("favorite",false);
    var favorites=Map.of("favoritesOnly",true,"count",20);
    mvc.perform(as(stranger,body(put(flag),yes))).andExpect(status().isNotFound());
    mvc.perform(as(c,body(put("/api/courses/"+unrelated+"/questions/"+q+"/favorite"),yes))).andExpect(status().isNotFound());
    mvc.perform(as(c,body(put(flag),Map.of()))).andExpect(status().isBadRequest());
    for(int i=0;i<2;i++) mvc.perform(as(c,body(put(flag),yes))).andExpect(jsonPath("$.data.favorite").value(true));
    mvc.perform(get(list).param("favoritesOnly","true").session(c.session())).andExpect(jsonPath("$.data.total").value(1))
        .andExpect(jsonPath("$.data.items[0].favorite").value(true)).andExpect(jsonPath("$.data.items[0].version").value(1));
    mvc.perform(as(c,body(put(run),favorites))).andExpect(jsonPath("$.data.items.length()").value(1))
        .andExpect(jsonPath("$.data.items[0].questionId").value(q)).andExpect(jsonPath("$.data.items[0].feedback").doesNotExist());
    mvc.perform(as(c,body(put(run),Map.of("count",20)))).andExpect(status().isConflict());
    mvc.perform(as(c,body(put(run+"/items/1"),Map.of("optionId","b")))).andExpect(jsonPath("$.data.items[0].outcome").value("INCORRECT"));
    for(int i=0;i<2;i++) mvc.perform(as(c,body(put(flag),no))).andExpect(status().isOk());
    mvc.perform(get(root+"/mistakes").session(c.session())).andExpect(jsonPath("$.data.items[0].wrongCount").value(1));
    mvc.perform(get(list).param("favoritesOnly","true").session(c.session())).andExpect(jsonPath("$.data.total").value(0));
    mvc.perform(as(c,body(put(root+"/single-practices/"+key()),favorites))).andExpect(status().isUnprocessableEntity());
    mvc.perform(as(c,body(put(run),favorites))).andExpect(jsonPath("$.data.items[0].version").value(1));
    mvc.perform(as(c,body(put(flag),yes))).andExpect(status().isOk());
    mvc.perform(as(c,body(put(root+"/mistakes/"+q+"/dismissal"),Map.of("expectedCount",1)))).andExpect(status().isNoContent());
    mvc.perform(get(list+"/"+q).session(c.session())).andExpect(jsonPath("$.data.item.favorite").value(true));
    questionBank.edit(owner,course,q,new QuestionBank.Edit(1,new QuestionBank.Body("新版协议",options,"a","新答案")));
    questionBank.delete(owner,course,q,2);
    mvc.perform(as(c,body(put(flag),yes))).andExpect(status().isConflict());
    mvc.perform(get(list).param("favoritesOnly","true").session(c.session())).andExpect(jsonPath("$.data.items[0].deleted").value(true))
        .andExpect(jsonPath("$.data.singleCount").value(0)).andExpect(jsonPath("$.data.total").value(1));
    mvc.perform(as(c,body(put(root+"/single-practices/"+key()),favorites))).andExpect(status().isUnprocessableEntity());
    mvc.perform(get(run).session(c.session())).andExpect(jsonPath("$.data.items[0].feedback.explanation").value("旧答案"));
    mvc.perform(as(c,body(put(flag),no))).andExpect(status().isOk());
    mvc.perform(get(list).param("favoritesOnly","true").session(c.session())).andExpect(jsonPath("$.data.total").value(0));
  }

  @Test
  void mistakeBookKeepsOneEntryAndPinsEachAttemptAfterDismissalAndReentry() throws Exception {
    Client c=login(), other=login();
    String course=course(c), otherCourse=course(c), root="/api/courses/"+course;
    String owner=db.queryForObject("SELECT owner_id FROM courses WHERE id=?",String.class,course);
    var opts=List.of(new QuestionBank.Option("a","TCP"),new QuestionBank.Option("b","UDP"));
    String q=questionBank.publish(owner,course,QuestionBank.Kind.SINGLE,
        new QuestionBank.Body("原题",opts,"a","旧解析"),new QuestionBank.Source(QuestionBank.Origin.UPLOAD,key(),null,List.of(),"题集.pdf","第 1 页"));
    String base=root+"/single-practices/",book=root+"/mistakes",detail=book+"/"+q,first=base+key();
    mvc.perform(as(c,body(put(first),Map.of("count",1)))).andExpect(status().isOk());
    for(int i=0;i<2;i++) mvc.perform(as(c,body(put(first+"/items/1"),Map.of("optionId","b")))).andExpect(status().isOk());
    mvc.perform(get(book).session(c.session())).andExpect(jsonPath("$.data.total").value(1)).andExpect(jsonPath("$.data.items[0].wrongCount").value(1));
    mvc.perform(get(book).session(other.session())).andExpect(status().isNotFound());
    mvc.perform(get("/api/courses/"+otherCourse+"/mistakes/"+q+"/attempts").session(c.session())).andExpect(status().isNotFound());
    mvc.perform(as(other,body(put(detail+"/dismissal"),Map.of("expectedCount",1)))).andExpect(status().isNotFound());
    questionBank.edit(owner,course,q,new QuestionBank.Edit(1,new QuestionBank.Body("新版",opts,"b","新解析")));
    String second=base+key();
    var target=Map.of("count",1,"mistakeScope",q);
    mvc.perform(as(c,body(put(second),target))).andExpect(jsonPath("$.data.items[0].version").value(2))
        .andExpect(jsonPath("$.data.items[0].feedback").doesNotExist());
    mvc.perform(as(c,body(put(second),Map.of("count",1,"mistakeScope","ALL")))).andExpect(status().isConflict());
    mvc.perform(as(c,body(put(second+"/items/1"),Map.of("optionId","a")))).andExpect(status().isOk());
    mvc.perform(as(c,body(put(detail+"/dismissal"),Map.of("expectedCount",1)))).andExpect(status().isConflict());
    String third=base+key();
    mvc.perform(as(c,body(put(third),Map.of("count",20,"mistakeScope","ALL")))).andExpect(jsonPath("$.data.items.length()").value(1));
    mvc.perform(as(c,body(put(third+"/items/1"),Map.of("optionId","b")))).andExpect(jsonPath("$.data.score.percent").value(100));
    mvc.perform(get(book).session(c.session())).andExpect(jsonPath("$.data.items[0].wrongCount").value(2))
        .andExpect(jsonPath("$.data.items[0].recentResult").value("CORRECT"));
    mvc.perform(get(third).session(c.session())).andExpect(jsonPath("$.data.items[0].canResolveMistake").value(true));
    mvc.perform(get(detail+"/attempts").session(c.session())).andExpect(jsonPath("$.data.length()").value(3))
        .andExpect(jsonPath("$.data[0].outcome").value("CORRECT")).andExpect(jsonPath("$.data[2].version").value(1));
    for(int i=0;i<2;i++) mvc.perform(as(c,body(put(detail+"/dismissal"),Map.of("expectedCount",2)))).andExpect(status().isNoContent());
    mvc.perform(as(c,body(put(first+"/items/1"),Map.of("optionId","b")))).andExpect(jsonPath("$.data.items[0].feedback.explanation").value("旧解析"));
    mvc.perform(get(book).session(c.session())).andExpect(jsonPath("$.data.total").value(0));
    mvc.perform(get(book+"/focuses").session(c.session()))
        .andExpect(jsonPath("$.data[0].active").value(0))
        .andExpect(jsonPath("$.data[0].historical").value(1))
        .andExpect(jsonPath("$.data[0].practiced").value(1));
    mvc.perform(get(book+"/focuses/unlinked").session(c.session()))
        .andExpect(jsonPath("$.data[0].wrongCount").value(2))
        .andExpect(jsonPath("$.data[0].recentResult").value("CORRECT"))
        .andExpect(jsonPath("$.data[0].active").value(false));
    mvc.perform(get(book+"/focuses/unlinked").session(other.session())).andExpect(status().isNotFound());
    mvc.perform(get(root+"/progress").session(c.session())).andExpect(jsonPath("$.data.practice.toReview").value(0));
    mvc.perform(as(c,body(put(base+key()),target))).andExpect(status().isUnprocessableEntity());
    mvc.perform(as(c,body(put(second),target))).andExpect(status().isOk());
    String fourth=base+key();
    mvc.perform(as(c,body(put(fourth),Map.of("count",1)))).andExpect(status().isOk());
    mvc.perform(as(c,body(put(fourth+"/items/1"),Map.of("optionId","a")))).andExpect(status().isOk());
    questionBank.delete(owner,course,q,2);
    mvc.perform(get(book).session(c.session())).andExpect(jsonPath("$.data.items[0].deleted").value(true))
        .andExpect(jsonPath("$.data.singleCount").value(0)).andExpect(jsonPath("$.data.items[0].wrongCount").value(3));
    mvc.perform(as(c,body(put(base+key()),target))).andExpect(status().isUnprocessableEntity());
    mvc.perform(get(detail+"/attempts").session(c.session())).andExpect(jsonPath("$.data.length()").value(4));
  }

  @Test
  void concurrentPracticeSubmissionsSkippingAndEarlyFinishKeepTheDenominator() throws Exception {
    Client c=login();
    String course=course(c),owner=db.queryForObject("SELECT owner_id FROM courses WHERE id=?",String.class,course);
    var options=List.of(new QuestionBank.Option("b","第二项"),new QuestionBank.Option("a","第一项"));
    for(int i=1;i<=3;i++) questionBank.publish(owner,course,QuestionBank.Kind.SINGLE,new QuestionBank.Body("单选 "+i,options,"a","解析"),
        new QuestionBank.Source(QuestionBank.Origin.UPLOAD,key(),null,List.of(),"练习.docx","第 "+i+" 题"));
    String url="/api/courses/"+course+"/single-practices/"+key();
    mvc.perform(as(c,body(put(url),Map.of("count",3)))).andExpect(status().isOk());
    var pool=Executors.newFixedThreadPool(2);
    try {
      Callable<Integer> submit=()->mvc.perform(as(c,body(put(url+"/items/1"),Map.of("optionId","a"))))
          .andReturn().getResponse().getStatus();
      for(var reply:pool.invokeAll(List.of(submit,submit))) assertThat(reply.get()).isEqualTo(200);
    } finally { pool.shutdownNow(); }
    mvc.perform(as(c,body(put(url+"/items/2"),Map.of("skip",true)))).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[1].feedback").doesNotExist());
    mvc.perform(as(c,put(url+"/finish"))).andExpect(jsonPath("$.data.score.percent").value(100))
        .andExpect(jsonPath("$.data.score.correct").value(1)).andExpect(jsonPath("$.data.score.graded").value(1))
        .andExpect(jsonPath("$.data.score.skipped").value(1)).andExpect(jsonPath("$.data.score.pending").value(1))
        .andExpect(jsonPath("$.data.items[2].feedback").doesNotExist());
    mvc.perform(as(c,body(put(url+"/items/3"),Map.of("optionId","b")))).andExpect(status().isConflict());
  }

  @Test
  void shortPracticeResumesDraftAndSelfAssessmentWithPinnedReference() throws Exception {
    Client c = login(), other = login();
    String course = course(c), owner = db.queryForObject("SELECT owner_id FROM courses WHERE id=?", String.class, course);
    String q = questionBank.publish(owner, course, QuestionBank.Kind.SHORT,
        new QuestionBank.Body("说明握手过程", List.of(), "参考答案甲", "解析甲"),
        new QuestionBank.Source(QuestionBank.Origin.UPLOAD, key(), null, List.of(), "协议.pdf", "题一"));
    String base = "/api/courses/" + course, id = key(), url = base + "/short-practices/" + id, item = url + "/items/1/";
    var first = data(mvc.perform(as(c, body(put(url), Map.of("count", 1)))).andExpect(status().isOk()).andReturn());
    assertThat(first.toString()).doesNotContain("参考答案甲", "解析甲");
    mvc.perform(get(base + "/single-practices/" + id).session(c.session())).andExpect(status().isNotFound());
    mvc.perform(get(url).session(other.session())).andExpect(status().isNotFound());
    var draft = Map.of("text", "发送 SYN", "expectedVersion", 0);
    mvc.perform(as(other, body(put(item + "draft"), draft))).andExpect(status().isNotFound());
    for (int i=0; i<2; i++) mvc.perform(as(c, body(put(item + "draft"), draft)))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.draftVersion").value(1));
    mvc.perform(as(c, body(put(item + "draft"), Map.of("text","旧窗口", "expectedVersion",0)))).andExpect(status().isConflict());
    mvc.perform(get(url).session(c.session())).andExpect(jsonPath("$.data.items[0].written.text").value("发送 SYN"))
        .andExpect(jsonPath("$.data.items[0].feedback").doesNotExist());
    questionBank.edit(owner, course, q, new QuestionBank.Edit(1, new QuestionBank.Body("新版", List.of(), "参考答案乙", "解析乙")));
    questionBank.delete(owner, course, q, 2);
    var rating = Map.of("rating", "PARTIAL");
    mvc.perform(as(c, body(put(item + "rating"), rating))).andExpect(status().isConflict());
    mvc.perform(as(c, body(put(item + "submit"), Map.of("expectedVersion",1,"text","  ")))).andExpect(status().isBadRequest());
    var answer = Map.of("text", "发送 SYN，再确认", "expectedVersion", 1);
    for (int i=0; i<2; i++) mvc.perform(as(c, body(put(item + "submit"), answer))).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.finished").value(false)).andExpect(jsonPath("$.data.items[0].feedback.reference").value("参考答案甲"));
    mvc.perform(get(url).session(c.session())).andExpect(jsonPath("$.data.items[0].outcome").value("REVEALED"));
    mvc.perform(get(base + "/practices").session(c.session())).andExpect(jsonPath("$.data[0].completed").value(0));
    mvc.perform(as(c, body(put(item + "draft"), draft))).andExpect(status().isConflict());
    for (int i=0; i<2; i++) mvc.perform(as(c, body(put(item + "rating"), rating))).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.finished").value(true)).andExpect(jsonPath("$.data.items[0].written.rating").value("PARTIAL"))
        .andExpect(jsonPath("$.data.score.graded").value(0)).andExpect(jsonPath("$.data.score.percent").isEmpty());
    mvc.perform(get(base+"/mistakes").session(c.session())).andExpect(jsonPath("$.data.total").value(1))
        .andExpect(jsonPath("$.data.items[0].wrongCount").value(1)).andExpect(jsonPath("$.data.shortCount").value(0));
    mvc.perform(as(c, body(put(item + "rating"), Map.of("rating","MASTERED")))).andExpect(status().isConflict());
    mvc.perform(get(base + "/single-practices").session(c.session())).andExpect(jsonPath("$.data.length()").value(0));
    mvc.perform(get(base + "/practices").session(c.session())).andExpect(jsonPath("$.data[0].completed").value(1));
  }

  @Test
  void uploadedShortQuestionsKeepUnratedAndSkippedAnswersOnEarlyFinish() throws Exception {
    Client c = login();
    String course = course(c), owner = db.queryForObject("SELECT owner_id FROM courses WHERE id=?", String.class, course);
    for (int i=1; i<=4; i++) questionBank.publish(owner,course,QuestionBank.Kind.SHORT,
        new QuestionBank.Body("简答 " + i,List.of(),"",""), new QuestionBank.Source(QuestionBank.Origin.UPLOAD,key(),null,List.of(),"题集.pdf","第 " + i + " 题"));
    String url = "/api/courses/"+course+"/short-practices/"+key(), items = url+"/items/";
    mvc.perform(as(c,body(put(url),Map.of("count",4,"origin","UPLOAD")))).andExpect(status().isOk());
    var answer=Map.of("text","我的回答","expectedVersion",0);
    mvc.perform(as(c,body(put(items+"1/submit"),answer))).andExpect(jsonPath("$.data.items[0].feedback.reference").value(""));
    mvc.perform(as(c,body(put(items+"1/rating"),Map.of("rating","UNFAMILIAR")))).andExpect(status().isOk());
    mvc.perform(as(c,body(put(items+"2/skip"),answer))).andExpect(status().isOk());
    mvc.perform(as(c,body(put(items+"3/submit"),answer))).andExpect(status().isOk());
    mvc.perform(as(c,body(put(items+"4/draft"),answer))).andExpect(status().isOk());
    String scopedResume = "/api/courses/"+course+"/study-resume";
    mvc.perform(get(scopedResume).param("bank","true").param("origin","MATERIAL").session(c.session()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.practice").isEmpty());
    mvc.perform(get(scopedResume).param("bank","true").param("origin","UPLOAD").session(c.session()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.practice.draftPage").value(4));
    for (String resume : List.of("/api/study-resume","/api/courses/"+course+"/study-resume"))
      mvc.perform(get(resume).session(c.session())).andExpect(status().isOk())
          .andExpect(jsonPath("$.data.practice.courseId").value(course))
          .andExpect(jsonPath("$.data.practice.draftPage").value(4))
          .andExpect(jsonPath("$.data.practice.worked").value(true));
    mvc.perform(as(c,put(url+"/finish"))).andExpect(jsonPath("$.data.finished").value(true))
        .andExpect(jsonPath("$.data.items[1].outcome").value("SKIPPED"))
        .andExpect(jsonPath("$.data.items[1].written.text").value("我的回答"))
        .andExpect(jsonPath("$.data.items[2].outcome").value("REVEALED"))
        .andExpect(jsonPath("$.data.items[3].written.text").value("我的回答"))
        .andExpect(jsonPath("$.data.score.pending").value(1)).andExpect(jsonPath("$.data.score.percent").isEmpty());
    mvc.perform(get("/api/courses/"+course+"/mistakes").session(c.session())).andExpect(jsonPath("$.data.total").value(1))
        .andExpect(jsonPath("$.data.shortCount").value(1)).andExpect(jsonPath("$.data.items[0].wrongCount").value(1));
    mvc.perform(get("/api/courses/"+course+"/progress").session(c.session()))
        .andExpect(jsonPath("$.data.practice.toReview").value(1))
        .andExpect(jsonPath("$.data.practice.shortToReview").value(1));
    mvc.perform(as(c,body(put(items+"3/rating"),Map.of("rating","MASTERED")))).andExpect(status().isConflict());
  }

  @Test
  void firstSaveCreatesExactlyOneDocumentPerPpt() throws Exception {
    Client c = login();
    String course = course(c);
    String material = upload(c, course, MaterialFixtures.deck(false), key()).path("materialId").asText();
    String endpoint = "/api/courses/" + course + "/notes/" + material;
    mvc.perform(as(c, body(put(endpoint), Map.of("markdown", "", "expectedVersion", 0))))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value(0));
    var first = Map.of("markdown", "# 标题\n\n  原样保留  \n", "expectedVersion", 0);
    for (int attempt = 0; attempt < 2; attempt++) {
      mvc.perform(as(c, body(put(endpoint), first))).andExpect(status().isOk())
          .andExpect(jsonPath("$.data.version").value(1))
          .andExpect(jsonPath("$.data.markdown").value(first.get("markdown")));
    }
    mvc.perform(as(c, body(put(endpoint), Map.of("markdown", "另一窗口首次保存", "expectedVersion", 0))))
        .andExpect(status().isConflict());
    assertThat(db.queryForObject(
        "SELECT COUNT(*) FROM material_notes WHERE course_id=?", Integer.class, course)).isEqualTo(1);
    drain();
  }

  @Test
  void retryKeepsStablePagesAndLastGoodPreview() throws Exception {
    previewSuccess();
    Client c = login();
    String course = course(c),
        id = upload(c, course, MaterialFixtures.deck(true), key()).path("materialId").asText();
    drain();
    var first = meta(c, id);
    String originalPdf = first.path("pdfUrl").asText(),
        slideId = slides(c, id).get(0).path("id").asText();
    doThrow(new ApiException(422, "PAGE_MAPPING_FAILED", "页码验证失败"))
        .when(converter)
        .convert(any(), any(), anyList(), any());
    String key = key();
    var job = retry(c, id, 1, "PREVIEW", key);
    assertThat(retry(c, id, 1, "PREVIEW", key).path("id")).isEqualTo(job.path("id"));
    drain();
    var failed = meta(c, id);
    assertThat(failed.at("/stages/PREVIEW/status").asText()).isEqualTo("FAILED");
    assertThat(failed.at("/capabilities/canReadPreview").asBoolean()).isTrue();
    assertThat(failed.path("pdfUrl").asText()).isEqualTo(originalPdf);
    mvc.perform(
            as(
                    c,
                    body(
                        post("/api/materials/" + id + "/processing-retries"),
                        Map.of("stage", "PREVIEW", "expectedVersion", 1)))
                .header("Idempotency-Key", key()))
        .andExpect(status().isConflict());
    previewSuccess();
    retry(c, id, 2, "PREVIEW", key());
    drain();
    assertThat(meta(c, id).at("/stages/PREVIEW/publishedRevision").asLong()).isEqualTo(3);
    assertThat(slides(c, id).get(0).path("id").asText()).isEqualTo(slideId);
    mvc.perform(get(originalPdf).session(c.session())).andExpect(status().isNotFound());
  }

  @Test
  void validationRejectsBadFilesAndMissingOwnership() throws Exception {
    Client c = login(), other = login();
    String course = course(c);
    mvc.perform(
            multipart("/api/courses/" + course + "/materials")
                .file(
                    new MockMultipartFile(
                        "file", "fake.pptx", "application/octet-stream", new byte[] {1, 2, 3}))
                .session(c.session())
                .header(c.header(), c.token())
                .header("Idempotency-Key", key()))
        .andExpect(status().isUnprocessableEntity());
    mvc.perform(
            multipart("/api/courses/" + course + "/materials")
                .file(
                    new MockMultipartFile(
                        "file", "old.ppt", "application/octet-stream", new byte[] {1}))
                .session(c.session())
                .header(c.header(), c.token())
                .header("Idempotency-Key", key()))
        .andExpect(status().isUnsupportedMediaType());
    mvc.perform(
            multipart("/api/courses/" + course + "/materials")
                .file(
                    new MockMultipartFile(
                        "file",
                        "huge.pptx",
                        "application/octet-stream",
                        new byte[20 * 1024 * 1024 + 1]))
                .session(c.session())
                .header(c.header(), c.token())
                .header("Idempotency-Key", key()))
        .andExpect(status().isPayloadTooLarge());
    mvc.perform(
            multipart("/api/courses/" + course + "/materials")
                .file(
                    new MockMultipartFile(
                        "file",
                        "sample.pptx",
                        "application/octet-stream",
                        MaterialFixtures.deck(true)))
                .session(other.session())
                .header(other.header(), other.token())
                .header("Idempotency-Key", key()))
        .andExpect(status().isNotFound());
    assertThat(
            db.queryForObject(
                "SELECT COUNT(*) FROM materials WHERE course_id=?", Integer.class, course))
        .isZero();
  }

  @Test
  void blankTextDoesNotBlockPreviewAndInterruptedWorkRecovers() throws Exception {
    previewSuccess();
    Client c = login();
    String id =
        upload(c, course(c), MaterialFixtures.deck(false), key()).path("materialId").asText();
    String
        job =
            db.queryForObject(
                "SELECT id FROM async_jobs WHERE target_id=? AND type='TEXT_EXTRACT'",
                String.class,
                id),
        token = key();
    db.update(
        "UPDATE async_jobs SET"
            + " status='RUNNING',attempt_count=1,lease_token=?,lease_until=TIMESTAMPADD(SECOND,-10,CURRENT_TIMESTAMP(3))"
            + " WHERE id=?",
        token,
        job);
    db.update(
        "INSERT INTO job_attempts(id,job_id,attempt_no,lease_token,started_at,outcome)"
            + " VALUES(?,?,1,?,CURRENT_TIMESTAMP(3),'RUNNING')",
        key(),
        job,
        token);
    pipeline.recover();
    assertThat(
            db.queryForObject("SELECT outcome FROM job_attempts WHERE job_id=?", String.class, job))
        .isEqualTo("INTERRUPTED");
    drain();
    assertThat(meta(c, id).at("/stages/TEXT/error/code").asText()).isEqualTo("NO_EXTRACTABLE_TEXT");
    assertThat(meta(c, id).at("/capabilities/canReadPreview").asBoolean()).isTrue();
  }

  @Test
  void deletionWhileConverterRunsCannotPublishStaleAssets() throws Exception {
    previewSuccess();
    Client c = login();
    String course = course(c),
        id = upload(c, course, MaterialFixtures.deck(true), key()).path("materialId").asText();
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    doAnswer(
            inv -> {
              entered.countDown();
              if (!release.await(20, TimeUnit.SECONDS))
                throw new IllegalStateException("test timeout");
              artifacts(inv.getArgument(1), inv.getArgument(2));
              return null;
            })
        .when(converter)
        .convert(any(), any(), anyList(), any());
    var executor = Executors.newSingleThreadExecutor();
    var worker =
        executor.submit(
            () -> {
              for (int i = 0; i < 50 && entered.getCount() > 0; i++) pipeline.runOne();
            });
    try {
      assertThat(entered.await(15, TimeUnit.SECONDS)).isTrue();
      mvc.perform(
              as(
                  c,
                  delete("/api/courses/" + course)
                      .param("expectedVersion", "1")
                      .header("Idempotency-Key", key())))
          .andExpect(status().isAccepted());
      mvc.perform(get("/api/materials/" + id).session(c.session()))
          .andExpect(status().isNotFound());
      release.countDown();
      worker.get(15, TimeUnit.SECONDS);
      drain();
      assertThat(storage.resolve(storage.courseKey(course))).doesNotExist();
      assertThat(
              db.queryForObject(
                  "SELECT COUNT(*) FROM file_assets WHERE material_id=? AND status='READY'",
                  Integer.class,
                  id))
          .isZero();
    } finally {
      release.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void failedCleanupCanBeRetriedWithoutResettingAttemptHistory() throws Exception {
    Client c = login(), other = login();
    String course = course(c);
    var result =
        data(
            mvc.perform(
                    as(
                        c,
                        delete("/api/courses/" + course)
                            .param("expectedVersion", "1")
                            .header("Idempotency-Key", key())))
                .andExpect(status().isAccepted())
                .andReturn());
    String id = result.path("id").asText();
    db.update(
        "UPDATE async_jobs SET"
            + " status='FAILED',attempt_count=3,error_code='STORAGE_UNAVAILABLE',error_message='暂时不可用'"
            + " WHERE id=?",
        id);
    mvc.perform(get("/api/cleanup-jobs").session(c.session()))
        .andExpect(jsonPath("$.data[0].id").value(id));
    mvc.perform(as(other, post("/api/jobs/" + id + "/retries").header("Idempotency-Key", key())))
        .andExpect(status().isNotFound());
    String retryKey = key();
    for (int i = 0; i < 2; i++)
      mvc.perform(as(c, post("/api/jobs/" + id + "/retries").header("Idempotency-Key", retryKey)))
          .andExpect(status().isAccepted());
    assertThat(
            db.queryForObject("SELECT max_attempts FROM async_jobs WHERE id=?", Integer.class, id))
        .isEqualTo(6);
    drain();
    mvc.perform(get("/api/jobs/" + id).session(c.session()))
        .andExpect(jsonPath("$.data.status").value("SUCCEEDED"))
        .andExpect(jsonPath("$.data.attemptCount").value(4));
  }

  @Test
  void expiredWorkerCannotPublishAfterRecovery() throws Exception {
    previewSuccess();
    Client c = login();
    String id =
        upload(c, course(c), MaterialFixtures.deck(true), key()).path("materialId").asText();
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    doAnswer(
            inv -> {
              entered.countDown();
              if (!release.await(20, TimeUnit.SECONDS))
                throw new IllegalStateException("test timeout");
              artifacts(inv.getArgument(1), inv.getArgument(2));
              return null;
            })
        .when(converter)
        .convert(any(), any(), anyList(), any());
    var executor = Executors.newSingleThreadExecutor();
    var worker =
        executor.submit(
            () -> {
              for (int i = 0; i < 50 && entered.getCount() > 0; i++) pipeline.runOne();
            });
    try {
      assertThat(entered.await(15, TimeUnit.SECONDS)).isTrue();
      String job =
          db.queryForObject(
              "SELECT id FROM async_jobs WHERE target_id=? AND type='PREVIEW_RENDER'",
              String.class,
              id);
      db.update(
          "UPDATE async_jobs SET lease_until=TIMESTAMPADD(SECOND,-10,CURRENT_TIMESTAMP(3)) WHERE"
              + " id=?",
          job);
      pipeline.recover();
      release.countDown();
      worker.get(15, TimeUnit.SECONDS);
      assertThat(meta(c, id).at("/capabilities/canReadPreview").asBoolean()).isFalse();
      assertThat(db.queryForObject("SELECT status FROM async_jobs WHERE id=?", String.class, job))
          .isEqualTo("QUEUED");
      previewSuccess();
      drain();
      assertThat(meta(c, id).at("/capabilities/canReadPreview").asBoolean()).isTrue();
      assertThat(
              db.queryForObject(
                  "SELECT attempt_count FROM async_jobs WHERE id=?", Integer.class, job))
          .isEqualTo(2);
    } finally {
      release.countDown();
      executor.shutdownNow();
    }
  }
}
