package cn.weinews.chat.tools;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecifications;
import dev.langchain4j.service.tool.DefaultToolExecutor;
import dev.langchain4j.service.tool.ToolExecutor;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import tools.jackson.databind.json.JsonMapper;

/** Adapts LangChain4j tool schemas AND executors to Spring AI's tool calling loop. */
public final class LangChainToolCallback implements ToolCallback {
  private final ToolDefinition definition;
  private final ToolExecutor executor;
  private final AtomicInteger remainingCalls;

  private LangChainToolCallback(Object target, Method method, AtomicInteger remainingCalls) {
    var specification = ToolSpecifications.toolSpecificationFrom(method);
    String schema =
        JsonMapper.builder().build().readTree(specification.toJson()).path("parameters").toString();
    this.definition =
        ToolDefinition.builder()
            .name(specification.name())
            .description(specification.description())
            .inputSchema(schema)
            .build();
    this.executor = new DefaultToolExecutor(target, method);
    this.remainingCalls = remainingCalls;
  }

  public static List<ToolCallback> forRequest(Object target, int maxCalls) {
    return forRequest(List.of(target), maxCalls);
  }

  public static List<ToolCallback> forRequest(List<?> targets, int maxCalls) {
    AtomicInteger remaining = new AtomicInteger(maxCalls);
    return targets.stream()
        .flatMap(
            target ->
                Arrays.stream(target.getClass().getMethods())
                    .filter(method -> method.isAnnotationPresent(Tool.class))
                    .<ToolCallback>map(
                        method -> new LangChainToolCallback(target, method, remaining)))
        .toList();
  }

  @Override
  public ToolDefinition getToolDefinition() {
    return definition;
  }

  @Override
  public String call(String toolInput) {
    if (remainingCalls.decrementAndGet() < 0) {
      throw new IllegalStateException("本次问答的工具调用次数已达上限，请缩小查询范围后重试。");
    }
    return executor.execute(
        ToolExecutionRequest.builder().name(definition.name()).arguments(toolInput).build(), null);
  }
}
