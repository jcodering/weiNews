package cn.weinews.chat.knowledge;

import cn.weinews.chat.knowledge.DocumentSplitter.Chunk;
import java.util.List;

public record KnowledgeDocument(
    String id,
    String filename,
    String createdAt,
    ChunkOptions options,
    Status status,
    String error,
    String embeddingFingerprint,
    List<Chunk> chunks) {
  public enum Status {
    PREVIEW,
    INDEXING,
    READY,
    FAILED
  }

  public KnowledgeDocument withStatus(Status next, String message, String fingerprint) {
    return new KnowledgeDocument(
        id, filename, createdAt, options, next, message, fingerprint, chunks);
  }

  public Summary summary() {
    return new Summary(id, filename, createdAt, options, status, error, chunks.size());
  }

  public record Summary(
      String id,
      String filename,
      String createdAt,
      ChunkOptions options,
      Status status,
      String error,
      int chunkCount) {}
}
