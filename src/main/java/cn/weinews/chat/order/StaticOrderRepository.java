package cn.weinews.chat.order;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/** Immutable demonstration orders; no database or external order service is required. */
@Repository
public class StaticOrderRepository {
  private static final Map<String, Order> ORDERS =
      Map.of(
          "202612020001",
          new Order(
              "202612020001", "无线蓝牙耳机", 1, new BigDecimal("199.00"), "已发货", "2026-12-02 09:00:00"),
          "202612020002",
          new Order(
              "202612020002", "机械键盘", 1, new BigDecimal("329.00"), "待发货", "2026-12-02 10:30:00"),
          "202612020003",
          new Order(
              "202612020003",
              "笔记本电脑支架",
              2,
              new BigDecimal("178.00"),
              "已完成",
              "2026-12-01 15:20:00"));

  public Optional<Order> findByOrderNo(String orderNo) {
    return Optional.ofNullable(ORDERS.get(orderNo));
  }

  public record Order(
      String orderNo,
      String productName,
      int quantity,
      BigDecimal totalAmountCny,
      String orderStatus,
      String createdAtChinaTime) {}
}
