package cn.weinews.chat.knowledge;

import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class KnowledgeService {
  private final RagProperties properties;
  private final KnowledgeCatalog catalog;
  private final DocumentExtractor extractor;
  private final DocumentSplitter splitter;
  private final EmbeddingClient embeddings;
  private final QdrantStore qdrant;
  private final ThreadPoolExecutor worker =
      new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8));

  public KnowledgeService(
      RagProperties properties,
      KnowledgeCatalog catalog,
      DocumentExtractor extractor,
      DocumentSplitter splitter,
      EmbeddingClient embeddings,
      QdrantStore qdrant) {
    this.properties = properties;
    this.catalog = catalog;
    this.extractor = extractor;
    this.splitter = splitter;
    this.embeddings = embeddings;
    this.qdrant = qdrant;
  }

  public KnowledgeDocument preview(MultipartFile file, ChunkOptions options) {
    requireEnabled();
    var extracted = extractor.extract(file);
    var chunks = splitter.split(extracted.text(), options);
    KnowledgeDocument document =
        new KnowledgeDocument(
            UUID.randomUUID().toString(),
            extracted.filename(),
            Instant.now().toString(),
            options,
            KnowledgeDocument.Status.PREVIEW,
            "",
            "",
            chunks);
    catalog.save(document);
    return document;
  }

  public synchronized KnowledgeDocument index(String id) {
    requireEnabled();
    if (!properties.embeddingConfigured()) throw new RagException("请先配置独立的Embedding模型，再进行入库。");
    KnowledgeDocument document = catalog.get(id);
    if (document.status() == KnowledgeDocument.Status.INDEXING)
      throw new RagException(HttpStatus.CONFLICT, "文档正在入库，请勿重复提交。");
    if (document.status() == KnowledgeDocument.Status.READY)
      throw new RagException(HttpStatus.CONFLICT, "文档已经入库，无需重复操作。");
    if (catalog.all().stream()
        .anyMatch(
            item ->
                item.status() == KnowledgeDocument.Status.READY
                    && !item.embeddingFingerprint().equals(embeddings.fingerprint())))
      throw new RagException("当前知识库存在其他Embedding模型的向量，请恢复原配置或删除旧文档并改用新集合。");
    KnowledgeDocument indexing =
        document.withStatus(KnowledgeDocument.Status.INDEXING, "", embeddings.fingerprint());
    catalog.save(indexing);
    try {
      worker.execute(() -> ingest(indexing));
    } catch (RejectedExecutionException error) {
      catalog.save(document);
      throw new RagException(HttpStatus.TOO_MANY_REQUESTS, "入库任务已满，请稍后重试。");
    }
    return indexing;
  }

  private void ingest(KnowledgeDocument document) {
    try {
      List<List<Double>> vectors =
          embeddings.embed(document.chunks().stream().map(DocumentSplitter.Chunk::text).toList());
      qdrant.ensureCollection(vectors.get(0).size());
      qdrant.upsert(document, vectors);
      catalog.save(
          document.withStatus(KnowledgeDocument.Status.READY, "", document.embeddingFingerprint()));
    } catch (RuntimeException error) {
      String message =
          error instanceof RagException rag ? rag.getReason() : "入库失败，请检查Embedding和Qdrant服务后重试。";
      // Failed/partial points are excluded by the READY document-ID filter; retry overwrites stable
      // IDs.
      catalog.save(
          document.withStatus(
              KnowledgeDocument.Status.FAILED, message, document.embeddingFingerprint()));
    }
  }

  public synchronized void delete(String id) {
    KnowledgeDocument document = catalog.get(id);
    if (document.status() == KnowledgeDocument.Status.INDEXING)
      throw new RagException(HttpStatus.CONFLICT, "入库期间无法删除，请等待任务完成。");
    if (document.status() != KnowledgeDocument.Status.PREVIEW) qdrant.delete(id);
    catalog.remove(id);
  }

  public Status status() {
    return new Status(
        properties.enabled(),
        properties.embeddingConfigured(),
        qdrant.available(),
        properties.embeddingModel(),
        properties.collection(),
        catalog.all().stream()
            .filter(document -> document.status() == KnowledgeDocument.Status.READY)
            .count());
  }

  private void requireEnabled() {
    if (!properties.enabled()) throw new RagException("知识库已禁用，请设置 RAG_ENABLED=true。");
  }

  @PreDestroy
  void close() {
    worker.shutdownNow();
  }

  public record Status(
      boolean enabled,
      boolean embeddingConfigured,
      boolean qdrantAvailable,
      String embeddingModel,
      String collection,
      long readyDocuments) {}
}
