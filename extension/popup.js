const api = globalThis.browser ?? globalThis.chrome;
const $ = (id) => document.getElementById(id);
const label = () => { $("value").textContent = `${$("original").value}%`; };

api.storage.local.get(["key", "original"]).then(({ key = "", original = 10 }) => {
  $("key").value = key;
  $("original").value = original;
  label();
});
$("original").addEventListener("input", label);
$("save").addEventListener("click", async () => {
  await api.storage.local.set({ key: $("key").value.trim(), original: Number($("original").value) });
  $("done").textContent = "Збережено";
});
