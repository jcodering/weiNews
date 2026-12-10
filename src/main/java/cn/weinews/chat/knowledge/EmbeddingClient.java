package cn.weinews.chat.knowledge;

import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.errors.OpenAIServiceException;
import com.openai.models.embeddings.Embedding;
import com.openai.models.embeddings.EmbeddingCreateParams;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class EmbeddingClient {
  private final RagProperties properties;
  private OpenAIClient client;

  public EmbeddingClient(RagProperties properties) {
    this.properties = properties;
  }

  public String fingerprint() {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(
                      (properties.embeddingBaseUrl() + "\n" + properties.embeddingModel())
                          .getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  public List<List<Double>> embed(List<String> texts) {
    if (!properties.embeddingConfigured())
      throw new RagException(
          "请配置 EMBEDDING_BASE_URL、EMBEDDING_MODEL；百炼还需配置 DASHSCOPE_API_KEY 或 EMBEDDING_API_KEY。");
    List<List<Double>> vectors = new ArrayList<>();
    for (int start = 0; start < texts.size(); start += 16) {
      List<String> batch = texts.subList(start, Math.min(start + 16, texts.size()));
      List<Embedding> data;
      try {
        EmbeddingCreateParams params =
            EmbeddingCreateParams.builder()
                .model(properties.embeddingModel())
                .inputOfArrayOfStrings(batch)
                .encodingFormat(EmbeddingCreateParams.EncodingFormat.FLOAT)
                .build();
        data = client().embeddings().create(params).data();
      } catch (OpenAIServiceException error) {
        throw new RagException(
            HttpStatus.BAD_GATEWAY,
            "Embedding 服务请求失败（HTTP " + error.statusCode() + "），请检查百炼密钥、业务空间兼容地址和模型权限。");
      } catch (RuntimeException error) {
        throw new RagException(HttpStatus.BAD_GATEWAY, "Embedding 服务连接失败或返回格式有误，请检查服务配置。");
      }
      if (data.size() != batch.size()) throw new RagException("Embedding 返回的向量数量不正确，请检查兼容接口。");
      List<List<Double>> ordered = new ArrayList<>();
      for (int i = 0; i < batch.size(); i++) ordered.add(null);
      try {
        for (Embedding item : data) {
          long index = item.index();
          List<Float> embedding = item.embedding();
          if (index < 0
              || index >= batch.size()
              || ordered.get((int) index) != null
              || embedding.isEmpty()) throw new RagException("Embedding 返回格式有误。");
          List<Double> vector = new ArrayList<>();
          double norm = 0;
          for (Float value : embedding) {
            if (value == null || !Float.isFinite(value))
              throw new RagException("Embedding 返回了无效数值。");
            double number = value.doubleValue();
            vector.add(number);
            norm += number * number;
          }
          if (norm == 0) throw new RagException("Embedding 返回了零向量，无法检索。");
          ordered.set((int) index, List.copyOf(vector));
        }
      } catch (RagException error) {
        throw error;
      } catch (RuntimeException error) {
        throw new RagException(HttpStatus.BAD_GATEWAY, "Embedding 返回格式有误。");
      }
      vectors.addAll(ordered);
    }
    if (!vectors.isEmpty()
        && vectors.stream().anyMatch(vector -> vector.size() != vectors.get(0).size()))
      throw new RagException("Embedding 向量维度不一致。");
    return List.copyOf(vectors);
  }

  private synchronized OpenAIClient client() {
    if (client == null) {
      String key = properties.embeddingApiKey();
      boolean noAuth = key == null || key.isBlank();
      var builder =
          OpenAIOkHttpClient.builder()
              .baseUrl(properties.embeddingBaseUrl().replaceAll("/+$", ""))
              .apiKey(noAuth ? "local-no-key" : key)
              .timeout(Duration.ofSeconds(60))
              .maxRetries(0);
      // Preserve no-auth support for local OpenAI-compatible embedding servers.
      if (noAuth)
        builder.addInterceptor(
            chain ->
                chain.proceed(chain.request().newBuilder().removeHeader("Authorization").build()));
      client = builder.build();
    }
    return client;
  }

  @PreDestroy
  synchronized void close() {
    if (client != null) client.close();
  }
}
