package cn.weinews.chat.skill;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Skill 目录配置。外部目录优先于 classpath，便于运维在不重新打包的前提下增删技能。
 *
 * @param enabled 是否启用技能装配，关闭后等同于原始问答行为
 * @param directory 外部技能根目录，相对路径基于进程工作目录
 * @param maxBodyChars 单个技能正文进入 system prompt 的字符上限，超出截断
 * @param maxCatalogChars 技能清单（名称+描述）进入 system prompt 的字符上限
 */
@ConfigurationProperties("app.skills")
public record SkillProperties(
    boolean enabled, String directory, int maxBodyChars, int maxCatalogChars) {

  public SkillProperties {
    if (directory == null || directory.isBlank()) {
      directory = "./skills";
    }
    if (maxBodyChars <= 0) {
      maxBodyChars = 12000;
    }
    if (maxCatalogChars <= 0) {
      maxCatalogChars = 3000;
    }
  }
}
