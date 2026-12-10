package cn.weinews.chat.tools;

import java.util.List;

/** Tool objects exposed to the LangChain4j AI Service. */
public record ChatAgentTools(List<Object> tools) {
  public ChatAgentTools {
    tools = List.copyOf(tools);
  }
}
