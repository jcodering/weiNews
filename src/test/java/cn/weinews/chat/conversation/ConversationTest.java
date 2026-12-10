package cn.weinews.chat.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class ConversationTest {
  @Test
  void retainsOnlyTheLastTenCompleteTurns() {
    Conversation conversation = new Conversation();
    for (int i = 0; i < 12; i++) {
      conversation.begin();
      conversation.commit("question-" + i, "answer-" + i);
      conversation.release();
    }
    assertThat(conversation.history()).hasSize(20);
    assertThat(conversation.history().get(0))
        .isEqualTo(new Conversation.MessageView("user", "question-2"));
    assertThat(conversation.history().get(19))
        .isEqualTo(new Conversation.MessageView("assistant", "answer-11"));
  }

  @Test
  void rejectsConcurrentGenerationAndClearingUntilTheRequestFinishes() {
    Conversation conversation = new Conversation();
    conversation.begin();
    assertThatThrownBy(conversation::begin).isInstanceOf(ResponseStatusException.class);
    assertThatThrownBy(conversation::clear).isInstanceOf(ResponseStatusException.class);
    conversation.release();
    conversation.clear();
    assertThat(conversation.begin()).isEmpty();
    conversation.release();
  }

  @Test
  void clearingRemovesTheModelContext() {
    Conversation conversation = new Conversation();
    conversation.begin();
    conversation.commit("我的名字是小明", "你好，小明");
    conversation.release();
    conversation.clear();
    assertThat(conversation.history()).isEmpty();
    assertThat(conversation.begin()).isEmpty();
    conversation.release();
  }
}
