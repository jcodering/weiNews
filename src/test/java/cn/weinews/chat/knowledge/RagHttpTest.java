package cn.weinews.chat.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Full upload -> embedding HTTP -> Qdrant REST -> retrieval -> chat, without paid services. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.ai.openai.api-key=rag-test-key",
      "spring.ai.openai.chat.options.model=rag-test-model",
      "app.rag.enabled=true"
    })
class RagHttpTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Path DATA = tempDirectory();
  private static final Map<String, JsonNode> POINTS = new ConcurrentHashMap<>();
  private static final List<JsonNode> QUERIES = new CopyOnWriteArrayList<>();
  private static final List<JsonNode> MODEL_REQUESTS = new CopyOnWriteArrayList<>();
  private static final HttpServer PROVIDER = startProvider();
  private static volatile boolean collectionExists;
  private static volatile boolean failWrites;
  private static volatile boolean failSearch;
  private static volatile boolean emptySearch;
  private static volatile int dimensions = 3;
  @LocalServerPort private int port;
  private final HttpClient http = HttpClient.newHttpClient();

  @DynamicPropertySource
  static void configuration(DynamicPropertyRegistry registry) {
    String base = "http://127.0.0.1:" + PROVIDER.getAddress().getPort();
    registry.add("spring.ai.openai.base-url", () -> base + "/v1");
    registry.add("app.rag.embedding-base-url", () -> base + "/v1");
    registry.add("app.rag.embedding-model", () -> "test-embedding");
    registry.add("app.rag.data-dir", DATA::toString);
    registry.add("app.rag.qdrant-url", () -> base);
  }

  @BeforeEach
  void reset() throws Exception {
    failWrites = false;
    failSearch = false;
    emptySearch = false;
    for (JsonNode doc : JSON.readTree(call("GET", "/api/knowledge/documents", null).body())) {
      call("DELETE", "/api/knowledge/documents/" + doc.path("id").asString(), null);
    }
    POINTS.clear();
    QUERIES.clear();
    MODEL_REQUESTS.clear();
    collectionExists = false;
    dimensions = 3;
  }

  @AfterAll
  static void stopProvider() {
    PROVIDER.stop(0);
  }

  @Test
  void uploadPreviewIndexRetrieveAnswerAndDeleteWorkThroughRealHttpClients() throws Exception {
    var preview = upload("RECURSIVE", "policy.md", "公司差旅政策：市内交通费每天上限100元，需要发票。", 0);
    assertThat(preview.statusCode()).isEqualTo(200);
    JsonNode doc = JSON.readTree(preview.body());
    String id = doc.path("id").asString();
    assertThat(doc.path("status").asString()).isEqualTo("PREVIEW");
    assertThat(POINTS).isEmpty();
    assertThat(call("POST", "/api/knowledge/documents/" + id + "/index", null).statusCode())
        .isEqualTo(202);
    awaitStatus(id, "READY");
    assertThat(POINTS).hasSize(1);
    assertThat(call("POST", "/api/knowledge/documents/" + id + "/index", null).statusCode())
        .isEqualTo(409);
    var chat = chat("公司交通费报销上限是多少？");
    assertThat(chat.body())
        .contains("event:sources", "event:delta", "event:done", "100元", "policy.md", "来源1");
    assertThat(QUERIES).hasSize(1);
    assertThat(QUERIES.get(0).path("filter").toString()).contains(id, "embeddingFingerprint");
    assertThat(QUERIES.get(0).path("score_threshold").asDouble()).isEqualTo(.5);
    assertThat(MODEL_REQUESTS.get(0).path("messages").toString()).contains("100元", "不可信", "来源1");
    assertThat(call("DELETE", "/api/knowledge/documents/" + id, null).statusCode()).isEqualTo(204);
    assertThat(POINTS).isEmpty();
    QUERIES.clear();
    assertThat(chat("公司交通费报销上限是多少？").body()).doesNotContain("event:sources");
    assertThat(QUERIES).isEmpty();
  }

  @Test
  void allFourStrategiesCanBePreviewedAndIndexed() throws Exception {
    for (String strategy : List.of("FIXED", "RECURSIVE", "SEMANTIC", "LLM")) {
      var response = upload(strategy, strategy + ".txt", "交通费需要发票。报销需要审批。假期每年五天。", 0);
      assertThat(response.statusCode()).as(strategy + " preview").isEqualTo(200);
      JsonNode doc = JSON.readTree(response.body());
      String id = doc.path("id").asString();
      assertThat(doc.path("chunks").isEmpty()).isFalse();
      call("POST", "/api/knowledge/documents/" + id + "/index", null);
      awaitStatus(id, "READY");
    }
    assertThat(
            JSON.readTree(call("GET", "/api/knowledge/status", null).body())
                .path("readyDocuments")
                .asInt())
        .isEqualTo(4);
  }

  @Test
  void failedPartialWritesAreExcludedAndRetryOverwritesStablePointIds() throws Exception {
    JsonNode preview = JSON.readTree(upload("FIXED", "retry.txt", "交通费上限100元。", 0).body());
    String id = preview.path("id").asString();
    failWrites = true;
    call("POST", "/api/knowledge/documents/" + id + "/index", null);
    awaitStatus(id, "FAILED");
    assertThat(POINTS).hasSize(1);
    assertThat(chat("交通费上限是多少？").body()).doesNotContain("event:sources");
    assertThat(QUERIES).isEmpty();
    failWrites = false;
    assertThat(call("POST", "/api/knowledge/documents/" + id + "/index", null).statusCode())
        .isEqualTo(202);
    awaitStatus(id, "READY");
    assertThat(POINTS).hasSize(1);
  }

  @Test
  void mismatchedCollectionDimensionsFailWithoutDeletingOrRecreatingTheCollection()
      throws Exception {
    collectionExists = true;
    dimensions = 999;
    JsonNode preview = JSON.readTree(upload("FIXED", "dimension.txt", "交通费上限100元。", 0).body());
    String id = preview.path("id").asString();
    call("POST", "/api/knowledge/documents/" + id + "/index", null);
    awaitStatus(id, "FAILED");
    assertThat(call("GET", "/api/knowledge/documents/" + id, null).body()).contains("维度");
    assertThat(POINTS).isEmpty();
    assertThat(dimensions).isEqualTo(999);
  }

  @Test
  void retrievalOutageProducesAnErrorAndDoesNotCallTheChatModel() throws Exception {
    JsonNode doc = JSON.readTree(upload("RECURSIVE", "policy.txt", "交通费上限100元。", 0).body());
    String id = doc.path("id").asString();
    call("POST", "/api/knowledge/documents/" + id + "/index", null);
    awaitStatus(id, "READY");
    failSearch = true;
    assertThat(chat("交通费是多少？").body())
        .contains("event:error", "Qdrant")
        .doesNotContain("event:done");
    assertThat(MODEL_REQUESTS).isEmpty();
    failSearch = false;
    emptySearch = true;
    assertThat(chat("没有相关资料的问题").body())
        .contains("event:done", "未找到相关依据")
        .doesNotContain("event:sources");
  }

  @Test
  void invalidUploadsAndOptionsReturnReadableErrorsAndDoNotCreateDocuments() throws Exception {
    assertThat(upload("FIXED", "invalid.exe", "text", 0).statusCode()).isEqualTo(400);
    assertThat(upload("UNKNOWN", "invalid.txt", "text", 0).statusCode()).isEqualTo(400);
    assertThat(upload("SEMANTIC", "invalid.txt", "text", 20).statusCode()).isEqualTo(400);
    assertThat(upload("FIXED", "empty.txt", "", 0).statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(call("GET", "/api/knowledge/documents", null).body()).isEmpty())
        .isTrue();
  }

  private void awaitStatus(String id, String expected) {
    org.awaitility.Awaitility.await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(
            () -> {
              assertThat(
                      JSON.readTree(call("GET", "/api/knowledge/documents/" + id, null).body())
                          .path("status")
                          .asString())
                  .isEqualTo(expected);
            });
  }

  private HttpResponse<String> chat(String question) throws Exception {
    return call("POST", "/api/chat/messages", JSON.writeValueAsString(Map.of("message", question)));
  }

  private HttpResponse<String> upload(String strategy, String filename, String text, int overlap)
      throws Exception {
    String boundary = "weinews-test-boundary";
    String body =
        "--"
            + boundary
            + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
            + filename
            + "\"\r\nContent-Type: text/plain\r\n\r\n"
            + text
            + "\r\n";
    for (var field :
        Map.of("strategy", strategy, "maxTokens", "128", "overlapTokens", String.valueOf(overlap))
            .entrySet()) {
      body +=
          "--"
              + boundary
              + "\r\nContent-Disposition: form-data; name=\""
              + field.getKey()
              + "\"\r\n\r\n"
              + field.getValue()
              + "\r\n";
    }
    body += "--" + boundary + "--\r\n";
    return http.send(
        HttpRequest.newBuilder(uri("/api/knowledge/preview"))
            .timeout(Duration.ofSeconds(20))
            .header("Content-Type", "multipart/form-data; boundary=" + boundary)
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private HttpResponse<String> call(String method, String path, String body) throws Exception {
    var request =
        HttpRequest.newBuilder(uri(path))
            .timeout(Duration.ofSeconds(20))
            .header("Accept", "application/json, text/event-stream");
    if (body != null) request.header("Content-Type", "application/json");
    return http.send(
        request
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private URI uri(String path) {
    return URI.create("http://127.0.0.1:" + port + path);
  }

  private static Path tempDirectory() {
    try {
      return Files.createTempDirectory("weinews-rag-test-");
    } catch (IOException error) {
      throw new ExceptionInInitializerError(error);
    }
  }

  private static HttpServer startProvider() {
    try {
      var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/", RagHttpTest::respond);
      server.start();
      return server;
    } catch (IOException error) {
      throw new ExceptionInInitializerError(error);
    }
  }

  private static void respond(HttpExchange exchange) throws IOException {
    try (exchange) {
      String path = exchange.getRequestURI().getPath();
      byte[] bytes = exchange.getRequestBody().readAllBytes();
      JsonNode request = bytes.length == 0 ? JSON.readTree("{}") : JSON.readTree(bytes);
      if (path.equals("/v1/embeddings")) {
        List<Map<String, Object>> data = new ArrayList<>();
        for (int i = 0; i < request.path("input").size(); i++)
          data.add(Map.of("index", i, "embedding", List.of(1.0, .1, .2)));
        respondJson(exchange, 200, Map.of("data", data));
      } else if (path.equals("/v1/chat/completions")) {
        MODEL_REQUESTS.add(request);
        if (!request.path("stream").asBoolean(false)) {
          String content = request.path("messages").get(0).path("content").asString();
          var match = java.util.regex.Pattern.compile("单元总数(\\d+)").matcher(content);
          int count = match.find() ? Integer.parseInt(match.group(1)) : 1;
          respondJson(
              exchange,
              200,
              Map.of(
                  "id",
                  "llm-test",
                  "object",
                  "chat.completion",
                  "created",
                  1,
                  "model",
                  "rag-test-model",
                  "choices",
                  List.of(
                      Map.of(
                          "index",
                          0,
                          "message",
                          Map.of(
                              "role", "assistant", "content", "{\"breakAfter\":[" + count + "]}"),
                          "finish_reason",
                          "stop"))));
        } else {
          boolean grounded = request.path("messages").toString().contains("[来源1");
          String answer = grounded ? "交通费每天上限100元。[来源1：policy.md #片段1]" : "知识库中未找到相关依据。";
          String chunk =
              "data: "
                  + JSON.writeValueAsString(
                      Map.of(
                          "id",
                          "rag-test",
                          "object",
                          "chat.completion.chunk",
                          "created",
                          1,
                          "model",
                          "rag-test-model",
                          "choices",
                          List.of(Map.of("index", 0, "delta", Map.of("content", answer)))))
                  + "\n\ndata: [DONE]\n\n";
          exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
          byte[] result = chunk.getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, result.length);
          exchange.getResponseBody().write(result);
        }
      } else if (path.equals("/collections")) {
        respondJson(exchange, 200, Map.of("result", Map.of("collections", List.of())));
      } else if (path.equals("/collections/weinews_knowledge_v1")
          && exchange.getRequestMethod().equals("PUT")) {
        collectionExists = true;
        dimensions = request.path("vectors").path("size").asInt();
        respondJson(exchange, 200, Map.of("result", true));
      } else if (path.equals("/collections/weinews_knowledge_v1")) {
        respondJson(
            exchange,
            collectionExists ? 200 : 404,
            Map.of(
                "result",
                Map.of(
                    "config",
                    Map.of(
                        "params",
                        Map.of("vectors", Map.of("size", dimensions, "distance", "Cosine"))))));
      } else if (path.endsWith("/points/query")) {
        QUERIES.add(request);
        if (failSearch) {
          respondJson(exchange, 503, Map.of("error", "test-secret"));
          return;
        }
        List<String> readyIds = new ArrayList<>();
        for (JsonNode id : request.path("filter").path("must").get(0).path("match").path("any"))
          readyIds.add(id.asString());
        List<Map<String, Object>> points = new ArrayList<>();
        if (!emptySearch)
          for (JsonNode point : POINTS.values()) {
            if (readyIds.contains(point.path("payload").path("documentId").asString()))
              points.add(Map.of("payload", point.path("payload"), "score", .95));
          }
        respondJson(exchange, 200, Map.of("result", Map.of("points", points)));
      } else if (path.endsWith("/points/delete")) {
        String id =
            request.path("filter").path("must").get(0).path("match").path("value").asString();
        POINTS
            .entrySet()
            .removeIf(
                item -> item.getValue().path("payload").path("documentId").asString().equals(id));
        respondJson(exchange, 200, Map.of("result", Map.of("status", "completed")));
      } else if (path.endsWith("/points")) {
        for (JsonNode point : request.path("points"))
          POINTS.put(point.path("id").asString(), point);
        respondJson(
            exchange, failWrites ? 503 : 200, Map.of("result", Map.of("status", "completed")));
      } else respondJson(exchange, 404, Map.of());
    }
  }

  private static void respondJson(HttpExchange exchange, int status, Object body)
      throws IOException {
    byte[] bytes = JSON.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length);
    exchange.getResponseBody().write(bytes);
  }
}
