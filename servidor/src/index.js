// Servidor do Órbita: API do app Android + painel do desktop (login e senha).
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { cfg } from './config.js';
import { one, run, q, getS, setS } from './db.js';
import { startOfWeek, startOfDay, addDays, hm } from './tempo.js';
import { converse, acoes } from './cerebro.js';
import { speech } from './voz.js';
import { initPush, pushStatus, waitNotices } from './push.js';
import { startLogin, msStatus, msClientId } from './microsoft.js';
import { startWhatsApp, waStatus } from './whatsapp.js';
import { cycle, startClock, today } from './rotina.js';
import { lastWeeks, weekWithTips, exportWeek } from './relatorios.js';

const PUBLIC = path.join(path.dirname(fileURLToPath(import.meta.url)), '..', 'public');

// Segredos gerados na primeira execução, se não vierem do .env
const APP_TOKEN = cfg.appToken || getS('app_token') || (() => { const t = crypto.randomBytes(24).toString('base64url'); setS('app_token', t); return t; })();
const SECRET = getS('session_secret') || (() => { const t = crypto.randomBytes(32).toString('hex'); setS('session_secret', t); return t; })();
// Configurações feitas pela tela de boas-vindas do painel (sem precisar de terminal)
if (!cfg.anthropicKey && getS('cfg_claude')) cfg.anthropicKey = getS('cfg_claude');
if (!cfg.userName && getS('cfg_nome')) cfg.userName = getS('cfg_nome');
if (getS('cfg_whatsapp') !== null) cfg.whatsapp = !!getS('cfg_whatsapp');

const hashPass = (p, salt = crypto.randomBytes(16).toString('hex')) => `${salt}:${crypto.scryptSync(String(p), salt, 32).toString('hex')}`;
const needsSetup = () => !cfg.dashPass && !getS('painel_hash');
function checkPass(p) {
  if (cfg.dashPass) return same(p, cfg.dashPass);
  const h = getS('painel_hash');
  return !!h && same(hashPass(p, h.split(':')[0]), h);
}

const sha = s => crypto.createHash('sha256').update(String(s)).digest();
const same = (a, b) => crypto.timingSafeEqual(sha(a), sha(b));
const sign = v => crypto.createHmac('sha256', SECRET).update(v).digest('base64url');

function session(req) {
  const c = Object.fromEntries(String(req.headers.cookie || '').split(';').map(x => x.trim().split('=')).filter(x => x[0]));
  const [exp, sig] = String(c.orbita || '').split('.');
  return exp && sig && same(sign(exp), sig) && Number(exp) > Date.now();
}
const appOk = req => same(String(req.headers.authorization || ''), `Bearer ${APP_TOKEN}`);

// ---- rotas ----
const routes = [];
const on = (method, pattern, auth, handler) => routes.push({ method, re: new RegExp(`^${pattern.replace(/:(\w+)/g, '(?<$1>[^/]+)')}$`), auth, handler });

/* App Android */
on('GET', '/api/app/hoje', 'app', () => today());
on('POST', '/api/app/gestao', 'app', ({ body }) => { setS('gestao', !!body.ativa); if (body.ativa) setS('proxima_leitura', 0); return today().gestao; });
on('POST', '/api/app/ler-agora', 'app', async () => { await cycle(true); return today(); });
on('GET', '/api/app/avisos', 'app', ({ url, req }) => waitNotices(Number(url.searchParams.get('desde') ?? -1), Number(url.searchParams.get('esperar') || 0), req));
on('POST', '/api/app/tarefas', 'app', ({ body }) => acoes.criar(body));
on('POST', '/api/app/tarefas/:id/acao', 'app', ({ params, body }) => {
  const id = Number(params.id);
  if (body.acao === 'concluir') return acoes.concluir(id);
  if (body.acao === 'reabrir') return acoes.reabrir(id);
  if (body.acao === 'adiar') return acoes.adiar(id, body.para || 'amanha');
  throw Object.assign(new Error('ação inválida'), { status: 400 });
});
on('POST', '/api/app/temas/:id/tarefa', 'app', ({ params }) => {
  const th = one('SELECT * FROM themes WHERE id=?', Number(params.id));
  if (!th) throw Object.assign(new Error('tema não encontrado'), { status: 404 });
  const n = th.notice_id ? one('SELECT * FROM notices WHERE id=?', th.notice_id) : null;
  const r = acoes.criar({ titulo: n ? n.title : th.name, importancia: n?.importance || 'media' });
  run('UPDATE themes SET task_id=?, needs_action=1 WHERE id=?', r.id, th.id);
  return r;
});
on('GET', '/api/app/conversa', 'app', () => q('SELECT role,text,at FROM chat ORDER BY id DESC LIMIT 40').reverse().map(m => ({ quem: m.role, texto: m.text, hora: hm(m.at) })));
on('POST', '/api/app/sol', 'app', async ({ body }) => {
  const texto = String(body.texto || '').trim().slice(0, 2000);
  if (!texto) throw Object.assign(new Error('texto vazio'), { status: 400 });
  const r = await converse(texto);
  const audio = body.audio === false ? null : await speech(r.texto, r.humor);
  return { ...r, audio };
});

/* Painel (desktop) */
const tries = new Map();
on('POST', '/auth/entrar', null, ({ body, req, res }) => {
  const ip = req.headers['x-forwarded-for']?.split(',')[0] || req.socket.remoteAddress;
  const t = tries.get(ip) || { n: 0, ate: 0 };
  if (t.ate > Date.now()) throw Object.assign(new Error('Muitas tentativas. Espere alguns minutos.'), { status: 429 });
  if (needsSetup() || !same(body.usuario || '', cfg.dashUser) || !checkPass(body.senha || '')) {
    t.n++; if (t.n >= 5) { t.ate = Date.now() + 10 * 60 * 1000; t.n = 0; } tries.set(ip, t);
    throw Object.assign(new Error('Usuário ou senha incorretos.'), { status: 401 });
  }
  tries.delete(ip);
  openSession(req, res);
  return { ok: true };
});
function openSession(req, res) {
  const exp = String(Date.now() + 12 * 3600 * 1000);
  const secure = req.headers['x-forwarded-proto'] === 'https' ? '; Secure' : '';
  res.setHeader('Set-Cookie', `orbita=${exp}.${sign(exp)}; HttpOnly; SameSite=Strict; Path=/; Max-Age=43200${secure}`);
}
// Primeiro acesso: cria a senha do painel e guarda a chave do Claude
on('POST', '/auth/configurar', null, ({ body, req, res }) => {
  if (!needsSetup()) throw Object.assign(new Error('O painel já foi configurado. Entre com sua senha.'), { status: 409 });
  const senha = String(body.senha || '');
  const claude = String(body.claude || '').trim();
  if (senha.length < 8) throw Object.assign(new Error('A senha precisa ter pelo menos 8 caracteres.'), { status: 400 });
  if (!/^sk-ant-/.test(claude)) throw Object.assign(new Error('A chave do Claude começa com sk-ant-'), { status: 400 });
  setS('painel_hash', hashPass(senha));
  setS('cfg_claude', claude); cfg.anthropicKey = claude;
  const nome = String(body.nome || '').trim().slice(0, 60);
  if (nome) { setS('cfg_nome', nome); cfg.userName = nome; }
  setS('cfg_whatsapp', !!body.whatsapp); cfg.whatsapp = !!body.whatsapp;
  if (cfg.whatsapp) startWhatsApp();
  openSession(req, res);
  return { ok: true };
});
on('POST', '/auth/sair', null, ({ res }) => { res.setHeader('Set-Cookie', 'orbita=; Path=/; Max-Age=0'); return { ok: true }; });
on('GET', '/api/painel/sessao', null, ({ req }) => ({ logado: !!session(req), nome: cfg.userName, configurar: needsSetup() }));
on('GET', '/api/painel/semanas', 'painel', () => lastWeeks(8));
on('GET', '/api/painel/semana', 'painel', ({ url }) => weekWithTips(Number(url.searchParams.get('inicio')) || startOfWeek()));
on('GET', '/api/painel/exportar', 'painel', async ({ url, res }) => {
  const m = await weekWithTips(Number(url.searchParams.get('inicio')) || startOfWeek());
  const f = exportWeek(m, url.searchParams.get('formato') || 'csv');
  res.writeHead(200, { 'Content-Type': f.tipo, 'Content-Disposition': `attachment; filename="${f.nome}"` });
  res.end(f.corpo);
  return undefined;
});
function baseUrl(req) {
  if (process.env.DOMINIO) return `https://${process.env.DOMINIO}`;
  const proto = req.headers['x-forwarded-proto'] || 'http';
  return `${proto}://${req.headers['x-forwarded-host'] || req.headers.host}`;
}
on('GET', '/api/painel/conexoes', 'painel', async ({ req }) => {
  const link = `orbita://parear?s=${encodeURIComponent(baseUrl(req))}&t=${encodeURIComponent(APP_TOKEN)}`;
  let qr = null;
  try { qr = await (await import('qrcode')).default.toDataURL(link, { margin: 1, width: 260 }); } catch { /* sem biblioteca: mostra o link */ }
  return {
    microsoft: msStatus(), msClientId: msClientId(), whatsapp: waStatus(), celular: pushStatus(),
    ia: !!cfg.anthropicKey, voz: !!cfg.speechKey, gestao: getS('gestao', true),
    ultimaLeitura: getS('ultima_leitura', 0), log: getS('log_leitura', null),
    pareamento: { qr, link, servidor: baseUrl(req), token: APP_TOKEN },
    apk: process.env.REPO ? `https://github.com/${process.env.REPO}/releases/latest/download/Sol.apk` : null,
  };
});
on('POST', '/api/painel/microsoft/id', 'painel', ({ body }) => {
  const id = String(body.id || '').trim();
  if (!/^[0-9a-f-]{36}$/i.test(id)) throw Object.assign(new Error('O ID tem o formato 00000000-0000-0000-0000-000000000000'), { status: 400 });
  setS('ms_client_id', id); setS('ms_conta', null);
  return { ok: true };
});
on('POST', '/api/painel/microsoft/conectar', 'painel', () => startLogin());
on('POST', '/api/painel/ler-agora', 'painel', () => cycle(true));
on('POST', '/api/painel/claude', 'painel', ({ body }) => {
  const k = String(body.chave || '').trim();
  if (!/^sk-ant-/.test(k)) throw Object.assign(new Error('A chave do Claude começa com sk-ant-'), { status: 400 });
  setS('cfg_claude', k); cfg.anthropicKey = k;
  return { ok: true };
});
on('POST', '/api/painel/whatsapp', 'painel', ({ body }) => {
  setS('cfg_whatsapp', !!body.ativo); cfg.whatsapp = !!body.ativo;
  if (cfg.whatsapp) startWhatsApp();
  return { ok: true, aviso: cfg.whatsapp ? null : 'Desligado. Reinicie o servidor para desconectar a sessão atual.' };
});

// ---- servidor HTTP ----
const MIME = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.png': 'image/png', '.ico': 'image/x-icon' };

function readBody(req) {
  return new Promise((resolve, reject) => {
    let size = 0; const chunks = [];
    req.on('data', c => { size += c.length; if (size > 1e6) { reject(Object.assign(new Error('corpo grande demais'), { status: 413 })); req.destroy(); } else chunks.push(c); });
    req.on('end', () => { try { resolve(chunks.length ? JSON.parse(Buffer.concat(chunks).toString('utf8')) : {}); } catch { reject(Object.assign(new Error('JSON inválido'), { status: 400 })); } });
  });
}

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url, 'http://local');
  res.setHeader('X-Content-Type-Options', 'nosniff');
  res.setHeader('Referrer-Policy', 'no-referrer');
  try {
    if (url.pathname === '/saude') { res.end('ok'); return; }
    for (const r of routes) {
      const m = r.method === req.method && url.pathname.match(r.re);
      if (!m) continue;
      if (r.auth === 'app' && !appOk(req)) throw Object.assign(new Error('token do app inválido'), { status: 401 });
      if (r.auth === 'painel' && !session(req)) throw Object.assign(new Error('faça login'), { status: 401 });
      const body = req.method === 'POST' ? await readBody(req) : {};
      const out = await r.handler({ req, res, url, body, params: m.groups || {} });
      if (out !== undefined && !res.headersSent) { res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' }); res.end(JSON.stringify(out)); }
      return;
    }
    if (req.method === 'GET') {
      const file = path.normalize(path.join(PUBLIC, url.pathname === '/' ? 'index.html' : url.pathname));
      if (file.startsWith(PUBLIC) && fs.existsSync(file) && fs.statSync(file).isFile()) {
        res.writeHead(200, { 'Content-Type': MIME[path.extname(file)] || 'application/octet-stream', 'Content-Security-Policy': "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; font-src https://fonts.gstatic.com; script-src 'self' 'unsafe-inline'" });
        fs.createReadStream(file).pipe(res);
        return;
      }
    }
    throw Object.assign(new Error('não encontrado'), { status: 404 });
  } catch (e) {
    if (!(e.status < 500)) console.error('[erro]', req.method, url.pathname, e.message);
    if (!res.headersSent) { res.writeHead(e.status || 500, { 'Content-Type': 'application/json; charset=utf-8' }); res.end(JSON.stringify({ erro: e.status < 500 ? e.message : 'Erro interno. Veja os logs do servidor.' })); }
  }
});

if (cfg.demo) { const { seed } = await import('./demo.js'); seed(); }
await initPush();
startWhatsApp();
startClock();
server.listen(cfg.port, () => {
  console.log(`Órbita rodando na porta ${cfg.port}`);
  console.log(`Token do celular: ${APP_TOKEN}`);
});
