const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');

// قراءة ملف .env إن وجد
const envFile = path.join(__dirname, '.env');
if (fs.existsSync(envFile)) {
  for (const line of fs.readFileSync(envFile, 'utf8').split(/\r?\n/)) {
    const m = line.match(/^\s*([A-Z_]+)\s*=\s*(.*?)\s*$/);
    if (m && !process.env[m[1]]) process.env[m[1]] = m[2];
  }
}

const {
  API_BASE_URL = 'https://api.openai.com/v1',
  API_KEY = '', MODEL = '', IMAGE_MODEL = '',
  PORT = 3000, HOST = '127.0.0.1',
} = process.env;

const FILES = {
  '/': ['index.html', 'text/html'],
  '/style.css': ['style.css', 'text/css'],
  '/app.js': ['app.js', 'text/javascript'],
  '/brain.js': ['brain.js', 'text/javascript'],
};

const SYSTEM = 'أنت Ail، مساعد ذكاء اصطناعي مفيد. أجب بلغة المستخدم، والعربية هي الافتراضية.';
const MODES = { code: ' أنت الآن في وضع كتابة الكود: قدّم كوداً كاملاً مع شرح موجز.' };

function send(res, status, data) {
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8' });
  res.end(JSON.stringify(data));
}

async function readJson(req) {
  const chunks = [];
  let size = 0;
  for await (const c of req) {
    size += c.length;
    if (size > 1_000_000) throw new Error('الطلب كبير جداً');
    chunks.push(c);
  }
  return JSON.parse(Buffer.concat(chunks).toString('utf8'));
}

async function callApi(endpoint, body) {
  const r = await fetch(API_BASE_URL.replace(/\/$/, '') + endpoint, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${API_KEY}` },
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(120_000),
  });
  const data = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error(data.error?.message || `خطأ من مزوّد الخدمة (${r.status})`);
  return data;
}

const server = http.createServer(async (req, res) => {
  const url = req.url.split('?')[0];

  if (req.method === 'GET' && FILES[url]) {
    const [name, type] = FILES[url];
    res.writeHead(200, { 'Content-Type': `${type}; charset=utf-8` });
    return fs.createReadStream(path.join(__dirname, 'public', name)).pipe(res);
  }

  if (req.method !== 'POST' || !['/api/chat', '/api/image'].includes(url)) {
    return send(res, 404, { error: 'غير موجود' });
  }
  // يمنع المواقع الأخرى من استعمال مفتاحك عبر المتصفح
  if (!req.headers['content-type']?.startsWith('application/json')) {
    return send(res, 415, { error: 'نوع الطلب غير مدعوم' });
  }
  if (!API_KEY) return send(res, 500, { error: 'ضع API_KEY في ملف .env ثم أعد التشغيل' });

  try {
    const body = await readJson(req);

    if (url === '/api/image') {
      if (!IMAGE_MODEL) return send(res, 400, { error: 'ضع IMAGE_MODEL في ملف .env' });
      const data = await callApi('/images/generations', { model: IMAGE_MODEL, prompt: String(body.prompt || '') });
      const img = data.data?.[0];
      const src = img?.url || (img?.b64_json && `data:image/png;base64,${img.b64_json}`);
      if (!src) throw new Error('لم تصل صورة من مزوّد الخدمة');
      return send(res, 200, { image: src });
    }

    if (!MODEL) return send(res, 500, { error: 'ضع MODEL في ملف .env ثم أعد التشغيل' });
    const messages = (Array.isArray(body.messages) ? body.messages : [])
      .filter(m => ['user', 'assistant'].includes(m.role) && typeof m.content === 'string')
      .slice(-30)
      .map(({ role, content }) => ({ role, content }));
    const data = await callApi('/chat/completions', {
      model: MODEL,
      messages: [{ role: 'system', content: SYSTEM + (MODES[body.mode] || '') }, ...messages],
    });
    const reply = data.choices?.[0]?.message?.content;
    if (!reply) throw new Error('وصل رد فارغ من مزوّد الخدمة');
    send(res, 200, { reply });
  } catch (e) {
    send(res, 502, { error: e.message });
  }
});

server.listen(PORT, HOST, () => console.log(`Ail يعمل على http://localhost:${PORT}`));
