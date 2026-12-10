package cn.weinews.chat.skill;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

/**
 * 技能的装配与路由中心。
 *
 * <p>启动时扫描 classpath 的 skills/ 与外部配置目录，外部同名技能覆盖 classpath 上的技能，便于线上热修而不重新打包。 单个技能格式错误不会影响启动，错误原因通过
 * {@link #problems()} 暴露给管理接口。
 */
@Component
public class SkillRegistry {
  private static final Logger LOG = LoggerFactory.getLogger(SkillRegistry.class);
  private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9-]{0,63}");
  private static final int MAX_FILE_BYTES = 512 * 1024;
  private static final int MAX_REFERENCES = 50;

  private final SkillProperties properties;
  private final PathMatchingResourcePatternResolver resolver =
      new PathMatchingResourcePatternResolver();
  private volatile Snapshot snapshot = new Snapshot(Map.of(), List.of());

  public SkillRegistry(SkillProperties properties) {
    this.properties = properties;
    reload();
  }

  public boolean enabled() {
    return properties.enabled();
  }

  public String directory() {
    return properties.directory();
  }

  public List<Skill> all() {
    return List.copyOf(snapshot.skills().values());
  }

  public List<String> problems() {
    return snapshot.problems();
  }

  public Optional<Skill> find(String name) {
    if (name == null || name.isBlank()) {
      return Optional.empty();
    }
    return Optional.ofNullable(snapshot.skills().get(name.strip().toLowerCase(Locale.ROOT)));
  }

  /** 重新扫描技能目录，返回本次装配成功的技能数量。 */
  public synchronized int reload() {
    if (!properties.enabled()) {
      snapshot = new Snapshot(Map.of(), List.of());
      return 0;
    }
    Set<String> before = snapshot.skills().keySet();
    Map<String, Skill> loaded = new TreeMap<>(Comparator.naturalOrder());
    List<String> problems = new ArrayList<>();
    loadClasspath(loaded, problems);
    loadDirectory(loaded, problems);
    snapshot = new Snapshot(loaded, List.copyOf(problems));
    if (!before.isEmpty()) {
      List<String> added = loaded.keySet().stream().filter(name -> !before.contains(name)).toList();
      List<String> removed = before.stream().filter(name -> !loaded.containsKey(name)).toList();
      if (!added.isEmpty() || !removed.isEmpty()) {
        LOG.info("技能变更：新增 {}，移除 {}", added, removed);
      }
    }
    LOG.info(
        "已装配 {} 个 skill，来源目录 {}，异常 {} 条", loaded.size(), properties.directory(), problems.size());
    return loaded.size();
  }

  /** 技能清单，进入 system prompt 的第一层。只包含名称、描述与触发词，不含正文。 */
  public String catalog() {
    StringBuilder catalog = new StringBuilder();
    for (Skill skill : snapshot.skills().values()) {
      String line = skill.catalogLine();
      if (catalog.length() + line.length() + 1 > properties.maxCatalogChars()) {
        break;
      }
      catalog.append(line).append('\n');
    }
    return catalog.toString().strip();
  }

  /** 无模型路由的兼容入口，只返回技能。 */
  public Optional<Skill> match(String question) {
    return matchDetailed(question).map(Match::skill);
  }

  /**
   * 无模型路由：按触发词命中计分，命中越多、关键词越长得分越高，同分时取名称序靠前者以保证确定性。
   *
   * <p>返回值同时带上命中的词，便于在日志里看清"为什么选中了它"，避免只看到结果无法复盘。
   */
  public Optional<Match> matchDetailed(String question) {
    if (!properties.enabled() || question == null || question.isBlank()) {
      return Optional.empty();
    }
    String text = question.toLowerCase(Locale.ROOT);
    Skill best = null;
    List<String> bestHits = List.of();
    int bestScore = 0;
    int bestLength = 0;
    for (Skill skill : snapshot.skills().values()) {
      int score = 0;
      int longest = 0;
      List<String> hits = new ArrayList<>();
      String name = skill.name().toLowerCase(Locale.ROOT);
      if (text.contains(name)) {
        score += 5;
        longest = Math.max(longest, name.length());
        hits.add(name);
      }
      for (String trigger : skill.triggers()) {
        String keyword = trigger.toLowerCase(Locale.ROOT);
        if (keyword.isBlank() || !text.contains(keyword)) {
          continue;
        }
        score += keyword.length() >= 2 ? 2 : 1;
        longest = Math.max(longest, keyword.length());
        hits.add(trigger);
      }
      if (score > bestScore || (score == bestScore && score > 0 && longest > bestLength)) {
        best = skill;
        bestScore = score;
        bestLength = longest;
        bestHits = hits;
      }
    }
    if (best == null) {
      return Optional.empty();
    }
    Match result = new Match(best, prune(bestHits));
    return Optional.of(result);
  }

  /** 去掉被更长命中词包含的短词，避免日志里出现"退款政策、退款政策是什么"这类重复。 */
  private static List<String> prune(List<String> hits) {
    List<String> kept = new ArrayList<>();
    for (String hit : hits) {
      String lower = hit.toLowerCase(Locale.ROOT);
      boolean covered =
          hits.stream()
              .map(other -> other.toLowerCase(Locale.ROOT))
              .anyMatch(other -> other.length() > lower.length() && other.contains(lower));
      if (!covered) {
        kept.add(hit);
      }
    }
    return kept;
  }

  /**
   * 统一的技能选择入口：请求指定优先，其次触发词路由，都没有则返回未命中。
   *
   * <p>问答链路与管理接口的路由预览共用这一段逻辑，避免"预览说命中、实际不命中"。
   */
  public Selection select(String question, String requestedName) {
    var requested = find(requestedName);
    if (requested.isPresent()) {
      return new Selection(requested.get(), List.of(), "requested");
    }
    return matchDetailed(question)
        .map(match -> new Selection(match.skill(), match.triggers(), "auto"))
        .orElse(new Selection(null, List.of(), "none"));
  }

  /** 选择结果：命中的技能、命中的触发词、来源（requested/auto/none）。 */
  public record Selection(Skill skill, List<String> triggers, String source) {
    public Selection {
      triggers = List.copyOf(triggers);
    }
  }

  /** 一次路由结果：命中的技能，以及命中的触发词（按字面值，不包含用户原文）。 */
  public record Match(Skill skill, List<String> triggers) {
    public Match {
      triggers = List.copyOf(triggers);
    }
  }

  /** 技能正文，超过配置上限时截断并显式标注，避免静默丢失内容。 */
  public String bodyOf(Skill skill) {
    String body = skill.body();
    if (body.length() <= properties.maxBodyChars()) {
      return body;
    }
    return body.substring(0, properties.maxBodyChars()) + "\n（技能正文超过长度上限，已截断）";
  }

  private void loadClasspath(Map<String, Skill> loaded, List<String> problems) {
    try {
      Resource[] resources = resolver.getResources("classpath*:skills/*/SKILL.md");
      for (Resource resource : resources) {
        String prefix = prefixOf(resource);
        register(loaded, problems, read(resource, problems), "classpath:" + prefix, null, prefix);
      }
    } catch (IOException error) {
      problems.add("classpath 技能扫描失败：" + error.getClass().getSimpleName());
      LOG.warn("classpath 技能扫描失败", error);
    }
  }

  private void loadDirectory(Map<String, Skill> loaded, List<String> problems) {
    Path root = Path.of(properties.directory()).toAbsolutePath().normalize();
    if (!Files.isDirectory(root)) {
      LOG.info("外部技能目录不存在，仅使用 classpath 技能：{}", root);
      return;
    }
    try (Stream<Path> entries = Files.list(root)) {
      List<Path> manifests =
          entries
              .filter(Files::isDirectory)
              .map(directory -> directory.resolve("SKILL.md"))
              .filter(Files::isRegularFile)
              .sorted()
              .toList();
      for (Path manifest : manifests) {
        String raw = readFile(manifest, problems);
        if (raw != null) {
          register(loaded, problems, raw, manifest.toString(), manifest.getParent(), null);
        }
      }
    } catch (IOException error) {
      problems.add("外部技能目录读取失败：" + error.getClass().getSimpleName());
      LOG.warn("外部技能目录读取失败：{}", root, error);
    }
  }

  private void register(
      Map<String, Skill> loaded,
      List<String> problems,
      String raw,
      String source,
      Path directory,
      String classpathPrefix) {
    if (raw == null || raw.isBlank()) {
      return;
    }
    try {
      SkillParser.Frontmatter frontmatter = SkillParser.parse(raw, source);
      String name = frontmatter.value("name").toLowerCase(Locale.ROOT);
      if (name.isBlank() && directory != null) {
        name = directory.getFileName().toString().toLowerCase(Locale.ROOT);
      }
      if (!NAME.matcher(name).matches()) {
        problems.add(source + "：技能名必须是小写字母、数字或连字符，当前为 " + name);
        return;
      }
      String description = frontmatter.value("description");
      if (description.isBlank()) {
        problems.add(source + "：缺少 description，技能无法被路由。");
        return;
      }
      if (frontmatter.body().isBlank()) {
        problems.add(source + "：缺少正文，frontmatter 之后需要写入执行步骤。");
        return;
      }
      Skill skill =
          new Skill(
              name,
              description,
              SkillParser.list(frontmatter, "triggers"),
              frontmatter.body(),
              directory,
              classpathPrefix,
              referencesOf(directory, classpathPrefix));
      Skill previous = loaded.put(name, skill);
      if (previous != null) {
        LOG.info("技能 {} 由 {} 覆盖 {}", name, source, previous.origin());
      }
    } catch (SkillFormatException error) {
      problems.add(error.getMessage());
      LOG.warn("跳过格式错误的技能：{}", error.getMessage());
    }
  }

  private List<String> referencesOf(Path directory, String classpathPrefix) {
    if (directory != null) {
      Path references = directory.resolve("references");
      if (!Files.isDirectory(references)) {
        return List.of();
      }
      try (Stream<Path> files = Files.list(references)) {
        return files
            .filter(Files::isRegularFile)
            .map(file -> file.getFileName().toString())
            .sorted()
            .limit(MAX_REFERENCES)
            .toList();
      } catch (IOException error) {
        LOG.warn("读取技能参考文件失败：{}", references, error);
        return List.of();
      }
    }
    if (classpathPrefix == null) {
      return List.of();
    }
    try {
      Resource[] resources =
          resolver.getResources("classpath*:" + classpathPrefix + "/references/*");
      return Stream.of(resources)
          .map(Resource::getFilename)
          .filter(name -> name != null && !name.isBlank())
          .distinct()
          .sorted()
          .limit(MAX_REFERENCES)
          .toList();
    } catch (IOException error) {
      return List.of();
    }
  }

  private static String prefixOf(Resource resource) {
    try {
      String path = resource.getURL().getPath();
      int index = path.indexOf("skills/");
      return index < 0 ? "skills" : path.substring(index).replace("/SKILL.md", "");
    } catch (IOException error) {
      return "skills";
    }
  }

  private String read(Resource resource, List<String> problems) {
    try (InputStream input = resource.getInputStream()) {
      byte[] bytes = input.readNBytes(MAX_FILE_BYTES + 1);
      if (bytes.length > MAX_FILE_BYTES) {
        problems.add(resource.getDescription() + "：文件超过 512KB，未装配。");
        return null;
      }
      return new String(bytes, StandardCharsets.UTF_8);
    } catch (IOException error) {
      problems.add(resource.getDescription() + "：读取失败。");
      return null;
    }
  }

  private String readFile(Path path, List<String> problems) {
    try {
      if (Files.size(path) > MAX_FILE_BYTES) {
        problems.add(path + "：文件超过 512KB，未装配。");
        return null;
      }
      return Files.readString(path, StandardCharsets.UTF_8);
    } catch (IOException error) {
      problems.add(path + "：读取失败。");
      return null;
    }
  }

  private record Snapshot(Map<String, Skill> skills, List<String> problems) {}
}
