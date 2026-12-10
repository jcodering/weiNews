package cn.weinews.chat.knowledge;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Never propagates provider bodies, URLs or credentials in user-facing errors. */
final class JsonHttp {
  private final HttpClient client =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private final JsonMapper json = JsonMapper.builder().build();

  Result send(String method, String url, Object body, Map<String, String> headers, String service) {
    try {
      var request =
          HttpRequest.newBuilder(URI.create(url))
              .timeout(Duration.ofSeconds(60))
              .header("Accept", "application/json");
      headers.forEach(request::header);
      if (body != null) request.header("Content-Type", "application/json");
      request.method(
          method,
          body == null
              ? HttpRequest.BodyPublishers.noBody()
              : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
      var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() == 404) return new Result(404, json.readTree("{}"));
      if (response.statusCode() < 200 || response.statusCode() >= 300) {
        throw new RagException(
            HttpStatus.BAD_GATEWAY, service + "请求失败（HTTP " + response.statusCode() + "），请检查服务配置。");
      }
      return new Result(response.statusCode(), json.readTree(response.body()));
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      throw new RagException(HttpStatus.SERVICE_UNAVAILABLE, service + "请求已中断，请重试。");
    } catch (IOException | tools.jackson.core.JacksonException | IllegalArgumentException error) {
      throw new RagException(HttpStatus.BAD_GATEWAY, service + "连接失败或返回格式有误，请检查服务配置。");
    }
  }

  record Result(int status, JsonNode body) {}
}
