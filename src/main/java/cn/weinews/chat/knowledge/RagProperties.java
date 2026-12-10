package cn.weinews.chat.knowledge;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.rag")
public record RagProperties(
    boolean enabled,
    String dataDir,
    String qdrantUrl,
    String collection,
    String qdrantApiKey,
    String embeddingBaseUrl,
    String embeddingApiKey,
    String embeddingModel,
    int topK,
    double scoreThreshold) {
  public boolean embeddingConfigured() {
    return embeddingBaseUrl != null
        && !embeddingBaseUrl.isBlank()
        && embeddingModel != null
        && !embeddingModel.isBlank()
        && (!bailianEndpoint() || (embeddingApiKey != null && !embeddingApiKey.isBlank()));
  }

  boolean bailianEndpoint() {
    if (embeddingBaseUrl == null || embeddingBaseUrl.isBlank()) return false;
    try {
      String host = URI.create(embeddingBaseUrl).getHost();
      return host != null && host.toLowerCase(java.util.Locale.ROOT).endsWith(".aliyuncs.com");
    } catch (IllegalArgumentException error) {
      return false;
    }
  }
}
