package cn.weinews.chat.skill;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class SkillParserTest {

  @Test
  void parsesFrontmatterBodyAndTriggers() {
    var frontmatter =
        SkillParser.parse(
            """
            ---
            name: refund-help
            description: 处理退款诉求
            triggers: 退款, 退货、重复扣款
            ---
            # 正文

            先查订单。
            """,
            "test");

    assertThat(frontmatter.value("name")).isEqualTo("refund-help");
    assertThat(frontmatter.value("description")).isEqualTo("处理退款诉求");
    assertThat(SkillParser.list(frontmatter, "triggers")).containsExactly("退款", "退货", "重复扣款");
    assertThat(frontmatter.body()).startsWith("# 正文").contains("先查订单。");
  }

  @Test
  void foldsBlockScalarDescriptions() {
    var frontmatter =
        SkillParser.parse(
            """
            ---
            name: folded
            description: >
              第一段说明，
              第二段说明。
            triggers: [带伞, 出门]
            ---
            正文
            """,
            "test");

    assertThat(frontmatter.value("description")).isEqualTo("第一段说明， 第二段说明。");
    assertThat(SkillParser.list(frontmatter, "triggers")).containsExactly("带伞", "出门");
  }

  @Test
  void rejectsContentWithoutFrontmatter() {
    assertThatThrownBy(() -> SkillParser.parse("# 只有正文", "broken"))
        .isInstanceOf(SkillFormatException.class)
        .hasMessageContaining("broken");
  }

  @Test
  void rejectsUnterminatedFrontmatter() {
    assertThatThrownBy(() -> SkillParser.parse("---\nname: x\n正文", "broken"))
        .isInstanceOf(SkillFormatException.class)
        .hasMessageContaining("结束");
  }
}
