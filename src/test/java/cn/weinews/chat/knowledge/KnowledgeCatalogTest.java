package cn.weinews.chat.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KnowledgeCatalogTest {
  @TempDir Path directory;

  @Test
  void previewsSurviveRestartAndInterruptedIngestionBecomesRetryable() throws Exception {
    RagProperties properties =
        new RagProperties(
            true, directory.toString(), "http://localhost", "test", "", "", "", "", 4, .5);
    KnowledgeCatalog catalog = new KnowledgeCatalog(properties);
    String id = UUID.randomUUID().toString();
    var doc =
        new KnowledgeDocument(
            id,
            "policy.md",
            "2026-12-02T00:00:00Z",
            new ChunkOptions(ChunkOptions.Strategy.RECURSIVE, 512, 64, .75),
            KnowledgeDocument.Status.PREVIEW,
            "",
            "",
            List.of(new DocumentSplitter.Chunk(1, "报销政策", 6)));
    catalog.save(doc);
    assertThat(new KnowledgeCatalog(properties).get(id)).isEqualTo(doc);
    catalog.save(doc.withStatus(KnowledgeDocument.Status.INDEXING, "", "model"));
    KnowledgeCatalog reloaded = new KnowledgeCatalog(properties);
    assertThat(reloaded.get(id).status()).isEqualTo(KnowledgeDocument.Status.FAILED);
    assertThat(reloaded.get(id).error()).contains("重启");
    reloaded.remove(id);
    assertThat(new KnowledgeCatalog(properties).all()).isEmpty();
  }
}
