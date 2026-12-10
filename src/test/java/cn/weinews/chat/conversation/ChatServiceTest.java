package cn.weinews.chat.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cn.weinews.chat.knowledge.KnowledgeRetriever;
import cn.weinews.chat.skill.SkillProperties;
import cn.weinews.chat.skill.SkillRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

class ChatServiceTest {
  private final ChatModel model = mock(ChatModel.class);
  private final Conversation conversation = new Conversation();

  @BeforeEach
  void configureModelDefaults() {
    when(model.getOptions()).thenReturn(ToolCallingChatOptions.builder().build());
  }

  @Test
  void commitsOnlyAfterTheEntireModelResponseCompletes() {
    when(model.stream(any(Prompt.class))).thenReturn(Flux.just(chunk("你好"), chunk("，世界")));

    StepVerifier.create(service("test-key").reply(conversation, "打个招呼"))
        .assertNext(event -> assertThat(event.data().content()).isEqualTo("你好"))
        .assertNext(
            event -> {
              assertThat(event.data().content()).isEqualTo("，世界");
              assertThat(conversation.history()).isEmpty();
            })
        .assertNext(event -> assertThat(event.event()).isEqualTo("done"))
        .verifyComplete();

    assertThat(conversation.history())
        .containsExactly(
            new Conversation.MessageView("user", "打个招呼"),
            new Conversation.MessageView("assistant", "你好，世界"));
  }

  @Test
  void providerErrorsDoNotLeakDetailsOrCommitAPartialAnswer() {
    when(model.stream(any(Prompt.class)))
        .thenReturn(
            Flux.concat(
                Flux.just(chunk("未完成")),
                Flux.error(new IllegalStateException("sensitive-provider-details"))));

    StepVerifier.create(service("test-key").reply(conversation, "测试失败"))
        .expectNextCount(1)
        .assertNext(
            event -> {
              assertThat(event.event()).isEqualTo("error");
              assertThat(event.data().content()).doesNotContain("sensitive-provider-details");
            })
        .verifyComplete();

    assertThat(conversation.history()).isEmpty();
    assertThat(conversation.begin()).isEmpty();
    conversation.release();
  }

  @Test
  void cancellationReleasesTheConversationWithoutSavingThePartialTurn() {
    when(model.stream(any(Prompt.class)))
        .thenReturn(Flux.concat(Flux.just(chunk("未完成")), Flux.never()));

    StepVerifier.create(service("test-key").reply(conversation, "取消测试"))
        .expectNextCount(1)
        .thenCancel()
        .verify();

    assertThat(conversation.history()).isEmpty();
    assertThat(conversation.begin()).isEmpty();
    conversation.release();
  }

  @Test
  void synchronousProviderFailuresAlsoReleaseTheConversation() {
    when(model.stream(any(Prompt.class))).thenThrow(new IllegalArgumentException("bad provider"));

    StepVerifier.create(service("test-key").reply(conversation, "测试"))
        .assertNext(event -> assertThat(event.event()).isEqualTo("error"))
        .verifyComplete();

    assertThat(conversation.begin()).isEmpty();
    conversation.release();
  }

  @Test
  void anEmptyResponseIsAnErrorAndDoesNotBecomeConversationHistory() {
    when(model.stream(any(Prompt.class))).thenReturn(Flux.empty());

    StepVerifier.create(service("test-key").reply(conversation, "测试"))
        .assertNext(event -> assertThat(event.event()).isEqualTo("error"))
        .verifyComplete();

    assertThat(conversation.history()).isEmpty();
  }

  @Test
  void idleTimeoutReturnsAnErrorAndReleasesTheSession() {
    when(model.stream(any(Prompt.class))).thenReturn(Flux.never());
    ChatService service =
        new ChatService(
            model,
            "system",
            "test-model",
            Duration.ofMillis(30),
            "test-key",
            () -> new ToolCallback[0],
            mock(KnowledgeRetriever.class),
            noSkills());

    StepVerifier.create(service.reply(conversation, "测试超时"))
        .assertNext(
            event -> {
              assertThat(event.event()).isEqualTo("error");
              assertThat(event.data().content()).contains("超时");
            })
        .verifyComplete();

    assertThat(conversation.history()).isEmpty();
    // The terminal signal can precede the asynchronous doFinally callback.
    org.awaitility.Awaitility.await()
        .atMost(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              assertThat(conversation.begin()).isEmpty();
              conversation.release();
            });
  }

  @Test
  void oversizedAnswersAreRejectedWithoutSavingTheTurn() {
    when(model.stream(any(Prompt.class))).thenReturn(Flux.just(chunk("字".repeat(64001))));

    StepVerifier.create(service("test-key").reply(conversation, "测试长度限制"))
        .assertNext(event -> assertThat(event.event()).isEqualTo("error"))
        .verifyComplete();

    assertThat(conversation.history()).isEmpty();
  }

  @Test
  void missingCredentialsReturn503WithoutCallingTheProvider() {
    ChatService service = service("local-unconfigured");

    assertThat(service.status().configured()).isFalse();
    assertThatThrownBy(() -> service.reply(conversation, "你好"))
        .isInstanceOfSatisfying(
            ResponseStatusException.class,
            error -> assertThat(error.getStatusCode().value()).isEqualTo(503));
    org.mockito.Mockito.verify(model, org.mockito.Mockito.never()).stream(any(Prompt.class));
  }

  @Test
  void matchedSkillIsInjectedIntoTheSystemPromptAndAnnouncedFirst(@TempDir Path root)
      throws IOException {
    Path directory = root.resolve("refund-help");
    Files.createDirectories(directory);
    Files.writeString(
        directory.resolve("SKILL.md"),
        "---\nname: refund-help\ndescription: 处理退款诉求\ntriggers: 退款, 退货\n---\n先查订单再分类。\n");
    SkillRegistry registry = new SkillRegistry(new SkillProperties(true, root.toString(), 0, 0));
    when(model.stream(any(Prompt.class))).thenReturn(Flux.just(chunk("好的")));

    ChatService service =
        new ChatService(
            model,
            "system",
            "test-model",
            Duration.ofSeconds(5),
            "test-key",
            () -> new ToolCallback[0],
            mock(KnowledgeRetriever.class),
            registry);

    StepVerifier.create(service.reply(conversation, "我要申请退款"))
        .assertNext(
            event -> {
              assertThat(event.event()).isEqualTo("skill");
              assertThat(event.data().content()).isEqualTo("refund-help");
            })
        .assertNext(event -> assertThat(event.data().content()).isEqualTo("好的"))
        .assertNext(event -> assertThat(event.event()).isEqualTo("done"))
        .verifyComplete();

    var captor = org.mockito.ArgumentCaptor.forClass(Prompt.class);
    org.mockito.Mockito.verify(model).stream(captor.capture());
    String system = captor.getValue().getInstructions().get(0).getText();
    assertThat(system).contains("【已装配技能清单】").contains("【当前技能：refund-help】").contains("先查订单再分类。");
  }

  @Test
  void withoutAMatchingSkillNoSkillEventIsEmitted() {
    when(model.stream(any(Prompt.class))).thenReturn(Flux.just(chunk("你好")));

    StepVerifier.create(service("test-key").reply(conversation, "随便聊聊"))
        .assertNext(event -> assertThat(event.data().content()).isEqualTo("你好"))
        .assertNext(event -> assertThat(event.event()).isEqualTo("done"))
        .verifyComplete();
  }

  private ChatService service(String apiKey) {
    return new ChatService(
        model,
        "system",
        "test-model",
        Duration.ofSeconds(5),
        apiKey,
        () -> new ToolCallback[0],
        mock(KnowledgeRetriever.class),
        noSkills());
  }

  private static SkillRegistry noSkills() {
    return new SkillRegistry(new SkillProperties(false, "./target/no-skills", 0, 0));
  }

  private ChatResponse chunk(String text) {
    return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
  }
}
