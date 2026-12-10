package cn.weinews.chat.weather;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** A local HTTP weather provider shared by protocol and model/tool integration tests. */
public final class WeatherStub implements AutoCloseable {
  public static final String LOCATION =
      """
      {"id":1816670,"name":"北京","latitude":39.9075,"longitude":116.39723,
       "country_code":"CN","country":"中国","admin1":"北京市","timezone":"Asia/Shanghai"}
      """;

  public static final String FORECAST =
      """
      {"timezone":"Asia/Shanghai",
       "current":{"time":"2026-12-02T11:00","temperature_2m":10.5,"weather_code":0,"wind_speed_10m":7},
       "daily":{"time":["2026-12-02","2026-12-03","2026-12-04","2026-12-05","2026-12-06","2026-12-07","2026-12-08"],
                "weather_code":[0,61,3,45,71,95,999],
                "temperature_2m_max":[12,9,8,7,6,5,4],
                "temperature_2m_min":[3,2,1,0,-1,-2,-3],
                "precipitation_probability_max":[0,80,null,10,90,80,0],
                "precipitation_sum":[0,3.5,0,0,6,4,0],
                "wind_speed_10m_max":[10,15,20,8,6,12,9]}}
      """;

  private final HttpServer server;
  public final List<URI> requests = new CopyOnWriteArrayList<>();
  public volatile String searchBody = "{\"results\":[" + LOCATION + "]}";
  public volatile String locationBody = LOCATION;
  public volatile String forecastBody = FORECAST;
  public volatile int responseStatus = 200;

  public WeatherStub() {
    try {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(
          "/v1/",
          exchange -> {
            try (exchange) {
              requests.add(exchange.getRequestURI());
              String body =
                  switch (exchange.getRequestURI().getPath()) {
                    case "/v1/search" -> searchBody;
                    case "/v1/get" -> locationBody;
                    case "/v1/forecast" -> forecastBody;
                    default -> "{\"error\":true}";
                  };
              byte[] data = body.getBytes(StandardCharsets.UTF_8);
              exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
              exchange.sendResponseHeaders(responseStatus, data.length);
              exchange.getResponseBody().write(data);
            }
          });
      server.start();
    } catch (IOException error) {
      throw new IllegalStateException(error);
    }
  }

  public String baseUrl() {
    return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
  }

  public WeatherTools tools() {
    return new WeatherTools(new OpenMeteoClient(baseUrl(), baseUrl(), Duration.ofSeconds(2)));
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
