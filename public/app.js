const $ = id => document.getElementById(id);
let chats = [];
try { chats = JSON.parse(localStorage.getItem('ail-chats')) || []; } catch {}
let current = chats[0] || null;
let mode = null, attachment = null, busy = false;

function save() {
  try { localStorage.setItem('ail-chats', JSON.stringify(chats)); } catch {}
}

function el(tag, text, cls) {
  const n = document.createElement(tag);
  if (text) n.textContent = text; // textContent يمنع حقن HTML
  if (cls) n.className = cls;
  return n;
}

function render() {
  $('title').textContent = current?.title || 'محادثة جديدة';
  $('list').replaceChildren(...chats.map(c => {
    const b = el('button', c.title, c === current ? 'active' : '');
    b.onclick = () => { current = c; document.body.classList.remove('open'); render(); };
    return b;
  }));
  const nodes = (current?.messages || []).map(m => {
    const d = el('div', m.shown ?? m.content, `msg ${m.role}`);
    if (m.image) { const i = el('img'); i.src = m.image; i.alt = 'صورة مولّدة'; d.append(i); }
    if (m.q) {
      const f = el('button', '✎ الجواب خطأ؟ علّمني الصحيح', 'fix');
      f.onclick = () => { $('input').value = `تعلم: ${m.q} = `; $('input').focus(); };
      d.append(f);
    }
    return d;
  });
  if (!nodes.length) nodes.push(el('p', NATIVE && !useAPI() ? 'مرحباً! اسألني، أو علّمني بكتابة:\nتعلم: السؤال = الجواب\nأو الصق رابطاً لأقرأه وأتعلم منه.' : 'مرحباً! كيف أساعدك اليوم؟', 'empty'));
  if (busy && current?.pending) nodes.push(el('div', 'Ail يكتب...', 'msg'));
  if (current?.error) nodes.push(el('div', current.error, 'msg error'));
  $('messages').replaceChildren(...nodes);
  $('messages').scrollTop = $('messages').scrollHeight;
  $('send').disabled = busy;
  $('chip').hidden = !attachment;
  $('chip').textContent = attachment ? `📎 ${attachment.name}` : '';
  document.querySelectorAll('[data-mode]').forEach(b => b.classList.toggle('active', b.dataset.mode === mode));
}

async function post(url, body) {
  const r = await fetch(url, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  const data = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error(data.error || 'تعذّر الاتصال بالخادم');
  return data;
}

// ---- وضع التطبيق (أندرويد): الاتصال بمزوّد الخدمة مباشرة بدون خادم ----
const NATIVE = !!window.AilNative;
let cfg = {};
try { cfg = JSON.parse(localStorage.getItem('ail-config')) || {}; } catch {}
const SYSTEM = 'أنت Ail، مساعد ذكاء اصطناعي مفيد. أجب بلغة المستخدم، والعربية هي الافتراضية.';
const MODES = { code: ' أنت الآن في وضع كتابة الكود: قدّم كوداً كاملاً مع شرح موجز.' };
const waiting = {};
window.__ailResult = (id, status, text) => {
  const done = waiting[id];
  if (!done) return;
  delete waiting[id];
  done(status, text);
};

function api(endpoint, body) {
  const url = (cfg.base || 'https://api.openai.com/v1').replace(/\/$/, '') + endpoint;
  return new Promise((resolve, reject) => {
    const id = Date.now() + '-' + Math.random();
    waiting[id] = (status, text) => {
      let data = {};
      try { data = JSON.parse(text); } catch {}
      if (!status) return reject(new Error('تعذّر الاتصال: ' + text));
      if (status >= 400) return reject(new Error(data.error?.message || `خطأ من مزوّد الخدمة (${status})`));
      resolve(data);
    };
    window.AilNative.post(id, url, cfg.key || '', JSON.stringify(body));
  });
}

async function askChat(mode, messages) {
  if (!NATIVE) return (await post('/api/chat', { mode, messages })).reply;
  if (!cfg.key) throw new Error('ضع مفتاح API من ⚙ الإعدادات');
  if (!cfg.model) throw new Error('ضع اسم النموذج من ⚙ الإعدادات');
  const msgs = messages
    .filter(m => ['user', 'assistant'].includes(m.role) && typeof m.content === 'string')
    .slice(-30)
    .map(({ role, content }) => ({ role, content }));
  const data = await api('/chat/completions', {
    model: cfg.model,
    messages: [{ role: 'system', content: SYSTEM + (MODES[mode] || '') }, ...msgs],
  });
  const reply = data.choices?.[0]?.message?.content;
  if (!reply) throw new Error('وصل رد فارغ من مزوّد الخدمة');
  return reply;
}

async function askImage(prompt) {
  if (!NATIVE) return (await post('/api/image', { prompt })).image;
  if (!cfg.key) throw new Error('ضع مفتاح API من ⚙ الإعدادات');
  if (!cfg.imageModel) throw new Error('ضع نموذج الصور من ⚙ الإعدادات');
  const data = await api('/images/generations', { model: cfg.imageModel, prompt });
  const img = data.data?.[0];
  const src = img?.url || (img?.b64_json && `data:image/png;base64,${img.b64_json}`);
  if (!src) throw new Error('لم تصل صورة من مزوّد الخدمة');
  return src;
}


// ---- العقل الذاتي (بدون API): يتعلم ويبحث ----
const useAPI = () => !NATIVE || !!(cfg.key && cfg.model);
function nativeGet(url) {
  return new Promise((resolve, reject) => {
    const id = Date.now() + '-' + Math.random();
    waiting[id] = (status, text) => {
      if (!status) reject(new Error('offline: ' + text));
      else if (status >= 400) reject(new Error('HTTP ' + status));
      else resolve(text);
    };
    window.AilNative.get(id, url);
  });
}
if (NATIVE) Brain.init({ get: nativeGet });

$('form').onsubmit = async e => {
  e.preventDefault();
  const text = $('input').value.trim();
  if (busy || (!text && !attachment)) return;
  if (!current) {
    current = { title: (text || attachment.name).slice(0, 40), messages: [] };
    chats.unshift(current);
  }
  const chat = current, asImage = mode === 'image', att = attachment;
  const msg = { role: 'user', content: text };
  if (attachment) {
    msg.content = `${text || 'حلّل هذا المستند'}\n\n--- ${attachment.name} ---\n${attachment.text}`;
    msg.shown = `${text || 'حلّل هذا المستند'}\n📎 ${attachment.name}`;
    if (!useAPI()) { msg.content = msg.shown; delete msg.shown; }
  }
  chat.messages.push(msg);
  delete chat.error;
  chat.pending = busy = true;
  attachment = null;
  $('input').value = '';
  render();
  try {
    if (asImage && !useAPI()) {
      throw new Error('إنشاء الصور يحتاج نموذج صور عبر API (من ⚙ الإعدادات)');
    } else if (!asImage && mode === 'code' && !useAPI()) {
      throw new Error('وضع الكود يحتاج نموذجاً عبر API (من ⚙ الإعدادات)');
    } else if (!asImage && !useAPI()) {
      const reply = await Brain.reply(text, att ? { attachment: att } : {});
      const m = { role: 'assistant', content: reply };
      if (text && Brain.answered()) m.q = text;
      chat.messages.push(m);
    } else if (asImage) {
      const image = await askImage(text);
      chat.messages.push({ role: 'assistant', content: 'تم إنشاء الصورة', image });
    } else {
      const reply = await askChat(mode, chat.messages.map(({ role, content }) => ({ role, content })));
      chat.messages.push({ role: 'assistant', content: reply });
    }
  } catch (err) {
    chat.error = err.message;
    chat.messages.pop();
    if (!$('input').value) $('input').value = text;
  }
  delete chat.pending;
  busy = false;
  save();
  render();
};

$('input').onkeydown = e => {
  if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) { e.preventDefault(); $('form').requestSubmit(); }
};
$('new').onclick = () => { current = null; mode = attachment = null; document.body.classList.remove('open'); render(); };
$('menu').onclick = () => document.body.classList.add('open');
$('messages').onclick = () => document.body.classList.remove('open');
$('delete').onclick = () => {
  if (!current || busy || !confirm('حذف هذه المحادثة؟')) return;
  chats = chats.filter(c => c !== current);
  current = chats[0] || null;
  save();
  render();
};
$('share').onclick = async () => {
  if (!current) return;
  const text = current.messages.map(m => `${m.role === 'user' ? 'أنا' : 'Ail'}: ${m.shown ?? m.content}`).join('\n\n');
  try {
    if (NATIVE) window.AilNative.share(current.title, text);
    else if (navigator.share) await navigator.share({ title: current.title, text });
    else { await navigator.clipboard.writeText(text); alert('تم نسخ المحادثة'); }
  } catch {}
};

document.querySelectorAll('[data-mode]').forEach(b => b.onclick = () => {
  mode = mode === b.dataset.mode ? null : b.dataset.mode;
  document.body.classList.remove('open');
  if (mode === 'doc') $('file').click();
  render();
});
$('attach').onclick = () => $('file').click();
$('file').onchange = async () => {
  const f = $('file').files[0];
  $('file').value = '';
  if (!f) return;
  if (f.size > 100_000) return alert('الحد الأقصى للملف النصي 100 كيلوبايت');
  attachment = { name: f.name, text: await f.text() };
  if (mode === 'image') mode = null;
  render();
};

const Speech = window.SpeechRecognition || window.webkitSpeechRecognition;
if (!Speech) $('mic').hidden = true;
else $('mic').onclick = () => {
  const r = new Speech();
  r.lang = 'ar';
  r.onresult = e => { $('input').value += e.results[0][0].transcript; };
  r.start();
};

// ---- الإعدادات (التطبيق فقط) ----
const box = $('settings');
if (!NATIVE) $('open-settings').hidden = true;
function openSettings() {
  $('cfg-base').value = cfg.base || '';
  $('cfg-key').value = cfg.key || '';
  $('cfg-model').value = cfg.model || '';
  $('cfg-image').value = cfg.imageModel || '';
  const st = Brain.stats();
  $('kbstat').textContent = `المعرفة: ${st.taught} علّمتني، ${st.pages} صفحة/ملف، ${st.web} من الإنترنت`;
  box.hidden = false;
}
$('open-settings').onclick = () => { document.body.classList.remove('open'); openSettings(); };
$('kbclear').onclick = () => { if (confirm('مسح كل ما تعلّمه Ail؟')) { Brain.clear(); box.hidden = true; } };
$('cfg-cancel').onclick = () => { box.hidden = true; };
$('cfgform').onsubmit = e => {
  e.preventDefault();
  cfg = {
    base: $('cfg-base').value.trim(),
    key: $('cfg-key').value.trim(),
    model: $('cfg-model').value.trim(),
    imageModel: $('cfg-image').value.trim(),
  };
  try { localStorage.setItem('ail-config', JSON.stringify(cfg)); } catch {}
  box.hidden = true;
};

render();
