package cn.weinews.chat.weather;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class WeatherTools {
  private final OpenMeteoClient client;
  private final JsonMapper json = JsonMapper.builder().build();

  public WeatherTools(OpenMeteoClient client) {
    this.client = client;
  }

  @Tool("搜索天气查询城市，返回 locationId、城市、省份、国家和时区。同名城市须先请用户确认。查无结果时可尝试拼音或英文。")
  public String searchWeatherLocations(
      @P("用户明确提到的城市名称，不含日期，例如北京或 Beijing") String city,
      @P(value = "可选：用户明确提到的国家的两位代码，例如 CN、US；不确定则留空", required = false) String countryCode) {
    if (city == null || city.isBlank() || city.length() > 100) {
      return failure("INVALID_ARGUMENT", "请提供不超过100个字符的城市名称。");
    }
    String country = countryCode == null ? "" : countryCode.strip().toUpperCase(Locale.ROOT);
    if (!country.isEmpty() && !country.matches("[A-Z]{2}")) {
      return failure("INVALID_ARGUMENT", "国家代码应为两位字母，例如CN；不确定则留空。");
    }
    try {
      JsonNode results = client.search(city.strip(), country).path("results");
      List<Map<String, Object>> locations = new ArrayList<>();
      if (results.isArray()) {
        for (JsonNode result : results) {
          locations.add(locationView(result));
        }
      }
      if (locations.isEmpty()) {
        return failure("NOT_FOUND", "未找到城市，请用户补充城市、省份或国家，或尝试英文/拼音名称。");
      }
      return json.writeValueAsString(
          Map.of("status", "SUCCESS", "source", "Open-Meteo / GeoNames", "locations", locations));
    } catch (OpenMeteoClient.WeatherUnavailableException error) {
      return failure("UNAVAILABLE", error.getMessage());
    }
  }

  @Tool("查询搜索结果城市的当前天气及未来七天内的每日预报。必须使用搜索返回的locationId。返回真实日期、目的地时区、单位和来源；失败时不能编造天气。")
  public String getWeatherForecast(
      @P("searchWeatherLocations返回的locationId，不允许猜测") Integer locationId,
      @P("相对目的地当地今天的天数偏移：今天0，明天1，后天2；范围0到6") Integer startDayOffset,
      @P("预报天数1到7，startDayOffset加days不可大于7；未指定日期时用0和1") Integer days) {
    if (locationId == null || locationId <= 0) {
      return failure("INVALID_ARGUMENT", "请先搜索城市并使用返回的有效locationId。");
    }
    if (startDayOffset == null
        || days == null
        || startDayOffset < 0
        || startDayOffset > 6
        || days < 1
        || days > 7
        || startDayOffset + days > 7) {
      return failure("INVALID_ARGUMENT", "只能查询目的地当地今天起七天内的天气，不支持历史或更远日期。");
    }
    try {
      JsonNode location = client.location(locationId);
      if (!location.path("latitude").isNumber() || !location.path("longitude").isNumber()) {
        return failure("NOT_FOUND", "未找到城市坐标，请重新搜索城市，不要猜测位置。");
      }
      JsonNode forecast =
          client.forecast(
              location.path("latitude").asDouble(), location.path("longitude").asDouble());
      JsonNode daily = forecast.path("daily");
      JsonNode dates = daily.path("time");
      if (!dates.isArray() || dates.size() < startDayOffset + days) {
        return failure("UNAVAILABLE", "天气服务未返回所需日期的预报，请稍后重试，不要推测天气。");
      }
      List<Map<String, Object>> predictions = new ArrayList<>();
      for (int i = startDayOffset; i < startDayOffset + days; i++) {
        Map<String, Object> day = new LinkedHashMap<>();
        day.put("date", dates.get(i).asString());
        day.put("weather", weatherDescription(daily.path("weather_code").path(i)));
        day.put("weatherCode", numberOrNull(daily.path("weather_code").path(i)));
        day.put("temperatureMinC", numberOrNull(daily.path("temperature_2m_min").path(i)));
        day.put("temperatureMaxC", numberOrNull(daily.path("temperature_2m_max").path(i)));
        day.put(
            "precipitationProbabilityPercent",
            numberOrNull(daily.path("precipitation_probability_max").path(i)));
        day.put("precipitationMm", numberOrNull(daily.path("precipitation_sum").path(i)));
        day.put("windSpeedMaxKmh", numberOrNull(daily.path("wind_speed_10m_max").path(i)));
        predictions.add(day);
      }
      Map<String, Object> result = new LinkedHashMap<>();
      result.put("status", "SUCCESS");
      result.put("source", "Open-Meteo (https://open-meteo.com/)");
      result.put("queriedAtUtc", Instant.now().toString());
      result.put("location", locationView(location));
      result.put("timezone", forecast.path("timezone").asString("unknown"));
      result.put("note", "日期和当前天气时间均为目的地当地时间；null表示未知，不能当作0。");
      JsonNode current = forecast.path("current");
      if (startDayOffset == 0 && current.isObject()) {
        Map<String, Object> now = new LinkedHashMap<>();
        now.put("time", current.path("time").asString("unknown"));
        now.put("temperatureC", numberOrNull(current.path("temperature_2m")));
        now.put("weather", weatherDescription(current.path("weather_code")));
        now.put("windSpeedKmh", numberOrNull(current.path("wind_speed_10m")));
        result.put("current", now);
      }
      result.put("daily", predictions);
      return json.writeValueAsString(result);
    } catch (OpenMeteoClient.WeatherUnavailableException error) {
      return failure("UNAVAILABLE", error.getMessage());
    }
  }

  private Map<String, Object> locationView(JsonNode location) {
    return Map.of(
        "locationId", location.path("id").asInt(),
        "name", location.path("name").asString(""),
        "region", location.path("admin1").asString(""),
        "district", location.path("admin2").asString(""),
        "country", location.path("country").asString(""),
        "countryCode", location.path("country_code").asString(""),
        "timezone", location.path("timezone").asString("unknown"));
  }

  private String failure(String status, String message) {
    return json.writeValueAsString(Map.of("status", status, "message", message));
  }

  private Number numberOrNull(JsonNode node) {
    return node.isNumber() ? node.numberValue() : null;
  }

  private String weatherDescription(JsonNode code) {
    if (!code.isNumber()) {
      return "未知";
    }
    return switch (code.asInt()) {
      case 0 -> "晴";
      case 1 -> "大部晴朗";
      case 2 -> "局部多云";
      case 3 -> "阴";
      case 45, 48 -> "雾";
      case 51, 53, 55 -> "毛毛雨";
      case 56, 57 -> "冻毛毛雨";
      case 61 -> "小雨";
      case 63 -> "中雨";
      case 65 -> "大雨";
      case 66, 67 -> "冻雨";
      case 71 -> "小雪";
      case 73 -> "中雪";
      case 75 -> "大雪";
      case 77 -> "雪粒";
      case 80, 81, 82 -> "阵雨";
      case 85, 86 -> "阵雪";
      case 95 -> "雷暴";
      case 96, 99 -> "雷暴伴冰雹";
      default -> "未知天气代码：" + code.asInt();
    };
  }
}
