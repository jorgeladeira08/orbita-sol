// WhatsApp pela ponte NÃO OFICIAL do WhatsApp Web (biblioteca whatsapp-web.js).
// Atenção: viola os termos de uso do WhatsApp e pode levar ao bloqueio do número.
// Você conecta lendo um QR Code no painel, como no WhatsApp Web.
import path from 'node:path';
import { cfg } from './config.js';
import { run } from './db.js';

let state = { status: cfg.whatsapp ? 'iniciando' : 'desligado', qr: null };
let client = null;

export const waStatus = () => state;

export async function startWhatsApp() {
  if (!cfg.whatsapp) { state = { status: 'desligado', qr: null }; return; }
  if (client) return;
  state = { status: 'iniciando', qr: null };
  let pkg, QRCode;
  try {
    pkg = (await import('whatsapp-web.js')).default;
    QRCode = (await import('qrcode')).default;
  } catch (e) {
    state = { status: 'erro', erro: 'Biblioteca do WhatsApp não instalada' };
    return;
  }
  const { Client, LocalAuth } = pkg;
  client = new Client({
    authStrategy: new LocalAuth({ dataPath: path.join(cfg.dataDir, 'whatsapp') }),
    puppeteer: { executablePath: cfg.chromium, args: ['--no-sandbox', '--disable-dev-shm-usage', '--disable-gpu'] },
  });
  client.on('qr', async qr => { state = { status: 'ler_qr', qr: await QRCode.toDataURL(qr, { margin: 1, width: 280 }) }; });
  client.on('ready', () => { state = { status: 'conectado', qr: null, numero: client.info?.wid?.user || '' }; });
  client.on('auth_failure', m => { state = { status: 'erro', erro: `Falha ao autenticar: ${m}` }; });
  client.on('disconnected', r => {
    state = { status: 'desconectado', erro: String(r) };
    setTimeout(() => client.initialize().catch(() => {}), 30000);
  });
  client.on('message', async msg => {
    try {
      if (msg.fromMe || msg.isStatus || msg.from === 'status@broadcast') return;
      const chat = await msg.getChat();
      const contact = await msg.getContact();
      const text = msg.type === 'chat' ? msg.body : `[${msg.type}] ${msg.body || ''}`.trim();
      if (!text) return;
      run('INSERT OR IGNORE INTO items(source,ext_id,sender,subject,text,received_at) VALUES(?,?,?,?,?,?)',
        'whatsapp', `wa:${msg.id._serialized}`, contact.pushname || contact.name || contact.number || msg.from,
        chat.isGroup ? `Grupo ${chat.name}` : 'Conversa no WhatsApp', text.slice(0, 3000), msg.timestamp * 1000);
    } catch (e) { console.error('[whatsapp] mensagem', e.message); }
  });
  client.initialize().catch(e => { state = { status: 'erro', erro: e.message }; });
}
