"use strict";
const $ = selector => document.querySelector(selector);
const all = selector => document.querySelectorAll(selector);
const encode = encodeURIComponent;
let tab = "chat", taskId = null, chatStream, logStream, noticeTimer;

function el(tag, text, className) {
  const node = document.createElement(tag);
  node.textContent = text;
  if (className) node.className = className;
  return node;
}

function button(label, action) {
  const node = el("button", label);
  node.onclick = action;
  return node;
}

function notify(message) {
  $("#notice").textContent = message;
  $("#notice").hidden = false;
  clearTimeout(noticeTimer);
  noticeTimer = setTimeout(() => $("#notice").hidden = true, 6000);
}

window.addEventListener("unhandledrejection", event => {
  if (!$("#gate").open) notify(event.reason.message);
});

function lock() {
  chatStream?.close();
  logStream?.close();
  $("main").hidden = true;
  $("#logout").hidden = true;
  $("#preview").close();
  $("#connection").textContent = "Locked";
  if (!$("#gate").open) $("#gate").showModal();
}

async function api(path, body) {
  const response = await fetch("/api/" + path, {
    cache: "no-store",
    ...(body === undefined ? {} : {
      method: "POST", headers: {"Content-Type": "application/json"}, body: JSON.stringify(body)
    })
  });
  if (response.status === 401) lock();
  const data = await response.json().catch(() => ({}));
  if (!response.ok) throw new Error(data.error || response.statusText);
  return data;
}

async function connect() {
  const health = await api("health");
  $("#connection").textContent = health.llama_server.running ? "Model running" : "Daemon online";
  $("#logout").hidden = /^(127\.|localhost$|\[::1\]$)/.test(location.hostname);
  $("#gate").close();
  $("main").hidden = false;
  await historyList();
}

$("#gate").oncancel = event => event.preventDefault();
$("#login").onsubmit = async event => {
  event.preventDefault();
  $("#invalid").textContent = "";
  try {
    await api("remote/login", {token: $("#token").value.trim()});
    $("#token").value = "";
    await connect();
    selectTab(tab);
    if (taskId) await openTask(taskId);
  } catch (error) {
    $("#invalid").textContent = error.message === "unauthorized"
      ? "Local API access requires the configured legacy bearer token." : error.message;
  }
};
$("#logout").onclick = async () => {
  await api("remote/logout", {});
  location.reload();
};

function selectTab(name) {
  tab = name;
  for (const section of all("section")) section.hidden = section.id !== tab;
  for (const item of all("[data-tab]")) item.classList.toggle("active", item.dataset.tab === tab);
  logStream?.close();
  if (tab === "logs") startLogs();
  if (tab === "workspace") workspace();
  if (tab === "status") statusPage();
  if (tab === "chat") historyList();
}
for (const item of all("[data-tab]")) item.onclick = () => selectTab(item.dataset.tab);

function drawer(open) {
  $("aside").classList.toggle("open", open);
  $("#drawer").setAttribute("aria-expanded", String(open));
}
$("#drawer").onclick = () => drawer(!$("aside").classList.contains("open"));

async function historyList() {
  const {tasks} = await api("tasks");
  $("#history").replaceChildren(...tasks.map(task => {
    const item = button(task.title, () => openTask(task.id));
    item.title = task.title;
    item.classList.toggle("active", task.id === taskId);
    return item;
  }));
  if (!tasks.length) $("#history").append(el("small", "Your chats will appear here."));
}

function running(value) {
  $("#send").hidden = value;
  $("#stop").hidden = !value;
  $("#prompt").disabled = value;
}
function bottom() {
  $("#feed").scrollTop = $("#feed").scrollHeight;
}
function message(text, role) {
  const node = el("div", text, role);
  $("#messages").append(node);
  bottom();
  return node;
}
function stats(metrics) {
  const speed = Number(metrics.gen_tok_per_sec).toFixed(1);
  return metrics.completion_tokens + " tokens · " + speed + " tok/s · " + metrics.elapsed_ms + " ms";
}

async function openTask(id) {
  chatStream?.close();
  drawer(false);
  taskId = id;
  $("#messages").replaceChildren();
  $("#welcome").hidden = Boolean(id);
  running(Boolean(id));
  historyList();
  if (!id) {
    $("#prompt").value = "";
    $("#prompt").focus();
    return;
  }
  let task;
  try {
    task = await api("tasks/" + id);
  } catch (err) {
    if (taskId === id) {
      running(false);
      message("Failed to load chat: " + err.message, "stats");
    }
    return;
  }
  if (taskId !== id) return;
  const live = task.status === "running";
  for (const row of task.messages) {
    if (live && row.turn === task.current_turn && row.role !== "user") continue;
    if (row.role === "tool") message("⚙ " + row.name, "tool");
    else if (row.content) message(row.content, row.role);
  }
  if (live) {
    const previous = task.events.filter(e => e.payload.turn < task.current_turn).pop();
    streamTask(id, previous?.seq || 0);
  } else {
    running(false);
    if (task.metrics) message(stats(task.metrics), "stats");
    if (task.status !== "completed") message(task.error || task.status, "stats");
  }
}

function streamTask(id, after) {
  const stream = new EventSource("/api/tasks/" + id + "/stream?after=" + after);
  chatStream = stream;
  let output;
  const progress = message("Working…", "stats");
  stream.addEventListener("step", event => progress.textContent = JSON.parse(event.data).message);
  stream.addEventListener("tool_call", event => {
    output = null;
    message("⚙ " + JSON.parse(event.data).name, "tool");
  });
  stream.addEventListener("token", event => {
    const data = JSON.parse(event.data);
    if (data.channel === "reasoning") return;
    if (!output) output = message("", "assistant");
    output.append(document.createTextNode(data.delta));
    bottom();
  });
  stream.addEventListener("metrics", event => message(stats(JSON.parse(event.data)), "stats"));
  stream.addEventListener("done", () => openTask(id));
  stream.onerror = event => {
    if (event.data || stream.readyState === EventSource.CLOSED) openTask(id);
    else progress.textContent = "Reconnecting…";
  };
}

$("#new").onclick = () => openTask(null);
for (const chip of all("#chips button")) chip.onclick = () => {
  $("#prompt").value = chip.textContent;
  $("#prompt").focus();
};
$("#prompt").onkeydown = event => {
  if (event.key === "Enter" && !event.shiftKey && !event.isComposing) {
    event.preventDefault();
    $("#composer").requestSubmit();
  }
};
$("#composer").onsubmit = async event => {
  event.preventDefault();
  const prompt = $("#prompt").value.trim();
  if (!prompt || $("#send").disabled || $("#send").hidden) return;
  $("#send").disabled = true;
  const options = {temperature: $("#temp").valueAsNumber, max_tokens: $("#cap").valueAsNumber};
  try {
    const task = taskId
      ? await api("tasks/" + taskId + "/messages", {content: prompt, ...options})
      : await api("tasks", {prompt, ...options});
    $("#prompt").value = "";
    await openTask(task.task_id);
  } finally {
    $("#send").disabled = false;
  }
};
$("#stop").onclick = () => api("tasks/" + taskId + "/cancel", {});

async function statusPage() {
  const [status, remote] = await Promise.all([api("status"), api("remote/info")]);
  const {meminfo, thermal, battery} = status.system;
  const server = status.llama_server;
  const ram = (meminfo.MemTotal - meminfo.MemAvailable) / 1048576;
  const percent = battery.percentage ?? battery.capacity;
  const metrics = {
    "Generation": (server.tok_per_sec ?? "—") + " tok/s",
    "RAM used": Number.isFinite(ram) ? ram.toFixed(1) + " GiB" : "—",
    "Peak thermal": (thermal.max_c ?? "—") + " °C",
    "Battery": (percent ?? "—") + "%",
    "Android SDK": status.android_sdk.installed ? "Installed" : "Missing"
  };
  $("#metrics").replaceChildren(...Object.entries(metrics).map(([name, value]) => {
    const card = el("div", name);
    card.append(el("b", value));
    return card;
  }));
  $("#engine").textContent = server.status + " · " + (server.model?.split("/").pop() || "No active model");
  $("#connection").textContent = server.running ? "Model running" : "Daemon online";
  const models = status.models.filter(model => model.installed);
  const selected = $("#model").value || server.model;
  $("#model").replaceChildren(...models.map(model => new Option(model.display_name, model.path, false, selected === model.path)));
  if (!models.length) $("#model").append(new Option("No installed models", ""));
  $("#addresses").textContent = remote.enabled
    ? [...remote.urls, ...remote.tailscale_urls, ...remote.openai_base_urls].join("\n") || "No addresses detected"
    : "Disabled";
}
setInterval(() => {
  if (!document.hidden && !$("main").hidden && tab === "status") statusPage();
}, 5000);
for (const item of all("[data-action]")) item.onclick = async () => {
  for (const action of all("[data-action]")) action.disabled = true;
  try {
    await api("server/" + item.dataset.action, {model: $("#model").value});
    await statusPage();
  } finally {
    for (const action of all("[data-action]")) action.disabled = false;
  }
};

function download(path) {
  const link = el("a", "Download");
  link.href = "/api/workspace/download?path=" + encode(path);
  link.download = "";
  return link;
}
function entry(label, action) {
  const row = el("div", "", "entry");
  row.append(label, action);
  return row;
}
async function preview(path) {
  const file = await api("workspace/file?path=" + encode(path));
  $("#preview h2").textContent = file.path;
  $("#preview pre").textContent = file.is_binary ? "Binary file" : file.content + (file.truncated ? "\n… Preview truncated" : "");
  $("#preview").showModal();
}
async function browse(path = ".") {
  const data = await api("workspace/files?max_entries=2000&path=" + encode(path));
  const parts = path === "." ? [] : path.split("/");
  $("#crumbs").replaceChildren(button("Workspace", () => browse()));
  parts.forEach((name, i) => $("#crumbs").append(" / ", button(name, () => browse(parts.slice(0, i + 1).join("/")))));
  $("#files").replaceChildren(...data.entries.map(file => {
    const dir = file.type === "dir";
    const name = button(file.name + (dir ? "/" : ""), () => dir ? browse(file.rel_path) : preview(file.rel_path));
    return entry(name, dir ? "›" : download(file.rel_path));
  }));
  if (!data.entries.length) $("#files").append(el("p", "Empty folder"));
  if (data.truncated) $("#files").append(el("p", "Showing the first 2,000 entries."));
}
async function workspace() {
  browse();
  const [{apks}, {models}] = await Promise.all([api("workspace/apks"), api("models")]);
  $("#apks").replaceChildren(...apks.map(file => entry(el("span", file.path), download(file.path))));
  if (!apks.length) $("#apks").append(el("p", "No APKs built yet."));
  $("#models").replaceChildren(...models.sort((a, b) => b.installed - a.installed).map(model => {
    const action = button("Download", async () => {
      await api("models/download", {id: model.id});
      action.disabled = true;
      action.textContent = "Queued";
    });
    return entry(el("span", model.display_name), model.installed ? el("small", model.active ? "Active" : "Installed") : action);
  }));
}

let logs = [], source = "all", paused = false, logFrame;
function displayLogs() {
  const search = $("#search").value.toLowerCase();
  const lines = $("#lines");
  lines.textContent = logs.filter(log => (source === "all" || log.source === source)
    && log.line.toLowerCase().includes(search)).map(log => "[" + log.source + "] " + log.line).join("\n");
  lines.scrollTop = lines.scrollHeight;
}
function startLogs() {
  logs = [];
  displayLogs();
  logStream = new EventSource("/api/logs/stream?source=all");
  logStream.addEventListener("log", event => {
    logs.push(JSON.parse(event.data));
    if (logs.length > 1500) logs.shift();
    if (!logFrame) logFrame = requestAnimationFrame(() => {
      logFrame = null;
      if (!paused) displayLogs();
    });
  });
  logStream.onerror = () => api("health");
}
for (const item of all("[data-source]")) item.onclick = () => {
  source = item.dataset.source;
  for (const filter of all("[data-source]")) filter.classList.toggle("active", filter === item);
  displayLogs();
};
$("#search").oninput = displayLogs;
$("#pause").onclick = () => {
  paused = !paused;
  $("#pause").textContent = paused ? "Resume" : "Pause";
  if (!paused) displayLogs();
};
$("#clear").onclick = () => {
  logs = [];
  displayLogs();
};
connect();
