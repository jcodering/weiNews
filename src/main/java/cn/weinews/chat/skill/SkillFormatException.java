package cn.weinews.chat.skill;

/** SKILL.md 结构不符合约定时抛出，消息不包含文件正文。 */
public class SkillFormatException extends RuntimeException {
  public SkillFormatException(String message) {
    super(message);
  }
}
