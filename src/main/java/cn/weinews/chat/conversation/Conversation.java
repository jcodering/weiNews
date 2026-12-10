package cn.weinews.chat.conversation;

import java.util.ArrayList;
import java.util.List;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** One browser session owns one conversation. Only completed turns enter model context. */
public final class Conversation {
  private static final int MAX_MESSAGES = 20;

  private final List<Message> messages = new ArrayList<>();
  private boolean generating;

  public synchronized List<Message> begin() {
    requireIdle();
    generating = true;
    return List.copyOf(messages);
  }

  public synchronized void commit(String question, String answer) {
    messages.add(new UserMessage(question));
    messages.add(new AssistantMessage(answer));
    while (messages.size() > MAX_MESSAGES) {
      messages.subList(0, 2).clear();
    }
  }

  public synchronized void release() {
    generating = false;
  }

  public synchronized List<MessageView> history() {
    return messages.stream()
        .map(message -> new MessageView(message.getMessageType().getValue(), message.getText()))
        .toList();
  }

  public synchronized void clear() {
    requireIdle();
    messages.clear();
  }

  private void requireIdle() {
    if (generating) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "当前会话正在生成回复，请等待完成后再操作。");
    }
  }

  public record MessageView(String role, String content) {}
}
