// عقل Ail: يتعلم منك ومن المواقع ويبحث على الإنترنت إذا ما عرف (بدون API)
(function (root) {
  'use strict';
  const KEY = 'ail-kb';
  const MAX_CHARS = 1200000;
  let kb = [];
  let index = null;
  let io = { get: null, storage: null };

  // ---------- معالجة النص العربي ----------
  function norm(s) {
    return String(s).toLowerCase()
      .replace(/[\u064B-\u065F\u0670\u0640]/g, '')
      .replace(/[إأآٱ]/g, 'ا').replace(/ى/g, 'ي').replace(/ة/g, 'ه')
      .replace(/ؤ/g, 'و').replace(/ئ/g, 'ي')
      .replace(/[٠-٩]/g, d => '٠١٢٣٤٥٦٧٨٩'.indexOf(d))
      .replace(/[^\p{L}\p{N}\s]/gu, ' ')
      .replace(/\s+/g, ' ').trim();
  }

  const STOP = new Set(('ما ماذا من منو هو هي هم هن في على الى عن هل كيف لماذا لما متى اين كم اي ايش وش شنو ' +
    'التي الذي الذين هذا هذه ذلك تلك هناك هنا و او ثم مع قد لا لم لن ان كان كانت يكون تكون يا عند عندي ' +
    'لي لك بين حتى كل بعض غير بعد قبل اذا ايضا فقط معني معنى يعني اخبرني قل لي اشرح لي عرفني ' +
    'مين ليش وين شو ليه فين ازاي امتى اللي هاد هاي ' +
    'the a an is are was were of in on at to for and or what who how why when where which do does did ' +
    'can you i me my it this that with by from be as tell about').split(/\s+/).map(norm).filter(Boolean));

  function stem(w) {
    if (/^[a-z0-9]+$/.test(w)) {
      if (w.length > 4) { const r = w.replace(/(ing|ed|es|s)$/, ''); if (r.length >= 3) return r; }
      return w;
    }
    for (const p of ['وال', 'فال', 'بال', 'كال', 'لل', 'ال']) {
      if (w.startsWith(p) && w.length > p.length + 1) { w = w.slice(p.length); break; }
    }
    if (w.length > 4 && w[0] === 'و' && !w.startsWith('وال')) w = w.slice(1);
    for (const s of ['ات', 'ون', 'ين', 'ان', 'ها', 'هم', 'ه', 'ي']) {
      if (w.endsWith(s) && w.length > s.length + 2) { w = w.slice(0, -s.length); break; }
    }
    return w;
  }

  function tokens(s) {
    return norm(s).split(' ').filter(w => w.length > 1 && !STOP.has(w)).map(stem);
  }

  function keywords(q) {
    return String(q).replace(/[؟?!.,،:;"“”()]/g, ' ').split(/\s+/)
      .filter(w => w && !STOP.has(norm(w))).join(' ');
  }

  // ---------- التخزين ----------
  function store() {
    if (io.storage) return io.storage;
    try { return root.localStorage; } catch { return null; }
  }
  function load() {
    try { kb = JSON.parse(store().getItem(KEY)) || []; } catch { kb = []; }
    index = null;
  }
  function size(e) { return (e.text || '').length + (e.q || '').length + (e.a || '').length; }
  function total() { return kb.reduce((n, e) => n + size(e), 0); }
  function trim(limit) {
    let n = total();
    for (const kind of ['web', 'page']) {
      while (n > limit) {
        const i = kb.findIndex(e => e.kind === kind);
        if (i < 0) break;
        n -= size(kb[i]);
        kb.splice(i, 1);
      }
    }
  }
  function persist() {
    trim(MAX_CHARS);
    for (let k = 0; k < 2; k++) {
      try { store().setItem(KEY, JSON.stringify(kb)); return; }
      catch { trim(Math.floor(total() * 0.6)); }
    }
  }
  function add(entries) {
    const t = Date.now();
    entries.forEach((e, i) => { e.id = t + '-' + i + '-' + Math.random().toString(36).slice(2, 6); e.t = t; });
    kb.push(...entries);
    index = null;
    persist();
  }

  // ---------- الفهرسة والبحث (BM25) ----------
  function entryTokens(e) {
    if (e.kind === 'qa') { const q = tokens(e.q); return q.concat(q, tokens(e.a)); }
    return tokens((e.title || '') + ' ' + (e.text || ''));
  }
  function build() {
    const df = {};
    const docs = kb.map(e => {
      const toks = entryTokens(e);
      const tf = {};
      for (const t of toks) tf[t] = (tf[t] || 0) + 1;
      for (const t in tf) df[t] = (df[t] || 0) + 1;
      return { tf, len: toks.length || 1 };
    });
    const N = docs.length;
    index = { docs, df, N, avg: N ? docs.reduce((n, d) => n + d.len, 0) / N : 1 };
  }
  function idfOf(t) {
    const d = index.df[t] || 0;
    return Math.log(1 + (index.N - d + 0.5) / (d + 0.5));
  }
  function search(query, k) {
    const qt = [...new Set(tokens(query))];
    if (!qt.length || !kb.length) return [];
    if (!index) build();
    const hits = [];
    index.docs.forEach((d, i) => {
      let s = 0, mw = 0;
      for (const t of qt) {
        const f = d.tf[t];
        if (!f) continue;
        const w = idfOf(t);
        mw += 1;
        s += w * (f * 2.2) / (f + 1.2 * (0.25 + 0.75 * d.len / index.avg));
      }
      if (s > 0) {
        if (kb[i].kind === 'qa') s *= 1.5;
        hits.push({ entry: kb[i], score: s, cov: mw / qt.length });
      }
    });
    hits.sort((a, b) => b.score - a.score);
    return hits.slice(0, k || 3);
  }

  // ---------- تركيب الإجابة ----------
  function sentences(text) {
    return String(text).split(/(?<=[.!؟?۔])\s+|\n+/).map(s => s.trim()).filter(s => s.length >= 10);
  }
  function sourceOf(e) {
    if (e.kind === 'qa' || e.kind === 'fact') return '';
    if (e.url) return (e.title ? e.title + ' — ' : '') + e.url;
    return e.title ? 'ملف: ' + e.title : '';
  }
  function compose(query, entries) {
    const qt = new Set(tokens(query));
    const first = entries[0];
    if (first && first.kind === 'qa') return first.a;
    const all = [];
    let order = 0;
    for (const e of entries) {
      if (e.kind === 'qa') continue;
      for (const s of sentences(e.text)) {
        const st = new Set(tokens(s));
        let sc = 0;
        for (const t of qt) if (st.has(t)) sc++;
        all.push({ s, sc, e, order: order++ });
      }
    }
    if (!all.length) return '';
    const seenS = new Set();
    const uniq = all.filter(x => !seenS.has(x.s) && seenS.add(x.s));
    all.length = 0; all.push(...uniq);
    const top = Math.max(0, ...all.map(x => x.sc));
    let pick = all.filter(x => x.sc > 0 && x.sc >= top * 0.6).sort((a, b) => b.sc - a.sc || a.order - b.order).slice(0, 3);
    if (!pick.length) pick = all.slice(0, 2);
    pick.sort((a, b) => a.order - b.order);
    let out = pick.map(x => x.s).join(' ');
    if (out.length > 800) out = out.slice(0, 800).replace(/\s+\S*$/, '') + '…';
    const src = sourceOf(pick[0].e);
    return src ? out + '\n\n🔗 ' + src : out;
  }

  // ---------- القراءة من الصفحات والملفات ----------
  function chunk(paras) {
    const out = [];
    let cur = '';
    const push = () => { if (cur.trim().length >= 20) out.push(cur.trim()); cur = ''; };
    for (const p of paras) {
      if (p.length > 700) { push(); for (const s of sentences(p)) { if ((cur + ' ' + s).length > 600) push(); cur += ' ' + s; } push(); }
      else { if ((cur + '\n' + p).length > 600) push(); cur += (cur ? '\n' : '') + p; }
    }
    push();
    return out.slice(0, 200);
  }
  function htmlToParas(html) {
    if (!/<\w+[^>]*>/.test(html)) return { title: '', paras: html.split(/\n+/).map(s => s.trim()).filter(Boolean) };
    const DP = root.DOMParser;
    const doc = new DP().parseFromString(html, 'text/html');
    doc.querySelectorAll('script,style,nav,footer,header,aside,noscript,svg,form,iframe').forEach(n => n.remove());
    const title = (doc.querySelector('title') || {}).textContent || '';
    const scope = doc.querySelector('article') || doc.querySelector('main') || doc.body;
    const seen = new Set();
    const paras = [];
    scope.querySelectorAll('p,li,h1,h2,h3,h4,blockquote,td,pre').forEach(n => {
      const t = n.textContent.replace(/\s+/g, ' ').trim();
      if (t.length >= 25 && !seen.has(t)) { seen.add(t); paras.push(t); }
    });
    return { title: title.replace(/\s+/g, ' ').trim(), paras };
  }
  async function learnUrl(url) {
    const html = await io.get(url);
    const { title, paras } = htmlToParas(html);
    const chunks = chunk(paras);
    if (!chunks.length) return { title, n: 0 };
    kb = kb.filter(e => e.url !== url);
    add(chunks.map(text => ({ kind: 'page', title: title || url, url, text })));
    return { title: title || url, n: chunks.length };
  }
  function learnFile(name, text) {
    const chunks = chunk(String(text).split(/\n+/).map(s => s.trim()).filter(Boolean));
    kb = kb.filter(e => !(e.kind === 'page' && !e.url && e.title === name));
    if (chunks.length) add(chunks.map(t => ({ kind: 'page', title: name, text: t })));
    return chunks.length;
  }

  // ---------- البحث على الإنترنت ----------
  function overlapCount(text, qt) {
    const st = new Set(tokens(text));
    let n = 0;
    for (const t of qt) if (st.has(t)) n++;
    return n;
  }
  async function wikipedia(query, lang) {
    const base = `https://${lang}.wikipedia.org/w/api.php`;
    const kw = keywords(query) || query;
    const s = JSON.parse(await io.get(`${base}?action=query&list=search&srsearch=${encodeURIComponent(kw)}&srlimit=3&format=json&utf8=1`));
    const titles = (s.query && s.query.search || []).map(x => x.title);
    if (!titles.length) return null;
    const ex = JSON.parse(await io.get(`${base}?action=query&prop=extracts&exintro=1&explaintext=1&exlimit=3&redirects=1&titles=${encodeURIComponent(titles.join('|'))}&format=json&utf8=1`));
    const pages = Object.values(ex.query && ex.query.pages || {}).filter(p => p.extract && p.extract.length > 40);
    if (!pages.length) return null;
    const qt = [...new Set(tokens(query))];
    pages.sort((a, b) => {
      const sa = overlapCount(a.title, qt) * 3 + overlapCount(a.extract, qt);
      const sb = overlapCount(b.title, qt) * 3 + overlapCount(b.extract, qt);
      return sb - sa || titles.indexOf(a.title) - titles.indexOf(b.title);
    });
    return pages.slice(0, 3).map(p => ({
      title: p.title + ' (ويكيبيديا)', text: p.extract,
      url: `https://${lang}.wikipedia.org/wiki/${encodeURIComponent(p.title.replace(/ /g, '_'))}`
    }));
  }
  async function duck(query) {
    const html = await io.get('https://html.duckduckgo.com/html/?q=' + encodeURIComponent(keywords(query) || query));
    const doc = new root.DOMParser().parseFromString(html, 'text/html');
    const out = [];
    doc.querySelectorAll('.result').forEach(r => {
      const a = r.querySelector('a.result__a'), sn = r.querySelector('.result__snippet');
      if (!a || !sn) return;
      let href = a.getAttribute('href') || '';
      const m = href.match(/[?&]uddg=([^&]+)/);
      if (m) href = decodeURIComponent(m[1]);
      if (href.startsWith('//')) href = 'https:' + href;
      out.push({ title: a.textContent.trim(), text: sn.textContent.trim(), url: href });
    });
    return out.slice(0, 4);
  }
  async function webAnswer(query) {
    let failed = 0, tried = 0;
    const run = async fn => { tried++; try { return await fn(); } catch { failed++; return null; } };
    const arabic = /[\u0600-\u06FF]/.test(query);
    const w = await run(() => wikipedia(query, arabic ? 'ar' : 'en'));
    if (w && w.length) {
      const entries = [];
      for (const p of w) {
        for (const text of chunk(p.text.split(/\n+/).filter(Boolean))) entries.push({ kind: 'web', title: p.title, url: p.url, text });
      }
      kb = kb.filter(e => !(e.kind === 'web' && entries.some(n => n.url === e.url)));
      add(entries);
      return { text: compose(query, entries) };
    }
    const d = await run(() => duck(query));
    if (d && d.length) {
      const entries = d.filter(x => x.text.length >= 20).map(x => ({ kind: 'web', title: x.title, url: x.url, text: x.text }));
      if (entries.length) {
        kb = kb.filter(e => !(e.kind === 'web' && entries.some(n => n.url === e.url)));
        add(entries);
        const body = compose(query, entries);
        const links = entries.slice(0, 3).map(e => '• ' + e.url).join('\n');
        return { text: body.replace(/\n\n🔗 .*$/s, '') + '\n\n🔗 روابط للمزيد (الصق رابطاً لأقرأه وأتعلم منه):\n' + links };
      }
    }
    return { offline: tried > 0 && failed === tried };
  }

  // ---------- الأوامر ----------
  function calc(t) {
    const s = t.replace(/[٠-٩]/g, d => '٠١٢٣٤٥٦٧٨٩'.indexOf(d)).replace(/×/g, '*').replace(/÷/g, '/').replace(/\s+/g, '');
    if (!/^[\d+\-*/().%]+$/.test(s) || !/\d/.test(s) || !/[+\-*/%]/.test(s)) return null;
    try {
      const v = Function('"use strict";return (' + s + ')')();
      if (typeof v === 'number' && isFinite(v)) return String(+v.toFixed(10));
    } catch {}
    return null;
  }
  const TEACH = /^\s*(?:تعلم|تعلّم|علمتك|احفظ|تذكر)\s*[:：]?\s*([\s\S]+?)\s*(?:=>|->|=|＝)\s*([\s\S]+)$/;
  const FACT = /^\s*(?:تذكر|احفظ|تعلم|تعلّم)\s*[:：]?\s*([\s\S]+)$/;
  function parseTeach(text) {
    let m = text.match(TEACH);
    if (m) return { q: m[1].trim(), a: m[2].trim() };
    m = text.match(FACT);
    if (m && m[1].trim().length >= 10) return { fact: m[1].trim() };
    return null;
  }
  function smallTalk(text) {
    if (text.length > 30) return null;
    const t = norm(text);
    if (/^(مرحبا|اهلا|هلا|السلام عليكم|سلام|صباح الخير|مساء الخير|hi|hello)/.test(t)) return 'أهلاً! اسألني أي شيء، أو علّمني بكتابة: تعلم: السؤال = الجواب';
    if (/(شكرا|مشكور|يعطيك العافيه|thanks)/.test(t)) return 'العفو!';
    if (/^(من انت|ايش انت|ما اسمك|who are you)/.test(t)) return 'أنا Ail. أتعلم منك ومن المواقع، وإذا ما عرفت شيئاً أبحث عنه في الإنترنت.';
    return null;
  }

  // ---------- الواجهة العامة ----------
  const LOCAL_OK = 0.6;
  let answered = false;
  async function reply(text, opts) {
    answered = false;
    text = String(text || '').trim();
    opts = opts || {};
    let prefix = '';
    if (opts.attachment) {
      const n = learnFile(opts.attachment.name, opts.attachment.text);
      prefix = `📚 قرأت «${opts.attachment.name}» وحفظت ${n} مقطعاً.`;
      if (!text) return prefix + '\nاسألني عن محتواه.';
    }
    const withPrefix = r => prefix ? prefix + '\n\n' + r : r;

    const c = calc(text);
    if (c !== null) return c;

    const t = parseTeach(text);
    if (t) {
      if (t.fact) {
        add([{ kind: 'fact', title: 'علّمتني', text: t.fact }]);
        return 'تعلمت ✓ سأتذكر هذه المعلومة.';
      }
      const key = norm(t.q);
      kb = kb.filter(e => !(e.kind === 'qa' && norm(e.q) === key));
      add([{ kind: 'qa', title: 'علّمتني', q: t.q, a: t.a }]);
      return 'تعلمت ✓ إذا سألتني «' + t.q + '» سأجيب بما علّمتني.';
    }

    const urls = text.match(/https?:\/\/[^\s]+/g);
    if (urls) {
      const lines = [];
      for (const u of urls.slice(0, 3)) {
        try {
          const r = await learnUrl(u);
          lines.push(r.n ? `📖 قرأت «${r.title}» وحفظت ${r.n} مقطعاً.` : `ما وجدت نصاً أقرأه في: ${u}`);
        } catch { lines.push(`تعذّر فتح: ${u}`); }
      }
      return lines.join('\n') + '\nاسألني الآن عن محتواها.';
    }

    const st = smallTalk(text);
    if (st) return withPrefix(st);

    const hits = search(text, 3);
    if (hits.length && hits[0].cov >= LOCAL_OK) {
      const good = hits.filter(h => h.cov >= LOCAL_OK).map(h => h.entry);
      const r = compose(text, good);
      if (r) { answered = true; return withPrefix(r); }
    }

    const web = await webAnswer(text);
    if (web.text) { answered = true; return withPrefix(web.text); }

    if (hits.length && hits[0].cov >= 0.3) {
      const r = compose(text, hits.map(h => h.entry));
      if (r) { answered = true; return withPrefix('ما لقيت إجابة مؤكدة، وأقرب شيء عندي:\n' + r); }
    }
    answered = true;
    return withPrefix((web.offline ? 'ما قدرت أتصل بالإنترنت للبحث.\n' : 'ما لقيت إجابة.\n') +
      'علّمني بكتابة: تعلم: ' + text.replace(/[؟?]+$/, '') + ' = الجواب');
  }

  function stats() {
    const taught = kb.filter(e => e.kind === 'qa' || e.kind === 'fact').length;
    const pages = new Set(kb.filter(e => e.kind === 'page').map(e => e.url || e.title)).size;
    const web = new Set(kb.filter(e => e.kind === 'web').map(e => e.url)).size;
    return { taught, pages, web, chars: total() };
  }
  function clear() { kb = []; index = null; persist(); }
  function init(opts) { io = Object.assign({ get: null, storage: null }, opts || {}); load(); }

  root.Brain = { init, reply, stats, clear, answered: () => answered, _tokens: tokens, _kb: () => kb };
})(typeof window !== 'undefined' ? window : globalThis);
