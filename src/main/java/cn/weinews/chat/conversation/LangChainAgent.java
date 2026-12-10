package cn.weinews.chat.conversation;

import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.UserMessage;

/** The LangChain4j AI Service entry point for one streamed answer. */
public interface LangChainAgent {
  TokenStream chat(@UserMessage String message);
}
