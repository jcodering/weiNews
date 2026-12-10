package cn.weinews.chat.knowledge;

public record ChunkOptions(
    Strategy strategy, int maxTokens, int overlapTokens, double semanticThreshold) {
  public ChunkOptions {
    if (strategy == null) throw new RagException("请选择切分方式。");
    if (maxTokens < 128 || maxTokens > 2048) throw new RagException("片段大小应为128到2048 tokens。");
    if (overlapTokens < 0 || overlapTokens > maxTokens / 2)
      throw new RagException("重叠 tokens 应为0到片段大小的一半。");
    if (!Double.isFinite(semanticThreshold) || semanticThreshold < 0 || semanticThreshold > 1)
      throw new RagException("语义相似度阈值应为0到1。");
    if ((strategy == Strategy.SEMANTIC || strategy == Strategy.LLM) && overlapTokens != 0)
      throw new RagException("语义和LLM切分不使用重叠，请将重叠 tokens 设为0。");
  }

  public enum Strategy {
    FIXED,
    RECURSIVE,
    SEMANTIC,
    LLM
  }
}
