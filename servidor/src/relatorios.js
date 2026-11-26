// Números da semana para o painel: entregas, prazo, pendências, horas, evidências.
import { cfg } from './config.js';
import { q, one, run } from './db.js';
import { DAY, HOUR, ddmm, startOfWeek, addDays } from './tempo.js';
import { weeklyTips } from './cerebro.js';

const SRC = { outlook: 'Outlook', teams: 'Teams', whatsapp: 'WhatsApp', sol: 'Sol (voz)' };
const isFoco = s => /\b(foco|focus|bloqueio|deep work)\b/i.test(s || '');
const hours = evs => Math.round(evs.reduce((a, e) => a + Math.max(0, e.end_at - e.start_at), 0) / HOUR * 10) / 10;

export function weekMetrics(ws) {
  const we = addDays(ws, 7);
  const done = q("SELECT * FROM tasks WHERE status='feita' AND done_at>=? AND done_at<? ORDER BY done_at DESC", ws, we);
  const onTime = done.filter(t => !t.due_at || t.done_at <= t.due_at).length;
  const created = q('SELECT created_at, source FROM tasks WHERE created_at>=? AND created_at<?', ws, we);
  const pend = one("SELECT count(*) n FROM tasks WHERE created_at<? AND (status='aberta' OR (status='feita' AND done_at>=?))", Math.min(we, Date.now()), we).n;
  const ev = q('SELECT * FROM events WHERE start_at>=? AND start_at<?', ws, we).filter(e => e.end_at - e.start_at < 10 * HOUR);
  const msgs = q('SELECT source, count(*) n FROM items WHERE received_at>=? AND received_at<? GROUP BY source', ws, we);
  const rec = q('SELECT * FROM notices WHERE recognition=1 AND created_at>=? AND created_at<?', ws, we);

  const dias = [0, 1, 2, 3, 4, 5, 6].map(i => {
    const a = addDays(ws, i), b = addDays(ws, i + 1);
    return { dia: ddmm(a), entregas: done.filter(t => t.done_at >= a && t.done_at < b).length, novas: created.filter(t => t.created_at >= a && t.created_at < b).length };
  });
  const fontes = {};
  for (const c of created) fontes[SRC[c.source] || c.source] = (fontes[SRC[c.source] || c.source] || 0) + 1;

  const evidencias = [
    ...done.map(t => ({
      data: ddmm(t.done_at), entrega: t.title, para: t.sender || '', origem: SRC[t.source] || t.source,
      evidencia: t.evidence || '',
      resultado: !t.due_at ? 'Entregue' : t.done_at <= t.due_at ? (t.due_at - t.done_at > DAY ? 'Antes do prazo' : 'No prazo') : 'Após o prazo',
    })),
    ...rec.map(r => ({ data: ddmm(r.created_at), entrega: r.title, para: r.sender || '', origem: SRC[r.source] || r.source, evidencia: 'Reconhecimento recebido', resultado: 'Elogio' })),
  ];

  return {
    inicio: ws, rotulo: `${ddmm(ws)} a ${ddmm(addDays(ws, 4))}`, parcial: Date.now() < we,
    entregas: done.length, noPrazo: done.length ? Math.round(onTime / done.length * 100) : null,
    pendencias: pend, novas: created.length,
    reunioes: hours(ev.filter(e => !isFoco(e.subject))), foco: hours(ev.filter(e => isFoco(e.subject))),
    mensagens: Object.fromEntries(msgs.map(m => [SRC[m.source] || m.source, m.n])),
    fontes, dias, evidencias,
  };
}

export function lastWeeks(n = 8) {
  const cur = startOfWeek();
  return Array.from({ length: n }, (_, i) => addDays(cur, -7 * (n - 1 - i))).map(ws => {
    const m = weekMetrics(ws);
    return { inicio: m.inicio, rotulo: m.rotulo, parcial: m.parcial, entregas: m.entregas, noPrazo: m.noPrazo, pendencias: m.pendencias };
  });
}

// Dicas da semana: guardadas; semanas em andamento são refeitas a cada 6 horas
export async function weekWithTips(ws) {
  const m = weekMetrics(ws);
  const prev = weekMetrics(addDays(ws, -7));
  const saved = one('SELECT * FROM reports WHERE week=?', ws);
  let dicas = saved ? JSON.parse(saved.json) : null;
  const stale = !saved || (m.parcial && Date.now() - saved.at > 6 * HOUR);
  if (stale && cfg.anthropicKey && (m.entregas || m.novas)) {
    try {
      dicas = await weeklyTips(m, prev);
      run('INSERT INTO reports(week,json,at) VALUES(?,?,?) ON CONFLICT(week) DO UPDATE SET json=excluded.json, at=excluded.at', ws, JSON.stringify(dicas), Date.now());
    } catch (e) { console.error('[dicas]', e.message); }
  }
  return { ...m, anterior: prev, dicas: dicas || [] };
}

export function exportWeek(m, formato) {
  if (formato === 'json') return { tipo: 'application/json', nome: `orbita-semana-${ddmm(m.inicio).replace('/', '-')}.json`, corpo: JSON.stringify(m, null, 2) };
  if (formato === 'txt') {
    const t = [
      `Semana ${m.rotulo}`, '',
      `• ${m.entregas} ${m.entregas === 1 ? 'entrega' : 'entregas'}${m.noPrazo != null ? `, ${m.noPrazo}% no prazo` : ''}`,
      `• ${m.pendencias} ${m.pendencias === 1 ? 'pendência aberta' : 'pendências abertas'}`,
      `• ${String(m.foco).replace('.', ',')} h de foco e ${String(m.reunioes).replace('.', ',')} h em reuniões`, '',
      'Principais entregas',
      ...m.evidencias.map(e => `• ${e.entrega}${e.para ? ` (${e.para})` : ''}: ${e.resultado}. Evidência: ${e.evidencia}`),
      '', 'Dicas da Sol', ...(m.dicas || []).map(d => `• ${d.titulo}: ${d.texto}`),
    ];
    return { tipo: 'text/plain; charset=utf-8', nome: `orbita-resumo-${ddmm(m.inicio).replace('/', '-')}.txt`, corpo: t.join('\n') };
  }
  const c = v => `"${String(v ?? '').replace(/"/g, '""')}"`;
  const rows = [
    'dia;entregas;novas_tarefas', ...m.dias.map(d => [d.dia, d.entregas, d.novas].join(';')), '',
    'data;entrega;para;origem;evidencia;resultado', ...m.evidencias.map(e => [e.data, e.entrega, e.para, e.origem, e.evidencia, e.resultado].map(c).join(';')),
  ];
  return { tipo: 'text/csv; charset=utf-8', nome: `orbita-semana-${ddmm(m.inicio).replace('/', '-')}.csv`, corpo: '﻿' + rows.join('\n') };
}
