# Repository Guidelines

## Project Structure & Module Organization

This workspace contains a Java 17, Maven, Spring Boot 4.0.10, Spring AI 2.0.3, and LangChain4j 1.24.1 chatbot. No Git repository is initialized.

Application code lives in `src/main/java/cn/weinews/chat/`, grouped into conversation, weather, order, tools, knowledge, and web features. Spring AI owns model calls and tool orchestration; LangChain4j declares and executes tools through an adapter. Weather data comes from Open-Meteo; demonstration orders are an immutable Map in `order/StaticOrderRepository.java`. Register tool objects through the single provider in `tools/ChatToolConfiguration.java`, with one shared per-answer invocation budget. The knowledge feature uses a separate OpenAI Java SDK client (default Bailian qwen3.7-text-embedding-flash; independent DASHSCOPE_API_KEY/EMBEDDING_API_KEY) and Qdrant REST, with fixed-token, recursive, semantic and LLM splitting. Local catalog files under ignored `data/knowledge/` persist preview chunks and ingestion state; only READY document IDs enter retrieval. The skill feature assembles `skills/<name>/SKILL.md` files (frontmatter `name`/`description`/`triggers` plus body) from the external `app.skills.directory` and the classpath, routing by explicit `skill` parameter or trigger-word scoring; only the matched body enters the system prompt, and `references/` files stay out of context until the model calls `listSkillReferences`/`readSkillReference`. Keep `skills/` under version control so skill changes are reviewable. Spring Boot serves static resources from `src/main/resources/static/`, including `knowledge.html`. JUnit tests follow Maven conventions in `src/test/java/`; dependency-free JavaScript tests live in `tests/`. Entry points and architecture are documented in `README.md`.

## Build, Test, and Development Commands

Use JDK 17 and the included Maven Wrapper (Maven 3.9.11). Run `./mvnw compile` to resolve dependencies and compile, `./mvnw spring-boot:run` for development, and `./mvnw clean verify` for tests, format checks, lint, and a runnable JAR. Use `./mvnw spotless:apply` to format Java. Run `node --test tests/*.test.mjs` with Node.js 22+ for SSE parser tests; there is no npm build or npm dependency installation.

Keep tool and dependency versions pinned. Maven versions are managed by the fixed parent, BOM, and plugin versions in `pom.xml`; wrapper distribution verification is in `.mvn/wrapper/maven-wrapper.properties`. Document command and runtime changes in `README.md`.

## Coding Style & Naming Conventions

Use Google Java Format through Spotless and the shared Checkstyle rules. Keep frontend files at two-space indentation. Use descriptive, feature-oriented names and avoid unrelated formatting changes.

Configure a shared formatter and linter when source code is introduced. Prefer feature-oriented names over generic modules such as `misc` or `helpers`.

## Testing Guidelines

Use JUnit 5, AssertJ, and Reactor Test for Java. HTTP integration tests run local model, weather, embedding and Qdrant stubs through the actual clients, Spring AI adapter and LangChain4j executor, never a paid provider. Knowledge tests cover extraction, all four splitters, persistent catalog recovery, asynchronous indexing and retries, vector dimension mismatch, retrieval and chat sources. Skill tests cover frontmatter parsing, directory assembly, malformed skill isolation, trigger routing, body truncation and reference-file whitelisting. Distinguish protocol stub checks from real Qdrant/provider verification. JavaScript protocol tests use Node's built-in test runner. No coverage threshold is configured. Name tests after the behavior being verified.

Bug fixes should include a regression test where practical. Document how to run the complete suite and any required test configuration.

## Commit & Pull Request Guidelines

No commit history is available to establish a message convention. Use concise, imperative subjects, such as `Add initial application scaffold`, and keep commits focused.

Pull requests should explain the change, list verification performed, and link relevant issues. Include screenshots for visible interface changes and identify configuration or migration steps.

## Security & Configuration

Never commit credentials or local secrets. `.env.example` and `application-local.properties.example` contain placeholders; `.env` and `application-local.properties` are ignored. The latter is auto-imported from the project working directory. Keep model credentials on the server, render user/model text without HTML interpretation, and keep conversation history isolated by session. Weather tools use configured hosts, bounded timeouts and a per-answer tool budget; never fabricate data when weather services fail. Default network binding is localhost.
