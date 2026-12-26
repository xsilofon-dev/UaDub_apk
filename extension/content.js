(() => {
  const api = globalThis.browser ?? globalThis.chrome;
  const pageFetch = globalThis.content?.fetch ?? fetch; // Firefox: запит від імені сторінки
  const BATCH = 40;
  let session = null;

  const videoId = () => (location.pathname === "/watch" ? new URLSearchParams(location.search).get("v") : null);
  const player = () => document.querySelector("#movie_player");
  const video = () => document.querySelector("#movie_player video");

  async function ask(message) {
    const r = await api.runtime.sendMessage(message);
    if (!r || r.error) throw new Error(r?.error ?? "розширення не відповіло");
    return r.value;
  }

  // ---------- Субтитри ----------
  async function load(url, options) {
    const r = await pageFetch(url, { credentials: "omit", ...options });
    if (!r.ok) throw new Error(`YouTube відповів кодом ${r.status}`);
    return r.text();
  }

  async function captionTrack(id) {
    const data = JSON.parse(await load("https://www.youtube.com/youtubei/v1/player?prettyPrint=false", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ context: { client: { clientName: "ANDROID", clientVersion: "20.10.38" } }, videoId: id }),
    }));
    const tracks = data.captions?.playerCaptionsTracklistRenderer?.captionTracks ?? [];
    if (!tracks.length) throw new Error("YouTube не віддав субтитри для цього відео");
    const rank = (t) => (t.languageCode.startsWith("uk") ? 4 : t.languageCode.startsWith("en") ? 2 : 0) + (t.kind === "asr" ? 0 : 1);
    const best = tracks.reduce((a, b) => (rank(b) > rank(a) ? b : a));
    return { url: best.baseUrl.replace("&fmt=srv3", ""), language: best.languageCode.split("-")[0] };
  }

  async function prepare(s) {
    const track = await captionTrack(s.id);
    const { key } = await api.storage.local.get("key");
    const ready = (list) => list.forEach((l) => { l.uk = UaText.clean(l.uk ?? l.text, false); });

    const simple = async () => {
      const lines = UaText.parse(await load(track.url + "&tlang=uk"));
      if (!lines.length) throw new Error("простий переклад недоступний, додайте ключ Gemini");
      ready(lines);
      return lines;
    };

    if (track.language === "uk" || !key) {
      s.lines = track.language === "uk" ? UaText.parse(await load(track.url)) : await simple();
      ready(s.lines);
      return track.language === "uk" ? "" : "простий переклад";
    }

    const lines = UaText.parse(await load(track.url))
      .map((l) => ({ ...l, text: UaText.clean(l.text, track.language === "en") })).filter((l) => l.text);
    if (!lines.length) throw new Error("субтитри порожні");
    s.lines = lines;

    // Починаємо з місця, де зараз відео, а решту перекладаємо під час перегляду
    const now = video()?.currentTime ?? 0;
    const at = Math.max(0, lines.findIndex((l) => l.start >= now - 1));
    const batches = [];
    for (let i = at; i < lines.length; i += BATCH) batches.push(lines.slice(i, i + BATCH));
    for (let i = 0; i < at; i += BATCH) batches.push(lines.slice(i, Math.min(i + BATCH, at)));

    const run = async (batch) => {
      const out = await ask({ type: "translate", texts: batch.map((l) => l.text) });
      batch.forEach((l, i) => { l.uk = UaText.clean(out[i], false); });
    };
    try {
      await run(batches[0]);
    } catch (e) {
      s.lines = await simple();
      return `простий переклад, бо ${e.message}`;
    }
    (async () => {
      for (const batch of batches.slice(1)) {
        if (session !== s) return;
        try {
          await run(batch);
        } catch (e) {
          if (session !== s) return;
          // Готові речення лишаємо, решту беремо з простого перекладу
          try {
            const rest = await simple();
            const pending = s.lines.filter((l) => l.uk === undefined).map((l) => l.start);
            const done = s.lines.filter((l) => l.uk !== undefined);
            const [from, to] = [Math.min(...pending), Math.max(...pending)];
            s.lines = [...done, ...rest.filter((l) => l.start >= from && l.start <= to + 1)].sort((a, b) => a.start - b.start);
            s.seek = true;
            show(s, `Далі простий переклад: ${e.message}`);
          } catch (e2) {
            fail(s, e2);
          }
          return;
        }
      }
    })();
    return "якісний переклад";
  }

  // ---------- Голос ----------
  function systemVoice() {
    const list = speechSynthesis.getVoices().filter((v) => /^uk\b/i.test(v.lang));
    return list.find((v) => /natural|online/i.test(v.name)) ?? list[0] ?? null;
  }

  function pieces(text) {
    const out = [""];
    for (const word of text.split(" ")) {
      if ((out.at(-1) + " " + word).length > 180 && out.at(-1)) out.push(word);
      else out[out.length - 1] = (out.at(-1) + " " + word).trim();
    }
    return out.filter(Boolean);
  }

  // Запасний голос: завантажуємо наперед, щоб не було пауз
  function audio(s, line) {
    line.audio ??= Promise.all(pieces(line.uk).map(async (p) => {
      const raw = atob(await ask({ type: "speech", text: p }));
      return s.sound.decodeAudioData(Uint8Array.from(raw, (c) => c.charCodeAt(0)).buffer);
    }));
    line.audio.catch(() => { line.audio = undefined; });
    return line.audio;
  }

  async function speak(s, line) {
    s.speaking = true;
    const turn = ++s.turn;
    try {
      const voice = systemVoice();
      if (voice) {
        await new Promise((done) => {
          const u = new SpeechSynthesisUtterance(line.uk);
          u.voice = voice;
          u.lang = voice.lang;
          u.rate = 1.1;
          u.onend = u.onerror = done;
          s.utterance = u; // інакше Chrome може видалити його до завершення
          speechSynthesis.speak(u);
        });
      } else {
        for (const buffer of await audio(s, line)) {
          if (turn !== s.turn || session !== s) return;
          await new Promise((done) => {
            s.source = s.sound.createBufferSource();
            s.source.buffer = buffer;
            s.source.playbackRate.value = 1.1;
            s.source.connect(s.sound.destination);
            s.source.onended = done;
            s.source.start();
          });
        }
      }
    } catch (e) {
      if (session === s) fail(s, e);
    } finally {
      if (turn === s.turn) s.speaking = false;
    }
  }

  function hush(s) {
    s.turn++;
    s.speaking = false;
    speechSynthesis.cancel();
    try { s.source?.stop(); } catch { /* ще не почався */ }
  }

  // ---------- Синхронізація ----------
  function tick(s) {
    const v = video();
    if (!v || !s.lines || document.querySelector("#movie_player.ad-showing")) return;
    v.volume = s.original;
    const time = v.currentTime;
    if (s.seek || time < s.time - 2 || time > s.time + 3) {
      hush(s);
      if (!s.seek) show(s, "");
      const i = s.lines.findIndex((l) => l.start >= time - 0.5);
      s.next = i < 0 ? s.lines.length : i;
      s.seek = false;
    }
    s.time = time;
    if (v.paused && !s.held) return; // паузу поставила людина

    const line = s.lines[s.next];
    const due = line && line.start <= time;
    if (due && (s.speaking || line.uk === undefined)) {
      if (!s.held) { s.held = true; v.pause(); }
      return;
    }
    if (due) {
      s.next++;
      if (line.uk) {
        show(s, line.uk);
        speak(s, line);
      }
    }
    if (s.held) { s.held = false; v.play(); }
    if (!systemVoice()) for (const l of s.lines.slice(s.next, s.next + 3)) if (l.uk) audio(s, l).catch(() => {});
  }

  // ---------- Кнопка ----------
  function show(s, text) {
    if (session === s) s.box.textContent = text;
  }

  function fail(s, e) {
    if (session !== s) return;
    stop();
    const box = panel();
    box.textContent = `UA Озвучка: ${e.message}`;
    setTimeout(() => box.remove(), 8000);
  }

  function panel() {
    document.querySelector("#uadub-text")?.remove();
    const box = document.createElement("div");
    box.id = "uadub-text";
    (player() ?? document.body).append(box);
    return box;
  }

  async function start() {
    const v = video(), id = videoId();
    if (!v || !id) return;
    const { original = 10 } = await api.storage.local.get("original");
    const s = { id, box: panel(), next: 0, time: v.currentTime, turn: 0, volume: v.volume, original: original / 100, seek: true, sound: new AudioContext() };
    session = s;
    paint();
    show(s, "Готую переклад…");
    try {
      const how = await prepare(s);
      if (session !== s) return;
      show(s, `Готово${how ? ` (${how})` : ""}`);
      s.timer = setInterval(() => tick(s), 200);
    } catch (e) {
      fail(s, e);
    }
  }

  function stop() {
    const s = session;
    if (!s) return;
    session = null;
    clearInterval(s.timer);
    hush(s);
    s.sound.close();
    s.box.remove();
    const v = video();
    if (v) {
      v.volume = s.volume;
      if (s.held) v.play();
    }
    paint();
  }

  function paint() {
    document.querySelector("#uadub-button")?.classList.toggle("on", Boolean(session));
  }

  function place() {
    if (session && session.id !== videoId()) stop();
    const old = document.querySelector("#uadub-button");
    if (!videoId() || !player()) return old?.remove();
    if (old) return;
    const button = document.createElement("button");
    button.id = "uadub-button";
    button.title = "Озвучити українською";
    button.textContent = "UA";
    button.addEventListener("click", (e) => {
      e.stopPropagation();
      session ? stop() : start();
    });
    const bar = player().querySelector(".ytp-right-controls");
    if (bar) bar.prepend(button);
    else { button.className = "floating"; player().append(button); }
    paint();
  }

  speechSynthesis.getVoices(); // голоси підвантажуються не одразу
  setInterval(place, 1000);
  place();
})();
