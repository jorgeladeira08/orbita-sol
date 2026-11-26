// Outlook (emails e agenda) e Teams (chats) pela Microsoft Graph,
// usando o SEU login (permissões delegadas). Você autoriza uma única vez no painel.
import fs from 'node:fs';
import path from 'node:path';
import { cfg } from './config.js';
import { run, getS, setS } from './db.js';
import { DAY, startOfDay } from './tempo.js';

const SCOPES = ['User.Read', 'Mail.Read', 'Calendars.Read', 'Chat.Read'];
let pca = null, pcaId = null;
let state = { status: 'desconectado' };

export const msClientId = () => cfg.msClientId || getS('ms_client_id', '');

async function client() {
  const id = msClientId();
  if (!id) return null;
  if (pca && pcaId === id) return pca;
  const msal = await import('@azure/msal-node');
  const file = path.join(cfg.dataDir, 'msal-cache.json');
  const cachePlugin = {
    beforeCacheAccess: async ctx => { if (fs.existsSync(file)) ctx.tokenCache.deserialize(fs.readFileSync(file, 'utf8')); },
    afterCacheAccess: async ctx => { if (ctx.cacheHasChanged) fs.writeFileSync(file, ctx.tokenCache.serialize()); },
  };
  pca = new msal.PublicClientApplication({
    auth: { clientId: id, authority: `https://login.microsoftonline.com/${cfg.msTenant}` },
    cache: { cachePlugin },
  });
  pcaId = id;
  return pca;
}

// Login por código: o painel mostra um código e o link microsoft.com/devicelogin
export async function startLogin() {
  const c = await client();
  if (!c) throw new Error('Informe primeiro o ID do app Microsoft (campo acima).');
  return new Promise(resolve => {
    c.acquireTokenByDeviceCode({
      scopes: SCOPES,
      deviceCodeCallback: r => {
        state = { status: 'aguardando', codigo: r.userCode, link: r.verificationUri, expira: Date.now() + r.expiresIn * 1000 };
        resolve(state);
      },
    }).then(res => {
      state = { status: 'conectado', conta: res.account.username };
      setS('ms_conta', res.account.username);
      setS('ms_me', null);
    }).catch(e => {
      const msg = String(e.errorMessage || e.message || e);
      state = {
        status: 'erro',
        erro: /AADSTS65001|AADSTS90094|admin/i.test(msg)
          ? 'Sua empresa exige aprovação de um administrador para este app. Só a TI consegue liberar.'
          : msg.slice(0, 300),
      };
      resolve(state);
    });
  });
}

export function msStatus() {
  if (state.status === 'desconectado' && getS('ms_conta')) return { status: 'conectado', conta: getS('ms_conta') };
  return state;
}

async function token() {
  const c = await client();
  if (!c) return null;
  const accounts = await c.getTokenCache().getAllAccounts();
  if (!accounts.length) return null;
  try {
    const r = await c.acquireTokenSilent({ account: accounts[0], scopes: SCOPES });
    return r.accessToken;
  } catch {
    state = { status: 'erro', erro: 'A sessão da Microsoft expirou. Conecte de novo no painel.' };
    setS('ms_conta', null);
    return null;
  }
}

async function graph(url, headers = {}) {
  const t = await token();
  if (!t) return null;
  const r = await fetch(url.startsWith('http') ? url : `https://graph.microsoft.com/v1.0${url}`, {
    headers: { Authorization: `Bearer ${t}`, ...headers },
  });
  if (!r.ok) throw new Error(`Graph ${r.status}: ${(await r.text()).slice(0, 200)}`);
  return r.json();
}

const strip = h => String(h || '')
  .replace(/<style[\s\S]*?<\/style>/gi, ' ').replace(/<[^>]+>/g, ' ')
  .replace(/&nbsp;/g, ' ').replace(/&amp;/g, '&').replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"')
  .replace(/\s+/g, ' ').trim();
const gdate = s => Date.parse(String(s).slice(0, 19) + 'Z'); // datas da Graph em UTC

// Busca o que chegou desde a última leitura. Retorna null se a Microsoft não estiver conectada.
export async function pullMicrosoft(since) {
  if (!(await token())) return null;
  const out = { emails: 0, chats: 0, eventos: 0 };
  const sinceIso = new Date(since).toISOString();

  // Emails da caixa de entrada
  const mail = await graph(
    `/me/mailFolders/inbox/messages?$filter=receivedDateTime ge ${sinceIso}&$orderby=receivedDateTime desc&$top=50&$select=id,subject,from,receivedDateTime,body,importance`,
    { Prefer: 'outlook.body-content-type="text"' });
  for (const m of mail?.value || []) {
    const r = run('INSERT OR IGNORE INTO items(source,ext_id,sender,subject,text,received_at) VALUES(?,?,?,?,?,?)',
      'outlook', `mail:${m.id}`, m.from?.emailAddress?.name || m.from?.emailAddress?.address || '',
      m.subject || '(sem assunto)', String(m.body?.content || '').replace(/\s+\n/g, '\n').slice(0, 6000),
      Date.parse(m.receivedDateTime));
    out.emails += Number(r.changes);
  }

  // Chats do Teams
  let me = getS('ms_me');
  if (!me) { const x = await graph('/me?$select=id,displayName'); me = { id: x.id, nome: x.displayName }; setS('ms_me', me); }
  const chats = await graph('/me/chats?$expand=lastMessagePreview&$top=50');
  for (const c of chats?.value || []) {
    const lp = c.lastMessagePreview;
    if (!lp || Date.parse(lp.createdDateTime) <= since) continue;
    const msgs = await graph(`/me/chats/${c.id}/messages?$top=20`);
    for (const m of msgs?.value || []) {
      const at = Date.parse(m.createdDateTime);
      if (at <= since || m.messageType !== 'message' || m.from?.user?.id === me.id) continue;
      const r = run('INSERT OR IGNORE INTO items(source,ext_id,sender,subject,text,received_at) VALUES(?,?,?,?,?,?)',
        'teams', `chat:${m.id}`, m.from?.user?.displayName || '',
        c.topic || (c.chatType === 'oneOnOne' ? 'Conversa no Teams' : 'Grupo no Teams'),
        strip(m.body?.content).slice(0, 3000), at);
      out.chats += Number(r.changes);
    }
  }

  // Agenda: de ontem até 7 dias à frente (reuniões do Teams entram aqui)
  const a = startOfDay() - DAY, b = startOfDay() + 8 * DAY;
  const ev = await graph(
    `/me/calendarView?startDateTime=${new Date(a).toISOString()}&endDateTime=${new Date(b).toISOString()}&$select=id,subject,start,end,isOnlineMeeting,organizer,isCancelled,isAllDay&$top=200&$orderby=start/dateTime`,
    { Prefer: 'outlook.timezone="UTC"' });
  if (ev) run('DELETE FROM events WHERE start_at>=? AND start_at<?', Date.now(), b);
  for (const e of ev?.value || []) {
    if (e.isCancelled || e.isAllDay) continue;
    run(`INSERT INTO events(id,subject,start_at,end_at,online,organizer) VALUES(?,?,?,?,?,?)
         ON CONFLICT(id) DO UPDATE SET subject=excluded.subject,start_at=excluded.start_at,end_at=excluded.end_at`,
      e.id, e.subject || '(sem título)', gdate(e.start.dateTime), gdate(e.end.dateTime),
      e.isOnlineMeeting ? 1 : 0, e.organizer?.emailAddress?.name || '');
    out.eventos++;
  }
  return out;
}
