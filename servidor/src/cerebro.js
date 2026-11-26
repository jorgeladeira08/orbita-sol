// Cérebro da Sol: triagem das mensagens (tarefas, prazos, temas, importância)
// e a conversa por voz, com ferramentas para agir e busca na internet.
import { cfg } from './config.js';
import { q, one, run, getS, setS } from './db.js';
import { DAY, HOUR, hm, ddmm, weekday, isoLocal, prazoLabel, period, startOfDay, addDays, atTime } from './tempo.js';

const SRC = { outlook: 'Outlook', teams: 'Teams', whatsapp: 'WhatsApp', sol: 'Sol' };
const RANK = { alta: 0, media: 1, baixa: 2 };

export async function claude(body) {
  if (!cfg.anthropicKey) throw new Error('ANTHROPIC_API_KEY não configurada');
  const r = await fetch('https://api.anthropic.com/v1/messages', {
    method: 'POST',
    headers: { 'content-type': 'application/json', 'x-api-key': cfg.anthropicKey, 'anthropic-version': '2023-06-01' },
    body: JSON.stringify(body),
  });
  const j = await r.json();
  if (!r.ok) throw new Error(`Claude ${r.status}: ${(j.error?.message || JSON.stringify(j)).slice(0, 300)}`);
  return j;
}

/* ------------------------------------------------------------------ */
/* 1. Triagem: transforma mensagens novas em tarefas, avisos e temas   */
/* ------------------------------------------------------------------ */
const TRIAGEM = () => `Você é o motor de triagem da Sol, assistente pessoal de ${cfg.userName || 'um profissional'}. Você recebe mensagens novas do Outlook, Teams e WhatsApp e NÃO pode deixar nada passar.
Para cada mensagem identifique pedidos, compromissos e prazos, e também temas citados de passagem (por exemplo, um assunto no fim de um email ou no meio de uma conversa) que exijam ação ou decisão do usuário.
Importância:
- alta: prazo em até 24h, pedido de cliente ou de liderança/diretoria, palavras como urgente/hoje/agora/ASAP, risco de prejuízo.
- media: prazo em até 3 dias, afeta outra tarefa, compromisso pessoal com data.
- baixa: sem prazo, informativo, reconhecimento.
Prazo: converta referências ("até quinta", "amanhã às 10h", "fim do dia") em data e hora ISO 8601 com fuso, a partir de agora. Fim do dia = 18:00. Sem prazo = null.
Não duplique: se a mensagem trata de uma tarefa já aberta, use atualiza_tarefa_id com o id dela.
Mensagens sem ação (avisos, confirmações, elogios) entram com informativo=true. Elogios ou reconhecimentos ao usuário: também reconhecimento=true.
Ignore propaganda, newsletters, spam e mensagens automáticas sem relevância (não as liste).
Títulos curtos, começando com verbo, em português.`;

const REGISTRAR = {
  name: 'registrar',
  description: 'Registra as tarefas, avisos e temas encontrados nas mensagens.',
  input_schema: {
    type: 'object',
    properties: {
      itens: {
        type: 'array',
        items: {
          type: 'object',
          properties: {
            mensagens: { type: 'array', items: { type: 'integer' }, description: 'ids das mensagens de origem' },
            titulo: { type: 'string' },
            tema: { type: 'string', description: 'assunto em até 5 palavras' },
            prazo: { type: ['string', 'null'] },
            importancia: { type: 'string', enum: ['alta', 'media', 'baixa'] },
            motivo: { type: 'string', description: 'por que essa importância, em até 12 palavras' },
            informativo: { type: 'boolean' },
            reconhecimento: { type: 'boolean' },
            atualiza_tarefa_id: { type: ['integer', 'null'] },
          },
          required: ['mensagens', 'titulo', 'tema', 'importancia', 'motivo', 'informativo'],
        },
      },
    },
    required: ['itens'],
  },
};

// Processa mensagens ainda não lidas pela IA. Retorna as tarefas novas.
export async function processNew() {
  const created = [];
  for (let lote = 0; lote < 4; lote++) {
    const items = q('SELECT * FROM items WHERE processed=0 ORDER BY received_at LIMIT 30');
    if (!items.length) break;
    const open = q("SELECT id,title,due_at FROM tasks WHERE status='aberta'")
      .map(t => ({ id: t.id, titulo: t.title, prazo: prazoLabel(t.due_at) }));
    const content = `Agora: ${isoLocal()} (${weekday(Date.now())}).
Tarefas abertas: ${JSON.stringify(open)}

Mensagens novas:
${items.map(i => `[${i.id}] ${SRC[i.source]} | de: ${i.sender} | ${i.subject} | ${ddmm(i.received_at)} ${hm(i.received_at)}\n${String(i.text).slice(0, 2500)}`).join('\n---\n')}`;
    const res = await claude({
      model: cfg.modelFast, max_tokens: 4000, system: TRIAGEM(),
      messages: [{ role: 'user', content }],
      tools: [REGISTRAR], tool_choice: { type: 'tool', name: 'registrar' },
    });
    const itens = res.content.find(b => b.type === 'tool_use')?.input?.itens || [];
    for (const it of itens) {
      const origin = items.filter(i => (it.mensagens || []).includes(i.id));
      const src = origin[0] || {};
      const due = it.prazo ? Date.parse(it.prazo) || null : null;
      const fontes = origin.map(o => `${SRC[o.source]}: ${o.sender}`).join(', ') || SRC[src.source] || '';
      const evidence = origin.map(o => `${SRC[o.source]} de ${o.sender}, ${ddmm(o.received_at)}: ${o.subject}`).join(' | ');
      const now = Date.now();

      const upd = it.atualiza_tarefa_id && one("SELECT * FROM tasks WHERE id=? AND status='aberta'", it.atualiza_tarefa_id);
      if (upd) {
        const imp = RANK[it.importancia] < RANK[upd.importance] ? it.importancia : upd.importance;
        run('UPDATE tasks SET due_at=COALESCE(?,due_at), importance=?, reason=?, evidence=? WHERE id=?',
          due, imp, it.motivo, [upd.evidence, evidence].filter(Boolean).join(' | '), upd.id);
        continue;
      }
      if (it.informativo) {
        const n = run('INSERT INTO notices(title,source,sender,importance,reason,recognition,created_at) VALUES(?,?,?,?,?,?,?)',
          it.titulo, src.source || 'outlook', src.sender || '', it.importancia, it.motivo, it.reconhecimento ? 1 : 0, now);
        run('INSERT INTO themes(name,sources,needs_action,notice_id,created_at) VALUES(?,?,0,?,?)', it.tema, fontes, n.lastInsertRowid, now);
        continue;
      }
      const t = run(`INSERT INTO tasks(title,source,sender,theme,due_at,importance,reason,created_at,item_ids,evidence)
                     VALUES(?,?,?,?,?,?,?,?,?,?)`,
        it.titulo, src.source || 'outlook', src.sender || '', it.tema, due, it.importancia, it.motivo, now,
        JSON.stringify(it.mensagens || []), evidence);
      run('INSERT INTO themes(name,sources,needs_action,task_id,created_at) VALUES(?,?,1,?,?)', it.tema, fontes, t.lastInsertRowid, now);
      created.push(one('SELECT * FROM tasks WHERE id=?', t.lastInsertRowid));
    }
    const ids = items.map(i => i.id);
    run(`UPDATE items SET processed=1 WHERE id IN (${ids.map(() => '?').join(',')})`, ...ids);
  }
  return created;
}

/* ------------------------------------------------------------------ */
/* 2. Ações (usadas pela conversa e pelo app)                          */
/* ------------------------------------------------------------------ */
export function deferTo(para) {
  const now = Date.now();
  if (para === 'uma_hora') return now + HOUR;
  if (para === 'segunda') { let d = addDays(startOfDay(), 1); while (new Date(d).getDay() !== 1) d = addDays(d, 1); return atTime(d, '09:00'); }
  if (para === 'amanha' || !para) return atTime(addDays(startOfDay(), 1), '09:00');
  const p = Date.parse(para);
  return Number.isNaN(p) ? atTime(addDays(startOfDay(), 1), '09:00') : p;
}

export const acoes = {
  concluir(id) {
    const t = one('SELECT * FROM tasks WHERE id=?', id);
    if (!t) throw new Error('tarefa não encontrada');
    run("UPDATE tasks SET status='feita', done_at=? WHERE id=?", Date.now(), id);
    return { ok: true, titulo: t.title, no_prazo: !t.due_at || Date.now() <= t.due_at };
  },
  reabrir(id) { run("UPDATE tasks SET status='aberta', done_at=NULL WHERE id=?", id); return { ok: true }; },
  adiar(id, para) {
    const t = one('SELECT * FROM tasks WHERE id=?', id);
    if (!t) throw new Error('tarefa não encontrada');
    const due = deferTo(para);
    run('UPDATE tasks SET due_at=?, deferred=1, reminded=0, reason=? WHERE id=?', due, 'Adiada por você', id);
    return { ok: true, titulo: t.title, novo_prazo: prazoLabel(due) };
  },
  criar({ titulo, prazo, importancia }) {
    const imp = ['alta', 'media', 'baixa'].includes(importancia) ? importancia : 'media';
    const due = prazo ? Date.parse(prazo) || null : null;
    const r = run('INSERT INTO tasks(title,source,sender,theme,due_at,importance,reason,created_at,evidence) VALUES(?,?,?,?,?,?,?,?,?)',
      String(titulo).slice(0, 120), 'sol', 'Você', 'Pedido por voz', due, imp, 'Criada por você', Date.now(), 'Criada por voz com a Sol');
    return { ok: true, id: Number(r.lastInsertRowid), prazo: prazoLabel(due) };
  },
  abertosHoje() {
    const end = startOfDay() + DAY;
    return q("SELECT id,title,due_at,importance FROM tasks WHERE status='aberta' AND due_at IS NOT NULL AND due_at<? ORDER BY due_at", end)
      .map(t => ({ id: t.id, titulo: t.title, prazo: prazoLabel(t.due_at), importancia: t.importance }));
  },
};

export function searchMessages(termo) {
  const words = String(termo || '').toLowerCase().split(/\s+/).filter(w => w.length > 2).slice(0, 5);
  if (!words.length) return [];
  const since = Date.now() - 45 * DAY;
  const cond = words.map(() => '(lower(sender) LIKE ? OR lower(subject) LIKE ? OR lower(text) LIKE ?)').join(' OR ');
  const args = words.flatMap(w => [`%${w}%`, `%${w}%`, `%${w}%`]);
  return q(`SELECT * FROM items WHERE received_at>? AND (${cond}) ORDER BY received_at DESC LIMIT 8`, since, ...args)
    .map(i => ({ origem: SRC[i.source], de: i.sender, quando: `${ddmm(i.received_at)} ${hm(i.received_at)}`, assunto: i.subject, trecho: String(i.text).slice(0, 600) }));
}

/* ------------------------------------------------------------------ */
/* 3. Conversa por voz                                                 */
/* ------------------------------------------------------------------ */
const HUMOR = { manha: 'animada', tarde: 'leve e focada', noite: 'tranquila' };

const SOL = () => `Você é a Sol, assistente pessoal de voz de ${cfg.userName || 'seu usuário'} no app Órbita (Android).
Personalidade: jovem, leve, calorosa e direta; português do Brasil informal ("tá", "bora", "pra"). Agora é ${weekday(Date.now())}, ${isoLocal()}; seu tom neste horário é ${HUMOR[period()]}.
Sua resposta será FALADA em voz alta: frases curtas, sem markdown, listas, emojis, links ou símbolos. Em geral até 3 frases. Para explicações ou resultados de pesquisa, até 120 palavras, indo direto ao ponto.
Você tem autonomia: use as ferramentas para agir (ver o dia, buscar nos emails/Teams/WhatsApp, criar, concluir e adiar tarefas, fechar o dia, pausar ou retomar a gestão) e pesquise na internet sempre que a pergunta envolver informação atual, fatos que você não tem certeza, preços, notícias, endereços ou o usuário pedir. Confirme em uma frase o que você fez.
Nunca invente mensagens, pessoas, prazos ou números. Se não encontrar, diga.
Dê sugestões práticas de como otimizar o tempo quando fizer sentido.
Se o usuário parecer cansado, ansioso ou sobrecarregado, comece a resposta com a marca #apoio, acolha primeiro e ofereça aliviar a agenda. Se ele contou uma conquista ou concluiu algo, comece com #elogio e comemore. Caso contrário, sem marca.`;

const TOOLS = [
  { name: 'ver_dia', description: 'Agenda de hoje, tarefas abertas com prazo, avisos recentes e temas encontrados.', input_schema: { type: 'object', properties: {} } },
  { name: 'buscar_mensagens', description: 'Busca nos emails do Outlook, chats do Teams e conversas do WhatsApp por palavras-chave (pessoa, assunto, tema).', input_schema: { type: 'object', properties: { termo: { type: 'string' } }, required: ['termo'] } },
  { name: 'criar_tarefa', description: 'Cria uma tarefa.', input_schema: { type: 'object', properties: { titulo: { type: 'string' }, prazo: { type: ['string', 'null'], description: 'ISO 8601 com fuso, ou null' }, importancia: { type: 'string', enum: ['alta', 'media', 'baixa'] } }, required: ['titulo', 'importancia'] } },
  { name: 'concluir_tarefa', description: 'Marca uma tarefa como concluída (vira evidência no relatório).', input_schema: { type: 'object', properties: { id: { type: 'integer' } }, required: ['id'] } },
  { name: 'adiar_tarefa', description: 'Adia uma tarefa por decisão do usuário.', input_schema: { type: 'object', properties: { id: { type: 'integer' }, para: { type: 'string', description: 'uma_hora, amanha, segunda ou data ISO 8601' } }, required: ['id', 'para'] } },
  { name: 'fechar_dia', description: 'Lista o que tinha prazo até hoje e continua aberto.', input_schema: { type: 'object', properties: {} } },
  { name: 'gestao', description: 'Pausa (modo folga) ou retoma a leitura automática a cada 10 minutos.', input_schema: { type: 'object', properties: { ativa: { type: 'boolean' } }, required: ['ativa'] } },
];

const EXEC = {
  ver_dia: () => {
    const d0 = startOfDay(), d1 = d0 + DAY;
    return {
      agenda: q('SELECT subject,start_at,end_at FROM events WHERE start_at>=? AND start_at<? ORDER BY start_at', d0, d1)
        .map(e => `${hm(e.start_at)}-${hm(e.end_at)} ${e.subject}`),
      tarefas_abertas: q("SELECT * FROM tasks WHERE status='aberta' ORDER BY COALESCE(due_at, 9e15) LIMIT 25")
        .map(t => ({ id: t.id, titulo: t.title, de: t.sender, origem: SRC[t.source], prazo: prazoLabel(t.due_at), importancia: t.importance })),
      concluidas_hoje: one("SELECT count(*) n FROM tasks WHERE status='feita' AND done_at>=?", d0).n,
      avisos: q('SELECT title,importance FROM notices WHERE created_at>=? ORDER BY id DESC LIMIT 8', d0 - DAY).map(n => n.title),
    };
  },
  buscar_mensagens: ({ termo }) => { const r = searchMessages(termo); return r.length ? r : { resultado: 'nada encontrado' }; },
  criar_tarefa: i => acoes.criar(i),
  concluir_tarefa: ({ id }) => acoes.concluir(id),
  adiar_tarefa: ({ id, para }) => acoes.adiar(id, para),
  fechar_dia: () => ({ abertos: acoes.abertosHoje() }),
  gestao: ({ ativa }) => { setS('gestao', !!ativa); return { ok: true, gestao: ativa ? 'ativa' : 'modo folga' }; },
};

function history() {
  const rows = q('SELECT role,text FROM chat ORDER BY id DESC LIMIT 12').reverse();
  const msgs = [];
  for (const r of rows) {
    const role = r.role === 'eu' ? 'user' : 'assistant';
    if (!msgs.length && role !== 'user') continue;
    if (msgs.length && msgs[msgs.length - 1].role === role) msgs[msgs.length - 1].content += `\n${r.text}`;
    else msgs.push({ role, content: r.text });
  }
  if (msgs.length && msgs[msgs.length - 1].role === 'user') msgs.pop();
  return msgs;
}

export async function converse(texto) {
  const msgs = [...history(), { role: 'user', content: texto }];
  run('INSERT INTO chat(role,text,at) VALUES(?,?,?)', 'eu', texto, Date.now());
  const tools = [
    ...TOOLS,
    { type: cfg.webSearchTool, name: 'web_search', max_uses: 3,
      user_location: { type: 'approximate', country: 'BR', timezone: process.env.TZ || 'America/Sao_Paulo' } },
  ];
  let res = null;
  for (let i = 0; i < 8; i++) {
    res = await claude({ model: cfg.modelChat, max_tokens: 1200, system: SOL(), messages: msgs, tools });
    msgs.push({ role: 'assistant', content: res.content });
    if (res.stop_reason === 'pause_turn') continue;
    if (res.stop_reason !== 'tool_use') break;
    const results = [];
    for (const b of res.content) {
      if (b.type !== 'tool_use') continue;
      let out;
      try { out = await EXEC[b.name](b.input || {}); } catch (e) { out = { erro: e.message }; }
      results.push({ type: 'tool_result', tool_use_id: b.id, content: JSON.stringify(out) });
    }
    msgs.push({ role: 'user', content: results });
  }
  const raw = (res?.content || []).filter(b => b.type === 'text').map(b => b.text).join('').trim();
  const fontes = [...new Set((res?.content || []).flatMap(b => (b.citations || []).map(c => c.url)).filter(Boolean))].slice(0, 3);
  const humor = /^\s*#apoio/i.test(raw) ? 'apoio' : /^\s*#elogio/i.test(raw) ? 'elogio' : null;
  const texto2 = raw.replace(/^\s*#(apoio|elogio)\s*/i, '').replace(/[*_#`]/g, '').trim() || 'Pronto!';
  run('INSERT INTO chat(role,text,at) VALUES(?,?,?)', 'sol', texto2, Date.now());
  return { texto: texto2, humor, fontes };
}

/* ------------------------------------------------------------------ */
/* 4. Dicas da semana para o relatório                                 */
/* ------------------------------------------------------------------ */
export async function weeklyTips(m, prev) {
  const res = await claude({
    model: cfg.modelFast, max_tokens: 1200,
    system: 'Você é a Sol, assistente de produtividade. Analise os números da semana do usuário e escreva 4 dicas práticas e específicas para a próxima semana, em português, citando os números. Seja honesto: aponte o que piorou também.',
    messages: [{ role: 'user', content: `Semana atual: ${JSON.stringify({ ...m, evidencias: m.evidencias.length })}\nSemana anterior: ${JSON.stringify(prev ? { ...prev, evidencias: prev.evidencias.length } : null)}` }],
    tools: [{ name: 'dicas', description: 'Registra as dicas', input_schema: { type: 'object', properties: { dicas: { type: 'array', items: { type: 'object', properties: { titulo: { type: 'string' }, texto: { type: 'string' } }, required: ['titulo', 'texto'] } } }, required: ['dicas'] } }],
    tool_choice: { type: 'tool', name: 'dicas' },
  });
  return res.content.find(b => b.type === 'tool_use')?.input?.dicas || [];
}
