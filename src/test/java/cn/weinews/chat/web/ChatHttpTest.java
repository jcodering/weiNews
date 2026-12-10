package cn.weinews.chat.web;

import static org.assertj.core.api.Assertions.assertThat;

import cn.weinews.chat.weather.WeatherStub;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Exercises the real HTTP server and Spring AI OpenAI adapter against a local model stub. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "app.rag.enabled=false",
      "spring.ai.openai.api-key=test-only-key",
      "spring.ai.openai.chat.options.model=test-model"
    })
class ChatHttpTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final List<JsonNode> REQUESTS = new CopyOnWriteArrayList<>();
  private static final HttpServer PROVIDER = startProvider();
  private static final WeatherStub WEATHER = new WeatherStub();

  @LocalServerPort private int port;
  private HttpClient client;

  @DynamicPropertySource
  static void providerAddress(DynamicPropertyRegistry registry) {
    registry.add(
        "spring.ai.openai.base-url",
        () -> "http://127.0.0.1:" + PROVIDER.getAddress().getPort() + "/v1");
    registry.add("app.weather.geocoding-base-url", WEATHER::baseUrl);
    registry.add("app.weather.forecast-base-url", WEATHER::baseUrl);
  }

  @BeforeEach
  void resetClient() {
    REQUESTS.clear();
    WEATHER.requests.clear();
    WEATHER.responseStatus = 200;
    client = newClient();
  }

  @AfterAll
  static void stopProvider() {
    PROVIDER.stop(0);
    WEATHER.close();
  }

  @Test
  void streamsChineseTokensAndSendsPreviousTurnsToTheModel() throws Exception {
    HttpResponse<String> first = post(client, "你好");
    assertThat(first.statusCode()).isEqualTo(200);
    assertThat(first.headers().firstValue("content-type").orElseThrow())
        .contains("text/event-stream");
    assertThat(first.body()).contains("event:delta", "event:done");
    assertThat(contents(first.body())).containsExactly("你", "好\n世界", "");

    assertThat(post(client, "我刚才说了什么？").statusCode()).isEqualTo(200);
    JsonNode messages = REQUESTS.get(1).path("messages");
    assertThat(messages.size()).isEqualTo(4);
    assertThat(messages.toString()).contains("WeiNews 智能问答助手");
    assertThat(messages.toString()).contains("你好", "你好", "我刚才说了什么？");
    assertThat(history(client).size()).isEqualTo(4);
  }

  @Test
  void sessionsAreIsolatedAndClearingOnlyResetsTheCurrentSession() throws Exception {
    HttpClient other = newClient();
    post(client, "我是甲");
    assertThat(history(other).isEmpty()).isTrue();
    post(other, "我是乙");
    assertThat(REQUESTS.get(1).path("messages").size()).isEqualTo(2);

    HttpResponse<String> cleared = request(client, "DELETE", "/api/chat/history", null);
    assertThat(cleared.statusCode()).isEqualTo(200);
    assertThat(history(client).isEmpty()).isTrue();
    assertThat(history(other).size()).isEqualTo(2);
    post(client, "重新开始");
    assertThat(REQUESTS.get(2).path("messages").size()).isEqualTo(2);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "\n\t"})
  void blankQuestionsReturn400WithoutCallingTheModel(String input) throws Exception {
    HttpResponse<String> response = post(client, input);
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(response.body()).contains("请输入问题");
    assertThat(REQUESTS).isEmpty();
  }

  @Test
  void oversizedQuestionsReturn400() throws Exception {
    assertThat(post(client, "字".repeat(8001)).statusCode()).isEqualTo(400);
    assertThat(REQUESTS).isEmpty();
  }

  @Test
  void malformedJsonReturnsAReadableError() throws Exception {
    HttpResponse<String> response = request(client, "POST", "/api/chat/messages", "{");
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(response.body()).contains("请求格式有误");
    assertThat(REQUESTS).isEmpty();
  }

  @Test
  void providerFailureIsAnSseErrorAndDoesNotPolluteFutureContext() throws Exception {
    HttpResponse<String> response = post(client, "触发失败");
    assertThat(response.body()).contains("event:error").doesNotContain("test-provider-secret");
    assertThat(history(client).isEmpty()).isTrue();
    assertThat(post(client, "重新提问").body()).contains("event:done");
    assertThat(REQUESTS.get(1).path("messages").size()).isEqualTo(2);
  }

  @Test
  void modelCallsLangChainWeatherToolsThenStreamsAnAnswerBasedOnTheRealToolResults()
      throws Exception {
    HttpResponse<String> response = post(client, "北京明天天气怎么样？");

    assertThat(response.body()).contains("event:done").doesNotContain("event:error");
    assertThat(String.join("", contents(response.body())))
        .contains("北京", "2026-12-03", "小雨", "80", "Open-Meteo");
    assertThat(REQUESTS).hasSize(3);
    JsonNode functions = REQUESTS.get(0).path("tools");
    assertThat(functions.toString())
        .contains("searchWeatherLocations", "getWeatherForecast", "startDayOffset");
    assertThat(REQUESTS.get(1).path("messages").get(3).path("role").asString()).isEqualTo("tool");
    assertThat(REQUESTS.get(2).path("messages").get(5).path("content").asString())
        .contains("2026-12-03", "小雨", "80", "Asia/Shanghai");
    assertThat(WEATHER.requests).hasSize(3);
    assertThat(history(client).size()).isEqualTo(2);
    assertThat(history(client).get(1).path("content").asString()).contains("小雨");
  }

  @Test
  void weatherOutageIsReturnedToTheModelWithoutInventingAWeatherReport() throws Exception {
    WEATHER.responseStatus = 503;

    HttpResponse<String> response = post(client, "北京明天天气怎么样？");

    assertThat(response.body()).contains("event:done");
    assertThat(String.join("", contents(response.body())))
        .contains("天气服务暂时不可用")
        .doesNotContain("小雨", "80%");
    assertThat(REQUESTS).hasSize(2);
    assertThat(WEATHER.requests).hasSize(1);
  }

  @Test
  void repeatedModelToolCallsAreBoundedAndDoNotSaveAnIncompleteTurn() throws Exception {
    HttpResponse<String> response = post(client, "测试工具循环");

    assertThat(response.body()).contains("event:error").doesNotContain("event:done");
    assertThat(REQUESTS).hasSize(9);
    assertThat(WEATHER.requests).hasSize(8);
    assertThat(history(client).isEmpty()).isTrue();
    assertThat(post(client, "重新提问").body()).contains("event:done");
  }

  @Test
  void modelQueriesStaticOrdersAndReceivesOnlyTheMatchingOrder() throws Exception {
    HttpResponse<String> response = post(client, "查询订单 202612020001");

    assertThat(response.body()).contains("event:done").doesNotContain("event:error");
    assertThat(String.join("", contents(response.body())))
        .contains("202612020001", "无线蓝牙耳机", "199", "已发货", "静态演示数据")
        .doesNotContain("机械键盘");
    assertThat(REQUESTS).hasSize(2);
    assertThat(REQUESTS.get(0).path("tools").toString())
        .contains("queryOrder", "orderNo", "searchWeatherLocations", "getWeatherForecast");
    JsonNode result = REQUESTS.get(1).path("messages").get(3);
    assertThat(result.path("role").asString()).isEqualTo("tool");
    assertThat(
            JSON.readTree(result.path("content").asString())
                .path("order")
                .path("orderNo")
                .asString())
        .isEqualTo("202612020001");
    assertThat(WEATHER.requests).isEmpty();
    assertThat(history(client).size()).isEqualTo(2);
  }

  @Test
  void aBareOrderNumberCanTriggerTheOrderTool() throws Exception {
    HttpResponse<String> response = post(client, "202612020002");

    assertThat(response.body()).contains("event:done");
    assertThat(String.join("", contents(response.body()))).contains("202612020002", "机械键盘", "待发货");
    assertThat(REQUESTS).hasSize(2);
    assertThat(WEATHER.requests).isEmpty();
  }

  @Test
  void unknownOrderAfterASuccessfulLookupDoesNotReuseThePreviousOrder() throws Exception {
    post(client, "查询订单 202612020001");
    HttpResponse<String> response = post(client, "查询订单 999999999999");

    assertThat(response.body()).contains("event:done").doesNotContain("event:error");
    assertThat(String.join("", contents(response.body())))
        .contains("没有查到该订单，请核对订单号")
        .doesNotContain("无线蓝牙耳机", "已发货");
    assertThat(REQUESTS).hasSize(4);
    JsonNode lastMessages = REQUESTS.get(3).path("messages");
    JsonNode result =
        JSON.readTree(lastMessages.get(lastMessages.size() - 1).path("content").asString());
    assertThat(result.path("status").asString()).isEqualTo("NOT_FOUND");
    assertThat(result.has("order")).isFalse();
    assertThat(WEATHER.requests).isEmpty();
  }

  @Test
  void asksForAMissingOrderNumberWithoutExecutingAQuery() throws Exception {
    HttpResponse<String> response = post(client, "帮我查询订单");

    assertThat(String.join("", contents(response.body()))).contains("请提供订单号");
    assertThat(REQUESTS).hasSize(1);
    assertThat(REQUESTS.get(0).path("messages").get(0).path("content").asString())
        .contains("queryOrder", "先询问用户");
    assertThat(WEATHER.requests).isEmpty();
  }

  @Test
  void servesTheChatPageAndExposesModelConfigurationWithoutCredentials() throws Exception {
    HttpResponse<String> page = request(client, "GET", "/", null);
    assertThat(page.statusCode()).isEqualTo(200);
    assertThat(page.body()).contains("你好，今天想聊些什么？", "lang=\"zh-CN\"");
    HttpResponse<String> config = request(client, "GET", "/api/config", null);
    assertThat(config.statusCode()).isEqualTo(200);
    assertThat(config.headers().firstValue("cache-control")).contains("no-store");
    assertThat(JSON.readTree(config.body()).path("configured").asBoolean()).isTrue();
    assertThat(config.body()).contains("test-model").doesNotContain("test-only-key");
  }

  private HttpResponse<String> post(HttpClient http, String message) throws Exception {
    return request(
        http, "POST", "/api/chat/messages", JSON.writeValueAsString(Map.of("message", message)));
  }

  private JsonNode history(HttpClient http) throws Exception {
    return JSON.readTree(request(http, "GET", "/api/chat/history", null).body());
  }

  private HttpResponse<String> request(HttpClient http, String method, String path, String body)
      throws Exception {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(10))
            .header("Accept", "text/event-stream, application/json, text/html");
    if (body != null) {
      builder.header("Content-Type", "application/json");
    }
    return http.send(
        builder
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private static HttpClient newClient() {
    return HttpClient.newBuilder()
        .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
        .connectTimeout(Duration.ofSeconds(5))
        .build();
  }

  private static List<String> contents(String sse) {
    return sse.lines()
        .filter(line -> line.startsWith("data:"))
        .map(line -> JSON.readTree(line.substring(5).strip()).path("content").asString())
        .toList();
  }

  private static HttpServer startProvider() {
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/v1/chat/completions", ChatHttpTest::respond);
      server.start();
      return server;
    } catch (IOException error) {
      throw new ExceptionInInitializerError(error);
    }
  }

  private static void respond(HttpExchange exchange) throws IOException {
    try (exchange) {
      JsonNode request = JSON.readTree(exchange.getRequestBody().readAllBytes());
      REQUESTS.add(request);
      JsonNode messages = request.path("messages");
      JsonNode lastMessage = messages.get(messages.size() - 1);
      String question = lastMessage.path("content").asString();
      if (messages.toString().contains("测试工具循环")) {
        streamToolCall(
            exchange,
            "loop-" + REQUESTS.size(),
            "searchWeatherLocations",
            "{\"city\":\"北京\",\"countryCode\":\"CN\"}");
        return;
      }
      if (lastMessage.path("role").asString().equals("tool")) {
        JsonNode toolResult = JSON.readTree(question);
        if (toolResult.path("source").asString().equals("本服务静态演示数据")) {
          if (toolResult.path("status").asString().equals("NOT_FOUND")) {
            streamText(exchange, List.of(toolResult.path("message").asString()));
          } else {
            JsonNode order = toolResult.path("order");
            streamText(
                exchange,
                List.of(
                    "静态演示数据：订单"
                        + order.path("orderNo").asString()
                        + "，商品"
                        + order.path("productName").asString()
                        + "，总金额"
                        + order.path("totalAmountCny").asString()
                        + "元，状态"
                        + order.path("orderStatus").asString()));
          }
          return;
        }
        if (!toolResult.path("status").asString().equals("SUCCESS")) {
          streamText(exchange, List.of("天气服务暂时不可用，请稍后重试。"));
        } else if (toolResult.has("locations")) {
          streamToolCall(
              exchange,
              "weather-forecast",
              "getWeatherForecast",
              "{\"locationId\":1816670,\"startDayOffset\":1,\"days\":1}");
        } else {
          JsonNode day = toolResult.path("daily").get(0);
          streamText(
              exchange,
              List.of(
                  "北京 "
                      + day.path("date").asString()
                      + "："
                      + day.path("weather").asString()
                      + "，降水概率"
                      + day.path("precipitationProbabilityPercent").asInt()
                      + "%。（来源：Open-Meteo）"));
        }
        return;
      }
      if (question.equals("帮我查询订单")) {
        streamText(exchange, List.of("请提供订单号。"));
        return;
      }
      if (question.startsWith("查询订单 ") || question.matches("[0-9]{12}")) {
        String number = question.replace("查询订单 ", "");
        streamToolCall(
            exchange,
            "order-query",
            "queryOrder",
            JSON.writeValueAsString(Map.of("orderNo", number)));
        return;
      }
      if (question.equals("北京明天天气怎么样？")) {
        streamToolCall(
            exchange,
            "weather-search",
            "searchWeatherLocations",
            "{\"city\":\"北京\",\"countryCode\":\"CN\"}");
        return;
      }
      if (question.equals("触发失败")) {
        byte[] error =
            "{\"error\":{\"message\":\"test-provider-secret\",\"type\":\"server_error\"}}"
                .getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(500, error.length);
        exchange.getResponseBody().write(error);
        return;
      }
      streamText(exchange, List.of("你", "好\n世界"));
    }
  }

  private static void streamText(HttpExchange exchange, List<String> tokens) throws IOException {
    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
    exchange.sendResponseHeaders(200, 0);
    for (String token : tokens) {
      String chunk =
          "data: {\"id\":\"test\",\"object\":\"chat.completion.chunk\",\"created\":1,"
              + "\"model\":\"test-model\",\"choices\":[{\"index\":0,\"delta\":{\"content\":"
              + JSON.writeValueAsString(token)
              + "},\"finish_reason\":null}]}\n\n";
      exchange.getResponseBody().write(chunk.getBytes(StandardCharsets.UTF_8));
      exchange.getResponseBody().flush();
    }
    String end =
        "data: {\"id\":\"test\",\"object\":\"chat.completion.chunk\",\"created\":1,"
            + "\"model\":\"test-model\",\"choices\":[{\"index\":0,\"delta\":{},"
            + "\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n";
    exchange.getResponseBody().write(end.getBytes(StandardCharsets.UTF_8));
  }

  private static void streamToolCall(
      HttpExchange exchange, String id, String name, String arguments) throws IOException {
    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
    exchange.sendResponseHeaders(200, 0);
    // Split JSON arguments across streaming chunks, as providers commonly do.
    int middle = arguments.length() / 2;
    String first =
        "data: {\"id\":\"test\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"test-model\","
            + "\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"tool_calls\":[{\"index\":0,\"id\":"
            + JSON.writeValueAsString(id)
            + ",\"type\":\"function\",\"function\":{\"name\":"
            + JSON.writeValueAsString(name)
            + ",\"arguments\":"
            + JSON.writeValueAsString(arguments.substring(0, middle))
            + "}}]},\"finish_reason\":null}]}\n\n";
    String second =
        "data: {\"id\":\"test\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"test-model\","
            + "\"choices\":[{\"index\":0,\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":"
            + JSON.writeValueAsString(arguments.substring(middle))
            + "}}]},\"finish_reason\":null}]}\n\n";
    String end =
        "data: {\"id\":\"test\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"test-model\","
            + "\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\ndata: [DONE]\n\n";
    exchange.getResponseBody().write((first + second + end).getBytes(StandardCharsets.UTF_8));
  }
}
