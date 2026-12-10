package cn.weinews.chat.knowledge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class KnowledgeCatalog {
  private final Path directory;
  private final Map<String, KnowledgeDocument> documents = new LinkedHashMap<>();
  private final JsonMapper json = JsonMapper.builder().build();

  public KnowledgeCatalog(RagProperties properties) throws IOException {
    directory = Path.of(properties.dataDir()).toAbsolutePath().normalize();
    Files.createDirectories(directory);
    try (var paths = Files.list(directory)) {
      for (Path file :
          paths.filter(path -> path.getFileName().toString().endsWith(".json")).toList()) {
        KnowledgeDocument document =
            json.readValue(Files.readString(file), KnowledgeDocument.class);
        UUID.fromString(document.id());
        if (document.status() == KnowledgeDocument.Status.INDEXING) {
          document =
              document.withStatus(
                  KnowledgeDocument.Status.FAILED,
                  "服务重启中断了入库，可重新入库。",
                  document.embeddingFingerprint());
          write(document);
        }
        documents.put(document.id(), document);
      }
    }
  }

  public synchronized void save(KnowledgeDocument document) {
    UUID.fromString(document.id());
    if (!documents.containsKey(document.id()) && documents.size() >= 100)
      throw new RagException("本地知识库最多保存100份文档，请删除不用的文档。");
    try {
      write(document);
      documents.put(document.id(), document);
    } catch (IOException error) {
      throw new RagException(HttpStatus.INTERNAL_SERVER_ERROR, "无法保存知识库元数据，请检查本地目录权限和磁盘空间。");
    }
  }

  private void write(KnowledgeDocument document) throws IOException {
    Path target = directory.resolve(document.id() + ".json");
    Path staging = Files.createTempFile(directory, "document-", ".tmp");
    try {
      Files.writeString(staging, json.writeValueAsString(document));
      Files.move(
          staging, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } finally {
      Files.deleteIfExists(staging);
    }
  }

  public synchronized KnowledgeDocument get(String id) {
    KnowledgeDocument document = documents.get(id);
    if (document == null) throw new RagException(HttpStatus.NOT_FOUND, "未找到文档。");
    return document;
  }

  public synchronized List<KnowledgeDocument> all() {
    return documents.values().stream()
        .sorted(Comparator.comparing(KnowledgeDocument::createdAt).reversed())
        .toList();
  }

  public synchronized void remove(String id) {
    get(id);
    try {
      Files.deleteIfExists(directory.resolve(id + ".json"));
      documents.remove(id);
    } catch (IOException error) {
      throw new RagException(HttpStatus.INTERNAL_SERVER_ERROR, "无法删除文档元数据。");
    }
  }
}
