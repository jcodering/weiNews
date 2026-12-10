package cn.weinews.chat.skill;

import java.nio.file.Path;
import java.util.List;

/**
 * 一个已装配的技能。正文来自 SKILL.md 的 frontmatter 之后部分，附件位于 references/ 目录。
 *
 * @param name 技能标识，小写字母、数字和连字符
 * @param description 一句话说明，决定技能清单的可读性与路由效果
 * @param triggers 触发词，用于服务端无模型路由
 * @param body 技能正文，按需进入 system prompt
 * @param directory 外部目录技能的根目录；classpath 技能为 null
 * @param classpathPrefix classpath 技能前缀；外部目录技能为 null
 * @param references references/ 下的文件名
 */
public record Skill(
    String name,
    String description,
    List<String> triggers,
    String body,
    Path directory,
    String classpathPrefix,
    List<String> references) {

  public Skill {
    triggers = triggers == null ? List.of() : List.copyOf(triggers);
    references = references == null ? List.of() : List.copyOf(references);
  }

  public String origin() {
    return directory != null ? directory.toString() : "classpath:" + classpathPrefix;
  }

  public int bodySize() {
    return body.length();
  }

  public SkillView view() {
    return new SkillView(name, description, triggers, origin(), references, body);
  }

  public SkillSummary summary() {
    return new SkillSummary(name, description, triggers, origin(), references.size(), bodySize());
  }

  /** 技能清单中的一行，进入 system prompt 的第一层。 */
  public String catalogLine() {
    String triggerText = triggers.isEmpty() ? "" : "（触发词：" + String.join("、", triggers) + "）";
    return "- " + name + "：" + description + triggerText;
  }

  public record SkillSummary(
      String name,
      String description,
      List<String> triggers,
      String origin,
      int referenceCount,
      int bodyChars) {}

  public record SkillView(
      String name,
      String description,
      List<String> triggers,
      String origin,
      List<String> references,
      String body) {}
}
