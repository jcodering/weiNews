package cn.weinews.chat.order;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class OrderTools {
  private final StaticOrderRepository orders;
  private final JsonMapper json = JsonMapper.builder().build();

  public OrderTools(StaticOrderRepository orders) {
    this.orders = orders;
  }

  @Tool(
      "根据用户提供的完整订单号精确查询本服务的静态演示订单，返回商品、数量、人民币总金额、订单状态和下单时间。没有订单号时先询问。NOT_FOUND表示没有查到，不得编造订单或改用其他订单号。")
  public String queryOrder(@P("用户提供的完整订单号，按字符串传入并保留前导零，不要猜测或修改") String orderNo) {
    if (orderNo == null || orderNo.isBlank() || orderNo.length() > 64) {
      return json.writeValueAsString(
          Map.of("status", "INVALID_ARGUMENT", "message", "请提供有效的完整订单号（不超过64个字符）。"));
    }
    String number = orderNo.strip();
    return orders
        .findByOrderNo(number)
        .map(
            order ->
                json.writeValueAsString(
                    Map.of("status", "SUCCESS", "source", "本服务静态演示数据", "order", order)))
        .orElseGet(
            () ->
                json.writeValueAsString(
                    Map.of(
                        "status", "NOT_FOUND",
                        "source", "本服务静态演示数据",
                        "orderNo", number,
                        "message", "没有查到该订单，请核对订单号。")));
  }
}
