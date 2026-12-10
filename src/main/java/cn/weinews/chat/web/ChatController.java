package cn.weinews.chat.web;

import cn.weinews.chat.conversation.ChatService;
import cn.weinews.chat.conversation.ChatService.ChatEvent;
import cn.weinews.chat.conversation.ChatService.ModelStatus;
import cn.weinews.chat.conversation.Conversation;
import cn.weinews.chat.conversation.Conversation.MessageView;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

@RestController
@RequestMapping("/api")
public class ChatController {
  private static final String CONVERSATION = Conversation.class.getName();
  private final ChatService service;

  public ChatController(ChatService service) {
    this.service = service;
  }

  @GetMapping("/config")
  public ModelStatus config() {
    return service.status();
  }

  @GetMapping("/chat/history")
  public List<MessageView> history(HttpServletRequest request) {
    HttpSession session = request.getSession(false);
    return session == null ? List.of() : conversation(session).history();
  }

  @DeleteMapping("/chat/history")
  public void clear(HttpServletRequest request) {
    HttpSession session = request.getSession(false);
    if (session != null) {
      conversation(session).clear();
    }
  }

  @PostMapping(value = "/chat/messages", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public Flux<ServerSentEvent<ChatEvent>> chat(
      @Valid @RequestBody ChatRequest request, HttpSession session) {
    return service.reply(conversation(session), request.message().strip(), request.skill());
  }

  private Conversation conversation(HttpSession session) {
    synchronized (session) {
      Conversation conversation = (Conversation) session.getAttribute(CONVERSATION);
      if (conversation == null) {
        conversation = new Conversation();
        session.setAttribute(CONVERSATION, conversation);
      }
      return conversation;
    }
  }

  public record ChatRequest(
      @NotBlank(message = "请输入问题。") @Size(max = 8000, message = "问题不能超过 8000 个字符。") String message,
      @Size(max = 64, message = "技能名不能超过 64 个字符。") String skill) {}
}
