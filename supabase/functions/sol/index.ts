// Órbita / Sol — servidor no Supabase (Edge Function + Postgres + pg_cron).
// Grátis e sem cartão. Lê Outlook/Teams a cada 10 min, recebe o WhatsApp pelo app Android,
// organiza tarefas com o Claude, conversa por voz, avisa o celular e alimenta o painel.
import postgres from "npm:postgres@3.4.5";

const sql = postgres(Deno.env.get("SUPABASE_DB_URL")!, {
  prepare: false, max: 3, idle_timeout: 20,
  types: { bigint: { to: 20, from: [20], serialize: (x: number) => String(x), parse: (x: string) => Number(x) } },
});

/* ================= utilidades ================= */
const HOUR = 36e5, DAY = 864e5, OFF = -3 * HOUR; // America/Sao_Paulo (sem horário de verão)
const p2 = (n: number) => String(n).padStart(2, "0");
const L = (ms: number) => new Date(ms + OFF);
const hm = (ms: number) => { const d = L(ms); return `${p2(d.getUTCHours())}:${p2(d.getUTCMinutes())}`; };
const ddmm = (ms: number) => { const d = L(ms); return `${p2(d.getUTCDate())}/${p2(d.getUTCMonth() + 1)}`; };
const DIAS = ["domingo", "segunda", "terça", "quarta", "quinta", "sexta", "sábado"];
const weekday = (ms: number) => DIAS[L(ms).getUTCDay()];
const startOfDay = (ms = Date.now()) => { const d = L(ms); return Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate()) - OFF; };
const startOfWeek = (ms = Date.now()) => { const s = startOfDay(ms); return s - ((L(s).getUTCDay() + 6) % 7) * DAY; };
const atTime = (day: number, hhmm: string) => { const [h, m] = hhmm.split(":").map(Number); return startOfDay(day) + h * HOUR + m * 60000; };
const isoLocal = (ms = Date.now()) => { const d = L(ms); return `${d.getUTCFullYear()}-${p2(d.getUTCMonth() + 1)}-${p2(d.getUTCDate())}T${p2(d.getUTCHours())}:${p2(d.getUTCMinutes())}:00-03:00`; };
const period = (ms = Date.now()) => { const h = L(ms).getUTCHours(); return h >= 5 && h < 12 ? "manha" : h >= 12 && h < 18 ? "tarde" : "noite"; };
function prazoLabel(ms: number | null) {
  if (!ms) return "Sem prazo";
  const diff = Math.round((startOfDay(ms) - startOfDay()) / DAY), h = hm(ms), hs = h === "23:59" ? "" : ` ${h}`;
  if (ms < Date.now()) return `Atrasada · ${diff === 0 ? "hoje" : ddmm(ms)}${hs}`;
  if (diff === 0) return `Hoje${hs}`;
  if (diff === 1) return `Amanhã${hs}`;
  if (diff < 7) return weekday(ms).replace(/^./, (c) => c.toUpperCase()) + hs;
  return ddmm(ms) + hs;
}
const SRC: Record<string, string> = { outlook: "Outlook", teams: "Teams", whatsapp: "WhatsApp", sol: "Sol (voz)" };
const RANK: Record<string, number> = { alta: 0, media: 1, baixa: 2 };
class HttpErr extends Error { constructor(public status: number, msg: string) { super(msg); } }
const fail = (status: number, msg: string): never => { throw new HttpErr(status, msg); };

async function getS<T = any>(k: string, def: T | null = null): Promise<T | null> {
  const r = await sql`select value from sol.settings where key=${k}`;
  return r.length && r[0].value !== null ? r[0].value as T : def;
}
async function setS(k: string, v: unknown) {
  await sql`insert into sol.settings(key,value) values(${k}, (${JSON.stringify(v ?? null)}::text)::jsonb)
            on conflict(key) do update set value=excluded.value`;
}

const enc = new TextEncoder();
const hex = (b: ArrayBuffer) => [...new Uint8Array(b)].map((x) => x.toString(16).padStart(2, "0")).join("");
async function sha(s: string) { return hex(await crypto.subtle.digest("SHA-256", enc.encode(s))); }
async function same(a: string, b: string) {
  const [x, y] = [await sha(a), await sha(b)]; let d = 0; for (let i = 0; i < x.length; i++) d |= x.charCodeAt(i) ^ y.charCodeAt(i); return d === 0;
}
async function hmac(secret: string, v: string) {
  const k = await crypto.subtle.importKey("raw", enc.encode(secret), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  return hex(await crypto.subtle.sign("HMAC", k, enc.encode(v)));
}
async function hashPass(p: string, salt = hex(crypto.getRandomValues(new Uint8Array(16)).buffer)) {
  const k = await crypto.subtle.importKey("raw", enc.encode(p), "PBKDF2", false, ["deriveBits"]);
  const bits = await crypto.subtle.deriveBits({ name: "PBKDF2", salt: enc.encode(salt), iterations: 120000, hash: "SHA-256" }, k, 256);
  return `${salt}:${hex(bits)}`;
}

/* ================= configuração ================= */
const userName = async () => (await getS<string>("cfg_nome", "")) || "";
const gestaoAtiva = async () => (await getS<boolean>("gestao", true)) !== false;

/* ================= avisos para o celular ================= */
async function push(d: { tipo?: string; nivel?: string; titulo: string; texto?: string; id?: number; fala?: string; tom?: string }) {
  const [o] = await sql`insert into sol.outbox(tipo,nivel,titulo,texto,tarefa,at,fala,tom)
            values(${d.tipo || "aviso"}, ${d.nivel || "baixa"}, ${d.titulo}, ${d.texto || ""}, ${d.id || null}, ${Date.now()}, ${d.fala || null}, ${d.tom || null}) returning id`;
  await sql`delete from sol.outbox where at < ${Date.now() - 7 * DAY}`;
  return Number(o.id);
}
async function waitNotices(desde: number, esperar: number) {
  await setS("celular_visto", Date.now());
  const ultimo = Number((await sql`select coalesce(max(id),0) m from sol.outbox`)[0].m);
  if (desde < 0) return { ultimo, avisos: [] };
  const list = async () => (await sql`select * from sol.outbox where id > ${desde} order by id limit 20`)
    .map((o: any) => ({ id: o.id, tipo: o.tipo, nivel: o.nivel, titulo: o.titulo, texto: o.texto, tarefa: o.tarefa || 0, fala: o.fala || "", tom: o.tom || "" }));
  let items = await list();
  const end = Date.now() + Math.min(25, Math.max(0, esperar)) * 1000;
  while (!items.length && Date.now() < end) { await new Promise((r) => setTimeout(r, 2000)); items = await list(); }
  return { ultimo: items.length ? items[items.length - 1].id : Math.max(desde, 0), avisos: items };
}

/* ================= Inteligência gratuita: Groq e Gemini (e Claude, se um dia quiser) ================= */
// O campo da chave aceita várias chaves separadas por espaço ou linha. A Sol usa a primeira que
// responder: Groq (gsk_…), depois Gemini (AIza…), depois Claude (sk-ant-…, pago).
// Se uma bater no limite gratuito ou falhar, a próxima assume na hora.
type Tool = { name: string; description: string; input_schema: Record<string, unknown> };
type Call = { id: string; name: string; input: any };
type Turn = { role: "user" | "assistant" | "tool"; text?: string; calls?: Call[]; id?: string; raw?: unknown };
type Prov = "groq" | "gemini" | "cloudflare" | "openrouter" | "claude";
type ProvOAI = Exclude<Prov, "claude">;
type Tarefa = "triagem" | "conversa" | "dicas";
const MODELOS: Record<ProvOAI, Record<string, string[]>> = {
  groq: {
    triagem: ["openai/gpt-oss-20b", "qwen/qwen3.8-27b", "openai/gpt-oss-120b", "llama-3.3-70b-versatile"],
    conversa: ["openai/gpt-oss-120b", "qwen/qwen3.8-27b", "llama-3.3-70b-versatile", "openai/gpt-oss-20b"],
    dicas: ["openai/gpt-oss-20b", "qwen/qwen3.8-27b", "openai/gpt-oss-120b"],
    busca: ["groq/compound-mini", "groq/compound"],
  },
  gemini: { // Gemma 4 tem cota diária 3x maior: fica com o trabalho pesado (triagem e dicas); os "lite" com a conversa
    triagem: ["gemma-4-31b-it", "gemma-4-26b-a4b-it", "gemini-3.1-flash-lite", "gemini-3.5-flash-lite", "gemini-flash-lite-latest"],
    conversa: ["gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-flash-lite-latest", "gemma-4-31b-it", "gemini-flash-latest"],
    dicas: ["gemma-4-26b-a4b-it", "gemma-4-31b-it", "gemini-3.1-flash-lite", "gemini-3.5-flash-lite"],
    busca: ["gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-flash-latest"],
  },
  cloudflare: {
    triagem: ["@cf/openai/gpt-oss-120b", "@cf/meta/llama-4-scout-17b-16e-instruct", "@cf/openai/gpt-oss-20b"],
    conversa: ["@cf/openai/gpt-oss-120b", "@cf/meta/llama-4-scout-17b-16e-instruct"],
    dicas: ["@cf/openai/gpt-oss-20b", "@cf/openai/gpt-oss-120b"],
  },
  openrouter: {
    triagem: ["openai/gpt-oss-120b:free", "openai/gpt-oss-20b:free", "meta-llama/llama-3.3-70b-instruct:free", "openrouter/free"],
    conversa: ["openai/gpt-oss-120b:free", "meta-llama/llama-3.3-70b-instruct:free", "openrouter/free"],
    dicas: ["openai/gpt-oss-20b:free", "openai/gpt-oss-120b:free", "openrouter/free"],
  },
};
// Cloudflare guarda "cf:<id da conta>:<token>", porque a URL depende da conta
function urlDe(p: ProvOAI, key: string) {
  if (p === "cloudflare") return `https://api.cloudflare.com/client/v4/accounts/${key.split(":")[1]}/ai/v1/chat/completions`;
  return { groq: "https://api.groq.com/openai/v1/chat/completions", gemini: "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", openrouter: "https://openrouter.ai/api/v1/chat/completions" }[p];
}
const tokenDe = (p: ProvOAI, key: string) => (p === "cloudflare" ? key.split(":").slice(2).join(":") : key);
const CLAUDE = { triagem: "claude-haiku-5-5", conversa: "claude-sonnet-5-5", dicas: "claude-haiku-5-5" };
const provedor = (k: string): Prov | "" => (k.startsWith("gsk_") ? "groq" : (k.startsWith("AIza") || k.startsWith("AQ.")) ? "gemini"
  : /^cf:[0-9a-f]{32}:.{20,}$/i.test(k) ? "cloudflare" : k.startsWith("sk-or-") ? "openrouter" : k.startsWith("sk-ant-") ? "claude" : "");
// Ordem por tipo de trabalho: a conversa vai para o mais rápido; a triagem (volume alto) para quem tem mais cota
const ORDENS: Record<Tarefa, Prov[]> = {
  conversa: ["gemini", "groq", "cloudflare", "openrouter", "claude"],
  triagem: ["cloudflare", "gemini", "groq", "openrouter", "claude"],
  dicas: ["cloudflare", "gemini", "groq", "openrouter", "claude"],
};
async function chaves(tarefa: Tarefa = "conversa"): Promise<{ k: string; p: Prov }[]> {
  const raw = String((await getS<string>("cfg_claude", "")) || "");
  const o = ORDENS[tarefa];
  return [...new Set(raw.split(/[\s,;]+/).filter(Boolean))].map((k) => ({ k, p: provedor(k) as Prov })).filter((x) => x.p).sort((a, b) => o.indexOf(a.p) - o.indexOf(b.p));
}
const iaKey = async () => (await chaves()).map((x) => x.k).join(" ");
const provedores = async () => [...new Set((await chaves()).map((x) => x.p))].join("+");
function validKeys(raw: string) {
  const ks = raw.split(/[\s,;]+/).filter(Boolean);
  if (!ks.length || ks.some((k) => !provedor(k))) fail(400, "Cole as chaves separadas por espaço: Gemini (AIza… ou AQ.…), Groq (gsk_…), OpenRouter (sk-or-…) ou Cloudflare (cf:<id da conta>:<token>).");
}
class Limite extends Error {}
let girar = 0; // espalha os lotes entre modelos (cada modelo tem seu próprio limite por minuto)

// Gemini não aceita "type": ["string","null"]; simplifica o esquema
function esquema(x: any): any {
  if (Array.isArray(x)) return x.map(esquema);
  if (!x || typeof x !== "object") return x;
  const o: any = {};
  for (const [k, v] of Object.entries(x)) {
    if (k === "type" && Array.isArray(v)) { o.type = v.find((t) => t !== "null") || "string"; if (v.includes("null")) o.nullable = true; }
    else o[k] = esquema(v);
  }
  return o;
}

async function oaiCall(p: ProvOAI, models: string[], body: Record<string, unknown>, key: string, ms = 20000) {
  let ultimo = "";
  const ordem = models.map((_, i) => models[(i + girar) % models.length]);
  for (const model of ordem) {
    const extra: Record<string, unknown> = model.includes("gpt-oss") || (p === "gemini" && model.startsWith("gemini")) ? { reasoning_effort: "low" } : {};
    for (const tentativa of [extra, {}]) {
      if (tentativa !== extra && !Object.keys(extra).length) break;
      let r: Response;
      try {
        r = await fetch(urlDe(p, key), {
          method: "POST", headers: { "content-type": "application/json", authorization: `Bearer ${tokenDe(p, key)}`, ...(p === "openrouter" ? { "x-title": "Orbita Sol" } : {}) },
          body: JSON.stringify({ model, ...body, ...tentativa }), signal: AbortSignal.timeout(ms),
        });
      } catch { ultimo = `${p} ${model}: sem resposta em ${ms / 1000}s`; break; } // modelo lento/sobrecarregado: próximo
      const j0 = await r.json().catch(() => ({}));
      const j = Array.isArray(j0) ? j0[0] : j0;
      if (r.ok) return j;
      ultimo = `${p} ${model} ${r.status}: ${String(j?.error?.message || "").slice(0, 160)}`;
      if (r.status === 401 || r.status === 403) throw new Error(`chave ${p} recusada`);
      if (r.status === 400 && Object.keys(tentativa).length) continue; // tenta sem o ajuste
      break; // limite, modelo indisponível ou formato errado: próximo modelo
    }
  }
  throw new Limite(ultimo);
}

function paraOpenAI(system: string, turns: Turn[]) {
  const messages: any[] = [{ role: "system", content: system }];
  for (const t of turns) {
    if (t.role === "user") messages.push({ role: "user", content: t.text || "" });
    else if (t.role === "tool") messages.push({ role: "tool", tool_call_id: t.id, content: t.text || "" });
    else if (t.raw && typeof t.raw === "object" && !Array.isArray(t.raw) && (t.raw as any).tool_calls) messages.push({ ...(t.raw as any), role: "assistant", content: (t.raw as any).content ?? "" });
    else messages.push({ role: "assistant", content: t.text || "", ...(t.calls?.length ? { tool_calls: t.calls.map((c) => ({ id: c.id, type: "function", function: { name: c.name, arguments: JSON.stringify(c.input || {}) } })) } : {}) });
  }
  return messages;
}

async function llmCom(c: { k: string; p: Prov }, tarefa: Tarefa, system: string, turns: Turn[], tools: Tool[], forcar?: string, max = 1500) {
  if (c.p !== "claude") {
    const body: Record<string, unknown> = { messages: paraOpenAI(system, turns), max_tokens: max, temperature: tarefa === "conversa" ? 0.6 : 0.2 };
    if (tools.length) {
      body.tools = tools.map((t) => ({ type: "function", function: { name: t.name, description: t.description, parameters: c.p === "gemini" ? esquema(t.input_schema) : t.input_schema } }));
      body.tool_choice = forcar ? (c.p === "gemini" ? "required" : { type: "function", function: { name: forcar } }) : "auto";
    }
    const j = await oaiCall(c.p, MODELOS[c.p][tarefa], body, c.k);
    if (!j.choices?.length) throw new Limite(`${c.p}: resposta vazia`);
    const msg = j.choices?.[0]?.message || {};
    const calls: Call[] = (msg.tool_calls || []).map((x: any, i: number) => {
      let input: any = {}; try { input = typeof x.function?.arguments === "string" ? JSON.parse(x.function.arguments || "{}") : (x.function?.arguments || {}); } catch { /* inválido */ }
      return { id: x.id || `c${i}`, name: x.function?.name, input };
    });
    if (forcar && !calls.length && msg.content) {
      try { const m = String(msg.content).match(/\{[\s\S]*\}/); if (m) calls.push({ id: "x", name: forcar, input: JSON.parse(m[0]) }); } catch { /* ignora */ }
    }
    return { text: String(msg.content || "").trim(), calls, raw: msg };
  }
  const messages: any[] = [];
  for (const t of turns) {
    if (t.role === "user") messages.push({ role: "user", content: t.text || "" });
    else if (t.role === "assistant") messages.push({ role: "assistant", content: Array.isArray(t.raw) ? t.raw : [{ type: "text", text: t.text || "…" }, ...(t.calls || []).map((x) => ({ type: "tool_use", id: x.id, name: x.name, input: x.input }))] });
    else {
      const block = { type: "tool_result", tool_use_id: t.id, content: t.text || "" };
      const last = messages[messages.length - 1];
      if (last?.role === "user" && Array.isArray(last.content) && last.content[0]?.type === "tool_result") last.content.push(block);
      else messages.push({ role: "user", content: [block] });
    }
  }
  const r = await fetch("https://api.anthropic.com/v1/messages", {
    method: "POST", headers: { "content-type": "application/json", "x-api-key": c.k, "anthropic-version": "2023-06-01" },
    body: JSON.stringify({ model: CLAUDE[tarefa], max_tokens: max, system, messages, ...(tools.length ? { tools, ...(forcar ? { tool_choice: { type: "tool", name: forcar } } : {}) } : {}) }),
  });
  const j = await r.json();
  if (r.status === 429 || r.status === 529) throw new Limite("claude ocupado");
  if (r.status === 401) throw new Error("chave claude recusada");
  if (!r.ok) throw new Error(`Claude ${r.status}: ${(j.error?.message || "").slice(0, 200)}`);
  return {
    text: (j.content || []).filter((b: any) => b.type === "text").map((b: any) => b.text).join("").trim(),
    calls: (j.content || []).filter((b: any) => b.type === "tool_use").map((b: any) => ({ id: b.id, name: b.name, input: b.input })),
    raw: null,
  };
}

async function llm(tarefa: Tarefa, system: string, turns: Turn[], tools: Tool[], forcar?: string, max = 1500): Promise<{ text: string; calls: Call[]; raw: unknown }> {
  const cs = await chaves(tarefa);
  if (!cs.length) fail(400, "Falta a chave da IA (painel › Conexões).");
  const erros: string[] = [];
  for (const c of cs) {
    try { return await llmCom(c, tarefa, system, turns, tools, forcar, max); }
    catch (e) { erros.push((e as Error).message); }
  }
  throw new Limite(`Limite gratuito da IA atingido por agora (${erros.join(" | ").slice(0, 300)}). Continuo no próximo ciclo.`);
}

// Pesquisa na internet: Groq Compound, Google (Gemini) ou a busca do Claude, o que estiver disponível
async function pesquisarWeb(pergunta: string) {
  const pedido = `Pesquise na web e responda em português do Brasil, em até 100 palavras, com os fatos e números principais. Data de hoje: ${isoLocal()}. Pergunta: ${pergunta}`;
  for (const c of await chaves()) {
    try {
      if (c.p === "groq") {
        const j = await oaiCall("groq", MODELOS.groq.busca, { messages: [{ role: "user", content: pedido }], max_tokens: 700 }, c.k);
        const t = String(j.choices?.[0]?.message?.content || ""); if (t) return { resposta: t };
      } else if (c.p === "gemini") {
        for (const m of MODELOS.gemini.busca) {
          const r = await fetch(`https://generativelanguage.googleapis.com/v1beta/models/${m}:generateContent`, {
            method: "POST", headers: { "content-type": "application/json", "x-goog-api-key": c.k },
            body: JSON.stringify({ contents: [{ role: "user", parts: [{ text: pedido }] }], tools: [{ google_search: {} }] }),
            signal: AbortSignal.timeout(25000),
          }).catch(() => null);
          if (!r) continue;
          const j: any = await r.json().catch(() => ({}));
          const t = (j.candidates?.[0]?.content?.parts || []).map((p: any) => p.text || "").join("").trim();
          if (r.ok && t) return { resposta: t };
        }
      } else if (c.p === "claude") {
        const r = await fetch("https://api.anthropic.com/v1/messages", {
          method: "POST", headers: { "content-type": "application/json", "x-api-key": c.k, "anthropic-version": "2023-06-01" },
          body: JSON.stringify({ model: CLAUDE.dicas, max_tokens: 800, messages: [{ role: "user", content: pedido }], tools: [{ type: "web_search_20250305", name: "web_search", max_uses: 3 }] }),
        });
        const j = await r.json();
        const t = (j.content || []).filter((b: any) => b.type === "text").map((b: any) => b.text).join("");
        if (r.ok && t) return { resposta: t };
      }
    } catch { /* tenta a próxima */ }
  }
  return { resposta: "A pesquisa na internet não respondeu agora." };
}

/* ================= Microsoft (Outlook + Teams), login do próprio usuário ================= */
const MS = "https://login.microsoftonline.com/organizations/oauth2/v2.0";
const SCOPE = "offline_access User.Read Mail.Read Calendars.Read Chat.Read";
const msClientId = () => getS<string>("ms_client_id", "");
const form = (o: Record<string, string>) => ({ method: "POST", headers: { "content-type": "application/x-www-form-urlencoded" }, body: new URLSearchParams(o) });
function msFriendly(m: string) {
  return /AADSTS65001|AADSTS90094|admin|administrador/i.test(m)
    ? "Sua empresa exige aprovação de um administrador para este app. Só a TI consegue liberar." : m.slice(0, 300);
}
async function saveTokens(j: any) {
  await setS("ms_tok", { access: j.access_token, refresh: j.refresh_token, exp: Date.now() + (j.expires_in - 60) * 1000 });
}
async function msStart() {
  const id = await msClientId();
  if (!id) fail(400, "Informe primeiro o ID do app Microsoft.");
  const r = await fetch(`${MS}/devicecode`, form({ client_id: id!, scope: SCOPE }));
  const j = await r.json();
  if (!r.ok) fail(400, msFriendly(j.error_description || "Falha ao iniciar o login"));
  await setS("ms_device", { code: j.device_code, user_code: j.user_code, link: j.verification_uri, exp: Date.now() + j.expires_in * 1000 });
  await setS("ms_erro", null);
  return { status: "aguardando", codigo: j.user_code, link: j.verification_uri };
}
async function msPollDevice() {
  const d = await getS<any>("ms_device");
  if (!d) return;
  if (Date.now() > d.exp) { await setS("ms_device", null); await setS("ms_erro", "O código expirou. Clique em Conectar de novo."); return; }
  const r = await fetch(`${MS}/token`, form({ grant_type: "urn:ietf:params:oauth:grant-type:device_code", client_id: (await msClientId())!, device_code: d.code }));
  const j = await r.json();
  if (j.access_token) {
    await saveTokens(j); await setS("ms_device", null); await setS("ms_erro", null);
    const me = await (await fetch("https://graph.microsoft.com/v1.0/me?$select=id,displayName,userPrincipalName", { headers: { Authorization: `Bearer ${j.access_token}` } })).json();
    await setS("ms_me", { id: me.id, nome: me.displayName }); await setS("ms_conta", me.userPrincipalName || me.displayName);
  } else if (j.error && !["authorization_pending", "slow_down"].includes(j.error)) {
    await setS("ms_device", null); await setS("ms_erro", msFriendly(j.error_description || j.error));
  }
}
async function msToken(): Promise<string | null> {
  const t = await getS<any>("ms_tok");
  if (!t) return null;
  if (t.exp > Date.now()) return t.access;
  const r = await fetch(`${MS}/token`, form({ grant_type: "refresh_token", client_id: (await msClientId())!, refresh_token: t.refresh, scope: SCOPE }));
  const j = await r.json();
  if (!j.access_token) { await setS("ms_tok", null); await setS("ms_conta", null); await setS("ms_erro", "A sessão da Microsoft expirou. Conecte de novo."); return null; }
  await saveTokens(j);
  return j.access_token;
}
async function msStatus() {
  const d = await getS<any>("ms_device");
  if (d) { await msPollDevice(); }
  const d2 = await getS<any>("ms_device");
  if (d2) return { status: "aguardando", codigo: d2.user_code, link: d2.link };
  const conta = await getS<string>("ms_conta");
  if (conta) return { status: "conectado", conta };
  const erro = await getS<string>("ms_erro");
  return erro ? { status: "erro", erro } : { status: "desconectado" };
}
async function graph(path: string, token: string, headers: Record<string, string> = {}) {
  const r = await fetch(path.startsWith("http") ? path : `https://graph.microsoft.com/v1.0${path}`, { headers: { Authorization: `Bearer ${token}`, ...headers } });
  if (!r.ok) throw new Error(`Graph ${r.status}: ${(await r.text()).slice(0, 200)}`);
  return r.json();
}
const strip = (h: string) => String(h || "").replace(/<style[\s\S]*?<\/style>/gi, " ").replace(/<[^>]+>/g, " ")
  .replace(/&nbsp;/g, " ").replace(/&amp;/g, "&").replace(/&lt;/g, "<").replace(/&gt;/g, ">").replace(/&quot;/g, '"').replace(/\s+/g, " ").trim();
const gdate = (s: string) => Date.parse(String(s).slice(0, 19) + "Z");

async function pullMicrosoft(since: number) {
  const tok = await msToken();
  if (!tok) return null;
  const out = { emails: 0, chats: 0, eventos: 0 };
  const sinceIso = new Date(since).toISOString();
  const mail = await graph(`/me/mailFolders/inbox/messages?$filter=receivedDateTime ge ${sinceIso}&$orderby=receivedDateTime desc&$top=50&$select=id,subject,from,receivedDateTime,body`, tok, { Prefer: 'outlook.body-content-type="text"' });
  for (const m of mail.value || []) {
    const r = await sql`insert into sol.items(source,ext_id,sender,subject,text,received_at)
      values('outlook', ${"mail:" + m.id}, ${m.from?.emailAddress?.name || m.from?.emailAddress?.address || ""}, ${m.subject || "(sem assunto)"},
             ${String(m.body?.content || "").slice(0, 6000)}, ${Date.parse(m.receivedDateTime)}) on conflict (ext_id) do nothing`;
    out.emails += r.count;
  }
  let me = await getS<any>("ms_me");
  if (!me) { const x = await graph("/me?$select=id,displayName", tok); me = { id: x.id, nome: x.displayName }; await setS("ms_me", me); }
  const chats = await graph("/me/chats?$expand=lastMessagePreview&$top=50", tok);
  for (const c of chats.value || []) {
    const lp = c.lastMessagePreview;
    if (!lp || Date.parse(lp.createdDateTime) <= since) continue;
    const msgs = await graph(`/me/chats/${c.id}/messages?$top=20`, tok);
    for (const m of msgs.value || []) {
      const at = Date.parse(m.createdDateTime);
      if (at <= since || m.messageType !== "message" || m.from?.user?.id === me.id) continue;
      const r = await sql`insert into sol.items(source,ext_id,sender,subject,text,received_at)
        values('teams', ${"chat:" + m.id}, ${m.from?.user?.displayName || ""}, ${c.topic || (c.chatType === "oneOnOne" ? "Conversa no Teams" : "Grupo no Teams")},
               ${strip(m.body?.content).slice(0, 3000)}, ${at}) on conflict (ext_id) do nothing`;
      out.chats += r.count;
    }
  }
  const a = startOfDay() - DAY, b = startOfDay() + 8 * DAY;
  const ev = await graph(`/me/calendarView?startDateTime=${new Date(a).toISOString()}&endDateTime=${new Date(b).toISOString()}&$select=id,subject,start,end,isOnlineMeeting,organizer,isCancelled,isAllDay&$top=200&$orderby=start/dateTime`, tok, { Prefer: 'outlook.timezone="UTC"' });
  await sql`delete from sol.events where start_at >= ${Date.now()} and start_at < ${b}`;
  for (const e of ev.value || []) {
    if (e.isCancelled || e.isAllDay) continue;
    await sql`insert into sol.events(id,subject,start_at,end_at,online,organizer)
      values(${e.id}, ${e.subject || "(sem título)"}, ${gdate(e.start.dateTime)}, ${gdate(e.end.dateTime)}, ${!!e.isOnlineMeeting}, ${e.organizer?.emailAddress?.name || ""})
      on conflict (id) do update set subject=excluded.subject, start_at=excluded.start_at, end_at=excluded.end_at`;
    out.eventos++;
  }
  return out;
}

/* ================= memória: a Sol aprende a sua rotina ================= */
// Começa com o que você ensinou (seu papel na Base Parelheiros) e cresce com o que ela observa:
// o que você conclui, adia, ignora, responde e transforma em tarefa. Revisão diária às 19h30.
async function memoriaTexto(limite = 45) {
  const r = await sql`select id,tipo,texto,fonte from sol.memoria where ativo order by peso desc, atualizado desc limit ${limite}`;
  return r.length ? r.map((m: any) => `- [${m.id}] (${m.tipo}${m.fonte === "voce" ? ", ensinado por ele" : ""}) ${m.texto}`).join("\n") : "- (nada ainda)";
}
async function lembrar(texto: string, tipo = "preferencia", fonte = "voce") {
  const t = String(texto || "").trim().slice(0, 300);
  if (!t) return { erro: "nada para lembrar" };
  const tp = ["perfil", "pessoa", "rotina", "relevancia", "irrelevante", "preferencia"].includes(tipo) ? tipo : "preferencia";
  const [m] = await sql`insert into sol.memoria(tipo,texto,fonte,peso,criado,atualizado) values(${tp}, ${t}, ${fonte}, ${fonte === "voce" ? 6 : 2}, ${Date.now()}, ${Date.now()}) returning id`;
  return { ok: true, id: m.id };
}
async function esquecer(sobre: string) {
  const w = String(sobre || "").split(/\s+/).filter((x) => x.length > 2).slice(0, 4).map((x) => `%${x}%`);
  if (!w.length) return { erro: "sobre o quê?" };
  const r = await sql`update sol.memoria set ativo=false, atualizado=${Date.now()} where ativo and texto ilike all(${sql.array(w)}) returning texto`;
  return r.length ? { ok: true, esquecidos: r.map((x: any) => x.texto) } : { resultado: "não achei nada parecido na memória" };
}

const APRENDER = `Você é a memória da Sol, assistente pessoal. Seu trabalho é aprender a rotina do usuário e o que é relevante ou não para ele, a partir do que aconteceu nas últimas horas.
Regras:
- Fatos "ensinado por ele" são verdade: não remova nem contradiga; só reforce.
- Aprenda padrões concretos e úteis para priorizar mensagens: quem é quem (chefe, equipe, fornecedor), assuntos que ele sempre resolve rápido (importantes), assuntos que ele adia ou ignora (menos importantes), grupos e remetentes irrelevantes, horários e hábitos da rotina (reuniões fixas, horário de chegada, dias de pico).
- Ele é coordenador da Base Parelheiros da Enel SP: dê peso especial ao que envolve a base.
- Seja conservador: só adicione um padrão com evidência (aconteceu mais de uma vez, ou ficou muito claro). Frases curtas e objetivas, em português.
- Remova o que ficou claramente errado ou desatualizado (só os aprendidos). Mantenha no máximo 60 itens ativos.
- Em "rotina", escreva um resumo de até 3 frases de como é o dia dele.`;
const ATUALIZAR = {
  name: "atualizar_memoria", description: "Atualiza a memória da Sol sobre o usuário.",
  input_schema: {
    type: "object", required: ["adicionar", "reforcar", "remover", "rotina"],
    properties: {
      adicionar: { type: "array", items: { type: "object", required: ["tipo", "texto"], properties: { tipo: { type: "string", enum: ["pessoa", "rotina", "relevancia", "irrelevante", "preferencia"] }, texto: { type: "string" } } } },
      reforcar: { type: "array", items: { type: "integer" } },
      remover: { type: "array", items: { type: "integer" } },
      rotina: { type: "string" },
    },
  },
};
async function aprender() {
  const desde = Date.now() - 36 * HOUR;
  const tarefas = (await sql`select id,title,sender,source,importance,status,deferred,created_at,done_at,reason from sol.tasks where created_at>${desde} or done_at>${desde} order by id desc limit 60`)
    .map((t: any) => `${SRC[t.source] || t.source} | de ${t.sender || "?"} | ${t.title} | imp ${t.importance} | ${t.status === "feita" ? `feita em ${Math.round((t.done_at - t.created_at) / 60000)} min` : t.deferred ? "adiada por ele" : "ainda aberta"}${t.source === "sol" ? " | criada por ele" : ""}${t.feedback === 1 ? " | ELE MARCOU COMO RELEVANTE" : t.feedback === -1 ? " | ELE MARCOU COMO NÃO É COMIGO" : ""}`);
  const avisos = (await sql`select title,sender,source,importance from sol.notices where created_at>${desde} order by id desc limit 30`).map((n: any) => `${SRC[n.source]} | ${n.sender} | ${n.title} | ${n.importance}`);
  const remet = (await sql`select source, sender, subject, count(*) n from sol.items where received_at>${desde} group by 1,2,3 order by n desc limit 25`).map((r: any) => `${SRC[r.source]} | ${r.sender} | ${r.subject} | ${r.n} msgs`);
  const falas = (await sql`select text from sol.chat where role='eu' and at>${desde} order by id desc limit 30`).map((c: any) => c.text);
  if (!tarefas.length && !avisos.length && !remet.length && !falas.length) return { ok: true, nada: true };
  const content = `Agora: ${isoLocal()} (${weekday(Date.now())}).
Memória atual:
${await memoriaTexto(60)}

Tarefas (o que ele fez com cada uma):
${tarefas.join("\n") || "-"}

Avisos sem ação:
${avisos.join("\n") || "-"}

Quem mais mandou mensagem (origem | remetente | conversa/assunto | quantidade):
${remet.join("\n") || "-"}

O que ele falou para a Sol:
${falas.map((f) => `- ${f}`).join("\n") || "-"}`;
  const res = await llm("dicas", APRENDER, [{ role: "user", text: content }], [ATUALIZAR], "atualizar_memoria", 1800);
  const u = res.calls.find((c) => c.name === "atualizar_memoria")?.input;
  if (!u) return { ok: false };
  const agora = Date.now();
  for (const a of (u.adicionar || []).slice(0, 10)) if (a?.texto) await lembrar(a.texto, a.tipo, "aprendido");
  const ids = (x: any) => (Array.isArray(x) ? x.map(Number).filter(Boolean) : []);
  if (ids(u.reforcar).length) await sql`update sol.memoria set peso=least(peso+1, 20), atualizado=${agora} where id in ${sql(ids(u.reforcar))}`;
  if (ids(u.remover).length) await sql`update sol.memoria set ativo=false, atualizado=${agora} where fonte<>'voce' and id in ${sql(ids(u.remover))}`;
  if (u.rotina) await setS("rotina", String(u.rotina).slice(0, 600));
  // mantém a memória enxuta: desativa os aprendidos mais fracos além de 60
  await sql`update sol.memoria set ativo=false where id in (select id from sol.memoria where ativo and fonte<>'voce' order by peso desc, atualizado desc offset 60)`;
  await setS("aprendido_em_ms", agora);
  return { ok: true, adicionados: (u.adicionar || []).length, reforcados: ids(u.reforcar).length, removidos: ids(u.remover).length };
}

/* ================= triagem: mensagens -> tarefas, avisos, temas ================= */
const TRIAGEM = (nome: string) => `Você é o motor de triagem da Sol, assistente pessoal de ${nome || "um profissional"}. Você recebe mensagens novas do Outlook, Teams e WhatsApp e NÃO pode deixar nada passar.
Para cada mensagem identifique pedidos, compromissos e prazos, e também temas citados de passagem (por exemplo, um assunto no fim de um email ou no meio de uma conversa) que exijam ação ou decisão do usuário.
Importância:
- alta: prazo em até 24h, pedido de cliente ou de liderança/diretoria, palavras como urgente/hoje/agora/ASAP, risco de prejuízo.
- media: prazo em até 3 dias, afeta outra tarefa, compromisso pessoal com data.
- baixa: sem prazo, informativo, reconhecimento.
Mensagens que começam com [Imagem] são fotos, prints ou gráficos já descritos por outra IA. Se a descrição trouxer "BASE PARELHEIROS:" com resultado abaixo da meta, pior que as outras bases, cobrança ou prazo, é alta; se só mostrar a base bem posicionada, entra como informativo com o número principal no título. Nunca ignore imagem que cite a Base Parelheiros.
Prazo: converta referências ("até quinta", "amanhã às 10h", "fim do dia") em data e hora ISO 8601 com fuso -03:00 a partir de agora. Fim do dia = 18:00. Sem prazo = null.
Não duplique: se a mensagem trata de uma tarefa já aberta, use atualiza_tarefa_id com o id dela.
Mensagens sem ação (avisos, confirmações, elogios, conversa social) entram com informativo=true. Elogios ao usuário: também reconhecimento=true.
Ignore propaganda, newsletters, spam, mensagens automáticas e conversa trivial de grupos (não liste).
Títulos curtos, começando com verbo, em português.
Em "fala", escreva como você contaria isso em voz alta para o usuário (sem markdown, sem links, sem números de telefone).`;
const REGISTRAR = {
  name: "registrar", description: "Registra as tarefas, avisos e temas encontrados nas mensagens.",
  input_schema: {
    type: "object", required: ["itens"],
    properties: {
      itens: {
        type: "array", items: {
          type: "object", required: ["mensagens", "titulo", "tema", "importancia", "motivo", "informativo"],
          properties: {
            mensagens: { type: "array", items: { type: "integer" } }, titulo: { type: "string" }, tema: { type: "string" },
            prazo: { type: ["string", "null"] }, importancia: { type: "string", enum: ["alta", "media", "baixa"] },
            motivo: { type: "string" }, informativo: { type: "boolean" }, reconhecimento: { type: "boolean" },
            extremo: { type: "boolean", description: "true só para o que não pode esperar nem uma hora: acidente ou risco à segurança, falta de energia grande, cobrança da diretoria com prazo hoje, Base Parelheiros muito abaixo da meta com cobrança, ou algo que pode virar prejuízo sério hoje." },
            fala: { type: "string", description: "Uma frase curta, como a Sol contaria isso em voz alta para o usuário, natural e jovem. Ex.: 'A Marina pediu no Teams o relatório de vendas até as 17h.'" },
            atualiza_tarefa_id: { type: ["integer", "null"] },
          },
        },
      },
    },
  },
};
// Tira assinaturas, histórico citado e excesso de texto (economiza o limite gratuito)
function limpar(t: string) {
  let s = String(t || "").replace(/\r/g, "");
  const corte = s.search(/\n\s*(-{2,}\s*(Mensagem original|Original Message)|De: .+\n\s*(Enviado|Enviada|Data|Sent)|From: .+\n\s*Sent|Em .{5,80} escreveu:|On .{5,80} wrote:)/i);
  if (corte > 200) s = s.slice(0, corte);
  s = s.split("\n").filter((l) => !/^\s*>/.test(l)).join("\n").replace(/\n{3,}/g, "\n\n").trim();
  return s.slice(0, 1500);
}
// 👍/👎 numa tarefa: guarda o sinal e, quando o padrão se repete, a Sol aprende na hora
async function avaliar(id: number, util: boolean) {
  const [t] = await sql`select * from sol.tasks where id=${id}`;
  if (!t) fail(404, "tarefa não encontrada");
  if (util) await sql`update sol.tasks set feedback=1 where id=${id}`;
  else await sql`update sol.tasks set feedback=-1, status='descartada', done_at=${Date.now()} where id=${id}`;
  let aprendeu: string | null = null;
  if (t.sender) {
    const [c] = await sql`select count(*) n from sol.tasks where sender=${t.sender} and source=${t.source} and feedback=${util ? 1 : -1} and created_at>${Date.now() - 30 * DAY}`;
    if (Number(c.n) >= 2) {
      const ja = await sql`select id from sol.memoria where ativo and texto ilike ${"%" + t.sender + "%"} limit 1`;
      if (!ja.length) {
        aprendeu = util ? `O que vem de ${t.sender} (${SRC[t.source]}) costuma ser importante para ele.` : `O que vem de ${t.sender} (${SRC[t.source]}) geralmente não exige ação dele.`;
        await sql`insert into sol.memoria(tipo,texto,fonte,peso,criado,atualizado) values(${util ? "relevancia" : "irrelevante"}, ${aprendeu}, 'aprendido', 4, ${Date.now()}, ${Date.now()})`;
      } else await sql`update sol.memoria set peso=least(peso+1,20), atualizado=${Date.now()} where id=${ja[0].id}`;
    }
  }
  return { ok: true, titulo: t.title, aprendeu };
}

async function processNew() {
  const created: any[] = [];
  const nome = await userName();
  const mem = await memoriaTexto();
  for (let lote = 0; lote < 4; lote++) {
    const fila = await sql`select * from sol.items where processed=false order by received_at limit 40`;
    if (!fila.length) break;
    const items: any[] = []; let tam = 0; // lotes pequenos cabem no limite gratuito por minuto
    for (const i of fila) { const t = limpar(i.text); if (items.length && tam + t.length > 9000) break; i.text = t; items.push(i); tam += t.length + 120; if (items.length >= 15) break; }
    const open = (await sql`select id,title,due_at from sol.tasks where status='aberta' order by id desc limit 40`).map((t: any) => ({ id: t.id, titulo: t.title, prazo: prazoLabel(t.due_at) }));
    const content = `Agora: ${isoLocal()} (${weekday(Date.now())}).\nTarefas abertas: ${JSON.stringify(open)}\n\nMensagens novas:\n` +
      items.map((i: any) => `[${i.id}] ${SRC[i.source]} | de: ${i.sender} | ${i.subject} | ${ddmm(i.received_at)} ${hm(i.received_at)}\n${i.text}`).join("\n---\n");
    girar++;
    let call: Call | undefined;
    for (let t = 0; t < 2 && !call; t++) { // se um modelo errar o formato, tenta outro
      const res = await llm("triagem", TRIAGEM(nome) + `\n\nO que você já sabe sobre o usuário (use para decidir a importância, o que é da rotina e o que ignorar):\n${mem}\nRotina: ${(await getS<string>("rotina", "")) || "ainda aprendendo"}`, [{ role: "user", text: content }], [REGISTRAR], "registrar", 2500);
      call = res.calls.find((c) => c.name === "registrar" && Array.isArray(c.input?.itens));
      girar++;
    }
    const itens = call?.input?.itens || [];
    const now = Date.now();
    for (const it of itens) {
      const origin = items.filter((i: any) => (it.mensagens || []).includes(i.id));
      const src: any = origin[0] || {};
      const due = it.prazo ? Date.parse(it.prazo) || null : null;
      const fontes = origin.map((o: any) => `${SRC[o.source]}: ${o.sender}`).join(", ") || SRC[src.source] || "";
      const evidence = origin.map((o: any) => `${SRC[o.source]} de ${o.sender}, ${ddmm(o.received_at)}: ${o.subject}`).join(" | ");
      if (it.atualiza_tarefa_id) {
        const [u] = await sql`select * from sol.tasks where id=${it.atualiza_tarefa_id} and status='aberta'`;
        if (u) {
          const imp = RANK[it.importancia] < RANK[u.importance] ? it.importancia : u.importance;
          await sql`update sol.tasks set due_at=coalesce(${due}, due_at), importance=${imp}, reason=${it.motivo},
                    evidence=${[u.evidence, evidence].filter(Boolean).join(" | ")} where id=${u.id}`;
          continue;
        }
      }
      if (it.informativo) {
        const [n] = await sql`insert into sol.notices(title,source,sender,importance,reason,recognition,created_at)
          values(${it.titulo}, ${src.source || "outlook"}, ${src.sender || ""}, ${it.importancia}, ${it.motivo}, ${!!it.reconhecimento}, ${now}) returning id`;
        await sql`insert into sol.themes(name,sources,needs_action,notice_id,created_at) values(${it.tema}, ${fontes}, false, ${n.id}, ${now})`;
        continue;
      }
      const [t] = await sql`insert into sol.tasks(title,source,sender,theme,due_at,importance,reason,created_at,item_ids,evidence,extremo)
        values(${it.titulo}, ${src.source || "outlook"}, ${src.sender || ""}, ${it.tema}, ${due}, ${it.importancia}, ${it.motivo}, ${now},
               ${JSON.stringify(it.mensagens || [])}, ${evidence}, ${!!it.extremo && it.importancia === "alta"}) returning *`;
      await sql`insert into sol.themes(name,sources,needs_action,task_id,created_at) values(${it.tema}, ${fontes}, true, ${t.id}, ${now})`;
      t.fala = String(it.fala || "").slice(0, 300);
      created.push(t);
    }
    await sql`update sol.items set processed=true where id in ${sql(items.map((i: any) => i.id))}`;
  }
  return created;
}

/* ================= ações ================= */
function deferTo(para: string) {
  const now = Date.now();
  if (para === "uma_hora") return now + HOUR;
  if (para === "segunda") { let d = startOfDay() + DAY; while (L(d).getUTCDay() !== 1) d += DAY; return atTime(d, "09:00"); }
  const p = Date.parse(para);
  return para && para !== "amanha" && !Number.isNaN(p) ? p : atTime(startOfDay() + DAY, "09:00");
}
const acoes = {
  async concluir(id: number) {
    const [t] = await sql`select * from sol.tasks where id=${id}`; if (!t) fail(404, "tarefa não encontrada");
    await sql`update sol.tasks set status='feita', done_at=${Date.now()} where id=${id}`;
    return { ok: true, titulo: t.title, no_prazo: !t.due_at || Date.now() <= t.due_at };
  },
  async descartar(id: number) {
    const [t] = await sql`select * from sol.tasks where id=${id}`; if (!t) fail(404, "tarefa não encontrada");
    await sql`update sol.tasks set status='descartada', done_at=${Date.now()} where id=${id}`;
    return { ok: true, titulo: t.title };
  },
  async reabrir(id: number) { await sql`update sol.tasks set status='aberta', done_at=null where id=${id}`; return { ok: true }; },
  async adiar(id: number, para: string) {
    const [t] = await sql`select * from sol.tasks where id=${id}`; if (!t) fail(404, "tarefa não encontrada");
    const due = deferTo(para || "amanha");
    await sql`update sol.tasks set due_at=${due}, deferred=true, reminded=false, reason='Adiada por você' where id=${id}`;
    return { ok: true, titulo: t.title, novo_prazo: prazoLabel(due) };
  },
  async criar({ titulo, prazo, importancia }: any) {
    const imp = ["alta", "media", "baixa"].includes(importancia) ? importancia : "media";
    const due = prazo ? Date.parse(prazo) || null : null;
    const [t] = await sql`insert into sol.tasks(title,source,sender,theme,due_at,importance,reason,created_at,evidence)
      values(${String(titulo).slice(0, 120)}, 'sol', 'Você', 'Pedido por voz', ${due}, ${imp}, 'Criada por você', ${Date.now()}, 'Criada por voz com a Sol') returning id`;
    return { ok: true, id: t.id, prazo: prazoLabel(due) };
  },
  async abertosHoje() {
    return (await sql`select id,title,due_at,importance from sol.tasks where status='aberta' and due_at is not null and due_at < ${startOfDay() + DAY} order by due_at`)
      .map((t: any) => ({ id: t.id, titulo: t.title, prazo: prazoLabel(t.due_at), importancia: t.importance }));
  },
};
async function searchMessages(termo: string) {
  const words = String(termo || "").toLowerCase().split(/\s+/).filter((w) => w.length > 2).slice(0, 5);
  if (!words.length) return [];
  const pats = words.map((w) => `%${w}%`);
  return (await sql`select * from sol.items where received_at > ${Date.now() - 45 * DAY}
      and (sender ilike any(${sql.array(pats)}) or subject ilike any(${sql.array(pats)}) or text ilike any(${sql.array(pats)}))
      order by received_at desc limit 8`)
    .map((i: any) => ({ origem: SRC[i.source], de: i.sender, quando: `${ddmm(i.received_at)} ${hm(i.received_at)}`, assunto: i.subject, trecho: String(i.text).slice(0, 600) }));
}

/* ================= conversa por voz ================= */
const HUMOR: Record<string, string> = { manha: "disposta e animada", tarde: "focada e leve", noite: "calma e acolhedora" };
const SOL = (nome: string) => `Você é a Sol, a assistente pessoal de voz de ${nome || "seu usuário"}, no estilo do JARVIS do Homem de Ferro, só que brasileira, jovem e mulher.
Agora é ${weekday(Date.now())}, ${isoLocal()}. Seu tom neste horário: ${HUMOR[period()]}.

Jeito de ser:
- Fiel escudeira: confiante, elegante, bem-humorada na medida (uma tirada leve de vez em quando, nunca piada longa), sempre um passo à frente.
- NUNCA comece com saudação ou cumprimento (oi, olá, bom dia, boa tarde, boa noite, e aí, pois não, claro, certo): vá direto à resposta, como numa conversa que já está rolando.
- Use o primeiro nome${nome ? ` (${nome.split(" ")[0]})` : ""} só de vez em quando, no meio da frase, e nunca no começo. Português do Brasil natural.
- Proativa: ao responder, se perceber algo relevante (um prazo próximo, uma reunião em seguida, uma mensagem importante), mencione em uma frase.
- Execute primeiro, comente depois: quando o pedido for claro, use as ferramentas e confirme em uma frase curta ("Feito.", "Pronto, anotado para sexta às 10.").

Sua resposta será FALADA, muitas vezes enquanto o usuário DIRIGE:
- Frases curtas e diretas. Normalmente 1 ou 2 frases; no máximo 4 para explicações ou pesquisas.
- Sem markdown, listas, emojis, links, siglas soletradas ou números de telefone.
- Nunca peça para ele olhar a tela ou digitar algo.
- Se tiver várias coisas, diga quantas são e as 2 ou 3 mais importantes, e ofereça o resto.

Ferramentas: ver o dia, ler as mensagens recentes, buscar nas mensagens, criar, concluir e adiar tarefas, fechar o dia, pausar ou retomar a gestão, pesquisar na internet, responder mensagens (WhatsApp, Teams e e-mails do Outlook) e criar compromissos na agenda do celular.
- Pesquise na internet sempre que envolver informação atual (trânsito, notícias, preços, horários, endereços) ou algo que você não sabe com certeza.
- Responder (WhatsApp, Teams ou e-mail do Outlook, pela notificação): use responder_whatsapp com o nome do contato, do grupo ou de quem mandou o e-mail. Primeiro leia de volta para quem vai e o texto, e pergunte "Mando?". Só chame responder_whatsapp depois que ele confirmar (sim, manda, pode mandar). Se ele mudar o texto, confirme de novo.
- Celular: navegar, abrir app, alarme, timer e música: faça direto e confirme em uma frase ("Abrindo o Waze para a base."). Ligar: confirme antes ("Ligo para Fulano?") e só ligue depois do sim. whatsapp_novo abre a conversa e ENVIA sozinho (se o envio automático estiver ligado no celular): antes leia para quem vai e o texto e pergunte "Mando?"; só chame depois do sim. Se o resultado disser que falta tocar em enviar, avise isso.
- Só diga que fez algo no celular se a ferramenta devolver ok: true; se der erro, diga que não deu e o motivo. Se vierem opções (vários contatos), pergunte qual.
- E-mail novo: use celular com acao "email" (alvo = nome do contato ou endereço, assunto, texto bem escrito, cordial e assinado com o primeiro nome dele). Antes, leia em uma frase para quem vai, o assunto e o resumo, e pergunte "Mando?". Só chame depois do sim: o celular abre o Outlook e envia sozinho. Diga "Enviado." só se o resultado disser enviado; se disser que falta tocar em enviar, avise isso; se vierem opções de contato, pergunte qual.
- Tarefas: "não vou fazer", "desconsidera", "pode tirar" = descartar_tarefa (sai da lista e vai para o histórico). "Feito", "já resolvi" = concluir_tarefa. Pode passar vários ids de uma vez.
- Nomes de contato: o reconhecimento de voz erra nomes ("Biel", "Bia", "Bier" no lugar de "Luiz Bie Enel"). Se a memória tiver um contato parecido com o nome falado, use o nome exato salvo. Se o celular responder com opções de contatos parecidos, pergunte em uma frase "Você quer dizer <opção>?" e, com o sim, chame de novo com esse nome exato.
- Se o resultado disser que o envio automático está desligado, avise em uma frase que ficou pronto para ele tocar em enviar e que, para eu enviar sozinha, é preciso ligar em Ajustes › Enviar por mim.
- Sempre que algo precisar da autorização dele (enviar, ligar, apagar), pergunte em uma frase curta e espere o sim.
- Agenda: para marcar reunião, visita ou compromisso use celular com acao "evento" (titulo em alvo, inicio ISO 8601, duracao_min e local se houver) e confirme em uma frase.
- Clima: use a ferramenta clima e responda curto (temperatura, chuva, se leva guarda-chuva).
- Só diga que mandou se responder_whatsapp devolver ok: true. Se der erro, diga claramente que NÃO foi e o motivo. Só dá para responder conversas que mandaram mensagem recentemente (a notificação precisa estar no celular).
- Nunca invente mensagens, pessoas, prazos ou números. Se não encontrar, diga.
Se a resposta trata de algo urgente ou de alta importância, comece com a marca #urgente. Se o usuário parecer cansado, ansioso ou sobrecarregado, comece com a marca #apoio, acolha e ofereça aliviar a agenda. Se ele contou uma conquista ou concluiu algo, comece com #elogio e comemore em uma frase. Caso contrário, sem marca.`;
const TOOLS = [
  { name: "ver_dia", description: "Agenda de hoje, tarefas abertas com prazo e avisos recentes.", input_schema: { type: "object", properties: {} } },
  { name: "buscar_mensagens", description: "Busca nos emails do Outlook, chats do Teams e mensagens do WhatsApp por palavras-chave.", input_schema: { type: "object", properties: { termo: { type: "string" } }, required: ["termo"] } },
  { name: "criar_tarefa", description: "Cria uma tarefa.", input_schema: { type: "object", properties: { titulo: { type: "string" }, prazo: { type: ["string", "null"], description: "ISO 8601 com fuso, ou null" }, importancia: { type: "string", enum: ["alta", "media", "baixa"] } }, required: ["titulo", "importancia"] } },
  { name: "concluir_tarefa", description: "Marca uma ou mais tarefas como concluídas (saem da lista e vão para o histórico).", input_schema: { type: "object", properties: { id: { type: "integer" }, ids: { type: "array", items: { type: "integer" } } } } },
  { name: "descartar_tarefa", description: "Tira da lista uma ou mais tarefas que ele decidiu não fazer ou desconsiderar (ficam só no histórico).", input_schema: { type: "object", properties: { id: { type: "integer" }, ids: { type: "array", items: { type: "integer" } } } } },
  { name: "adiar_tarefa", description: "Adia uma tarefa por decisão do usuário.", input_schema: { type: "object", properties: { id: { type: "integer" }, para: { type: "string", description: "uma_hora, amanha, segunda ou data ISO 8601" } }, required: ["id", "para"] } },
  { name: "fechar_dia", description: "Lista o que tinha prazo até hoje e continua aberto.", input_schema: { type: "object", properties: {} } },
  { name: "gestao", description: "Pausa (modo folga) ou retoma a leitura automática.", input_schema: { type: "object", properties: { ativa: { type: "boolean" } }, required: ["ativa"] } },
  { name: "celular", description: "Faz ações no celular do usuário: ligar para um contato ou número, navegar até um endereço no Waze (ou Maps), abrir um aplicativo, criar alarme, iniciar timer, tocar música ou abrir uma conversa nova no WhatsApp com texto pronto, criar um compromisso na agenda ou deixar um e-mail novo pronto no Outlook.", input_schema: { type: "object", properties: {
    acao: { type: "string", enum: ["ligar", "navegar", "abrir_app", "alarme", "timer", "musica", "whatsapp_novo", "evento", "email"] },
    assunto: { type: "string", description: "email: assunto" },
    alvo: { type: "string", description: "ligar/whatsapp_novo: nome do contato ou número; navegar: endereço ou lugar; abrir_app: nome do app; musica: o que tocar; alarme/timer: rótulo opcional; evento: título do compromisso" },
    inicio: { type: "string", description: "evento: data e hora ISO 8601 com fuso" },
    duracao_min: { type: "number", description: "evento: duração em minutos (padrão 60)" },
    local: { type: "string", description: "evento: local (opcional)" },
    app: { type: "string", enum: ["waze", "maps"], description: "só para navegar (padrão waze)" },
    texto: { type: "string", description: "whatsapp_novo: a mensagem; email: o corpo do e-mail" },
    hora: { type: "string", description: "alarme: HH:MM" },
    minutos: { type: "number", description: "timer: duração em minutos" } }, required: ["acao"] } },
  { name: "clima", description: "Previsão do tempo agora e nos próximos dias (onde o usuário está, ou num lugar citado).", input_schema: { type: "object", properties: { lugar: { type: "string" } } } },
  { name: "lembrar", description: "Guarda na memória algo que o usuário ensinou: quem é quem, o que é importante ou não, hábitos, preferências.", input_schema: { type: "object", properties: { texto: { type: "string" }, tipo: { type: "string", enum: ["pessoa", "rotina", "relevancia", "irrelevante", "preferencia", "perfil"] } }, required: ["texto", "tipo"] } },
  { name: "esquecer", description: "Apaga da memória algo que o usuário pediu para esquecer.", input_schema: { type: "object", properties: { sobre: { type: "string" } }, required: ["sobre"] } },
  { name: "o_que_sei", description: "Lista o que a Sol já sabe e aprendeu sobre o usuário e a rotina dele.", input_schema: { type: "object", properties: {} } },
  { name: "mensagens_recentes", description: "Lista as mensagens que chegaram recentemente (Outlook, Teams e WhatsApp), mais novas primeiro.", input_schema: { type: "object", properties: { horas: { type: "integer", description: "Quantas horas para trás (padrão 3)" }, origem: { type: "string", enum: ["todas", "outlook", "teams", "whatsapp"] } } } },
  { name: "responder_whatsapp", description: "Envia uma resposta pela notificação para quem mandou mensagem recentemente no WhatsApp, no Teams ou por e-mail no Outlook. Só use depois de o usuário confirmar o texto.", input_schema: { type: "object", properties: { contato: { type: "string", description: "Nome do contato ou do grupo, como aparece na mensagem" }, texto: { type: "string" } }, required: ["contato", "texto"] } },
  { name: "pesquisar_web", description: "Pesquisa na internet informação atual: notícias, preços, horários, endereços, fatos que você não sabe com certeza.", input_schema: { type: "object", properties: { pergunta: { type: "string" } }, required: ["pergunta"] } },
];
// Espera o celular confirmar que executou (ligação, Waze, WhatsApp…)
async function esperarCelular(id: number, segundos = 20) {
  for (let i = 0; i < segundos * 3; i++) {
    await new Promise((r) => setTimeout(r, 330));
    const r = await getS<any>(`resp_${id}`);
    if (r) {
      await sql`delete from sol.settings where key=${`resp_${id}`}`;
      return r.ok ? { ok: true, feito: r.para || "feito" }
        : { ok: false, erro: r.motivo || "não consegui", opcoes: r.conversas || [], dica: "Diga ao usuário que NÃO foi feito e o motivo. Se houver opções, pergunte qual." };
    }
  }
  return { ok: false, erro: "o celular não respondeu (sem internet ou app fechado)", dica: "Diga que NÃO conseguiu confirmar." };
}

// Previsão do tempo grátis (Open-Meteo, sem chave): lugar falado ou a localização do celular
const WMO: Record<number, string> = { 0: "céu limpo", 1: "quase limpo", 2: "parcialmente nublado", 3: "nublado", 45: "neblina", 48: "neblina", 51: "garoa fraca", 53: "garoa", 55: "garoa forte", 61: "chuva fraca", 63: "chuva", 65: "chuva forte", 80: "pancadas de chuva", 81: "pancadas de chuva", 82: "pancadas fortes", 95: "trovoadas", 96: "trovoadas com granizo", 99: "trovoadas com granizo" };
async function clima(lugar?: string) {
  let lat = -23.8303, lon = -46.7275, nome = "Parelheiros";
  const loc = await getS<any>("local");
  if (loc?.lat) { lat = loc.lat; lon = loc.lon; nome = loc.nome || "sua localização"; }
  if (lugar && !/aqui|onde estou|minha/i.test(lugar)) {
    const g: any = await (await fetch(`https://geocoding-api.open-meteo.com/v1/search?name=${encodeURIComponent(lugar)}&count=1&language=pt&countryCode=BR`, { signal: AbortSignal.timeout(8000) })).json().catch(() => ({}));
    if (g.results?.[0]) { lat = g.results[0].latitude; lon = g.results[0].longitude; nome = g.results[0].name; }
  }
  const j: any = await (await fetch(`https://api.open-meteo.com/v1/forecast?latitude=${lat}&longitude=${lon}&current=temperature_2m,apparent_temperature,weather_code,precipitation&hourly=precipitation_probability&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max,weather_code&timezone=America%2FSao_Paulo&forecast_days=3`, { signal: AbortSignal.timeout(8000) })).json().catch(() => ({}));
  if (!j.current) return { erro: "a previsão não respondeu agora" };
  const h = new Date(Date.now() + OFF).getUTCHours();
  const chuvaProx = (j.hourly?.precipitation_probability || []).slice(h, h + 6);
  return {
    lugar: nome, agora: `${Math.round(j.current.temperature_2m)} graus, sensação de ${Math.round(j.current.apparent_temperature)}, ${WMO[j.current.weather_code] || ""}`,
    proximas_6h_chance_de_chuva_max: chuvaProx.length ? Math.max(...chuvaProx) : null,
    dias: (j.daily?.time || []).map((d: string, i: number) => ({ dia: i === 0 ? "hoje" : i === 1 ? "amanhã" : d, max: Math.round(j.daily.temperature_2m_max[i]), min: Math.round(j.daily.temperature_2m_min[i]), chuva: j.daily.precipitation_probability_max[i], tempo: WMO[j.daily.weather_code[i]] || "" })),
  };
}

const EXEC: Record<string, (i: any) => Promise<unknown>> = {
  ver_dia: async () => {
    const d0 = startOfDay();
    return {
      agenda: (await sql`select subject,start_at,end_at from sol.events where start_at>=${d0} and start_at<${d0 + DAY} order by start_at`).map((e: any) => `${hm(e.start_at)}-${hm(e.end_at)} ${e.subject}`),
      tarefas_abertas: (await sql`select * from sol.tasks where status='aberta' order by coalesce(due_at, 9e15) limit 25`).map((t: any) => ({ id: t.id, titulo: t.title, de: t.sender, origem: SRC[t.source], prazo: prazoLabel(t.due_at), importancia: t.importance })),
      concluidas_hoje: Number((await sql`select count(*) n from sol.tasks where status='feita' and done_at>=${d0}`)[0].n),
      avisos: (await sql`select title from sol.notices where created_at>=${d0 - DAY} order by id desc limit 8`).map((n: any) => n.title),
    };
  },
  buscar_mensagens: async ({ termo }) => { const r = await searchMessages(termo); return r.length ? r : { resultado: "nada encontrado" }; },
  criar_tarefa: (i) => acoes.criar(i),
  concluir_tarefa: async ({ id, ids }) => Promise.all([...new Set([...(ids || []), ...(id ? [id] : [])])].map((i: number) => acoes.concluir(i).catch((e) => ({ id: i, erro: e.message })))),
  descartar_tarefa: async ({ id, ids }) => Promise.all([...new Set([...(ids || []), ...(id ? [id] : [])])].map((i: number) => acoes.descartar(i).catch((e) => ({ id: i, erro: e.message })))),
  adiar_tarefa: ({ id, para }) => acoes.adiar(id, para),
  fechar_dia: async () => ({ abertos: await acoes.abertosHoje() }),
  lembrar: ({ texto, tipo }) => lembrar(texto, tipo, "voce"),
  esquecer: ({ sobre }) => esquecer(sobre),
  o_que_sei: async () => ({ memoria: await memoriaTexto(60), rotina: (await getS("rotina", "")) || "ainda aprendendo" }),
  mensagens_recentes: async ({ horas, origem }) => {
    const desde = Date.now() - Math.min(48, Math.max(1, Number(horas) || 3)) * HOUR;
    const o = ["outlook", "teams", "whatsapp"].includes(origem) ? origem : null;
    const r = await sql`select source,sender,subject,text,received_at from sol.items where received_at>${desde} ${o ? sql`and source=${o}` : sql``} order by received_at desc limit 15`;
    return r.length ? r.map((i: any) => ({ origem: SRC[i.source], de: i.sender, quando: hm(i.received_at), assunto: i.subject, texto: String(i.text).slice(0, 300) })) : { resultado: "nenhuma mensagem nesse período" };
  },
  celular: async (i) => {
    const acao = String(i.acao || "");
    if (!["ligar", "navegar", "abrir_app", "alarme", "timer", "musica", "whatsapp_novo", "evento", "email"].includes(acao)) return { erro: "ação desconhecida" };
    const id = await push({ tipo: "comando", nivel: "baixa", titulo: acao, texto: JSON.stringify(i).slice(0, 1500) });
    return await esperarCelular(id);
  },
  clima: async ({ lugar }) => clima(lugar),
  responder_whatsapp: async ({ contato, texto }) => {
    const c = String(contato || "").trim(), t = String(texto || "").trim();
    if (!c || !t) return { erro: "faltou o contato ou o texto" };
    const id = await push({ tipo: "responder", nivel: "baixa", titulo: c.slice(0, 120), texto: t.slice(0, 1000) });
    // espera o celular confirmar que mandou de verdade
    for (let i = 0; i < 20; i++) {
      await new Promise((r) => setTimeout(r, 1000));
      const r = await getS<any>(`resp_${id}`);
      if (r) {
        await sql`delete from sol.settings where key=${`resp_${id}`}`;
        return r.ok ? { ok: true, enviado_para: r.para || c }
          : { ok: false, erro: r.motivo || "não consegui mandar", conversas_disponiveis: r.conversas || [], dica: "Diga ao usuário que NÃO foi enviado. Se o nome estava diferente, pergunte se é uma das conversas disponíveis." };
      }
    }
    return { ok: false, erro: "o celular não confirmou o envio (pode estar sem internet ou com o app fechado)", dica: "Diga ao usuário que NÃO conseguiu confirmar o envio." };
  },
  pesquisar_web: ({ pergunta }) => pesquisarWeb(String(pergunta || "")),
  gestao: async ({ ativa }) => { await setS("gestao", !!ativa); return { ok: true, gestao: ativa ? "ativa" : "modo folga" }; },
};
async function converse(texto: string) {
  const rows = (await sql`select role,text from sol.chat where at > ${Date.now() - 6 * HOUR} order by id desc limit 8`).reverse();
  const msgs: any[] = [];
  for (const r of rows) {
    const role = r.role === "eu" ? "user" : "assistant";
    if (!msgs.length && role !== "user") continue;
    if (msgs.length && msgs[msgs.length - 1].role === role) msgs[msgs.length - 1].content += `\n${r.text}`;
    else msgs.push({ role, content: r.text });
  }
  if (msgs.length && msgs[msgs.length - 1].role === "user") msgs.pop();
  msgs.push({ role: "user", content: texto });
  await sql`insert into sol.chat(role,text,at) values('eu', ${texto}, ${Date.now()})`;
  const system = SOL(await userName()) + `\n\nO que você sabe sobre ele (memória; use naturalmente, sem recitar):\n${await memoriaTexto()}\nRotina: ${(await getS<string>("rotina", "")) || "ainda aprendendo"}
Quando ele te ensinar algo sobre ele, a rotina, pessoas ou o que é ou não importante, use a ferramenta lembrar. Quando ele pedir para esquecer, use esquecer. Quando ele corrigir uma prioridade que você deu, lembre a correção.`
  const turns: Turn[] = msgs.map((m) => ({ role: m.role, text: m.content }));
  let res: any = null; const fontes: string[] = [];
  for (let i = 0; i < 4; i++) {
    try { res = await llm("conversa", system, turns, TOOLS, undefined, 700); }
    catch (e) { if (!(e instanceof Limite)) throw e; res = { text: "Bati no limite gratuito da inteligência agora. Me chama de novo daqui a um minutinho?", calls: [] }; }
    if (!res.calls.length) break;
    turns.push({ role: "assistant", text: res.text, calls: res.calls, raw: res.raw });
    // ferramentas em paralelo (antes era uma de cada vez)
    const outs = await Promise.all(res.calls.map(async (c: Call) => {
      try { return EXEC[c.name] ? await EXEC[c.name](c.input || {}) : { erro: "ferramenta desconhecida" }; } catch (e) { return { erro: (e as Error).message }; }
    }));
    res.calls.forEach((c: Call, k: number) => turns.push({ role: "tool", id: c.id, text: JSON.stringify(outs[k]).slice(0, 5000) }));
  }
  const raw = String(res?.text || "").trim();
  const humor = /^\s*#apoio/i.test(raw) ? "apoio" : /^\s*#elogio/i.test(raw) ? "elogio" : /^\s*#urgente/i.test(raw) ? "urgente" : null;
  const out = raw.replace(/^\s*#(apoio|elogio|urgente)\s*/i, "")
    .replace(/^\s*((oi|olá|ola|opa|e aí|e ai|bom dia|boa tarde|boa noite|pois não|pois nao|claro|certo|tudo bem)[^.!?\n]{0,25}[,.!]\s*)+(?=\S{2})/i, "").replace(/[*_#`]/g, "").trim() || "Pronto!";
  const primeiro = (await userName()).split(" ")[0];
  let fim = out;
  if (primeiro) { // sem "Jorge," no começo de toda resposta
    const sem = fim.replace(new RegExp(`^${primeiro.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}\\s*[,!.]\\s*`, "i"), "");
    if (sem.length > 3) fim = sem.charAt(0).toUpperCase() + sem.slice(1);
  }
  await sql`insert into sol.chat(role,text,at) values('sol', ${fim}, ${Date.now()})`;
  return { texto: fim, humor, fontes };
}

/* ================= voz neural gratuita (Gemini TTS), com Azure opcional ================= */
// Voz feminina jovem; o estilo muda com a importância do assunto e o momento da conversa.
const VOZES = ["Leda", "Aoede", "Zephyr", "Laomedeia", "Despina", "Kore", "Achernar", "Sulafat", "Vindemiatrix", "Callirrhoe", "Autonoe", "Erinome", "Pulcherrima"];
const ESTILO: Record<string, string> = {
  normal: "Diga de forma jovem, simpática e natural, em ritmo de conversa",
  urgente: "Diga de forma jovem, firme e um pouco mais rápida, mostrando que é importante",
  apoio: "Diga de forma jovem, calma e carinhosa, mais devagar",
  elogio: "Diga de forma jovem, animada e sorridente",
  leve: "Diga de forma jovem, tranquila e leve",
};
const TTS_MODELOS = ["gemini-3.8-flash-lite-tts", "gemini-2.5-flash-preview-tts"];
function wav(pcm0: Uint8Array, rate = 24000) {
  const pcm = new Uint8Array(pcm0.length + Math.round(rate * 0.45) * 2); pcm.set(pcm0, 0); // fim em silêncio: o carro/fone não corta a última palavra
  const h = new DataView(new ArrayBuffer(44));
  const w = (o: number, s: string) => { for (let i = 0; i < s.length; i++) h.setUint8(o + i, s.charCodeAt(i)); };
  w(0, "RIFF"); h.setUint32(4, 36 + pcm.length, true); w(8, "WAVE"); w(12, "fmt "); h.setUint32(16, 16, true); h.setUint16(20, 1, true);
  h.setUint16(22, 1, true); h.setUint32(24, rate, true); h.setUint32(28, rate * 2, true); h.setUint16(32, 2, true); h.setUint16(34, 16, true);
  w(36, "data"); h.setUint32(40, pcm.length, true);
  const out = new Uint8Array(44 + pcm.length); out.set(new Uint8Array(h.buffer), 0); out.set(pcm, 44); return out;
}
const b64 = (b: Uint8Array) => { let s = ""; for (let i = 0; i < b.length; i += 8192) s += String.fromCharCode(...b.subarray(i, i + 8192)); return btoa(s); };
const unb64 = (s: string) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0));

async function speech(text: string, mood: string | null, voz?: string): Promise<string | null> {
  if (!text) return null;
  const tom = mood && ESTILO[mood] ? mood : period() === "noite" ? "leve" : "normal";
  const gem = (await chaves()).find((c) => c.p === "gemini");
  if (gem && Number(await getS("tts_pausa_ate", 0)) < Date.now()) {
    const voice = VOZES.includes(String(voz)) ? voz : ((await getS<string>("cfg_voz", "Leda")) || "Leda");
    for (const m of TTS_MODELOS) {
      try {
        const r = await fetch(`https://generativelanguage.googleapis.com/v1beta/models/${m}:generateContent`, {
          method: "POST", headers: { "content-type": "application/json", "x-goog-api-key": gem.k }, signal: AbortSignal.timeout(15000),
          body: JSON.stringify({
            contents: [{ parts: [{ text }] }], // só a fala: instruções de estilo acabavam sendo lidas em voz alta
            generationConfig: { responseModalities: ["AUDIO"], speechConfig: { voiceConfig: { prebuiltVoiceConfig: { voiceName: voice } } } },
          }),
        });
        if (r.status === 429) { // cota grátis da voz acabou: usa a voz do Android até a cota renovar (meia-noite do Pacífico = 5h em Brasília)
          const d = new Date(); const renova = Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate() + (d.getUTCHours() >= 8 ? 1 : 0), 8, 5);
          await setS("tts_pausa_ate", renova); break;
        }
        if (!r.ok) continue;
        const j: any = await r.json();
        const part = (j.candidates?.[0]?.content?.parts || []).find((p: any) => p.inlineData?.data);
        if (!part) continue;
        const mime = String(part.inlineData.mimeType || "");
        if (/wav/i.test(mime)) return part.inlineData.data;
        const rate = Number(mime.match(/rate=(\d+)/)?.[1] || 24000);
        const pcm = unb64(part.inlineData.data);
        // às vezes o modelo devolve a fala cortada: se o áudio for curto demais para o texto, tenta o próximo modelo
        const dur = pcm.length / 2 / rate, esperado = text.length * 0.058;
        if (text.length > 40 && dur < esperado * 0.55 && m !== TTS_MODELOS[TTS_MODELOS.length - 1]) continue;
        return b64(wav(pcm, rate));
      } catch { /* lento: tenta o próximo */ }
    }
  }
  const az = await getS<any>("cfg_azure");
  if (!az?.key) return null; // o celular usa a própria voz do Android
  const PROS: Record<string, [string, string]> = { normal: ["+8%", "+6%"], urgente: ["+12%", "+2%"], apoio: ["-5%", "+3%"], elogio: ["+12%", "+10%"], leve: ["-2%", "+3%"] };
  const [rate, pitch] = PROS[tom];
  const x = text.replace(/[<>&'"]/g, (c) => ({ "<": "&lt;", ">": "&gt;", "&": "&amp;", "'": "&apos;", '"': "&quot;" }[c]!));
  const r = await fetch(`https://${az.region || "eastus"}.tts.speech.microsoft.com/cognitiveservices/v1`, {
    method: "POST",
    headers: { "Ocp-Apim-Subscription-Key": az.key, "Content-Type": "application/ssml+xml", "X-Microsoft-OutputFormat": "audio-24khz-48kbitrate-mono-mp3", "User-Agent": "orbita-sol" },
    body: `<speak version="1.0" xml:lang="pt-BR"><voice name="${az.voz || "pt-BR-ThalitaNeural"}"><prosody rate="${rate}" pitch="${pitch}">${x}</prosody></voice></speak>`,
  }).catch(() => null);
  return r?.ok ? b64(new Uint8Array(await r.arrayBuffer())) : null;
}

/* ================= rotina ================= */
async function cycle(force = false) {
  if (!force && !(await gestaoAtiva())) return null;
  const t0 = Date.now();
  const log: Record<string, unknown> = { inicio: new Date(t0).toISOString() };
  const since = Number(await getS<number>("ultima_leitura", t0 - DAY)) || t0 - DAY;
  try { log.microsoft = await pullMicrosoft(since); } catch (e) { log.microsoftErro = (e as Error).message; }
  await setS("ultima_leitura", t0 - 60000);
  let novas: any[] = [];
  if (await iaKey()) { try { novas = await processNew(); } catch (e) { log.triagemErro = (e as Error).message; if (e instanceof Limite) log.limite = true; } }
  log.novas = novas.length;
  const pn = (await userName()).split(" ")[0];
  for (const t of novas.filter((t) => t.importance === "alta")) {
    await push({ tipo: "alerta", nivel: t.extremo ? "extremo" : "alta", id: t.id, titulo: t.title, texto: `${t.sender ? t.sender + " · " : ""}${SRC[t.source]} · ${prazoLabel(t.due_at)}. ${t.reason}`,
      tom: "urgente", fala: `${pn ? pn + ", " : ""}${t.extremo ? "isso é urgente. " : ""}${t.fala || `${t.sender || "Chegou"} no ${SRC[t.source]}: ${t.title}.`} O prazo é ${prazoLabel(t.due_at).toLowerCase()}. Quer que eu faça algo?` });
    await sql`update sol.tasks set alerted=true where id=${t.id}`;
  }
  const outras = novas.filter((t) => t.importance !== "alta");
  if (outras.length) await push({ tipo: "aviso", nivel: outras.some((t) => t.importance === "media") ? "media" : "baixa", titulo: outras.length === 1 ? outras[0].title : `${outras.length} novas tarefas`, texto: outras.slice(0, 4).map((t) => `${t.title} (${prazoLabel(t.due_at)})`).join(" · "),
    fala: outras.length === 1 ? (outras[0].fala || `Nova tarefa: ${outras[0].title}.`) : `Chegaram ${outras.length} novidades. ${outras.slice(0, 2).map((t) => t.fala || t.title).join(" ")}${outras.length > 2 ? " Quer ouvir o resto?" : ""}` });
  // lembra 1 hora antes do prazo (e atrasadas, uma vez)
  for (const t of await sql`select * from sol.tasks where status='aberta' and reminded=false and due_at is not null and due_at <= ${Date.now() + HOUR}`) {
    await push({ tipo: t.importance === "alta" ? "alerta" : "aviso", nivel: t.importance, id: t.id, titulo: t.due_at < Date.now() ? `Atrasada: ${t.title}` : `Prazo às ${hm(t.due_at)}: ${t.title}`, texto: `${t.sender ? t.sender + " · " : ""}${t.reason || ""}`,
      tom: t.importance === "alta" ? "urgente" : "normal", fala: t.due_at < Date.now() ? `Lembrete: ${t.title} já passou do prazo. Faço algo, adio ou marco como feito?` : `Lembrete: ${t.title} vence às ${hm(t.due_at)}. Bora?` });
    await sql`update sol.tasks set reminded=true where id=${t.id}`;
  }
  await setS("proxima_leitura", t0 + 10 * 60000);
  await setS("log_leitura", log);
  return log;
}
async function tick() {
  const now = Date.now(), today = startOfDay(), key = String(today), dow = L(now).getUTCDay();
  if (await gestaoAtiva()) {
    await cycle();
    if (dow !== 0 && dow !== 6) {
      if (now >= atTime(today, "07:30") && (await getS("bomdia_em")) !== key) {
        await setS("bomdia_em", key);
        const ev = await sql`select * from sol.events where start_at>=${today} and start_at<${today + DAY} order by start_at`;
        const hoje = await acoes.abertosHoje(); const altas = hoje.filter((t: any) => t.importancia === "alta").length;
        await push({ tipo: "bomdia", nivel: "baixa", tom: "normal", titulo: "Bom dia! Seu dia está organizado", texto: `${hoje.length} entregas com prazo hoje${altas ? `, ${altas} de alta importância` : ""} e ${ev.length} compromissos${ev[0] ? `. Primeiro: ${hm(ev[0].start_at)} ${ev[0].subject}` : ""}.` });
      }
      if (now >= atTime(today, "17:30") && (await getS("fechamento_em")) !== key) {
        await setS("fechamento_em", key);
        const ab = await acoes.abertosHoje();
        await push({ tipo: "fechamento", nivel: ab.length ? "media" : "baixa", tom: "leve", titulo: "Fechamento do dia", texto: ab.length ? `Ficou ${ab.length === 1 ? "1 item" : ab.length + " itens"} de hoje: ${ab.slice(0, 4).map((t: any) => t.titulo).join("; ")}. Fazer agora ou deixar para amanhã?` : "Tudo que tinha prazo hoje foi feito. Que dia!" });
      }
    }
  }
  if (now >= atTime(today, "19:30") && (await getS("aprendido_em")) !== key) { await setS("aprendido_em", key); try { await aprender(); } catch (e) { console.error("aprender", e); } }
  if (dow === 5 && now >= atTime(today, "18:00") && (await getS("dicas_em")) !== key) { await setS("dicas_em", key); try { await weekWithTips(startOfWeek()); } catch { /* sem chave */ } }
}

/* ================= resumo do dia (app) ================= */
const SAUD: Record<string, (n: number, a: number, f: number, p: number) => [string, string]> = {
  manha: (n, a) => ["Bom dia!", n ? `Bora? Hoje tem ${n} ${n === 1 ? "entrega" : "entregas"} com prazo${a ? `, ${a} importante${a > 1 ? "s" : ""} de verdade` : ""}. Começamos pela mais importante?` : "Nada com prazo hoje. Que tal adiantar algo da semana?"],
  tarde: (n, _a, f) => ["Boa tarde!", `Você já fechou ${f} ${f === 1 ? "tarefa" : "tarefas"}, tá indo bem! ${n ? `Faltam ${n} com prazo hoje. Uma de cada vez.` : "Nada mais com prazo hoje."}`],
  noite: (_n, _a, f, p) => ["Boa noite", `Dia produtivo: ${f} ${f === 1 ? "tarefa concluída" : "tarefas concluídas"}. Deixei ${p} pendências organizadas pra amanhã, pode descansar.`],
};
async function today() {
  const d0 = startOfDay(), d1 = d0 + DAY;
  const mapa = (t: any) => ({ id: t.id, titulo: t.title, origem: t.source, de: t.sender || "", prazo: prazoLabel(t.due_at), prazoMs: t.due_at || 0, importancia: t.importance, motivo: t.reason || "", feita: t.status !== "aberta", status: t.status, extremo: !!t.extremo, adiada: !!t.deferred, tema: t.theme || "", avaliacao: t.feedback || 0, quandoMs: t.done_at || 0 });
  const tarefas = (await sql`select * from sol.tasks where status='aberta'
      order by extremo desc, case importance when 'alta' then 0 when 'media' then 1 else 2 end, coalesce(due_at, 9e15) limit 80`).map(mapa);
  const historico = (await sql`select * from sol.tasks where status<>'aberta' and done_at>=${Date.now() - 7 * DAY} order by done_at desc limit 40`).map(mapa);
  const agenda = [
    ...(await sql`select * from sol.events where start_at>=${d0} and start_at<${d1} order by start_at`).map((e: any) => ({ inicio: hm(e.start_at), inicioMs: e.start_at, titulo: e.subject, tipo: /foco|focus/i.test(e.subject) ? "foco" : "reuniao", detalhe: e.online ? "Reunião no Teams" : "Compromisso" })),
    ...tarefas.filter((t) => !t.feita && t.prazoMs >= d0 && t.prazoMs < d1).map((t) => ({ inicio: hm(t.prazoMs), inicioMs: t.prazoMs, titulo: `Prazo: ${t.titulo}`, tipo: "prazo", detalhe: `${t.importancia === "alta" ? "Alta" : t.importancia === "media" ? "Média" : "Baixa"} · ${SRC[t.origem] || ""}` })),
  ].sort((a, b) => a.inicioMs - b.inicioMs);
  const temas = [];
  for (const th of await sql`select * from sol.themes where created_at>=${d0} order by id desc limit 40`) {
    const t = th.task_id ? (await sql`select status,due_at from sol.tasks where id=${th.task_id}`)[0] : null;
    temas.push({ id: th.id, tema: th.name, fontes: th.sources || "", status: t ? (t.status === "feita" ? "Concluída" : `Tarefa · ${prazoLabel(t.due_at)}`) : "Sem ação necessária", podeCriar: !t });
  }
  const avisos = (await sql`select * from sol.notices where created_at>=${Date.now() - 2 * DAY} order by id desc limit 30`)
    .map((n: any) => ({ id: n.id, titulo: n.title, origem: n.source, de: n.sender || "", importancia: n.importance, motivo: n.reason || "" }));
  const contagem = Object.fromEntries((await sql`select source, count(*) n from sol.items where received_at>=${d0} group by source`).map((r: any) => [r.source, Number(r.n)]));
  const ab = tarefas.filter((t) => t.prazoMs && t.prazoMs < d1), feitas = historico.filter((t) => t.status === "feita" && t.quandoMs >= d0).length;
  const ativa = await gestaoAtiva();
  const [titulo, texto] = ativa ? SAUD[period()](ab.length, ab.filter((t) => t.importancia === "alta").length, feitas, tarefas.filter((t) => !t.feita).length)
    : ["Modo folga", "Pausei a leitura e os alertas. Aproveite, eu cuido de tudo quando você voltar."];
  const aprendizado = (await sql`select texto from sol.memoria where ativo and fonte='aprendido' order by atualizado desc limit 3`).map((m: any) => m.texto);
  return { agora: Date.now(), nome: (await userName()).split(" ")[0], historico, periodo: period(), saudacao: { titulo, texto }, gestao: { ativa, proximaLeitura: await getS("proxima_leitura", 0), ultimaLeitura: await getS("ultima_leitura", 0) }, contagem, agenda, tarefas, temas, avisos, aprendizado, rotina: (await getS("rotina", "")) || "" };
}

/* ================= relatórios (painel) ================= */
const isFoco = (s: string) => /\b(foco|focus|bloqueio|deep work)\b/i.test(s || "");
const hours = (evs: any[]) => Math.round(evs.reduce((a, e) => a + Math.max(0, e.end_at - e.start_at), 0) / HOUR * 10) / 10;
async function weekMetrics(ws: number) {
  const we = ws + 7 * DAY;
  const done = await sql`select * from sol.tasks where status='feita' and done_at>=${ws} and done_at<${we} order by done_at desc`;
  const onTime = done.filter((t: any) => !t.due_at || t.done_at <= t.due_at).length;
  const created = await sql`select created_at, source from sol.tasks where created_at>=${ws} and created_at<${we}`;
  const pend = Number((await sql`select count(*) n from sol.tasks where created_at<${Math.min(we, Date.now())} and (status='aberta' or (status='feita' and done_at>=${we}))`)[0].n);
  const ev = (await sql`select * from sol.events where start_at>=${ws} and start_at<${we}`).filter((e: any) => e.end_at - e.start_at < 10 * HOUR);
  const msgs = await sql`select source, count(*) n from sol.items where received_at>=${ws} and received_at<${we} group by source`;
  const rec = await sql`select * from sol.notices where recognition=true and created_at>=${ws} and created_at<${we}`;
  const dias = [0, 1, 2, 3, 4, 5, 6].map((i) => { const a = ws + i * DAY, b = a + DAY; return { dia: ddmm(a), entregas: done.filter((t: any) => t.done_at >= a && t.done_at < b).length, novas: created.filter((t: any) => t.created_at >= a && t.created_at < b).length }; });
  const fontes: Record<string, number> = {};
  for (const c of created) fontes[SRC[c.source] || c.source] = (fontes[SRC[c.source] || c.source] || 0) + 1;
  const evidencias = [
    ...done.map((t: any) => ({ data: ddmm(t.done_at), entrega: t.title, para: t.sender || "", origem: SRC[t.source] || t.source, evidencia: t.evidence || "", resultado: !t.due_at ? "Entregue" : t.done_at <= t.due_at ? (t.due_at - t.done_at > DAY ? "Antes do prazo" : "No prazo") : "Após o prazo" })),
    ...rec.map((r: any) => ({ data: ddmm(r.created_at), entrega: r.title, para: r.sender || "", origem: SRC[r.source] || r.source, evidencia: "Reconhecimento recebido", resultado: "Elogio" })),
  ];
  return { inicio: ws, rotulo: `${ddmm(ws)} a ${ddmm(ws + 4 * DAY)}`, parcial: Date.now() < we, entregas: done.length, noPrazo: done.length ? Math.round(onTime / done.length * 100) : null, pendencias: pend, novas: created.length, reunioes: hours(ev.filter((e: any) => !isFoco(e.subject))), foco: hours(ev.filter((e: any) => isFoco(e.subject))), mensagens: Object.fromEntries(msgs.map((m: any) => [SRC[m.source] || m.source, Number(m.n)])), fontes, dias, evidencias };
}
async function lastWeeks(n = 8) {
  const cur = startOfWeek(), out = [];
  for (let i = n - 1; i >= 0; i--) { const m = await weekMetrics(cur - 7 * i * DAY); out.push({ inicio: m.inicio, rotulo: m.rotulo, parcial: m.parcial, entregas: m.entregas, noPrazo: m.noPrazo, pendencias: m.pendencias }); }
  return out;
}
async function weekWithTips(ws: number) {
  const m = await weekMetrics(ws), prev = await weekMetrics(ws - 7 * DAY);
  const [saved] = await sql`select * from sol.reports where week=${ws}`;
  let dicas = saved ? saved.json : null;
  if ((!saved || (m.parcial && Date.now() - saved.at > 6 * HOUR)) && (await iaKey()) && (m.entregas || m.novas)) {
    try {
      const res = await llm("dicas", "Você é a Sol, assistente de produtividade. Analise os números da semana do usuário e escreva 4 dicas práticas e específicas para a próxima semana, em português, citando os números. Seja honesto: aponte o que piorou também.",
        [{ role: "user", text: `Semana atual: ${JSON.stringify({ ...m, evidencias: m.evidencias.length })}\nSemana anterior: ${JSON.stringify({ ...prev, evidencias: prev.evidencias.length })}` }],
        [{ name: "dicas", description: "Registra as dicas", input_schema: { type: "object", properties: { dicas: { type: "array", items: { type: "object", properties: { titulo: { type: "string" }, texto: { type: "string" } }, required: ["titulo", "texto"] } } }, required: ["dicas"] } }],
        "dicas", 1200);
      dicas = res.calls.find((c) => c.name === "dicas")?.input?.dicas || [];
      await sql`insert into sol.reports(week,json,at) values(${ws}, (${JSON.stringify(dicas)}::text)::jsonb, ${Date.now()}) on conflict(week) do update set json=excluded.json, at=excluded.at`;
    } catch { /* mantém as anteriores */ }
  }
  return { ...m, anterior: prev, dicas: dicas || [] };
}
function exportWeek(m: any, formato: string) {
  const dm = ddmm(m.inicio).replace("/", "-");
  if (formato === "json") return { tipo: "application/json", nome: `orbita-semana-${dm}.json`, corpo: JSON.stringify(m, null, 2) };
  if (formato === "txt") {
    const br = (v: number) => String(v).replace(".", ",");
    return { tipo: "text/plain; charset=utf-8", nome: `orbita-resumo-${dm}.txt`, corpo: [
      `Semana ${m.rotulo}`, "", `• ${m.entregas} ${m.entregas === 1 ? "entrega" : "entregas"}${m.noPrazo != null ? `, ${m.noPrazo}% no prazo` : ""}`,
      `• ${m.pendencias} ${m.pendencias === 1 ? "pendência aberta" : "pendências abertas"}`, `• ${br(m.foco)} h de foco e ${br(m.reunioes)} h em reuniões`, "",
      "Principais entregas", ...m.evidencias.map((e: any) => `• ${e.entrega}${e.para ? ` (${e.para})` : ""}: ${e.resultado}. Evidência: ${e.evidencia}`),
      "", "Dicas da Sol", ...(m.dicas || []).map((d: any) => `• ${d.titulo}: ${d.texto}`)].join("\n") };
  }
  const c = (v: unknown) => `"${String(v ?? "").replace(/"/g, '""')}"`;
  return { tipo: "text/csv; charset=utf-8", nome: `orbita-semana-${dm}.csv`, corpo: "﻿" + [
    "dia;entregas;novas_tarefas", ...m.dias.map((d: any) => [d.dia, d.entregas, d.novas].join(";")), "",
    "data;entrega;para;origem;evidencia;resultado", ...m.evidencias.map((e: any) => [e.data, e.entrega, e.para, e.origem, e.evidencia, e.resultado].map(c).join(";"))].join("\n") };
}

/* ================= autenticação ================= */
async function appOk(req: Request) {
  const tok = (await getS<string>("app_token"))!;
  return same(req.headers.get("authorization") || "", `Bearer ${tok}`);
}
async function panelToken() {
  const exp = String(Date.now() + 12 * HOUR);
  return `${exp}.${await hmac((await getS<string>("session_secret"))!, exp)}`;
}
async function panelOk(req: Request) {
  const a = req.headers.get("authorization") || "";
  const m = a.match(/^Painel (\d+)\.([0-9a-f]+)$/);
  if (!m || Number(m[1]) < Date.now()) return false;
  return same(await hmac((await getS<string>("session_secret"))!, m[1]), m[2]);
}
const needsSetup = async () => !(await getS("painel_hash"));

/* ================= rotas ================= */
type Ctx = { req: Request; url: URL; body: any; params: Record<string, string> };
const routes: { method: string; re: RegExp; auth: "app" | "painel" | "cron" | null; h: (c: Ctx) => Promise<unknown> }[] = [];
const on = (method: string, p: string, auth: "app" | "painel" | "cron" | null, h: (c: Ctx) => Promise<unknown>) =>
  routes.push({ method, re: new RegExp(`^${p.replace(/:(\w+)/g, "(?<$1>[^/]+)")}$`), auth, h });

// App Android
on("GET", "/api/app/hoje", "app", () => today());
on("POST", "/api/app/gestao", "app", async ({ body }) => { await setS("gestao", !!body.ativa); return (await today()).gestao; });
on("POST", "/api/app/ler-agora", "app", async () => { await cycle(true); return today(); });
on("GET", "/api/app/avisos", "app", ({ url }) => waitNotices(Number(url.searchParams.get("desde") ?? -1), Number(url.searchParams.get("esperar") || 0)));
on("POST", "/api/app/tarefas", "app", ({ body }) => acoes.criar(body));
on("POST", "/api/app/tarefas/:id/acao", "app", ({ params, body }) => {
  const id = Number(params.id);
  if (body.acao === "concluir") return acoes.concluir(id);
  if (body.acao === "reabrir") return acoes.reabrir(id);
  if (body.acao === "descartar") return acoes.descartar(id);
  if (body.acao === "adiar") return acoes.adiar(id, body.para || "amanha");
  if (body.acao === "relevante" || body.acao === "irrelevante") return avaliar(id, body.acao === "relevante");
  return fail(400, "ação inválida");
});
on("POST", "/api/app/temas/:id/tarefa", "app", async ({ params }) => {
  const [th] = await sql`select * from sol.themes where id=${Number(params.id)}`;
  if (!th) fail(404, "tema não encontrado");
  const n = th.notice_id ? (await sql`select * from sol.notices where id=${th.notice_id}`)[0] : null;
  const r = await acoes.criar({ titulo: n ? n.title : th.name, importancia: n?.importance || "media" });
  await sql`update sol.themes set task_id=${r.id}, needs_action=true where id=${th.id}`;
  return r;
});
on("GET", "/api/app/conversa", "app", async () => (await sql`select role,text,at from sol.chat order by id desc limit 40`).reverse().map((m: any) => ({ quem: m.role, texto: m.text, hora: hm(m.at) })));
on("POST", "/api/app/sol", "app", async ({ body }) => {
  const texto = String(body.texto || "").trim().slice(0, 2000);
  if (!texto) fail(400, "texto vazio");
  const r = await converse(texto);
  return { ...r, audio: body.audio === false ? null : await speech(r.texto, r.humor, body.voz) };
});
// Recado falado (fone/carro): devolve a voz e guarda na conversa, para ele poder responder em seguida
on("POST", "/api/app/falar", "app", async ({ body }) => {
  const texto = String(body.texto || "").trim().slice(0, 600);
  if (!texto) fail(400, "texto vazio");
  if (body.registrar !== false) await sql`insert into sol.chat(role,text,at) values('sol', ${texto}, ${Date.now()})`;
  if (body.so_registrar) return { ok: true }; // voz rápida: o celular fala sozinho, aqui só guarda na conversa
  return { audio: await speech(texto, String(body.tom || "") || null, body.voz) };
});
// WhatsApp: o app Android manda as mensagens que chegam nas notificações
on("POST", "/api/app/whatsapp", "app", async ({ body }) => {
  let n = 0;
  for (const m of (body.mensagens || []).slice(0, 50)) {
    const texto = String(m.texto || "").trim(); if (!texto || LIXO.test(texto) || LIXO.test(String(m.de || ""))) continue;
    const origem = ["outlook", "teams", "whatsapp"].includes(m.origem) ? m.origem : "whatsapp";
    const prefixo = { whatsapp: "wa:", outlook: "cel-mail:", teams: "cel-teams:" }[origem as "whatsapp"];
    const assunto = m.assunto ? String(m.assunto).slice(0, 200) : m.conversa ? (origem === "whatsapp" ? `Grupo ${String(m.conversa).slice(0, 100)}` : String(m.conversa).slice(0, 120))
      : origem === "outlook" ? "Email" : origem === "teams" ? "Conversa no Teams" : "Conversa no WhatsApp";
    const r = await sql`insert into sol.items(source,ext_id,sender,subject,text,received_at)
      values(${origem}, ${prefixo + String(m.id).slice(0, 120)}, ${String(m.de || "").slice(0, 120)}, ${assunto},
             ${texto.slice(0, 3000)}, ${Number(m.quando) || Date.now()}) on conflict (ext_id) do nothing`;
    n += r.count;
  }
  return { ok: true, novas: n };
});
// Fotos, prints e gráficos do WhatsApp: a IA com visão transforma em texto, com foco na Base Parelheiros
const VISAO: Partial<Record<ProvOAI, string[]>> = {
  gemini: ["gemini-3.1-flash-lite", "gemma-4-31b-it", "gemini-3.5-flash-lite", "gemini-flash-lite-latest"],
  cloudflare: ["@cf/meta/llama-4-scout-17b-16e-instruct"],
};
async function verImagem(b64: string, contexto: string) {
  const perfil = (await memoriaTexto(15).catch(() => "")) || "";
  const pedido = `Você é a assistente do coordenador da Base Parelheiros da Enel SP. Analise a imagem recebida no WhatsApp (${contexto}).
O que ele sabe sobre a rotina: ${perfil.slice(0, 900)}
Responda em português do Brasil, em até 120 palavras, só com fatos visíveis:
- O que é (gráfico, tabela, print de sistema, foto de campo, ofício, escala, mapa…).
- Transcreva os números, datas, prazos e nomes importantes. Em gráfico ou ranking, diga a tendência e quem está melhor e pior.
- Se aparecer a Base Parelheiros (ou "Parelheiros", "BP"), comece com "BASE PARELHEIROS:" e diga a posição ou o resultado dela, se está abaixo da meta ou pior que as outras, e o que exige ação.
- Se houver pedido, cobrança ou prazo, diga claramente.
Se for figurinha, meme, selfie, bom dia ou algo sem relação com o trabalho, responda apenas: IRRELEVANTE.`;
  const body = { messages: [{ role: "user", content: [{ type: "text", text: pedido }, { type: "image_url", image_url: { url: `data:image/jpeg;base64,${b64}` } }] }], max_tokens: 500, temperature: 0.1 };
  for (const c of await chaves("dicas")) {
    const ms = VISAO[c.p as ProvOAI]; if (!ms) continue;
    try {
      const j = await oaiCall(c.p as ProvOAI, ms, body, c.k, 45000);
      const t = String(j.choices?.[0]?.message?.content || "").trim();
      if (t) return t;
    } catch { /* próxima */ }
  }
  return null;
}
on("POST", "/api/app/imagem", "app", async ({ body }) => {
  const b64 = String(body.imagem || "");
  if (!b64 || b64.length > 2_500_000) fail(400, "imagem inválida");
  const id = String(body.id || "").slice(0, 120);
  const [ja] = await sql`select 1 from sol.items where ext_id=${"wa:" + id}`;
  if (ja) return { ok: true, repetida: true };
  const de = String(body.de || "WhatsApp").slice(0, 120), grupo = body.conversa ? String(body.conversa).slice(0, 100) : null;
  const legenda = body.legenda ? String(body.legenda).slice(0, 500) : "";
  const desc = await verImagem(b64, [grupo ? `grupo ${grupo}` : "", `enviada por ${de}`, legenda ? `legenda: ${legenda}` : ""].filter(Boolean).join(", "));
  if (desc === null) fail(503, "IA de imagem indisponível agora"); // o celular guarda e tenta depois
  if (/^IRRELEVANTE/i.test(desc!)) return { ok: true, relevante: false };
  const texto = `[Imagem${legenda ? `: ${legenda}` : ""}] ${desc}`;
  await sql`insert into sol.items(source,ext_id,sender,subject,text,received_at)
    values('whatsapp', ${"wa:" + id}, ${de}, ${grupo ? `Grupo ${grupo}` : "Imagem no WhatsApp"}, ${texto.slice(0, 3000)}, ${Number(body.quando) || Date.now()})
    on conflict (ext_id) do nothing`;
  return { ok: true, relevante: true, parelheiros: /BASE PARELHEIROS/i.test(desc!) };
});
// Avisos do próprio aplicativo (não são mensagens de gente): nunca viram tarefa nem alerta
const LIXO = /^(procurando novas mensagens|verificando (novas )?mensagens|conectando|reconectando|aguardando (rede|conex)|backup|sincroniz|atualizando|baixando|enviando (mensagem|arquivo)|\d+ (novas )?mensagens? (de|em) \d+ conversas?|chamada (perdida|de voz|de vídeo)|tocando|em chamada|reunião em andamento|whatsapp web (está )?ativo)/i;
// Localização aproximada do celular (para a previsão do tempo)
on("POST", "/api/app/local", "app", async ({ body }) => {
  const lat = Number(body.lat), lon = Number(body.lon);
  if (Number.isFinite(lat) && Number.isFinite(lon)) await setS("local", { lat: Math.round(lat * 100) / 100, lon: Math.round(lon * 100) / 100, nome: String(body.nome || "").slice(0, 60) });
  return { ok: true };
});
// Confirmação do celular para "responder no WhatsApp"
on("POST", "/api/app/resposta", "app", async ({ body }) => {
  await setS(`resp_${Number(body.id)}`, { ok: !!body.ok, motivo: String(body.motivo || "").slice(0, 200), para: String(body.para || "").slice(0, 120), conversas: (body.conversas || []).slice(0, 15).map((x: unknown) => String(x).slice(0, 80)) });
  return { ok: true };
});
// Chave de assinatura do app para o GitHub (sem segredo guardado no GitHub):
// só entrega se o pedido vier com um token OIDC do próprio repositório, ramo main.
on("POST", "/ci/keystore", null, async ({ req }) => {
  const { createRemoteJWKSet, jwtVerify } = await import("npm:jose@5.9.6");
  const tok = (req.headers.get("authorization") || "").replace(/^Bearer\s+/i, "");
  if (!tok) fail(401, "sem token");
  const jwks = createRemoteJWKSet(new URL("https://token.actions.githubusercontent.com/.well-known/jwks"));
  const { payload } = await jwtVerify(tok, jwks, { issuer: "https://token.actions.githubusercontent.com", audience: "orbita-sol" }).catch(() => fail(401, "token inválido"));
  if (payload.repository !== "jorgeladeira08/orbita-sol" || payload.ref !== "refs/heads/main") fail(403, "repositório não autorizado");
  return { keystore: await getS("ci_keystore") };
});
// Diagnóstico do app (para entender falhas no celular sem ver a tela)
on("POST", "/api/app/diagnostico", "app", async ({ body }) => {
  const atual = ((await getS<any[]>("diag", [])) || []).slice(-29);
  atual.push({ quando: isoLocal(), evento: String(body.evento || "").slice(0, 60), detalhe: String(body.detalhe || "").slice(0, 600), versao: String(body.versao || "") });
  await setS("diag", atual);
  return { ok: true };
});
// Agenda lida do calendário do celular (Outlook sincronizado no aparelho)
on("POST", "/api/app/agenda", "app", async ({ body }) => {
  const evs = (body.eventos || []).slice(0, 300);
  const a = Number(body.de) || startOfDay() - DAY, b = Number(body.ate) || startOfDay() + 8 * DAY;
  await sql`delete from sol.events where id like 'cel:%' and start_at >= ${a} and start_at < ${b}`;
  for (const e of evs) {
    const ini = Number(e.inicio), fim = Number(e.fim);
    if (!ini || !fim) continue;
    await sql`insert into sol.events(id,subject,start_at,end_at,online,organizer)
      values(${"cel:" + String(e.id).slice(0, 100)}, ${String(e.titulo || "(sem título)").slice(0, 200)}, ${ini}, ${fim}, ${!!e.online}, ${String(e.organizador || "").slice(0, 120)})
      on conflict (id) do update set subject=excluded.subject, start_at=excluded.start_at, end_at=excluded.end_at`;
  }
  await setS("agenda_celular", Date.now());
  return { ok: true, eventos: evs.length };
});

// Painel (desktop)
on("GET", "/api/painel/sessao", null, async ({ req }) => ({ logado: await panelOk(req), nome: await userName(), configurar: await needsSetup() }));
on("POST", "/auth/configurar", null, async ({ body }) => {
  if (!(await needsSetup())) fail(409, "O painel já foi configurado. Entre com sua senha.");
  const senha = String(body.senha || ""), key = String(body.claude || "").trim();
  if (senha.length < 8) fail(400, "A senha precisa ter pelo menos 8 caracteres.");
  if (key) validKeys(key); else if (!(await iaKey())) fail(400, "Cole a chave da IA.");
  await setS("painel_hash", await hashPass(senha)); if (key) await setS("cfg_claude", key);
  if (body.nome) await setS("cfg_nome", String(body.nome).trim().slice(0, 60));
  return { ok: true, token: await panelToken() };
});
on("POST", "/auth/entrar", null, async ({ body }) => {
  const t = (await getS<any>("login_tries", { n: 0, ate: 0 }))!;
  if (t.ate > Date.now()) fail(429, "Muitas tentativas. Espere alguns minutos.");
  const h = await getS<string>("painel_hash");
  const ok = !!h && String(body.usuario || "").trim().toLowerCase() === "admin" && (await same(await hashPass(String(body.senha || ""), h.split(":")[0]), h));
  if (!ok) { t.n++; if (t.n >= 5) { t.ate = Date.now() + 10 * 60000; t.n = 0; } await setS("login_tries", t); fail(401, "Usuário ou senha incorretos."); }
  await setS("login_tries", { n: 0, ate: 0 });
  return { ok: true, token: await panelToken() };
});
on("GET", "/api/painel/semanas", "painel", () => lastWeeks(8));
on("GET", "/api/painel/semana", "painel", ({ url }) => weekWithTips(Number(url.searchParams.get("inicio")) || startOfWeek()));
on("GET", "/api/painel/exportar", "painel", async ({ url }) => exportWeek(await weekWithTips(Number(url.searchParams.get("inicio")) || startOfWeek()), url.searchParams.get("formato") || "csv"));
on("GET", "/api/painel/conexoes", "painel", async ({ url }) => {
  const base = `${Deno.env.get("SUPABASE_URL")}/functions/v1/sol`;
  const visto = (await getS<number>("celular_visto", 0))!;
  return {
    microsoft: await msStatus(), msClientId: await msClientId(), ia: (await provedores()) || false, voz: !!(await getS<any>("cfg_azure"))?.key,
    gestao: await gestaoAtiva(), ultimaLeitura: await getS("ultima_leitura", 0), log: await getS("log_leitura"),
    celular: {
      conectado: Date.now() - visto < 3 * 60000, vistoEm: visto,
      ...Object.fromEntries(["whatsapp", "outlook", "teams"].map((o) => [o, 0])),
      ...Object.fromEntries((await sql`select source, count(*) n from sol.items where received_at>${Date.now() - DAY} group by source`).map((r: any) => [r.source, Number(r.n)])),
      agenda: await getS("agenda_celular", 0),
    },
    pareamento: { servidor: base, token: await getS("app_token"), link: `orbita://parear?s=${encodeURIComponent(base)}&t=${encodeURIComponent((await getS<string>("app_token"))!)}` },
    apk: "https://github.com/jorgeladeira08/orbita-sol/releases/latest/download/Sol.apk", origem: url.origin,
  };
});
on("POST", "/api/painel/microsoft/id", "painel", async ({ body }) => {
  const id = String(body.id || "").trim();
  if (!/^[0-9a-f-]{36}$/i.test(id)) fail(400, "O ID tem o formato 00000000-0000-0000-0000-000000000000");
  await setS("ms_client_id", id); await setS("ms_tok", null); await setS("ms_conta", null);
  return { ok: true };
});
on("POST", "/api/painel/microsoft/conectar", "painel", () => msStart());
on("POST", "/api/painel/ler-agora", "painel", () => cycle(true));
on("POST", "/api/painel/claude", "painel", async ({ body }) => {
  const k = String(body.chave || "").trim(); validKeys(k);
  await setS("cfg_claude", k); return { ok: true };
});
on("GET", "/api/painel/memoria", "painel", async () => ({
  itens: (await sql`select id,tipo,texto,fonte,peso,atualizado from sol.memoria where ativo order by fonte='voce' desc, peso desc, atualizado desc limit 80`)
    .map((m: any) => ({ id: m.id, tipo: m.tipo, texto: m.texto, fonte: m.fonte, peso: m.peso, quando: ddmm(m.atualizado) })),
  rotina: (await getS("rotina", "")) || "", aprendidoEm: await getS("aprendido_em_ms", 0),
}));
on("POST", "/api/painel/memoria/remover", "painel", async ({ body }) => { await sql`update sol.memoria set ativo=false, atualizado=${Date.now()} where id=${Number(body.id)}`; return { ok: true }; });
on("POST", "/api/painel/memoria/ensinar", "painel", async ({ body }) => lembrar(String(body.texto || ""), String(body.tipo || "preferencia"), "voce"));
on("POST", "/api/painel/aprender", "painel", () => aprender());
on("POST", "/api/painel/voz", "painel", async ({ body }) => {
  await setS("cfg_azure", body.key ? { key: String(body.key).trim(), region: String(body.region || "eastus").trim(), voz: "pt-BR-ThalitaNeural" } : null); return { ok: true };
});

// Relógio (pg_cron a cada 10 minutos)
on("POST", "/cron/tick", "cron", async () => {
  // @ts-ignore EdgeRuntime existe no Supabase
  EdgeRuntime.waitUntil(tick().catch((e) => console.error("tick", e)));
  return { ok: true };
});
on("GET", "/saude", null, async () => ({ ok: true, banco: Number((await sql`select count(*) n from sol.settings`)[0].n) > 0 }));

const CORS = { "Access-Control-Allow-Origin": "*", "Access-Control-Allow-Headers": "authorization, content-type, x-cron-secret", "Access-Control-Allow-Methods": "GET, POST, OPTIONS" };
const json = (status: number, data: unknown) => new Response(JSON.stringify(data), { status, headers: { ...CORS, "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store" } });

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: CORS });
  const url = new URL(req.url);
  const path = url.pathname.replace(/^\/(functions\/v1\/)?sol/, "") || "/";
  try {
    for (const r of routes) {
      const m = r.method === req.method && path.match(r.re);
      if (!m) continue;
      if (r.auth === "app" && !(await appOk(req))) fail(401, "token do app inválido");
      if (r.auth === "painel" && !(await panelOk(req))) fail(401, "faça login");
      if (r.auth === "cron" && !(await same(req.headers.get("x-cron-secret") || "", (await getS<string>("cron_secret"))!))) fail(401, "não autorizado");
      let body: any = {};
      if (req.method === "POST") { try { body = await req.json(); } catch { body = {}; } }
      return json(200, await r.h({ req, url, body, params: (m.groups || {}) as Record<string, string> }));
    }
    fail(404, "não encontrado");
  } catch (e) {
    const st = e instanceof HttpErr ? e.status : 500;
    if (st >= 500) console.error(req.method, path, e);
    return json(st, { erro: st < 500 ? (e as Error).message : `Erro interno: ${(e as Error).message}`.slice(0, 300) });
  }
  return json(404, { erro: "não encontrado" });
});
