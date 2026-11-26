// Avisos para o celular sem serviços de terceiros: o servidor guarda cada aviso numa fila
// e o app fica conectado esperando (long-polling). Chegou aviso, o celular recebe na hora.
import { run, q, one, getS, setS } from './db.js';

run(`CREATE TABLE IF NOT EXISTS outbox(
  id INTEGER PRIMARY KEY, tipo TEXT, nivel TEXT, titulo TEXT, texto TEXT, tarefa INTEGER, at INTEGER)`);

const waiting = new Set();

export async function initPush() { return true; }

export const pushStatus = () => {
  const seen = getS('celular_visto', 0);
  return { celular: Date.now() - seen < 3 * 60 * 1000, vistoEm: seen };
};

export async function push(d) {
  run('INSERT INTO outbox(tipo,nivel,titulo,texto,tarefa,at) VALUES(?,?,?,?,?,?)',
    d.tipo || 'aviso', d.nivel || 'baixa', d.titulo || 'Sol', d.texto || '', Number(d.id) || null, Date.now());
  run('DELETE FROM outbox WHERE at<?', Date.now() - 7 * 864e5);
  for (const w of waiting) w();
  console.log('[aviso]', d.nivel, d.titulo);
  return true;
}

const list = desde => q('SELECT * FROM outbox WHERE id>? ORDER BY id LIMIT 20', desde)
  .map(o => ({ id: o.id, tipo: o.tipo, nivel: o.nivel, titulo: o.titulo, texto: o.texto, tarefa: o.tarefa || 0 }));

// GET /api/app/avisos?desde=ID&esperar=50  (desde=-1 na primeira vez: só pega o número atual)
export async function waitNotices(desde, esperar, req) {
  setS('celular_visto', Date.now());
  const ultimo = one('SELECT COALESCE(MAX(id),0) m FROM outbox').m;
  if (desde < 0) return { ultimo, avisos: [] };
  let items = list(desde);
  if (items.length || !esperar) return { ultimo, avisos: items };
  const end = Date.now() + Math.min(55, esperar) * 1000;
  let closed = false;
  req.on('close', () => { closed = true; });
  while (!items.length && !closed && Date.now() < end) {
    await new Promise(resolve => {
      const done = () => { clearTimeout(t); waiting.delete(done); resolve(); };
      const t = setTimeout(done, Math.max(0, end - Date.now()));
      waiting.add(done);
      req.once('close', done);
    });
    items = list(desde);
  }
  setS('celular_visto', Date.now());
  return { ultimo: items.length ? items[items.length - 1].id : desde, avisos: items };
}
