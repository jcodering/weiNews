package cn.weinews.chat.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cn.weinews.chat.tools.LangChainToolCallback;
import cn.weinews.chat.weather.WeatherStub;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class OrderToolsTest {
  private final OrderTools tools = new OrderTools(new StaticOrderRepository());
  private final JsonMapper json = JsonMapper.builder().build();

  @ParameterizedTest
  @CsvSource({
    "202612020001,无线蓝牙耳机,1,199.00,已发货",
    "202612020002,机械键盘,1,329.00,待发货",
    "202612020003,笔记本电脑支架,2,178.00,已完成"
  })
  void returnsOnlyTheExactMatchingOrder(
      String number, String product, int quantity, String amount, String status) {
    JsonNode result = json.readTree(tools.queryOrder(number));

    assertThat(result.path("status").asString()).isEqualTo("SUCCESS");
    assertThat(result.path("source").asString()).isEqualTo("本服务静态演示数据");
    JsonNode order = result.path("order");
    assertThat(order.path("orderNo").asString()).isEqualTo(number);
    assertThat(order.path("productName").asString()).isEqualTo(product);
    assertThat(order.path("quantity").asInt()).isEqualTo(quantity);
    assertThat(order.path("totalAmountCny").decimalValue())
        .isEqualByComparingTo(new BigDecimal(amount));
    assertThat(order.path("orderStatus").asString()).isEqualTo(status);
  }

  @ParameterizedTest
  @ValueSource(strings = {"999999999999", "20261202", "0202612020001", "202612020001 OR 1=1"})
  void missingOrPartialNumbersDoNotMatchOtherOrders(String number) {
    JsonNode result = json.readTree(tools.queryOrder(number));

    assertThat(result.path("status").asString()).isEqualTo("NOT_FOUND");
    assertThat(result.path("orderNo").asString()).isEqualTo(number);
    assertThat(result.path("message").asString()).contains("没有查到该订单");
    assertThat(result.has("order")).isFalse();
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" ", "\n\t"})
  void missingNumbersRequestAValidOrderNumber(String number) {
    assertThat(tools.queryOrder(number)).contains("INVALID_ARGUMENT").doesNotContain("productName");
  }

  @Test
  void ignoresSurroundingWhitespaceAndRejectsOversizedInput() {
    assertThat(tools.queryOrder(" 202612020001 \n")).contains("SUCCESS", "无线蓝牙耳机");
    assertThat(tools.queryOrder("1".repeat(65))).contains("INVALID_ARGUMENT");
  }

  @Test
  void langChainSchemaAndExecutorExposeARequiredStringOrderNumber() {
    ToolCallback callback = LangChainToolCallback.forRequest(tools, 8).get(0);
    assertThat(callback.getToolDefinition().name()).isEqualTo("queryOrder");
    JsonNode schema = json.readTree(callback.getToolDefinition().inputSchema());
    assertThat(schema.path("properties").path("orderNo").path("type").asString())
        .isEqualTo("string");
    assertThat(schema.path("required").toString()).contains("orderNo");
    assertThat(callback.call("{\"orderNo\":\"202612020002\"}")).contains("SUCCESS", "机械键盘");
    assertThat(callback.call("{\"orderNo\":\"999999999999\"}")).contains("NOT_FOUND");
  }

  @Test
  void weatherAndOrderToolsShareOnePerAnswerBudget() {
    try (WeatherStub weather = new WeatherStub()) {
      List<ToolCallback> callbacks =
          LangChainToolCallback.forRequest(List.of(weather.tools(), tools), 2);
      ToolCallback search = find(callbacks, "searchWeatherLocations");
      ToolCallback order = find(callbacks, "queryOrder");
      assertThat(search.call("{\"city\":\"北京\"}")).contains("SUCCESS");
      assertThat(order.call("{\"orderNo\":\"202612020001\"}")).contains("SUCCESS");
      assertThatThrownBy(() -> order.call("{\"orderNo\":\"202612020002\"}"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("上限");
      assertThat(
              LangChainToolCallback.forRequest(tools, 2)
                  .get(0)
                  .call("{\"orderNo\":\"202612020002\"}"))
          .contains("SUCCESS");
    }
  }

  private ToolCallback find(List<ToolCallback> callbacks, String name) {
    return callbacks.stream()
        .filter(callback -> callback.getToolDefinition().name().equals(name))
        .findFirst()
        .orElseThrow();
  }
}
