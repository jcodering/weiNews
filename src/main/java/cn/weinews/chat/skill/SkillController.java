package cn.weinews.chat.skill;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** 技能管理接口：查看已装配技能、单个技能详情，以及在修改 SKILL.md 后热加载。 */
@RestController
@RequestMapping("/api/skills")
public class SkillController {
  private final SkillRegistry skills;

  public SkillController(SkillRegistry skills) {
    this.skills = skills;
  }

  @GetMapping
  public SkillStatus list() {
    return status();
  }

  @GetMapping("/{name}")
  public Skill.SkillView detail(@PathVariable String name) {
    return skills
        .find(name)
        .map(Skill::view)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "没有该技能。"));
  }

  /**
   * 路由预览：只走触发词匹配，不调用模型、不装配 prompt，用于调整触发词时验证某个问法是否命中。
   *
   * @param q 待验证的用户问法
   * @param skill 可选，模拟前端指定技能
   */
  @GetMapping("/route")
  public RoutePreview route(
      @RequestParam("q") String q, @RequestParam(required = false) String skill) {
    SkillRegistry.Selection selection = skills.select(q, skill);
    return new RoutePreview(
        q,
        selection.skill() == null ? null : selection.skill().name(),
        selection.triggers(),
        selection.source());
  }

  @PostMapping("/reload")
  public ResponseEntity<SkillStatus> reload() {
    skills.reload();
    return ResponseEntity.ok(status());
  }

  private SkillStatus status() {
    List<Skill.SkillSummary> items = skills.all().stream().map(Skill::summary).toList();
    return new SkillStatus(
        skills.enabled(), skills.directory(), items.size(), items, skills.problems());
  }

  public record SkillStatus(
      boolean enabled,
      String directory,
      int count,
      List<Skill.SkillSummary> skills,
      List<String> problems) {}

  /**
   * @param skill 命中的技能名，未命中为 null
   * @param triggers 命中的触发词
   * @param source requested 表示请求指定，auto 表示触发词路由，none 表示未命中
   */
  public record RoutePreview(String question, String skill, List<String> triggers, String source) {}
}
