package cn.weinews.chat.tools;

import cn.weinews.chat.order.OrderTools;
import cn.weinews.chat.skill.SkillTools;
import cn.weinews.chat.weather.WeatherTools;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** LangChain4j owns the model request and tool-calling loop for chat answers. */
@Configuration
public class LangChainAgentConfiguration {
  @Bean
  public ChatAgentTools chatAgentTools(
      WeatherTools weatherTools, OrderTools orderTools, SkillTools skillTools) {
    return new ChatAgentTools(List.of(weatherTools, orderTools, skillTools));
  }

  @Bean
  public OpenAiStreamingChatModel langChainStreamingChatModel(
      @Value("${spring.ai.openai.base-url}") String baseUrl,
      @Value("${spring.ai.openai.api-key}") String apiKey,
      @Value("${spring.ai.openai.chat.options.model}") String model,
      @Value("${spring.ai.openai.chat.options.temperature:0.7}") double temperature,
      @Value("${spring.ai.openai.timeout:90s}") Duration timeout) {
    return OpenAiStreamingChatModel.builder()
        .baseUrl(baseUrl)
        .apiKey(apiKey)
        .modelName(model)
        .temperature(temperature)
        .timeout(timeout)
        .build();
  }
}
