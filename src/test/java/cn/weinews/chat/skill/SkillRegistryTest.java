package cn.weinews.chat.skill;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SkillRegistryTest {

  @Test
  void loadsSkillsWithReferencesFromTheConfiguredDirectory(@TempDir Path root) throws IOException {
    write(root, "refund-help", "处理退款诉求", "退款, 退货", "先查订单。", "matrix.md");
    write(root, "weather-advice", "出行建议", "带伞, 出门", "再查天气。");

    SkillRegistry registry = registry(root);

    assertThat(registry.all())
        .extracting(Skill::name)
        .containsExactly("refund-help", "weather-advice");
    assertThat(registry.find("refund-help").orElseThrow().references())
        .containsExactly("matrix.md");
    assertThat(registry.find("weather-advice").orElseThrow().references()).isEmpty();
    assertThat(registry.problems()).isEmpty();
  }

  @Test
  void catalogKeepsDescriptionsButNeverTheBody(@TempDir Path root) throws IOException {
    write(root, "refund-help", "处理退款诉求", "退款", "这是正文，不应出现在清单里。");

    String catalog = registry(root).catalog();

    assertThat(catalog).contains("refund-help：处理退款诉求").contains("触发词：退款");
    assertThat(catalog).doesNotContain("这是正文");
  }

  @Test
  void matchPrefersTheSkillWithMoreTriggerHits(@TempDir Path root) throws IOException {
    write(root, "refund-help", "处理退款", "退款, 退货", "正文");
    write(root, "order-help", "处理订单", "订单", "正文");

    SkillRegistry registry = registry(root);

    assertThat(registry.match("我要退货退款").map(Skill::name)).contains("refund-help");
    assertThat(registry.match("查一下订单"))
        .hasValueSatisfying(s -> assertThat(s.name()).isEqualTo("order-help"));
    assertThat(registry.match("今天天气不错")).isEmpty();
  }

  @Test
  void matchReportsTheTriggersThatWonTheRouting(@TempDir Path root) throws IOException {
    write(root, "refund-help", "处理退款", "退款, 退货", "正文");

    var match = registry(root).matchDetailed("我要退货退款").orElseThrow();

    assertThat(match.skill().name()).isEqualTo("refund-help");
    assertThat(match.triggers()).containsExactly("退款", "退货");
  }

  @Test
  void overlappingTriggersAreReportedOnceUsingTheLongest(@TempDir Path root) throws IOException {
    write(root, "refund-policy", "退款规则", "退款, 退款政策", "正文");

    var match = registry(root).matchDetailed("退款政策是什么").orElseThrow();

    assertThat(match.triggers()).containsExactly("退款政策");
  }

  @Test
  void selectPrefersTheRequestedSkillAndFallsBackToTriggers(@TempDir Path root) throws IOException {
    write(root, "refund-help", "处理退款", "退款", "正文");
    write(root, "order-help", "处理订单", "订单", "正文");
    SkillRegistry registry = registry(root);

    var requested = registry.select("查一下订单", "refund-help");
    assertThat(requested.source()).isEqualTo("requested");
    assertThat(requested.skill().name()).isEqualTo("refund-help");

    var auto = registry.select("查一下订单", "missing");
    assertThat(auto.source()).isEqualTo("auto");
    assertThat(auto.skill().name()).isEqualTo("order-help");
    assertThat(auto.triggers()).containsExactly("订单");

    var none = registry.select("今天天气不错", null);
    assertThat(none.source()).isEqualTo("none");
    assertThat(none.skill()).isNull();
  }

  @Test
  void invalidSkillsAreReportedWithoutBlockingTheRest(@TempDir Path root) throws IOException {
    write(root, "good", "正常技能", "帮助", "正文");
    Path broken = root.resolve("broken");
    Files.createDirectories(broken);
    Files.writeString(broken.resolve("SKILL.md"), "---\nname: broken\n---\n没有描述的技能");

    SkillRegistry registry = registry(root);

    assertThat(registry.all()).extracting(Skill::name).containsExactly("good");
    assertThat(registry.problems()).singleElement().asString().contains("description");
  }

  @Test
  void reloadPicksUpNewSkillsAndDropsDeletedOnes(@TempDir Path root) throws IOException {
    write(root, "first", "第一个", "帮助", "正文");
    SkillRegistry registry = registry(root);
    assertThat(registry.all()).hasSize(1);

    write(root, "second", "第二个", "查询", "正文");
    assertThat(registry.reload()).isEqualTo(2);

    Files.delete(root.resolve("first").resolve("SKILL.md"));
    registry.reload();
    assertThat(registry.all()).extracting(Skill::name).containsExactly("second");
  }

  @Test
  void disabledRegistryStaysEmptyAndEmitsNoCatalog(@TempDir Path root) throws IOException {
    write(root, "refund-help", "处理退款", "退款", "正文");

    SkillRegistry registry = new SkillRegistry(new SkillProperties(false, root.toString(), 0, 0));

    assertThat(registry.all()).isEmpty();
    assertThat(registry.catalog()).isEmpty();
    assertThat(registry.match("退款")).isEmpty();
  }

  @Test
  void longBodyIsTruncatedWithAnExplicitMarker(@TempDir Path root) throws IOException {
    write(root, "long", "长正文", "帮助", "字".repeat(200));
    SkillRegistry registry = new SkillRegistry(new SkillProperties(true, root.toString(), 50, 0));

    assertThat(registry.bodyOf(registry.all().get(0))).hasSizeLessThan(120).contains("已截断");
  }

  private static SkillRegistry registry(Path root) {
    return new SkillRegistry(new SkillProperties(true, root.toString(), 0, 0));
  }

  private static void write(
      Path root, String name, String description, String triggers, String body, String... refs)
      throws IOException {
    Path directory = root.resolve(name);
    Files.createDirectories(directory);
    Files.writeString(
        directory.resolve("SKILL.md"),
        "---\nname: "
            + name
            + "\ndescription: "
            + description
            + "\ntriggers: "
            + triggers
            + "\n---\n"
            + body
            + "\n");
    if (refs.length > 0) {
      Path references = directory.resolve("references");
      Files.createDirectories(references);
      for (String reference : refs) {
        Files.writeString(references.resolve(reference), "参考内容");
      }
    }
  }
}
