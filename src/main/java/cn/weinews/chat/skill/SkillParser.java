package cn.weinews.chat.skill;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 解析 SKILL.md：文件以 --- 包裹的 frontmatter 开头，之后是正文。
 *
 * <p>只支持本能力需要的极简 YAML 子集，避免引入额外依赖：单行 key: value、块标量（&gt; 或 |）、以及逗号分隔列表。
 */
public final class SkillParser {
  private static final int MAX_TRIGGERS = 24;

  private SkillParser() {}

  public static Frontmatter parse(String raw, String source) {
    if (raw == null) {
      throw new SkillFormatException(source + "：内容为空。");
    }
    String normalized = raw.replace("\r\n", "\n").replace('\r', '\n');
    String[] lines = normalized.split("\n", -1);
    if (lines.length < 3 || !"---".equals(lines[0].strip())) {
      throw new SkillFormatException(source + "：必须以下一行 --- 开头，用于分隔 frontmatter。");
    }
    int close = -1;
    for (int i = 1; i < lines.length; i++) {
      if ("---".equals(lines[i].strip())) {
        close = i;
        break;
      }
    }
    if (close < 0) {
      throw new SkillFormatException(source + "：frontmatter 缺少结束的 --- 行。");
    }

    Map<String, String> values = new LinkedHashMap<>();
    String key = null;
    StringBuilder block = null;
    for (int i = 1; i < close; i++) {
      String line = lines[i];
      boolean indented = line.startsWith("  ") || line.startsWith("\t");
      if (line.isBlank()) {
        continue;
      }
      if (block != null && indented) {
        block.append(line.strip()).append(' ');
        continue;
      }
      if (block != null) {
        values.put(key, block.toString().strip());
        block = null;
      }
      int colon = line.indexOf(':');
      if (colon <= 0) {
        throw new SkillFormatException(source + "：第 " + (i + 1) + " 行不是 key: value 形式。");
      }
      key = line.substring(0, colon).strip().toLowerCase(Locale.ROOT);
      String value = line.substring(colon + 1).strip();
      if (isBlockMarker(value)) {
        block = new StringBuilder();
        continue;
      }
      values.put(key, unquote(value));
    }
    if (block != null) {
      values.put(key, block.toString().strip());
    }

    String body = String.join("\n", Arrays.copyOfRange(lines, close + 1, lines.length)).strip();
    return new Frontmatter(values, body);
  }

  private static boolean isBlockMarker(String value) {
    return ">".equals(value) || "|".equals(value) || ">-".equals(value) || "|-".equals(value);
  }

  private static String unquote(String value) {
    if (value.length() < 2) {
      return value;
    }
    char first = value.charAt(0);
    char last = value.charAt(value.length() - 1);
    if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
      return value.substring(1, value.length() - 1).strip();
    }
    return value;
  }

  /** 解析逗号、顿号、分号或空白分隔的列表。 */
  public static List<String> list(Frontmatter frontmatter, String key) {
    String raw = frontmatter.values().get(key);
    if (raw == null || raw.isBlank()) {
      return List.of();
    }
    String cleaned = raw.strip();
    if (cleaned.startsWith("[") && cleaned.endsWith("]")) {
      cleaned = cleaned.substring(1, cleaned.length() - 1);
    }
    LinkedHashSet<String> items = new LinkedHashSet<>();
    for (String part : cleaned.split("[,，、;；\\s]+")) {
      String item = unquote(part.strip());
      if (!item.isBlank()) {
        items.add(item);
      }
      if (items.size() >= MAX_TRIGGERS) {
        break;
      }
    }
    return List.copyOf(new ArrayList<>(items));
  }

  public record Frontmatter(Map<String, String> values, String body) {
    public String value(String key) {
      String value = values.get(key);
      return value == null ? "" : value.strip();
    }
  }
}
