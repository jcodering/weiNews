package cn.weinews.chat.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class EmbeddingClientTest {
  private static final String MODEL = "qwen3.7-text-embedding-flash";
  private final JsonMapper json = JsonMapper.builder().build();
  private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
  private final List<String> authorizations = new CopyOnWriteArrayList<>();
  private final List<EmbeddingClient> clients = new ArrayList<>();
  private HttpServer server;
  private String base;
  private String mode = "normal";

  @BeforeEach
  void startProvider() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/compatible-mode/v1/embeddings",
        exchange -> {
          try (exchange) {
            JsonNode request = json.readTree(exchange.getRequestBody().readAllBytes());
            requests.add(request);
            authorizations.add(
                exchange.getRequestHeaders().getFirst("Authorization") == null
                    ? ""
                    : exchange.getRequestHeaders().getFirst("Authorization"));
            int status = mode.equals("unauthorized") ? 401 : 200;
            List<Map<String, Object>> data = new ArrayList<>();
            for (int i = request.path("input").size() - 1; i >= 0; i--) {
              int index = mode.equals("duplicate") ? 0 : i;
              List<Double> vector =
                  mode.equals("zero")
                      ? List.of(0.0, 0.0)
                      : mode.equals("dimensions") && requests.size() > 1
                          ? List.of(1.0, 2.0, 3.0)
                          : List.of(i + 1.0, 2.0);
              data.add(Map.of("index", index, "object", "embedding", "embedding", vector));
            }
            String response =
                mode.equals("malformed")
                    ? "{not-json"
                    : mode.equals("unauthorized")
                        ? "{\"error\":{\"message\":\"provider-private-secret\",\"type\":\"invalid_request_error\"}}"
                        : json.writeValueAsString(
                            Map.of(
                                "object",
                                "list",
                                "model",
                                MODEL,
                                "data",
                                data,
                                "usage",
                                Map.of("prompt_tokens", 10, "total_tokens", 10)));
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
          }
        });
    server.start();
    base = "http://127.0.0.1:" + server.getAddress().getPort() + "/compatible-mode/v1/";
  }

  @AfterEach
  void stopProvider() {
    clients.forEach(EmbeddingClient::close);
    server.stop(0);
  }

  @Test
  void openAiSdkUsesBailianModelBearerAuthAndFloatBatchesAndRestoresInputOrder() {
    EmbeddingClient client = client("test-bailian-key");
    List<String> texts = IntStream.range(0, 21).mapToObj(i -> "中文知识片段" + i).toList();
    List<List<Double>> vectors = client.embed(texts);
    assertThat(requests).hasSize(2);
    assertThat(requests.get(0).path("input").size()).isEqualTo(16);
    assertThat(requests.get(1).path("input").size()).isEqualTo(5);
    assertThat(requests.get(0).path("input").get(0).asString()).isEqualTo(texts.get(0));
    for (JsonNode request : requests) {
      assertThat(request.path("model").asString()).isEqualTo(MODEL);
      assertThat(request.path("encoding_format").asString()).isEqualTo("float");
      assertThat(request.has("dimensions")).isFalse();
    }
    assertThat(authorizations)
        .containsExactly("Bearer test-bailian-key", "Bearer test-bailian-key");
    assertThat(vectors).hasSize(21);
    assertThat(vectors.get(0)).containsExactly(1.0, 2.0);
    assertThat(vectors.get(15)).containsExactly(16.0, 2.0);
    assertThat(vectors.get(16)).containsExactly(1.0, 2.0);
  }

  @Test
  void localCompatibleServersStillWorkWithoutAnAuthorizationHeader() {
    assertThat(client("").embed(List.of("本地资料"))).hasSize(1);
    assertThat(authorizations).containsExactly("");
  }

  @Test
  void providerErrorsHideCredentialsAndResponseBodiesAndAreNotRetried() {
    mode = "unauthorized";
    assertThatThrownBy(() -> client("test-bailian-key").embed(List.of("资料")))
        .isInstanceOf(RagException.class)
        .hasMessageContaining("401")
        .hasMessageNotContaining("provider-private-secret")
        .hasMessageNotContaining("test-bailian-key");
    assertThat(requests).hasSize(1);
  }

  @Test
  void malformedResponsesReturnSafeErrors() {
    mode = "malformed";
    assertThatThrownBy(() -> client("test-bailian-key").embed(List.of("资料")))
        .isInstanceOf(RagException.class)
        .hasMessageContaining("返回格式有误")
        .hasMessageNotContaining("not-json");
  }

  @Test
  void duplicateIndexesAndZeroVectorsAreRejected() {
    mode = "duplicate";
    assertThatThrownBy(() -> client("").embed(List.of("资料一", "资料二")))
        .isInstanceOf(RagException.class)
        .hasMessageContaining("返回格式有误");
    mode = "zero";
    assertThatThrownBy(() -> client("").embed(List.of("资料")))
        .isInstanceOf(RagException.class)
        .hasMessageContaining("零向量");
  }

  @Test
  void dimensionsMustMatchAcrossBatches() {
    mode = "dimensions";
    assertThatThrownBy(() -> client("").embed(java.util.Collections.nCopies(17, "资料")))
        .isInstanceOf(RagException.class)
        .hasMessageContaining("维度不一致");
  }

  @Test
  void bailianNeedsItsOwnApiKeyButLocalEmbeddingDoesNot() {
    String url = "https://test-workspace.cn-beijing.maas.aliyuncs.com/compatible-mode/v1";
    RagProperties missingKey = properties(url, "");
    assertThat(missingKey.embeddingConfigured()).isFalse();
    EmbeddingClient client = new EmbeddingClient(missingKey);
    clients.add(client);
    assertThatThrownBy(() -> client.embed(List.of("资料")))
        .isInstanceOf(RagException.class)
        .hasMessageContaining("DASHSCOPE_API_KEY");
    assertThat(properties(url, "bailian-key").embeddingConfigured()).isTrue();
    assertThat(properties(base, "").embeddingConfigured()).isTrue();
    assertThat(requests).isEmpty();
  }

  private EmbeddingClient client(String key) {
    EmbeddingClient client = new EmbeddingClient(properties(base, key));
    clients.add(client);
    return client;
  }

  private RagProperties properties(String url, String key) {
    return new RagProperties(
        true, "unused", "http://localhost:6333", "test", "", url, key, MODEL, 4, .5);
  }
}
