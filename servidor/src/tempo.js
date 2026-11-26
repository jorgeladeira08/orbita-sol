// Datas no fuso do usuário (defina TZ=America/Sao_Paulo no .env)
export const HOUR = 36e5;
export const DAY = 864e5;
const DIAS = ['domingo', 'segunda', 'terça', 'quarta', 'quinta', 'sexta', 'sábado'];
const p2 = n => String(n).padStart(2, '0');

export const hm = ms => { const d = new Date(ms); return `${p2(d.getHours())}:${p2(d.getMinutes())}`; };
export const ddmm = ms => { const d = new Date(ms); return `${p2(d.getDate())}/${p2(d.getMonth() + 1)}`; };
export const weekday = ms => DIAS[new Date(ms).getDay()];

export function startOfDay(ms = Date.now()) { const d = new Date(ms); d.setHours(0, 0, 0, 0); return d.getTime(); }
export function startOfWeek(ms = Date.now()) {
  const d = new Date(startOfDay(ms));
  d.setDate(d.getDate() - ((d.getDay() + 6) % 7));
  return d.getTime();
}
export function addDays(ms, n) { const d = new Date(ms); d.setDate(d.getDate() + n); return d.getTime(); }
export function atTime(dayMs, hhmm) {
  const [h, m] = String(hhmm).split(':').map(Number);
  const d = new Date(dayMs); d.setHours(h || 0, m || 0, 0, 0); return d.getTime();
}

// "2026-11-26T10:00:00-03:00"
export function isoLocal(ms = Date.now()) {
  const d = new Date(ms), off = -d.getTimezoneOffset(), s = off >= 0 ? '+' : '-', a = Math.abs(off);
  return `${d.getFullYear()}-${p2(d.getMonth() + 1)}-${p2(d.getDate())}T${p2(d.getHours())}:${p2(d.getMinutes())}:00${s}${p2(Math.floor(a / 60))}:${p2(a % 60)}`;
}

export function prazoLabel(ms) {
  if (!ms) return 'Sem prazo';
  const diff = Math.round((startOfDay(ms) - startOfDay()) / DAY);
  const h = hm(ms), hs = h === '23:59' ? '' : ` ${h}`;
  if (ms < Date.now()) return `Atrasada · ${diff === 0 ? 'hoje' : ddmm(ms)}${hs}`;
  if (diff === 0) return `Hoje${hs}`;
  if (diff === 1) return `Amanhã${hs}`;
  if (diff < 7) return weekday(ms).replace(/^./, c => c.toUpperCase()) + hs;
  return ddmm(ms) + hs;
}

export function period(ms = Date.now()) {
  const h = new Date(ms).getHours();
  if (h >= 5 && h < 12) return 'manha';
  if (h >= 12 && h < 18) return 'tarde';
  return 'noite';
}
