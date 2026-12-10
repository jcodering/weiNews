package cn.weinews.chat.weather;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Weather network access stays separate from model tools and always uses configured hosts. */
@Component
public class OpenMeteoClient {
  private final HttpClient http;
  private final JsonMapper json = JsonMapper.builder().build();
  private final String geocodingBaseUrl;
  private final String forecastBaseUrl;
  private final Duration timeout;

  public OpenMeteoClient(
      @Value("${app.weather.geocoding-base-url}") String geocodingBaseUrl,
      @Value("${app.weather.forecast-base-url}") String forecastBaseUrl,
      @Value("${app.weather.request-timeout}") Duration timeout) {
    this.geocodingBaseUrl = geocodingBaseUrl;
    this.forecastBaseUrl = forecastBaseUrl;
    this.timeout = timeout;
    this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
  }

  public JsonNode search(String query, String countryCode) {
    var uri =
        UriComponentsBuilder.fromUriString(geocodingBaseUrl)
            .path("/search")
            .queryParam("name", "{query}")
            .queryParam("count", 5)
            .queryParam("language", "zh")
            .queryParam("format", "json");
    if (countryCode != null && !countryCode.isBlank()) {
      uri.queryParam("countryCode", countryCode);
    }
    return get(uri.encode().buildAndExpand(query).toUri());
  }

  public JsonNode location(int locationId) {
    return get(
        UriComponentsBuilder.fromUriString(geocodingBaseUrl)
            .path("/get")
            .queryParam("id", locationId)
            .queryParam("language", "zh")
            .queryParam("format", "json")
            .build()
            .toUri());
  }

  public JsonNode forecast(double latitude, double longitude) {
    return get(
        UriComponentsBuilder.fromUriString(forecastBaseUrl)
            .path("/forecast")
            .queryParam("latitude", latitude)
            .queryParam("longitude", longitude)
            .queryParam("current", "temperature_2m,weather_code,wind_speed_10m")
            .queryParam(
                "daily",
                "weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max,"
                    + "precipitation_sum,wind_speed_10m_max")
            .queryParam("timezone", "auto")
            .queryParam("temperature_unit", "celsius")
            .queryParam("wind_speed_unit", "kmh")
            .queryParam("precipitation_unit", "mm")
            .queryParam("forecast_days", 7)
            .build()
            .toUri());
  }

  private JsonNode get(URI uri) {
    HttpRequest request =
        HttpRequest.newBuilder(uri)
            .timeout(timeout)
            .header("Accept", "application/json")
            .GET()
            .build();
    try {
      HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200) {
        throw new WeatherUnavailableException();
      }
      JsonNode data = json.readTree(response.body());
      if (data == null || !data.isObject() || data.path("error").asBoolean(false)) {
        throw new WeatherUnavailableException();
      }
      return data;
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      throw new WeatherUnavailableException();
    } catch (IOException | tools.jackson.core.JacksonException error) {
      throw new WeatherUnavailableException();
    }
  }

  public static final class WeatherUnavailableException extends RuntimeException {
    public WeatherUnavailableException() {
      super("天气服务暂时不可用，请稍后再试。不要编造天气信息。");
    }
  }
}
