package cn.weinews.chat.knowledge;

import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class KnowledgeRetriever {
  private final RagProperties properties;
  private final KnowledgeCatalog catalog;
  private final EmbeddingClient embeddings;
  private final QdrantStore qdrant;
  private final TokenCodec tokens;

  public KnowledgeRetriever(
      RagProperties properties,
      KnowledgeCatalog catalog,
      EmbeddingClient embeddings,
      QdrantStore qdrant,
      TokenCodec tokens) {
    this.properties = properties;
    this.catalog = catalog;
    this.embeddings = embeddings;
    this.qdrant = qdrant;
    this.tokens = tokens;
  }

  public List<QdrantStore.Source> retrieve(String question) {
    if (!properties.enabled()) return List.of();
    var ready =
        catalog.all().stream()
            .filter(document -> document.status() == KnowledgeDocument.Status.READY)
            .toList();
    if (ready.isEmpty()) return List.of();
    if (ready.stream()
        .anyMatch(document -> !document.embeddingFingerprint().equals(embeddings.fingerprint()))) {
      throw new RagException("知识库的Embedding配置已改变，请恢复原模型或重新入库。");
    }
    String query =
        tokens.count(question) <= 2048 ? question : tokens.windows(question, 2048, 0).get(0);
    List<Double> vector = embeddings.embed(List.of(query)).get(0);
    return qdrant.search(
        vector, ready.stream().map(KnowledgeDocument::id).toList(), embeddings.fingerprint());
  }
}
