// Обробка субтитрів: речення з часом початку і прибирання запинок.
const UaText = {
  clean(text, english) {
    let s = text.replace(/\s+/g, " ");
    if (english) s = s.replace(/(?<![\p{L}'’-])(?:uh|um|uhm|erm|mhm)(?![\p{L}'’-])[,.]?\s*/giu, "");
    const repeat = /(?<![\p{L}'’-])((?:[\p{L}'’]+[ ,]+){0,3}[\p{L}'’]+)(?:[ ,]+\1)+(?![\p{L}'’-])/giu;
    for (let before = null; before !== s;) {
      before = s;
      s = s.replace(repeat, "$1");
    }
    return s.trim();
  },

  unescape(s) {
    return s.replace(/&lt;/g, "<").replace(/&gt;/g, ">").replace(/&quot;/g, '"')
      .replace(/&#39;/g, "'").replace(/&amp;/g, "&");
  },

  parse(xml) {
    const lines = [];
    let sentence = "", start = 0;
    for (const m of xml.matchAll(/<text start="([\d.]+)"(?: dur="([\d.]+)")?[^>]*>([\s\S]*?)<\/text>/g)) {
      const from = Number(m[1]), length = Number(m[2] || 0);
      const text = this.unescape(this.unescape(m[3])).replace(/<[^>]+>/g, "").trim();
      if (!text) continue;
      const words = text.split(/\s+/);
      words.forEach((word, i) => {
        if (!sentence) start = from + length * i / words.length;
        sentence += (sentence ? " " : "") + word;
        const end = /[.?!]["”»)]?$/.test(word);
        if ((end && sentence.length >= 40) || sentence.length > 220) {
          lines.push({ start, text: sentence });
          sentence = "";
        }
      });
    }
    if (sentence) lines.push({ start, text: sentence });
    return lines;
  },
};
