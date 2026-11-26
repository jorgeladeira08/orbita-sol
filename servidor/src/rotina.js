// A rotina da Sol: lê tudo a cada 10 minutos (mesmo com seu computador desligado),
// avisa o que é importante, lembra prazos, dá bom dia, faz o fechamento do dia e as dicas da semana.
import { cfg } from './config.js';
import { q, one, run, getS, setS } from './db.js';
import { DAY, HOUR, hm, startOfDay, startOfWeek, atTime, prazoLabel, period } from './tempo.js';
import { pullMicrosoft } from './microsoft.js';
import { processNew, acoes } from './cerebro.js';
import { push } from './push.js';
import { weekWithTips } from './relatorios.js';

const SRC = { outlook: 'Outlook', teams: 'Teams', whatsapp: 'WhatsApp', sol: 'Sol' };
let running = false;

export const gestaoAtiva = () => getS('gestao', true);

export async function cycle(force = false) {
  if (running || (!force && !gestaoAtiva())) return null;
  running = true;
  const t0 = Date.now();
  const log = { inicio: new Date(t0).toISOString() };
  try {
    const since = getS('ultima_leitura', t0 - DAY);
    try { log.microsoft = await pullMicrosoft(since); } catch (e) { log.microsoftErro = e.message; console.error('[microsoft]', e.message); }
    setS('ultima_leitura', t0 - 60 * 1000); // 1 min de sobreposição para não perder nada
    let novas = [];
    if (cfg.anthropicKey) {
      try { novas = await processNew(); } catch (e) { log.triagemErro = e.message; console.error('[triagem]', e.message); }
    }
    log.novas = novas.length;
    await notifyNew(novas);
    await remindDue();
  } finally {
    setS('proxima_leitura', t0 + cfg.intervalMin * 60 * 1000);
    setS('log_leitura', log);
    running = false;
  }
  console.log('[leitura]', JSON.stringify(log));
  return log;
}

async function notifyNew(novas) {
  const altas = novas.filter(t => t.importance === 'alta');
  for (const t of altas) {
    await push({ tipo: 'alerta', nivel: 'alta', id: t.id, titulo: t.title, texto: `${t.sender ? `${t.sender} · ` : ''}${SRC[t.source]} · ${prazoLabel(t.due_at)}. ${t.reason}` });
    run('UPDATE tasks SET alerted=1 WHERE id=?', t.id);
  }
  const outras = novas.filter(t => t.importance !== 'alta');
  if (outras.length) {
    await push({
      tipo: 'aviso', nivel: outras.some(t => t.importance === 'media') ? 'media' : 'baixa',
      titulo: outras.length === 1 ? outras[0].title : `${outras.length} novas tarefas`,
      texto: outras.slice(0, 4).map(t => `${t.title} (${prazoLabel(t.due_at)})`).join(' · '),
    });
  }
}

// Lembra 1 hora antes do prazo. Nada passa: atrasadas também são lembradas uma vez.
async function remindDue() {
  const now = Date.now();
  const due = q("SELECT * FROM tasks WHERE status='aberta' AND reminded=0 AND due_at IS NOT NULL AND due_at<=?", now + HOUR);
  for (const t of due) {
    await push({
      tipo: t.importance === 'alta' ? 'alerta' : 'aviso', nivel: t.importance, id: t.id,
      titulo: t.due_at < now ? `Atrasada: ${t.title}` : `Prazo às ${hm(t.due_at)}: ${t.title}`,
      texto: `${t.sender ? `${t.sender} · ` : ''}${t.reason || ''}`,
    });
    run('UPDATE tasks SET reminded=1 WHERE id=?', t.id);
  }
}

async function goodMorning() {
  const d0 = startOfDay();
  const ev = q('SELECT * FROM events WHERE start_at>=? AND start_at<? ORDER BY start_at', d0, d0 + DAY);
  const hoje = acoes.abertosHoje();
  const altas = hoje.filter(t => t.importancia === 'alta').length;
  await push({
    tipo: 'bomdia', nivel: 'baixa', titulo: 'Bom dia! Seu dia está organizado',
    texto: `${hoje.length} entregas com prazo hoje${altas ? `, ${altas} de alta importância` : ''} e ${ev.length} compromissos${ev[0] ? `. Primeiro: ${hm(ev[0].start_at)} ${ev[0].subject}` : ''}.`,
  });
}

async function closeDay() {
  const abertos = acoes.abertosHoje();
  await push({
    tipo: 'fechamento', nivel: abertos.length ? 'media' : 'baixa', titulo: 'Fechamento do dia',
    texto: abertos.length
      ? `Ficou ${abertos.length === 1 ? '1 item' : `${abertos.length} itens`} de hoje: ${abertos.slice(0, 4).map(t => t.titulo).join('; ')}. Fazer agora ou deixar para amanhã?`
      : 'Tudo que tinha prazo hoje foi feito. Que dia!',
  });
}

// Relógio interno: confere a cada 30 segundos o que precisa rodar
export function startClock() {
  const tick = async () => {
    const now = Date.now(), today = startOfDay(), key = new Date(today).toDateString();
    try {
      if (gestaoAtiva() && now >= getS('proxima_leitura', 0)) await cycle();
      if (gestaoAtiva() && new Date(now).getDay() % 6 !== 0) {
        if (now >= atTime(today, cfg.briefing) && getS('bomdia_em') !== key) { setS('bomdia_em', key); await goodMorning(); }
        if (now >= atTime(today, cfg.closing) && getS('fechamento_em') !== key) { setS('fechamento_em', key); await closeDay(); }
      }
      if (new Date(now).getDay() === 5 && now >= atTime(today, '18:00') && getS('dicas_em') !== key) {
        setS('dicas_em', key); await weekWithTips(startOfWeek());
      }
    } catch (e) { console.error('[relógio]', e.message); }
  };
  setInterval(tick, 30 * 1000);
  setTimeout(tick, 3000);
}

// Resumo do dia para o app
const SAUDACAO = {
  manha: (n, a) => ['Bom dia!', n ? `Bora? Hoje tem ${n} ${n === 1 ? 'entrega' : 'entregas'} com prazo${a ? `, ${a} importante${a > 1 ? 's' : ''} de verdade` : ''}. Começamos pela mais importante?` : 'Nada com prazo hoje. Que tal adiantar algo da semana?'],
  tarde: (n, a, f) => ['Boa tarde!', `Você já fechou ${f} ${f === 1 ? 'tarefa' : 'tarefas'}, tá indo bem! ${n ? `Faltam ${n} com prazo hoje. Uma de cada vez.` : 'Nada mais com prazo hoje.'}`],
  noite: (n, a, f, p) => ['Boa noite', `Dia produtivo: ${f} ${f === 1 ? 'tarefa concluída' : 'tarefas concluídas'}. Deixei ${p} pendências organizadas pra amanhã, pode descansar.`],
};

export function today() {
  const now = Date.now(), d0 = startOfDay(), d1 = d0 + DAY;
  const taskOut = t => ({
    id: t.id, titulo: t.title, origem: t.source, de: t.sender || '', prazo: prazoLabel(t.due_at), prazoMs: t.due_at || 0,
    importancia: t.importance, motivo: t.reason || '', feita: t.status === 'feita', adiada: !!t.deferred, tema: t.theme || '',
  });
  const tarefas = q(`SELECT * FROM tasks WHERE status='aberta' OR (status='feita' AND done_at>=?)
     ORDER BY status='feita', CASE importance WHEN 'alta' THEN 0 WHEN 'media' THEN 1 ELSE 2 END, COALESCE(due_at, 9e15) LIMIT 80`, d0).map(taskOut);
  const agenda = [
    ...q('SELECT * FROM events WHERE start_at>=? AND start_at<? ORDER BY start_at', d0, d1)
      .map(e => ({ inicio: hm(e.start_at), inicioMs: e.start_at, titulo: e.subject, tipo: /foco|focus/i.test(e.subject) ? 'foco' : 'reuniao', detalhe: e.online ? 'Reunião no Teams' : 'Compromisso' })),
    ...tarefas.filter(t => !t.feita && t.prazoMs >= d0 && t.prazoMs < d1)
      .map(t => ({ inicio: hm(t.prazoMs), inicioMs: t.prazoMs, titulo: `Prazo: ${t.titulo}`, tipo: 'prazo', detalhe: `${t.importancia === 'alta' ? 'Alta' : t.importancia === 'media' ? 'Média' : 'Baixa'} · ${SRC[t.origem] || ''}` })),
  ].sort((a, b) => a.inicioMs - b.inicioMs);
  const temas = q('SELECT * FROM themes WHERE created_at>=? ORDER BY id DESC LIMIT 40', d0).map(th => {
    const t = th.task_id ? one('SELECT * FROM tasks WHERE id=?', th.task_id) : null;
    return {
      id: th.id, tema: th.name, fontes: th.sources || '',
      status: t ? (t.status === 'feita' ? 'Concluída' : `Tarefa · ${prazoLabel(t.due_at)}`) : 'Sem ação necessária',
      podeCriar: !t,
    };
  });
  const avisos = q('SELECT * FROM notices WHERE created_at>=? ORDER BY id DESC LIMIT 30', now - 2 * DAY)
    .map(n => ({ id: n.id, titulo: n.title, origem: n.source, de: n.sender || '', importancia: n.importance, motivo: n.reason || '' }));
  const contagem = Object.fromEntries(q('SELECT source, count(*) n FROM items WHERE received_at>=? GROUP BY source', d0).map(r => [r.source, r.n]));
  const hojeAbertas = tarefas.filter(t => !t.feita && t.prazoMs && t.prazoMs < d1);
  const feitas = tarefas.filter(t => t.feita).length;
  const p = period();
  const [titulo, texto] = gestaoAtiva()
    ? SAUDACAO[p](hojeAbertas.length, hojeAbertas.filter(t => t.importancia === 'alta').length, feitas, tarefas.filter(t => !t.feita).length)
    : ['Modo folga', 'Pausei a leitura e os alertas. Aproveite, eu cuido de tudo quando você voltar.'];
  return {
    agora: now, periodo: p, saudacao: { titulo, texto },
    gestao: { ativa: gestaoAtiva(), proximaLeitura: getS('proxima_leitura', 0), ultimaLeitura: getS('ultima_leitura', 0) },
    contagem, agenda, tarefas, temas, avisos,
  };
}
