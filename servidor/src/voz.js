// Voz da Sol: Azure Speech (voz neural jovem pt-BR). Ritmo e tom mudam com a hora e o momento.
import { cfg } from './config.js';
import { period } from './tempo.js';

const PROSODIA = {
  manha: { rate: '+10%', pitch: '+8%' },   // animada
  tarde: { rate: '+5%', pitch: '+5%' },    // leve e focada
  noite: { rate: '-3%', pitch: '+2%' },    // tranquila
  apoio: { rate: '-5%', pitch: '+3%' },    // acolhedora
  elogio: { rate: '+12%', pitch: '+10%' }, // comemorando
};
const xml = s => String(s).replace(/[<>&'"]/g, c => ({ '<': '&lt;', '>': '&gt;', '&': '&amp;', "'": '&apos;', '"': '&quot;' }[c]));

// Retorna o áudio MP3 em base64, ou null (o app usa a voz do Android)
export async function speech(text, mood) {
  if (!cfg.speechKey || !text) return null;
  const p = PROSODIA[mood] || PROSODIA[period()];
  const ssml = `<speak version="1.0" xml:lang="pt-BR"><voice name="${cfg.voice}"><prosody rate="${p.rate}" pitch="${p.pitch}">${xml(text)}</prosody></voice></speak>`;
  try {
    const r = await fetch(`https://${cfg.speechRegion}.tts.speech.microsoft.com/cognitiveservices/v1`, {
      method: 'POST',
      headers: {
        'Ocp-Apim-Subscription-Key': cfg.speechKey,
        'Content-Type': 'application/ssml+xml',
        'X-Microsoft-OutputFormat': 'audio-24khz-48kbitrate-mono-mp3',
        'User-Agent': 'orbita-sol',
      },
      body: ssml,
    });
    if (!r.ok) { console.error('[voz] Azure', r.status, (await r.text()).slice(0, 200)); return null; }
    return Buffer.from(await r.arrayBuffer()).toString('base64');
  } catch (e) { console.error('[voz]', e.message); return null; }
}
