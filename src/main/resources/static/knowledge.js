const $ = (id) => document.getElementById(id);
const form = $("upload-form");
const labels = { FIXED: "固定 Token", RECURSIVE: "递归切分", SEMANTIC: "语义切分", LLM: "LLM 切分" };
const states = { PREVIEW: "待入库", INDEXING: "入库中", READY: "已入库", FAILED: "入库失败" };
let selected;
let busy = false;
let service;
let refreshing = false;

function showError(message = "") {
  $("kb-error").textContent = message;
  $("kb-error").hidden = !message;
}
async function request(path, options = {}) {
  const response = await fetch(`/api/knowledge${path}`, options);
  if (!response.ok) {
    const result = await response.json().catch(() => ({}));
    throw new Error(result.message || `请求失败（${response.status}），请稍后重试。`);
  }
  return response.status === 204 ? undefined : response.json();
}
function controls() {
  $("upload-fields").disabled = busy || service?.enabled === false;
  $("index-button").disabled = busy || !selected || !service?.embeddingConfigured || !service?.qdrantAvailable || service?.enabled === false || ["INDEXING", "READY"].includes(selected.status);
  $("index-button").textContent = selected?.status === "FAILED" ? "重新入库" : "确认入库";
  $("refresh-documents").disabled = busy;
  for (const button of document.querySelectorAll(".document-row button")) button.disabled = busy || button.dataset.blocked === "true";
}
function invalidate() {
  selected = undefined;
  $("chunk-preview").replaceChildren();
  $("chunk-preview").hidden = true;
  $("preview-empty").hidden = false;
  $("preview-meta").textContent = "预览完成后，可将这些片段进行向量化入库";
  $("index-status").textContent = "预览不会自动写入 Qdrant。";
  controls();
}
function updateStrategy() {
  const strategy = form.elements.strategy.value;
  const noOverlap = ["SEMANTIC", "LLM"].includes(strategy);
  $("overlap-tokens").disabled = noOverlap;
  if (noOverlap) $("overlap-tokens").value = "0";
  $("overlap-tokens").max = String(Math.floor(Number($("max-tokens").value) / 2));
  $("semantic-setting").hidden = strategy !== "SEMANTIC";
  $("strategy-hint").textContent = {
    FIXED: "按实际 Token 长度形成窗口，可设置相邻片段重叠。",
    RECURSIVE: "按段落、换行、句子逐层切分，在长度限制内合并。",
    SEMANTIC: "调用向量模型计算相邻句子的相似度，低于阈值时分段。阈值越高，通常片段越细。",
    LLM: "调用聊天模型判断原文的主题边界，程序保留原文并校验长度；最多256个句子单元。",
  }[strategy];
}
function display(doc) {
  selected = doc;
  $("preview-empty").hidden = true;
  $("chunk-preview").hidden = false;
  $("preview-meta").textContent = `${doc.filename} · ${labels[doc.options.strategy]} · ${doc.chunks.length} 个片段`;
  $("chunk-preview").replaceChildren();
  for (const chunk of doc.chunks) {
    const card = document.createElement("article");
    card.className = "chunk-card";
    const header = document.createElement("header");
    const index = document.createElement("strong");
    index.textContent = `片段 ${String(chunk.index).padStart(2, "0")}`;
    const count = document.createElement("span");
    count.textContent = `${chunk.tokenCount} tokens`;
    const text = document.createElement("p");
    text.textContent = chunk.text;
    header.append(index, count);
    card.append(header, text);
    $("chunk-preview").append(card);
  }
  $("index-status").textContent = {
    PREVIEW: "切分预览已保存。确认后开始向量化并写入 Qdrant。",
    INDEXING: "正在向量化并入库，可以离开页面，任务在服务端继续。",
    READY: "入库完成，回到对话页即可根据文档提问。",
    FAILED: doc.error || "入库失败，请检查服务后重试。",
  }[doc.status];
  controls();
}
function renderDocuments(documents) {
  $("document-list").replaceChildren();
  if (!documents.length) $("document-list").textContent = "还没有文档。上传第一份资料，让机器人更了解你的业务。";
  $("ready-count").textContent = `${documents.filter((doc) => doc.status === "READY").length} 份已入库`;
  for (const doc of documents) {
    const row = document.createElement("div");
    row.className = "document-row";
    const info = document.createElement("div");
    const name = document.createElement("button");
    name.type = "button";
    name.className = "document-name";
    name.textContent = doc.filename;
    name.addEventListener("click", async () => {
      if (busy) return;
      showError();
      try { display(await request(`/documents/${doc.id}`)); }
      catch (error) { showError(error.message); }
    });
    const detail = document.createElement("div");
    detail.className = "document-detail";
    detail.textContent = `${labels[doc.options.strategy]} · ${doc.chunkCount} 个片段 · ${new Date(doc.createdAt).toLocaleString("zh-CN")}`;
    info.append(name, detail);
    if (doc.error) {
      const error = document.createElement("div");
      error.className = "document-detail document-error";
      error.textContent = doc.error;
      info.append(error);
    }
    const state = document.createElement("span");
    state.className = `document-state ${doc.status.toLowerCase()}`;
    state.textContent = states[doc.status];
    const remove = document.createElement("button");
    remove.type = "button";
    remove.className = "secondary-action";
    remove.textContent = "删除";
    remove.setAttribute("aria-label", `删除文档 ${doc.filename}`);
    remove.disabled = busy || doc.status === "INDEXING";
    remove.dataset.blocked = String(doc.status === "INDEXING");
    remove.addEventListener("click", async () => {
      if (busy || doc.status === "INDEXING" || !confirm(`删除“${doc.filename}”及其知识库片段？`)) return;
      busy = true;
      controls();
      showError();
      try {
        await request(`/documents/${doc.id}`, { method: "DELETE" });
        if (selected?.id === doc.id) invalidate();
        await refresh();
      } catch (error) { showError(error.message); }
      finally { busy = false; controls(); }
    });
    row.append(info, state, remove);
    $("document-list").append(row);
  }
}
async function refresh() {
  if (refreshing) return;
  refreshing = true;
  try {
    const documents = await request("/documents");
    renderDocuments(documents);
    if (selected) {
      const next = documents.find((doc) => doc.id === selected.id);
      if (!next) invalidate();
      else if (next.status !== selected.status || next.error !== selected.error) display(await request(`/documents/${selected.id}`));
    }
  } finally { refreshing = false; }
}
async function status() {
  service = await request("/status");
  const notices = [];
  if (!service.enabled) notices.push("知识库已禁用");
  if (!service.embeddingConfigured) notices.push("尚未配置向量模型；固定/递归切分可预览，入库需先完成配置");
  if (!service.qdrantAvailable) notices.push("Qdrant 尚未连接");
  $("service-status").classList.toggle("warning", notices.length > 0);
  $("service-status").textContent = notices.length ? notices.join("。") + "。" : `Qdrant 已连接 · 向量模型 ${service.embeddingModel} · 可以开始入库`;
  controls();
}
form.addEventListener("change", () => {
  $("file-name").textContent = $("upload-file").files[0]?.name || "点击选择，或将文档拖到这里";
  updateStrategy();
  invalidate();
});
form.addEventListener("input", () => { updateStrategy(); invalidate(); });
form.addEventListener("submit", async (event) => {
  event.preventDefault();
  if (busy) return;
  const file = $("upload-file").files[0];
  if (!file || file.size === 0 || file.size > 10 * 1024 * 1024) { showError("请选择非空文档，最大10MB。"); return; }
  const data = new FormData(form);
  data.set("overlapTokens", $("overlap-tokens").value);
  busy = true;
  controls();
  showError();
  $("preview-button").textContent = "正在解析和切分，请稍候…";
  try { display(await request("/preview", { method: "POST", body: data })); await refresh(); }
  catch (error) { showError(error.message); }
  finally { busy = false; $("preview-button").textContent = "切分并预览 →"; controls(); }
});
$("index-button").addEventListener("click", async () => {
  if (!selected || busy) return;
  busy = true;
  controls();
  showError();
  try { display(await request(`/documents/${selected.id}/index`, { method: "POST" })); await refresh(); }
  catch (error) { showError(error.message); }
  finally { busy = false; controls(); }
});
$("refresh-documents").addEventListener("click", async () => {
  showError();
  try { await Promise.all([refresh(), status()]); } catch (error) { showError(error.message); }
});
const zone = $("upload-zone");
zone.addEventListener("dragover", (event) => { event.preventDefault(); if (!busy) zone.classList.add("dragging"); });
zone.addEventListener("dragleave", () => zone.classList.remove("dragging"));
zone.addEventListener("drop", (event) => {
  event.preventDefault();
  zone.classList.remove("dragging");
  if (busy || service?.enabled === false) return;
  if (event.dataTransfer.files.length !== 1) { showError("每次请选择一份文档。"); return; }
  $("upload-file").files = event.dataTransfer.files;
  $("upload-file").dispatchEvent(new Event("change", { bubbles: true }));
});
updateStrategy();
try { await Promise.all([refresh(), status()]); } catch (error) { showError(error.message); }
setInterval(async () => {
  if (document.hidden || busy) return;
  try { await refresh(); } catch (error) { showError(`文档状态刷新失败：${error.message}`); }
}, 2000);
