// Configuração lida do arquivo .env (veja .env.exemplo)
import fs from 'node:fs';

const e = process.env;

export const cfg = {
  port: Number(e.PORT || 8080),
  dataDir: e.DATA_DIR || './dados',
  userName: e.SEU_NOME || '',

  // Acesso
  appToken: e.APP_TOKEN || '',            // se vazio, é gerado e mostrado no painel
  dashUser: e.PAINEL_USUARIO || 'admin',
  dashPass: e.PAINEL_SENHA || '',

  // IA (Claude)
  anthropicKey: e.ANTHROPIC_API_KEY || '',
  modelChat: e.MODELO_CONVERSA || 'claude-sonnet-5-5',
  modelFast: e.MODELO_TRIAGEM || 'claude-haiku-5-5',
  webSearchTool: e.FERRAMENTA_BUSCA_WEB || 'web_search_20250305',

  // Microsoft (Outlook + Teams), login do próprio usuário
  msClientId: e.MS_CLIENT_ID || '',
  msTenant: e.MS_TENANT || 'organizations',

  // Voz (Azure Speech). Sem chave, o celular usa a voz do próprio Android.
  speechKey: e.AZURE_SPEECH_KEY || '',
  speechRegion: e.AZURE_SPEECH_REGIAO || 'eastus',
  voice: e.VOZ_SOL || 'pt-BR-ThalitaNeural',

  // WhatsApp (ponte não oficial pelo WhatsApp Web)
  whatsapp: (e.WHATSAPP_ATIVO || 'sim').toLowerCase() !== 'nao',
  chromium: e.CHROMIUM_PATH || '/usr/bin/chromium',

  // Rotina
  intervalMin: Number(e.INTERVALO_MIN || 10),
  briefing: e.BOM_DIA || '07:30',
  closing: e.FECHAMENTO || '17:30',
  demo: e.DEMO === '1',
};

fs.mkdirSync(cfg.dataDir, { recursive: true });
