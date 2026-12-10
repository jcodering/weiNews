import { readEvents } from "./sse.js";

const $ = (id) => document.getElementById(id);
const form = $("chat-form");
const question = $("question");
const transcript = $("transcript");
const scrollArea = $("chat-scroll");
const sendButton = $("send-button");
const clearButton = $("clear-chat");
const suggestions = [...document.querySelectorAll(".suggestion")];
let configured = false;
let busy = false;
let ready = false;
let activeRequest;

function setBusy(value) {
  busy = value;
  question.disabled = busy || !configured || !ready;
  sendButton.disabled = busy || !configured || !ready || !question.value.trim();
  clearButton.disabled = busy || !ready || !transcript.children.length;
  for (const button of suggestions) button.disabled = busy || !configured || !ready;
  for (const button of document.querySelectorAll(".retry-button")) button.disabled = busy || !ready;
  sendButton.querySelector(".send-icon").hidden = busy;
  sendButton.querySelector(".sending-spinner").hidden = !busy;
  sendButton.setAttribute("aria-label", busy ? "正在生成回复" : "发送问题");
  transcript.setAttribute("aria-busy", String(busy));
}

function showError(message) {
  $("error-notice").textContent = message;
  $("error-notice").hidden = !message;
}

function updateView() {
  const hasMessages = transcript.children.length > 0;
  $("welcome").hidden = hasMessages;
  transcript.hidden = !hasMessages;
  const firstQuestion = transcript.querySelector(".user .message-content");
  $("conversation-title").textContent = firstQuestion?.textContent || "一起探索新的问题";
  setBusy(busy);
}

function scrollDown(force = false) {
  const nearBottom = scrollArea.scrollHeight - scrollArea.scrollTop - scrollArea.clientHeight < 140;
  if (force || nearBottom) scrollArea.scrollTop = scrollArea.scrollHeight;
}

function addMessage(role, content = "") {
  const item = document.createElement("article");
  item.className = `message ${role}`;
  const avatar = document.createElement("div");
  avatar.className = "message-avatar";
  avatar.textContent = role === "user" ? "你" : "w";
  avatar.setAttribute("aria-hidden", "true");
  const main = document.createElement("div");
  main.className = "message-main";
  const label = document.createElement("p");
  label.className = "message-label";
  label.textContent = role === "user" ? "你" : "WeiNews";
  const body = document.createElement("p");
  body.className = "message-content";
  // User and model output are always rendered as text, never as HTML.
  body.textContent = content;
  main.append(label, body);
  item.append(avatar, main);
  transcript.append(item);
  updateView();
  return { item, body, main };
}

async function apiError(response) {
  const error = await response.json().catch(() => ({}));
  return new Error(error.message || `请求失败（${response.status}），请稍后重试。`);
}

async function send(text) {
  if (busy || !configured || !ready || !text.trim()) return;
  showError("");
  addMessage("user", text);
  const reply = addMessage("assistant", "正在思考…");
  reply.item.classList.add("pending");
  question.value = "";
  resizeInput();
  setBusy(true);
  scrollDown(true);
  $("announcer").textContent = "正在生成回复。";
  activeRequest = new AbortController();
  let answer = "";
  let completed = false;
  try {
    const response = await fetch("/api/chat/messages", {
      method: "POST",
      headers: { "Content-Type": "application/json", Accept: "text/event-stream, application/json" },
      body: JSON.stringify({ message: text }),
      signal: activeRequest.signal,
    });
    if (!response.ok) throw await apiError(response);
    if (!response.body || !response.headers.get("content-type")?.includes("text/event-stream")) {
      throw new Error("服务返回了无法识别的响应，请刷新后重试。");
    }
    for await (const { event, data } of readEvents(response.body)) {
      if (event === "error") throw new Error(data.content);
      if (event === "sources") {
        const sources = JSON.parse(data.content);
        const details = document.createElement("details");
        details.className = "source-list";
        const summary = document.createElement("summary");
        summary.textContent = `检索参考 · ${sources.length} 个片段`;
        details.append(summary);
        for (const [index, source] of sources.entries()) {
          const section = document.createElement("div");
          const title = document.createElement("strong");
          title.textContent = `来源${index + 1}：${source.filename} #片段${source.chunkIndex}`;
          const excerpt = document.createElement("p");
          excerpt.textContent = source.text;
          section.append(title, excerpt);
          details.append(section);
        }
        reply.main.append(details);
      }
      if (event === "delta") {
        answer += data.content;
        reply.item.classList.remove("pending");
        reply.body.textContent = answer;
        scrollDown();
      }
      if (event === "done") {
        completed = true;
        break;
      }
    }
    if (!completed) throw new Error("连接已中断，本次问答未保存，请重试。");
    while (transcript.children.length > 20) transcript.firstElementChild.remove();
    $("announcer").textContent = "回复已完成。";
  } catch (error) {
    reply.item.classList.remove("pending");
    reply.body.textContent = answer || "这次没能完成回答。";
    const note = document.createElement("p");
    note.className = "message-error";
    note.textContent = `${error.message} 本次问答未加入会话记忆。`;
    note.setAttribute("role", "alert");
    const retry = document.createElement("button");
    retry.className = "retry-button";
    retry.type = "button";
    retry.textContent = "重新提问";
    retry.addEventListener("click", () => {
      question.value = text;
      resizeInput();
      setBusy(false);
      question.focus();
    });
    reply.main.append(note, retry);
    $("announcer").textContent = "回复失败，可重新提问。";
    scrollDown();
  } finally {
    activeRequest = undefined;
    setBusy(false);
    updateView();
    question.focus();
  }
}

function resizeInput() {
  question.style.height = "auto";
  question.style.height = `${Math.min(question.scrollHeight, 170)}px`;
  $("character-count").textContent = `${question.value.length} / 8000`;
  setBusy(busy);
}

form.addEventListener("submit", (event) => {
  event.preventDefault();
  void send(question.value.trim());
});
question.addEventListener("input", resizeInput);
question.addEventListener("keydown", (event) => {
  if (event.key === "Enter" && !event.shiftKey && !event.isComposing && event.keyCode !== 229) {
    event.preventDefault();
    form.requestSubmit();
  }
});
for (const button of suggestions) {
  button.addEventListener("click", () => {
    question.value = button.dataset.question;
    resizeInput();
    question.focus();
  });
}
clearButton.addEventListener("click", async () => {
  if (busy) return;
  setBusy(true);
  showError("");
  try {
    const response = await fetch("/api/chat/history", { method: "DELETE" });
    if (!response.ok) throw await apiError(response);
    transcript.replaceChildren();
    question.value = "";
    resizeInput();
    $("announcer").textContent = "已开始新对话。";
  } catch (error) {
    showError(error.message);
  } finally {
    setBusy(false);
    updateView();
    question.focus();
  }
});
window.addEventListener("pagehide", () => activeRequest?.abort());

async function initialize() {
  try {
    const [configResponse, historyResponse] = await Promise.all([
      fetch("/api/config", { cache: "no-store" }),
      fetch("/api/chat/history", { cache: "no-store" }),
    ]);
    if (!configResponse.ok) throw await apiError(configResponse);
    if (!historyResponse.ok) throw await apiError(historyResponse);
    const config = await configResponse.json();
    const history = await historyResponse.json();
    configured = config.configured;
    $("model-label").textContent = config.model;
    $("connection-label").textContent = configured ? "模型已配置" : "等待配置";
    $("connection").classList.toggle("ready", configured);
    $("setup-notice").hidden = configured;
    for (const message of history) addMessage(message.role, message.content);
    ready = true;
    updateView();
    scrollDown(true);
  } catch (error) {
    $("connection-label").textContent = "连接失败";
    showError(`${error.message} 请检查服务状态并刷新页面。`);
  }
}

void initialize();
