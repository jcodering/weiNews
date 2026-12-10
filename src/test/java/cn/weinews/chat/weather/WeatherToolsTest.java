package cn.weinews.chat.weather;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cn.weinews.chat.tools.LangChainToolCallback;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class WeatherToolsTest {
  private final WeatherStub provider = new WeatherStub();
  private final WeatherTools tools = provider.tools();
  private final JsonMapper json = JsonMapper.builder().build();

  @AfterEach
  void closeProvider() {
    provider.close();
  }

  @Test
  void searchesChineseCityNamesWithEncodedParametersAndOptionalCountryFiltering() {
    JsonNode result = json.readTree(tools.searchWeatherLocations("北京", "cn"));

    assertThat(result.path("status").asString()).isEqualTo("SUCCESS");
    assertThat(result.path("locations").get(0).path("locationId").asInt()).isEqualTo(1816670);
    assertThat(provider.requests.get(0).getRawQuery())
        .contains("name=%E5%8C%97%E4%BA%AC", "countryCode=CN");
  }

  @Test
  void preservesAllCandidatesSoTheModelCanAskTheUserAboutAmbiguousCities() {
    provider.searchBody =
        "{\"results\":["
            + WeatherStub.LOCATION
            + ","
            + WeatherStub.LOCATION.replace("北京市", "重庆市")
            + "]}";

    JsonNode result = json.readTree(tools.searchWeatherLocations("北京", null));

    assertThat(result.path("locations").size()).isEqualTo(2);
    assertThat(result.path("locations").get(1).path("region").asString()).isEqualTo("重庆市");
  }

  @Test
  void missingCitiesReturnNotFoundInsteadOfInventingCoordinates() {
    provider.searchBody = "{}";

    assertThat(
            json.readTree(tools.searchWeatherLocations("不存在的城市", null)).path("status").asString())
        .isEqualTo("NOT_FOUND");
    assertThat(provider.requests).hasSize(1);
  }

  @Test
  void tomorrowUsesTheProvidersLocalDateAndOnlyIncludesTheRequestedDay() {
    JsonNode result = json.readTree(tools.getWeatherForecast(1816670, 1, 1));

    assertThat(result.path("status").asString()).isEqualTo("SUCCESS");
    assertThat(result.path("timezone").asString()).isEqualTo("Asia/Shanghai");
    assertThat(result.path("daily").size()).isEqualTo(1);
    JsonNode tomorrow = result.path("daily").get(0);
    assertThat(tomorrow.path("date").asString()).isEqualTo("2026-12-03");
    assertThat(tomorrow.path("weather").asString()).isEqualTo("小雨");
    assertThat(tomorrow.path("temperatureMinC").asDouble()).isEqualTo(2);
    assertThat(tomorrow.path("temperatureMaxC").asDouble()).isEqualTo(9);
    assertThat(tomorrow.path("precipitationProbabilityPercent").asDouble()).isEqualTo(80);
    assertThat(result.has("current")).isFalse();
    assertThat(result.path("source").asString()).contains("Open-Meteo");
    assertThat(result.path("queriedAtUtc").asString()).endsWith("Z");
    assertThat(provider.requests.get(1).getQuery())
        .contains("timezone=auto", "forecast_days=7", "wind_speed_unit=kmh");
  }

  @Test
  void todayIncludesCurrentConditionsSeparateFromTheDailyPrediction() {
    JsonNode result = json.readTree(tools.getWeatherForecast(1816670, 0, 3));

    assertThat(result.path("current").path("time").asString()).isEqualTo("2026-12-02T11:00");
    assertThat(result.path("current").path("temperatureC").asDouble()).isEqualTo(10.5);
    assertThat(result.path("daily").size()).isEqualTo(3);
    assertThat(result.path("daily").get(2).path("precipitationProbabilityPercent").isNull())
        .isTrue();
  }

  @ParameterizedTest
  @CsvSource({"-1,1", "7,1", "0,0", "0,8", "6,2", "1,2147483647"})
  void unsupportedDateRangesAreRejectedBeforeAnyNetworkRequest(int offset, int days) {
    assertThat(
            json.readTree(tools.getWeatherForecast(1816670, offset, days))
                .path("status")
                .asString())
        .isEqualTo("INVALID_ARGUMENT");
    assertThat(provider.requests).isEmpty();
  }

  @Test
  void rejectsMissingLocationAndInvalidCountryCodesWithoutNetworkAccess() {
    assertThat(tools.getWeatherForecast(null, 0, 1)).contains("INVALID_ARGUMENT");
    assertThat(tools.getWeatherForecast(1816670, null, 1)).contains("INVALID_ARGUMENT");
    assertThat(tools.searchWeatherLocations(" ", "CN")).contains("INVALID_ARGUMENT");
    assertThat(tools.searchWeatherLocations("北京", "China")).contains("INVALID_ARGUMENT");
    assertThat(provider.requests).isEmpty();
  }

  @Test
  void upstreamFailuresAndMalformedJsonReturnSafeFailureMessages() {
    provider.responseStatus = 503;
    assertThat(tools.searchWeatherLocations("北京", null)).contains("UNAVAILABLE");
    provider.responseStatus = 200;
    provider.locationBody = "not-json-sensitive-provider-details";
    assertThat(tools.getWeatherForecast(1816670, 0, 1))
        .contains("UNAVAILABLE")
        .doesNotContain("sensitive-provider-details");
  }

  @Test
  void missingCoordinatesOrDatesNeverProduceASuccessfulForecast() {
    provider.locationBody = "{}";
    assertThat(tools.getWeatherForecast(1816670, 0, 1)).contains("NOT_FOUND");
    provider.locationBody = WeatherStub.LOCATION;
    provider.forecastBody = "{}";
    assertThat(tools.getWeatherForecast(1816670, 0, 1)).contains("UNAVAILABLE");
  }

  @Test
  void langChainAnnotationsGenerateTheModelSchemaAndItsExecutorInvokesTheWeatherTool() {
    List<ToolCallback> callbacks = LangChainToolCallback.forRequest(tools, 2);
    ToolCallback search = find(callbacks, "searchWeatherLocations");
    JsonNode schema = json.readTree(search.getToolDefinition().inputSchema());

    assertThat(schema.path("type").asString()).isEqualTo("object");
    assertThat(schema.path("required").toString()).contains("city").doesNotContain("countryCode");
    assertThat(schema.path("properties").has("countryCode")).isTrue();
    assertThat(search.call("{\"city\":\"北京\",\"countryCode\":\"CN\"}")).contains("SUCCESS");
    ToolCallback forecast = find(callbacks, "getWeatherForecast");
    assertThat(forecast.call("{\"locationId\":1816670,\"startDayOffset\":1,\"days\":1}"))
        .contains("小雨", "2026-12-03");
    assertThatThrownBy(() -> search.call("{\"city\":\"北京\"}"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("上限");
    assertThat(
            find(LangChainToolCallback.forRequest(tools, 2), "searchWeatherLocations")
                .call("{\"city\":\"北京\"}"))
        .contains("SUCCESS");
  }

  private ToolCallback find(List<ToolCallback> callbacks, String name) {
    return callbacks.stream()
        .filter(callback -> callback.getToolDefinition().name().equals(name))
        .findFirst()
        .orElseThrow();
  }
}
