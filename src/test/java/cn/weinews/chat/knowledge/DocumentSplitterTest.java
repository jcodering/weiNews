package cn.weinews.chat.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;

class DocumentSplitterTest {
  private final TokenCodec tokens = new TokenCodec();
  private final EmbeddingClient embeddings = mock(EmbeddingClient.class);
  private final ChatModel model = mock(ChatModel.class);
  private final DocumentSplitter splitter =
      new DocumentSplitter(tokens, embeddings, model, "test-key");

  @Test
  void fixedTokenWindowsPreserveChineseEmojiAndOriginalTextWithoutOverlap() {
    String text = "你好，知识库。🧑‍💻检索天气与订单。<|endoftext|>\n".repeat(60);
    var chunks = splitter.split(text, options(ChunkOptions.Strategy.FIXED, 0));
    assertThat(chunks).hasSizeGreaterThan(1);
    assertThat(String.join("", chunks.stream().map(DocumentSplitter.Chunk::text).toList()))
        .isEqualTo(text);
    assertThat(chunks)
        .allSatisfy(
            chunk -> {
              assertThat(chunk.tokenCount())
                  .isEqualTo(tokens.count(chunk.text()))
                  .isLessThanOrEqualTo(128);
              assertThat(chunk.text()).doesNotContain("\uFFFD");
            });
    verifyNoInteractions(embeddings, model);
  }

  @Test
  void overlappingWindowsRetainASharedSuffixWithinTheTokenLimit() {
    var chunks = tokens.windows("这是用于重叠切分的中文句子。".repeat(100), 128, 20);
    assertThat(chunks).hasSizeGreaterThan(1);
    assertThat(chunks)
        .allSatisfy(chunk -> assertThat(tokens.count(chunk)).isLessThanOrEqualTo(128));
    assertThat(
            java.util.stream.IntStream.rangeClosed(1, Math.min(100, chunks.get(1).length()))
                .anyMatch(
                    length ->
                        chunks.get(0).endsWith(chunks.get(1).substring(0, length))
                            && tokens.count(chunks.get(1).substring(0, length)) >= 15
                            && tokens.count(chunks.get(1).substring(0, length)) <= 20))
        .isTrue();
  }

  @Test
  void recursiveSplittingRetainsParagraphBoundariesAndFallsBackForLongUnbrokenText() {
    String text = "第一章 报销政策\n\n" + "交通费需要发票。".repeat(80) + "\n\n第二章 假期\n\n" + "请假需要审批。".repeat(80);
    var chunks = splitter.split(text, options(ChunkOptions.Strategy.RECURSIVE, 0));
    assertThat(String.join("", chunks.stream().map(DocumentSplitter.Chunk::text).toList()))
        .isEqualTo(text);
    assertThat(chunks).allSatisfy(chunk -> assertThat(chunk.tokenCount()).isLessThanOrEqualTo(128));
    var fallback =
        splitter.split(
            "abcdefgh0123456789".repeat(100), options(ChunkOptions.Strategy.RECURSIVE, 0));
    assertThat(fallback).hasSizeGreaterThan(1);
    verifyNoInteractions(embeddings, model);
  }

  @Test
  void semanticSplittingUsesEmbeddingSimilarityToSeparateTopics() {
    when(embeddings.embed(any()))
        .thenReturn(List.of(List.of(1.0, 0.0), List.of(0.99, 0.01), List.of(0.0, 1.0)));
    var chunks = splitter.split("交通费要发票。报销要审批。今天有小雨。", options(ChunkOptions.Strategy.SEMANTIC, 0));
    assertThat(chunks)
        .extracting(DocumentSplitter.Chunk::text)
        .containsExactly("交通费要发票。报销要审批。", "今天有小雨。");
    verifyNoInteractions(model);
  }

  @Test
  void llmSplittingUsesValidatedBoundariesAndPreservesOriginalText() {
    when(model.call(any(String.class))).thenReturn("```json\n{\"breakAfter\":[2,3]}\n```");
    var chunks = splitter.split("交通费要发票。\n\n报销要审批。今天有小雨。", options(ChunkOptions.Strategy.LLM, 0));
    assertThat(chunks)
        .extracting(DocumentSplitter.Chunk::text)
        .containsExactly("交通费要发票。\n\n报销要审批。", "今天有小雨。");
    verifyNoInteractions(embeddings);
  }

  @Test
  void invalidLlmBoundariesFailInsteadOfDroppingOrInventingDocumentContent() {
    for (String result :
        List.of(
            "{\"breakAfter\":[1]}",
            "{\"breakAfter\":[2,1,3]}",
            "{\"breakAfter\":[4]}",
            "not JSON")) {
      when(model.call(any(String.class))).thenReturn(result);
      assertThatThrownBy(() -> splitter.split("一。二。三。", options(ChunkOptions.Strategy.LLM, 0)))
          .isInstanceOf(RagException.class)
          .hasMessageContaining("边界无效");
    }
  }

  @Test
  void validatesOptionsAndLimitsBeforeMakingModelRequests() {
    assertThatThrownBy(() -> new ChunkOptions(ChunkOptions.Strategy.FIXED, 127, 0, .75))
        .isInstanceOf(RagException.class);
    assertThatThrownBy(() -> new ChunkOptions(ChunkOptions.Strategy.RECURSIVE, 128, 65, .75))
        .isInstanceOf(RagException.class);
    assertThatThrownBy(() -> options(ChunkOptions.Strategy.SEMANTIC, 1))
        .isInstanceOf(RagException.class);
    assertThatThrownBy(
            () -> splitter.split("句。".repeat(257), options(ChunkOptions.Strategy.LLM, 0)))
        .isInstanceOf(RagException.class)
        .hasMessageContaining("256");
    verifyNoInteractions(embeddings, model);
  }

  private ChunkOptions options(ChunkOptions.Strategy strategy, int overlap) {
    return new ChunkOptions(strategy, 128, overlap, .75);
  }
}
