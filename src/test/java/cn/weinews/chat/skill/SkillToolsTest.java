package cn.weinews.chat.skill;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SkillToolsTest {

  @TempDir Path root;
  private SkillTools tools;

  @BeforeEach
  void setUp() throws IOException {
    Path directory = root.resolve("refund-help");
    Files.createDirectories(directory.resolve("references"));
    Files.writeString(
        directory.resolve("SKILL.md"),
        "---\nname: refund-help\ndescription: 处理退款\ntriggers: 退款\n---\n先查订单。\n");
    Files.writeString(directory.resolve("references").resolve("matrix.md"), "退款处理矩阵");
    tools = new SkillTools(new SkillRegistry(new SkillProperties(true, root.toString(), 0, 0)));
  }

  @Test
  void listsReferenceFilesOfAKnownSkill() {
    assertThat(tools.listSkillReferences("refund-help")).contains("SUCCESS").contains("matrix.md");
  }

  @Test
  void readsAReferenceFileFromTheWhitelistedList() {
    assertThat(tools.readSkillReference("refund-help", "matrix.md"))
        .contains("SUCCESS")
        .contains("退款处理矩阵");
  }

  @Test
  void rejectsPathTraversalAndUnknownFiles() {
    assertThat(tools.readSkillReference("refund-help", "../SKILL.md")).contains("INVALID_ARGUMENT");
    assertThat(tools.readSkillReference("refund-help", "sub/dir.md")).contains("INVALID_ARGUMENT");
    assertThat(tools.readSkillReference("refund-help", "missing.md")).contains("NOT_FOUND");
  }

  @Test
  void rejectsUnknownSkills() {
    assertThat(tools.listSkillReferences("nope")).contains("NOT_FOUND");
    assertThat(tools.readSkillReference("nope", "matrix.md")).contains("NOT_FOUND");
  }
}
