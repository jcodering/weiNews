package cn.weinews.chat.skill;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 技能的第三层：正文里只留流程，大体积资料放在 references/ 目录，由模型按需读取。
 *
 * <p>只允许读取已装配技能清单内的文件，任何路径分隔符与上跳写法都会被拒绝。
 */
@Component
public class SkillTools {
  private static final Logger LOG = LoggerFactory.getLogger(SkillTools.class);
  private static final int MAX_READ_CHARS = 6000;

  private final SkillRegistry skills;
  private final JsonMapper json = JsonMapper.builder().build();

  public SkillTools(SkillRegistry skills) {
    this.skills = skills;
  }

  @Tool("列出技能附带的参考文件清单。仅在当前技能正文提示需要查阅参考资料时调用，不要凭猜测填写文件名。")
  public String listSkillReferences(@P("技能名称，与 system prompt 中给出的技能名一致") String skillName) {
    var skill = skills.find(skillName);
    if (skill.isEmpty()) {
      return json.writeValueAsString(Map.of("status", "NOT_FOUND", "message", "没有该技能，请使用清单中的技能名。"));
    }
    return json.writeValueAsString(
        Map.of(
            "status", "SUCCESS", "skill", skill.get().name(), "files", skill.get().references()));
  }

  @Tool("读取技能参考文件的正文。文件名必须来自参考文件清单，且不能包含路径分隔符。内容较长时只返回开头部分。")
  public String readSkillReference(
      @P("技能名称") String skillName, @P("参考文件名，例如 error-codes.md") String fileName) {
    if (fileName == null || fileName.isBlank()) {
      return failure("INVALID_ARGUMENT", "请提供参考文件名。");
    }
    String name = fileName.strip();
    if (name.contains("/") || name.contains("\\") || name.contains("..")) {
      return failure("INVALID_ARGUMENT", "文件名不能包含路径分隔符。");
    }
    var optional = skills.find(skillName);
    if (optional.isEmpty()) {
      return failure("NOT_FOUND", "没有该技能，请使用清单中的技能名。");
    }
    Skill skill = optional.get();
    if (!skill.references().contains(name)) {
      return json.writeValueAsString(
          Map.of(
              "status",
              "NOT_FOUND",
              "skill",
              skill.name(),
              "files",
              skill.references(),
              "message",
              "该技能没有这个参考文件，请从 files 中选择。"));
    }
    String content = read(skill, name);
    if (content == null) {
      LOG.warn("技能 {} 的参考文件读取失败：{}", skill.name(), name);
      return failure("UNREADABLE", "参考文件读取失败。");
    }
    boolean truncated = content.length() > MAX_READ_CHARS;
    LOG.info(
        "技能 {} 读取参考文件 {}{}（{} 字符）", skill.name(), name, truncated ? "（已截断）" : "", content.length());
    return json.writeValueAsString(
        Map.of(
            "status",
            "SUCCESS",
            "skill",
            skill.name(),
            "file",
            name,
            "truncated",
            truncated,
            "content",
            truncated ? content.substring(0, MAX_READ_CHARS) : content));
  }

  private String read(Skill skill, String fileName) {
    if (skill.directory() != null) {
      Path references = skill.directory().resolve("references").toAbsolutePath().normalize();
      Path target = references.resolve(fileName).normalize();
      if (!references.equals(target.getParent()) || !Files.isRegularFile(target)) {
        return null;
      }
      try {
        return Files.readString(target, StandardCharsets.UTF_8);
      } catch (IOException error) {
        return null;
      }
    }
    if (skill.classpathPrefix() == null) {
      return null;
    }
    try (InputStream input =
        new ClassPathResource(skill.classpathPrefix() + "/references/" + fileName)
            .getInputStream()) {
      return new String(input.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException error) {
      return null;
    }
  }

  private String failure(String status, String message) {
    return json.writeValueAsString(Map.of("status", status, "message", message));
  }

  /** 供测试与诊断使用。 */
  public List<String> referenceNames(String skillName) {
    return skills.find(skillName).map(Skill::references).orElse(List.of());
  }
}
