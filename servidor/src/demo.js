// Dados de exemplo (DEMO=1 no .env) para ver o painel e o app antes de conectar as contas.
import { one, run } from './db.js';
import { DAY, HOUR, startOfDay, startOfWeek, addDays, atTime } from './tempo.js';

export function seed() {
  if (one('SELECT count(*) n FROM tasks').n > 0) return;
  const d0 = startOfDay(), w0 = startOfWeek();
  const pessoas = [['Marina Lopes', 'outlook'], ['Ricardo (diretor)', 'teams'], ['Ana Souza', 'teams'], ['Carlos (fornecedor)', 'whatsapp'], ['Compras', 'outlook'], ['RH', 'outlook']];
  const titulos = ['Enviar relatório de indicadores', 'Revisar proposta comercial', 'Aprovar orçamento de mídia', 'Responder cotação de fornecedores', 'Preparar apresentação do comitê', 'Atualizar plano de projeto', 'Confirmar entrega de materiais', 'Revisar contrato de serviços', 'Organizar workshop do time', 'Enviar ata da reunião'];
  let seedN = 7;
  const rnd = () => (seedN = seedN * 16807 % 2147483647) / 2147483647;

  for (let w = 7; w >= 1; w--) {
    const ws = addDays(w0, -7 * w);
    const n = 12 + Math.round(rnd() * 10);
    for (let i = 0; i < n; i++) {
      const day = addDays(ws, Math.floor(rnd() * 5));
      const created = day + (8 + rnd() * 9) * HOUR;
      const due = created + (6 + rnd() * 60) * HOUR;
      const late = rnd() < 0.18;
      const done = late ? due + rnd() * 20 * HOUR : created + (due - created) * rnd();
      const [p, src] = pessoas[Math.floor(rnd() * pessoas.length)];
      run(`INSERT INTO tasks(title,source,sender,theme,due_at,importance,reason,status,created_at,done_at,evidence)
           VALUES(?,?,?,?,?,?,?,?,?,?,?)`,
        titulos[Math.floor(rnd() * titulos.length)], src, p, 'Exemplo', due, ['alta', 'media', 'baixa'][Math.floor(rnd() * 3)],
        'Exemplo', 'feita', created, Math.min(done, Date.now() - HOUR), `Email/mensagem de ${p}`);
    }
    for (let i = 0; i < 5; i++) {
      const day = addDays(ws, i);
      run('INSERT OR IGNORE INTO events(id,subject,start_at,end_at,online,organizer) VALUES(?,?,?,?,1,?)', `d${w}${i}a`, 'Daily do time', atTime(day, '08:30'), atTime(day, '08:45'), 'Time');
      run('INSERT OR IGNORE INTO events(id,subject,start_at,end_at,online,organizer) VALUES(?,?,?,?,0,?)', `d${w}${i}b`, 'Bloco de foco', atTime(day, '09:00'), atTime(day, '10:30'), 'Você');
      if (rnd() < 0.7) run('INSERT OR IGNORE INTO events(id,subject,start_at,end_at,online,organizer) VALUES(?,?,?,?,1,?)', `d${w}${i}c`, 'Reunião de projeto', atTime(day, '14:00'), atTime(day, '15:00'), 'Ana Souza');
    }
  }

  // Hoje
  const tasks = [
    ['Enviar proposta revisada ao cliente Atlas', 'outlook', 'Marina Lopes', atTime(d0, '11:00'), 'alta', 'Cliente estratégico e prazo hoje'],
    ['Aprovar orçamento de mídia do Q1', 'teams', 'Ricardo (diretor)', atTime(d0, '16:00'), 'alta', 'Pedido da diretoria, prazo hoje'],
    ['Revisar slides 4 a 9 da apresentação', 'teams', 'Ana Souza', atTime(d0, '13:30'), 'media', 'Necessário para a reunião das 14h'],
    ['Confirmar entrega do fornecedor', 'whatsapp', 'Carlos (fornecedor)', atTime(addDays(d0, 1), '10:00'), 'media', 'Prazo em 1 dia'],
    ['Responder Compras sobre reajuste do contrato de limpeza', 'outlook', 'Compras', atTime(addDays(d0, 2), '18:00'), 'media', 'Tema citado no fim de um email'],
    ['Responder pesquisa de clima', 'outlook', 'RH', atTime(addDays(d0, 3), '18:00'), 'baixa', 'Sem urgência'],
  ];
  for (const [t, s, p, due, imp, why] of tasks) {
    const r = run('INSERT INTO tasks(title,source,sender,theme,due_at,importance,reason,created_at,evidence) VALUES(?,?,?,?,?,?,?,?,?)',
      t, s, p, t.split(' ').slice(1, 4).join(' '), due, imp, why, d0 + 7 * HOUR, `Mensagem de ${p}`);
    run('INSERT INTO themes(name,sources,needs_action,task_id,created_at) VALUES(?,?,1,?,?)', t.split(' ').slice(1, 4).join(' '), `${p}`, r.lastInsertRowid, Date.now());
  }
  const n = run('INSERT INTO notices(title,source,sender,importance,reason,recognition,created_at) VALUES(?,?,?,?,?,?,?)',
    'Ricardo elogiou o plano de mídia', 'teams', 'Ricardo (diretor)', 'baixa', 'Reconhecimento guardado como evidência', 1, Date.now());
  run('INSERT INTO themes(name,sources,needs_action,notice_id,created_at) VALUES(?,?,0,?,?)', 'Elogio da diretoria', 'Teams: Ricardo', n.lastInsertRowid, Date.now());
  run('INSERT INTO events(id,subject,start_at,end_at,online,organizer) VALUES(?,?,?,?,1,?) ON CONFLICT(id) DO NOTHING', 'hoje1', 'Comitê de orçamento', atTime(d0, '14:00'), atTime(d0, '15:00'), 'Ricardo');
  run('INSERT INTO events(id,subject,start_at,end_at,online,organizer) VALUES(?,?,?,?,0,?) ON CONFLICT(id) DO NOTHING', 'hoje2', 'Bloco de foco: proposta Atlas', atTime(d0, '09:00'), atTime(d0, '10:30'), 'Você');
  const items = [
    ['outlook', 'Marina Lopes', 'Proposta Atlas: ajustes', 'Oi! Pode incluir desconto de 8% para contrato de 24 meses? Preciso da versão revisada até 11h de hoje.'],
    ['whatsapp', 'Paula (RH)', 'Conversa no WhatsApp', 'O estagiário começa hoje e está sem acesso aos sistemas.'],
  ];
  for (const [s, p, sub, t] of items) run('INSERT OR IGNORE INTO items(source,ext_id,sender,subject,text,received_at,processed) VALUES(?,?,?,?,?,?,1)', s, `demo:${sub}`, p, sub, t, d0 + 8 * HOUR);
  console.log('[demo] dados de exemplo criados');
}
