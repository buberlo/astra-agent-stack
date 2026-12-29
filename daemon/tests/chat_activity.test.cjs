// Run with node --test daemon/tests/chat_activity.test.cjs
const {test} = require("node:test");
const assert = require("node:assert/strict");
const {readFileSync} = require("node:fs");
const vm = require("node:vm");

const script = readFileSync(require.resolve("../astra_daemon/web/app.js"), "utf8");

function chat() {
  // Exercise the real composer handlers with a minimal DOM and controlled HTTP responses.
  const nodes = new Map();
  const element = () => ({
    value: "", classList: {toggle() {}}, children: [],
    append(...items) { this.children.push(...items); },
    replaceChildren(...items) { this.children = items; },
    setAttribute() {}, insertBefore() {}, scrollIntoView() {}, focus() {}, remove() {},
    close() {}, showModal() { this.open = true; }
  });
  const $ = key => {
    if (!nodes.has(key)) nodes.set(key, element());
    return nodes.get(key);
  };
  const actions = ["start", "restart"].map(action => Object.assign($("#" + action), {dataset: {action}}));
  const page = vm.createContext({
    window: {addEventListener() {}}, AbortSignal,
    document: {querySelector: $, querySelectorAll: selector => selector === "[data-action]" ? actions : [], createElement: element, addEventListener() {}},
    setInterval() {}, clearInterval() {}, setTimeout() {}, clearTimeout() {}, matchMedia: () => ({matches: false}),
    fetch: async path => {
      if (path === "/api/health") return new Promise(() => {});
      if (path === "/api/tasks/error") throw new Error("offline");
      if (path === "/api/tasks/locked") return {status: 401, json: async () => ({})};
      if (path.endsWith("/messages")) return page.post;
      return {ok: true, json: async () => ({status: "completed", events: [], messages: []})};
    }
  });
  vm.runInContext(script, page);
  page.refreshBots = page.historyList = async () => {};
  return {page, $, send: () => $("#composer").onsubmit({preventDefault() {}})};
}

test("failed task fetch and session lock both re-enable Send", async () => {
  const {page, $} = chat();
  for (const id of ["error", "locked"]) {
    await page.openTask(id, true);
    assert.equal($("#send").disabled, false);
    assert.equal($("#send").hidden, false);
    assert.equal($("#prompt").disabled, false);
  }
  assert.equal($("#gate").open, true);
});

test("sending before bots load uses Astra and leaves no submitted draft after navigation", async () => {
  const {page, $, send} = chat();
  await page.openTask("a");
  let acknowledge;
  page.post = new Promise(resolve => { acknowledge = resolve; });
  $("#prompt").value = "hello";
  const request = send();
  const card = $("#messages").children.at(-1);
  assert.equal(card.children[0].children[0].textContent, "Astra");
  await page.openTask("b");
  $("#prompt").value = "new draft";
  acknowledge({ok: true, json: async () => ({task_id: "a"})});
  await request;
  assert.equal($("#prompt").value, "new draft");
  await page.openTask("a");
  assert.equal($("#prompt").value, "");
});

test("failed sends restore only the original draft and preserve newer edits", async () => {
  const {page, $, send} = chat();
  await page.openTask("a");
  for (const edit of ["", "replacement"]) {
    let fail;
    page.post = new Promise((_, reject) => { fail = reject; });
    $("#prompt").value = "unsent";
    const request = send();
    await page.openTask("b");
    if (edit) {
      await page.openTask("a");
      $("#prompt").value = edit;
      await page.openTask("b");
    }
    fail(new Error("offline"));
    await request;
    await page.openTask("a");
    assert.equal($("#prompt").value, edit || "unsent");
  }
});

test("replaying a previous terminal event after a failed load keeps the new turn live", async () => {
  const {page, $, send} = chat();
  let stream;
  page.EventSource = class extends EventTarget {
    constructor() { super(); stream = this; }
    close() {}
  };
  await page.openTask("error");
  page.post = {ok: true, json: async () => ({task_id: "error", turn: 2})};
  $("#prompt").value = "continue";
  await send();
  stream.dispatchEvent(new MessageEvent("done", {data: '{"turn":1}'}));
  assert.equal($("#stop").hidden, false);
  stream.dispatchEvent(new MessageEvent("done", {data: '{"turn":2}'}));
  assert.equal($("#stop").hidden, true);
});

test("legacy daemon can start and restart without offload settings or storage metadata", async () => {
  const {page, $} = chat();
  const calls = [];
  page.statusPage = async () => {};
  page.api = async (path, body) => {
    if (path === "settings") throw new Error("Not Found");
    if (path === "jobs") return {jobs: []};
    if (path === "models") return {models: []};
    calls.push([path, body.model]);
  };
  $("#model").value = "local.gguf";
  await page.loadSettings();
  assert.equal($("#offload button").disabled, true);
  await $("#offload").onsubmit({preventDefault() {}});
  assert.match($("#notice").textContent, /Could not save/);
  await $("#start").onclick();
  await $("#restart").onclick();
  assert.deepEqual(calls, [["server/start", "local.gguf"], ["server/restart", "local.gguf"]]);
  await page.renderModels();
  assert.equal($("#models-space").hidden, true);
  assert.equal($("#offload-warning").hidden, true);
});

test("host cache validation and storage visibility", async () => {
  const {page, $} = chat();
  let requests = 0;
  page.api = async () => { requests++; };
  $("#host-mib").value = "128";
  $("#moe-fit").checked = false;
  await $("#offload").onsubmit({preventDefault() {}});
  assert.equal(requests, 0);
  assert.match($("#notice").textContent, /cache fit/);
  for (const free of [null, NaN, 0, 2 ** 30]) {
    page.api = async () => ({models: [], jobs: [], models_dir_free_bytes: free});
    await page.renderModels();
    assert.equal($("#models-space").hidden, !Number.isFinite(free));
  }
});
