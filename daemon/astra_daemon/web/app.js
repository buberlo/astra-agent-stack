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
  $("#bot-editor").close();
  $("#connection").textContent = "Locked";
  if (!$("#gate").open) $("#gate").showModal();
}

async function api(path, body, method = body === undefined ? "GET" : "POST") {
  const response = await fetch("/api/" + path, {
    cache: "no-store",
    method,
    ...(body === undefined ? {} : {
      headers: {"Content-Type": "application/json"}, body: JSON.stringify(body)
    })
  });
  if (response.status === 401) lock();
  const data = await response.json().catch(() => ({}));
  if (!response.ok) throw new Error(data.message || data.error || response.statusText);
  return data;
}

async function connect() {
  const health = await api("health");
  $("#connection").textContent = health.llama_server.running ? "Model running" : "Daemon online";
  $("#logout").hidden = /^(127\.|localhost$|\[::1\]$)/.test(location.hostname);
  $("#gate").close();
  $("main").hidden = false;
  await refreshBots();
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

const icons = ["spark", "android", "translate", "pen", "code", "book", "brain", "wrench", "chat", "star"];
const colors = ["#38BDF8", "#34D399", "#A78BFA", "#FBBF24", "#FB7185", "#949EB0"];
const profileLabels = {all: "All tools", coding: "Coding/APK", chat_only: "Chat only", memory: "Memory", custom: "Custom"};
const drafts = new Map();
let bots = [], botId = "astra", refreshId = 0, historyId = 0;

function avatar({kind, value}, color) {
  const node = el("span", "", "avatar");
  node.style.setProperty("--accent", color);
  if (kind === "emoji") node.textContent = value;
  else {
    const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
    const use = document.createElementNS(svg.namespaceURI, "use");
    use.setAttribute("href", "#" + (["chat", "star"].includes(value) ? value + "-icon" : value));
    svg.append(use);
    node.append(svg);
  }
  return node;
}

function selectedBot() {
  return bots.find(bot => bot.id === botId);
}

function renderBots() {
  $("#bot-list").replaceChildren();
  $("#bot-select").replaceChildren();
  for (const bot of bots) {
    const name = bot.archived ? "Archived bot · " + bot.name : bot.name;
    const row = el("div", "", "bot-row row");
    row.style.setProperty("--accent", bot.accent_color);
    row.classList.toggle("selected", bot.id === botId);
    const pick = button("", () => selectBot(bot.id));
    pick.title = bot.description || name;
    pick.append(avatar(bot.avatar, bot.accent_color), el("span", name));
    if (bot.running_count) pick.append(el("small", "●", "running-dot"));
    row.append(pick);
    if (!bot.archived || bot.is_builtin) {
      const edit = button(bot.archived ? "Reset" : "Edit", () => editBot(bot));
      edit.setAttribute("aria-label", edit.textContent + " " + bot.name);
      row.append(edit);
    }
    $("#bot-list").append(row);
    const prefix = (bot.running_count ? "● " : "") + (bot.avatar.kind === "emoji" ? bot.avatar.value + " " : "");
    $("#bot-select").append(new Option(prefix + name, bot.id, false, bot.id === botId));
  }
  const bot = selectedBot();
  $("#chat").style.setProperty("--accent", bot.accent_color);
  $("#mobile-avatar").replaceChildren(avatar(bot.avatar, bot.accent_color));
  $("#welcome-avatar").replaceChildren(avatar(bot.avatar, bot.accent_color));
  $("#welcome h1").textContent = bot.archived ? "Archived bot" : bot.name;
  $("#welcome p").textContent = bot.archived ? "Choose an existing chat from history." : bot.description;
  $("#new").hidden = bot.archived;
  $("#composer").hidden = bot.archived && !taskId;
  $("#edit-bot").hidden = bot.archived && !bot.is_builtin;
  $("#edit-bot").textContent = bot.archived ? "Reset" : "Edit";
  $("#history-title").textContent = "Chats · " + bot.name;
  $("#prompt").placeholder = "Message " + bot.name + "…";
  $("#prompt").setAttribute("aria-label", "Message " + bot.name);
  $("#temp").placeholder = bot.temperature ?? "0.3";
  $("#cap").placeholder = bot.max_tokens ?? "Default";
  $("#chips").replaceChildren(...(bot.archived ? [] : bot.starter_prompts).map(prompt => button(prompt, () => {
    $("#prompt").value = prompt;
    $("#prompt").focus();
  })));
}

async function refreshBots(select) {
  const version = ++refreshId;
  const [active, archived] = await Promise.all([api("bots"), api("bots?archived=1")]);
  if (version !== refreshId) return;
  const next = active.bots.concat(archived.bots.filter(b => b.chat_count || b.is_builtin)
    .map(bot => ({...bot, archived: true})));
  const changed = JSON.stringify(next) !== JSON.stringify(bots);
  bots = next;
  if (!selectedBot()) select ??= "astra";
  if (select && select !== botId) return selectBot(select);
  if (changed && taskId && selectedBot().archived && !selectedBot().chat_count) return selectBot("astra");
  if (changed) renderBots();
}

async function selectBot(id) {
  drafts.set(taskId || botId, $("#prompt").value);
  $("#prompt").value = drafts.get(id) || "";
  $("#temp").value = $("#cap").value = "";
  taskId = null;
  botId = id;
  renderBots();
  $("#history").replaceChildren();
  const recent = await openTask(null);
  if (recent?.length && botId === id && !taskId && !$("#prompt").value) {
    const latest = recent.reduce((a, b) => a.updated_at >= b.updated_at ? a : b);
    await openTask(latest.id);
  }
}

$("#bot-select").onchange = event => selectBot(event.target.value);
$("#edit-bot").onclick = () => editBot(selectedBot());
for (const item of all(".new-bot")) item.onclick = () => editBot();
setInterval(() => {
  if (!document.hidden && !$("main").hidden && tab === "chat" && !$("#bot-editor").open) refreshBots();
}, 5000);

async function editBot(bot) {
  const path = bot ? "bots/" + encode(bot.id) : "bots";
  if (bot?.archived) {
    if (confirm("Restore this bot with its default settings?")) {
      await api(path + "/reset", {});
      await refreshBots(bot.id);
    }
    return;
  }
  const {profiles, tools} = await api("bots/tool-profiles");
  const dialog = $("#bot-editor"), form = $("#bot-form");
  form.reset();
  $("#bot-error").textContent = "";
  $("#editor-title").textContent = bot ? "Edit Bot" : "New Bot";
  $("#bot-name").value = bot?.name ?? "";
  $("#bot-description").value = bot?.description ?? "";
  $("#bot-system").value = bot?.system_prompt ?? "";
  $("#bot-emoji").value = bot?.avatar.kind === "emoji" ? bot.avatar.value : "";
  $("#bot-temp").value = bot?.temperature ?? "";
  $("#bot-cap").value = bot?.max_tokens ?? "";
  $("#bot-model").value = bot?.model_id ?? "";
  $("#bot-memory").value = bot?.memory_mode ?? "inherit";
  $("#bot-profile").replaceChildren(...profiles.map(p => new Option(profileLabels[p.id], p.id)));
  $("#bot-profile").value = bot?.tool_profile ?? "all";
  $("#bot-tools").replaceChildren(...tools.map(name => {
    const label = el("label", "");
    const check = el("input", "");
    check.type = "checkbox";
    check.value = name;
    check.checked = bot?.allowed_tools?.includes(name) ?? false;
    label.append(check, name);
    return label;
  }));
  $("#bot-form details").open = false;
  $("#bot-starters").replaceChildren(...Array.from({length: 4}, (_, i) => {
    const input = el("input", "");
    input.maxLength = 200;
    input.placeholder = "Prompt " + (i + 1);
    input.setAttribute("aria-label", input.placeholder);
    input.value = bot?.starter_prompts[i] ?? "";
    return input;
  }));
  let icon = bot?.avatar.kind === "icon" ? bot.avatar.value : "spark";
  let color = bot?.accent_color ?? colors[0];
  const choice = () => $("#bot-emoji").value.trim()
    ? {kind: "emoji", value: $("#bot-emoji").value.trim()} : {kind: "icon", value: icon};
  function previewBot() {
    const current = choice();
    $("#bot-preview").replaceChildren(avatar(current, color), el("b", $("#bot-name").value || "New Bot"),
      el("small", $("#bot-description").value));
    $("#prompt-count").textContent = $("#bot-system").value.length + " / 8000";
    $("#bot-tools").hidden = $("#bot-profile").value !== "custom";
    for (const item of all("#bot-icons button, #bot-colors button")) {
      item.setAttribute("aria-pressed", String(item.title === color || (current.kind === "icon" && item.title === icon)));
    }
  }
  function picker(value, action) {
    const item = button("", () => { action(); previewBot(); });
    item.type = "button";
    item.title = value;
    item.setAttribute("aria-label", value);
    return item;
  }
  $("#bot-icons").replaceChildren(...icons.map(key => {
    const item = picker(key, () => { icon = key; $("#bot-emoji").value = ""; });
    item.append(avatar({kind: "icon", value: key}, colors[5]));
    return item;
  }));
  $("#bot-colors").replaceChildren(...colors.map(value => {
    const item = picker(value, () => color = value);
    item.style.backgroundColor = value;
    return item;
  }));
  form.oninput = previewBot;
  previewBot();
  $("#bot-reset").hidden = !bot?.is_builtin;
  $("#chat-policy").hidden = $("#bot-delete").hidden = !bot || bot.id === "astra";
  $("#bot-cancel").onclick = () => dialog.close();
  async function commit(url, data, method) {
    if ($("#bot-save").disabled) return;
    $("#bot-save").disabled = true;
    try {
      const result = await api(url, data, method);
      dialog.close();
      await refreshBots(result.deleted ? "astra" : result.id);
    } catch (error) {
      if (dialog.open) $("#bot-error").textContent = error.message;
      else notify(error.message);
    } finally {
      $("#bot-save").disabled = false;
    }
  }
  $("#bot-delete").onclick = () => {
    if (confirm("Delete this bot?")) commit(path + "?chats=" + $("#bot-chats").value, undefined, "DELETE");
  };
  $("#bot-reset").onclick = () => {
    if (confirm("Replace this bot’s settings with the original defaults?")) commit(path + "/reset", {});
  };
  form.onsubmit = event => {
    event.preventDefault();
    const profile = $("#bot-profile").value;
    commit(path, {
      name: $("#bot-name").value.trim(), description: $("#bot-description").value,
      avatar: choice(), accent_color: color, system_prompt: $("#bot-system").value,
      tool_profile: profile, memory_mode: $("#bot-memory").value,
      allowed_tools: profile === "custom" ? Array.from(all("#bot-tools :checked"), node => node.value) : null,
      temperature: $("#bot-temp").value ? $("#bot-temp").valueAsNumber : null,
      max_tokens: $("#bot-cap").value ? $("#bot-cap").valueAsNumber : null,
      model_id: $("#bot-model").value || null,
      starter_prompts: Array.from(all("#bot-starters input"), node => node.value.trim()).filter(Boolean)
    }, bot ? "PATCH" : "POST");
  };
  dialog.showModal();
  dialog.scrollTop = 0;
}

async function historyList() {
  const version = ++historyId;
  const {tasks} = await api("tasks?bot_id=" + encode(botId));
  if (version !== historyId) return;
  const activity = task => Number(["running", "queued"].includes(task.status));
  tasks.sort((a, b) => activity(b) - activity(a));
  $("#history").replaceChildren(...tasks.map(task => {
    const item = button(task.title, () => openTask(task.id));
    item.title = task.title;
    item.classList.toggle("active", task.id === taskId);
    return item;
  }));
  if (!tasks.length) $("#history").append(el("small", "Your chats will appear here."));
  return tasks;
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
  drafts.set(taskId || botId, $("#prompt").value);
  taskId = id;
  $("#prompt").value = drafts.get(id || botId) || "";
  $("#composer").hidden = selectedBot()?.archived && !id;
  $("#messages").replaceChildren();
  $("#welcome").hidden = Boolean(id);
  running(Boolean(id));
  if (!id) {
    if (!selectedBot()?.archived) $("#prompt").focus();
    return historyList();
  }
  historyList();
  refreshBots();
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
  const currentBot = botId, currentTask = taskId;
  const options = {};
  if ($("#temp").value) options.temperature = $("#temp").valueAsNumber;
  if ($("#cap").value) options.max_tokens = $("#cap").valueAsNumber;
  try {
    const task = taskId
      ? await api("tasks/" + taskId + "/messages", {content: prompt, ...options})
      : await api("tasks", {prompt, bot_id: botId, ...options});
    if (botId !== currentBot || taskId !== currentTask) return;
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
