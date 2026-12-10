package cn.weinews.chat.knowledge;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** Qdrant REST adapter. The collection is validated, never silently recreated. */
@Component
public class QdrantStore {
  private final RagProperties properties;
  private final JsonHttp http = new JsonHttp();

  public QdrantStore(RagProperties properties) {
    if (!properties.collection().matches("[A-Za-z0-9_-]{1,80}"))
      throw new IllegalArgumentException("Invalid Qdrant collection name");
    this.properties = properties;
  }

  public boolean available() {
    try {
      return request("GET", "", null).status() == 200;
    } catch (RagException error) {
      return false;
    }
  }

  public synchronized void ensureCollection(int dimensions) {
    JsonHttp.Result response = request("GET", collectionPath(), null);
    if (response.status() == 404) {
      request(
          "PUT",
          collectionPath(),
          Map.of("vectors", Map.of("size", dimensions, "distance", "Cosine")));
      response = request("GET", collectionPath(), null);
    }
    JsonNode config = response.body().path("result").path("config").path("params").path("vectors");
    if (config.path("size").asInt(-1) != dimensions
        || !config.path("distance").asString().equalsIgnoreCase("Cosine")) {
      throw new RagException("Qdrant集合的向量维度或距离算法不匹配，请为当前Embedding模型配置新集合后重新入库。");
    }
  }

  public void upsert(KnowledgeDocument document, List<List<Double>> vectors) {
    for (int start = 0; start < vectors.size(); start += 32) {
      List<Map<String, Object>> points = new ArrayList<>();
      for (int i = start; i < Math.min(start + 32, vectors.size()); i++) {
        var chunk = document.chunks().get(i);
        String pointId =
            UUID.nameUUIDFromBytes(
                    (document.id() + ":" + chunk.index()).getBytes(StandardCharsets.UTF_8))
                .toString();
        points.add(
            Map.of(
                "id",
                pointId,
                "vector",
                vectors.get(i),
                "payload",
                Map.of(
                    "documentId",
                    document.id(),
                    "filename",
                    document.filename(),
                    "chunkIndex",
                    chunk.index(),
                    "text",
                    chunk.text(),
                    "embeddingFingerprint",
                    document.embeddingFingerprint())));
      }
      JsonHttp.Result result =
          request("PUT", collectionPath() + "/points?wait=true", Map.of("points", points));
      if (result.status() == 404) throw new RagException("Qdrant集合不存在，请重新入库。");
      if (!result.body().path("result").path("status").asString().equals("completed")) {
        throw new RagException("Qdrant未确认向量写入完成，请稍后重试。");
      }
    }
  }

  public void delete(String documentId) {
    JsonHttp.Result result =
        request(
            "POST",
            collectionPath() + "/points/delete?wait=true",
            Map.of(
                "filter",
                Map.of(
                    "must",
                    List.of(Map.of("key", "documentId", "match", Map.of("value", documentId))))));
    // An absent collection contains no points to delete.
    if (result.status() != 404 && result.status() != 200) throw new RagException("Qdrant删除未完成。");
  }

  public List<Source> search(List<Double> vector, List<String> readyIds, String fingerprint) {
    Map<String, Object> filter =
        Map.of(
            "must",
            List.of(
                Map.of("key", "documentId", "match", Map.of("any", readyIds)),
                Map.of("key", "embeddingFingerprint", "match", Map.of("value", fingerprint))));
    JsonHttp.Result response =
        request(
            "POST",
            collectionPath() + "/points/query",
            Map.of(
                "query",
                vector,
                "filter",
                filter,
                "limit",
                properties.topK(),
                "score_threshold",
                properties.scoreThreshold(),
                "with_payload",
                true));
    if (response.status() == 404) throw new RagException("Qdrant知识库集合不存在，请重新入库。");
    JsonNode points = response.body().path("result").path("points");
    if (!points.isArray()) throw new RagException("Qdrant检索响应格式有误。");
    List<Source> sources = new ArrayList<>();
    for (JsonNode point : points) {
      JsonNode payload = point.path("payload");
      String id = payload.path("documentId").asString("");
      String text = payload.path("text").asString("");
      if (!readyIds.contains(id) || text.isBlank()) continue;
      sources.add(
          new Source(
              id,
              payload.path("filename").asString("文档"),
              payload.path("chunkIndex").asInt(),
              text,
              point.path("score").asDouble()));
    }
    return List.copyOf(sources);
  }

  private String collectionPath() {
    return "/" + properties.collection();
  }

  private JsonHttp.Result request(String method, String path, Object body) {
    Map<String, String> headers =
        properties.qdrantApiKey().isBlank()
            ? Map.of()
            : Map.of("api-key", properties.qdrantApiKey());
    return http.send(
        method,
        properties.qdrantUrl().replaceAll("/+$", "") + "/collections" + path,
        body,
        headers,
        "Qdrant");
  }

  public record Source(
      String documentId, String filename, int chunkIndex, String text, double score) {}
}
