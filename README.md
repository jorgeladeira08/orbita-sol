# Órbita: a Sol, sua assistente pessoal

A Sol lê seus emails e sua agenda no **Outlook**, seus chats no **Teams** e suas conversas no **WhatsApp** a cada 10 minutos, inclusive com o computador desligado. Ela organiza tarefas e prazos e avisa o que é importante. Você conversa com ela por voz no **celular Android**: ela explica, pesquisa na internet e faz o que você pedir. No **desktop**, você entra com login e senha para ver resultados, histórico e evidências das suas entregas.

## O que você faz (o resto já está pronto)

Leva cerca de 30 minutos. Só você pode fazer estes passos, porque envolvem pagamento, chaves e logins.

### 1. Contrate um servidor (≈ 5 min)

Qualquer VPS com **Ubuntu 24.04 e 2 GB de RAM** serve (Hetzner, DigitalOcean, Contabo, AWS Lightsail…). Deixe as portas **80 e 443** liberadas no firewall do provedor.

### 2. Pegue a chave do Claude (≈ 3 min)

Em **console.anthropic.com**, crie a chave em *API Keys* e adicione créditos em *Billing*. O uso é cobrado por volume. Deixe a chave copiada para o próximo passo.

### 3. Instale a Sol no servidor: um comando (≈ 10 min)

Entre no servidor pelo terminal (SSH) e cole o comando abaixo:

```bash
curl -fsSL https://raw.githubusercontent.com/jorgeladeira08/orbita-sol/main/instalar.sh | sudo bash
```

O instalador pergunta seu nome, a senha do painel e a chave do Claude, e resolve o resto: endereço com HTTPS, Docker e configuração. No fim, ele mostra o endereço do painel.

### 4. Crie o app da Microsoft: um comando (≈ 3 min)

1. Entre em **portal.azure.com**. Se a conta da empresa não deixar criar apps, use uma conta pessoal.
2. Abra o **Cloud Shell** (ícone `>_` no topo) › *Bash*.
3. Cole o comando:

   ```bash
   curl -fsSL https://raw.githubusercontent.com/jorgeladeira08/orbita-sol/main/microsoft-app.sh | bash
   ```

4. Copie o **ID** que aparecer no final.

> Sem Cloud Shell? Faça pelo portal: *Microsoft Entra ID › Registros de aplicativo › Novo registro*.
> - Contas: **qualquer diretório organizacional**.
> - Em *Autenticação*: **Permitir fluxos de clientes públicos = Sim**.
> - Em *Permissões de API*: Microsoft Graph delegadas `User.Read`, `Mail.Read`, `Calendars.Read`, `Chat.Read`.

### 5. Conecte tudo no painel (≈ 5 min)

Abra o endereço do painel no computador, entre com a senha e vá em **Conexões**.

- **Outlook e Teams**:
  1. Cole o ID do passo 4 e clique em *Conectar com minha conta*.
  2. Abra `microsoft.com/devicelogin`, digite o código e entre com a conta da empresa.
- **WhatsApp** (se você ativou): no celular, abra *WhatsApp › Aparelhos conectados › Conectar aparelho* e leia o QR Code do painel.
- **Celular**: siga o passo 6.

### 6. Instale o app no celular (≈ 3 min)

1. No celular, abra **https://github.com/jorgeladeira08/orbita-sol/releases/latest/download/Sol.apk**. O link também está no painel › Conexões.
2. Instale o arquivo. Se o Android perguntar, permita instalar apps desta fonte.
3. Abra o app e aceite **microfone** e **notificações**.
4. Em **Ajustes › Escanear QR do painel**, aponte para o QR Code que aparece no painel › Conexões. Pronto, o app conectou.
5. Ainda em Ajustes:
   - Toque em **Permitir alerta em tela cheia**.
   - Toque em **Não economizar bateria com a Sol**.
   - Toque em **Testar alerta alto**.

Pronto. A partir daqui a Sol trabalha sozinha a cada 10 minutos.

---

## No dia a dia

- **"Ei, Sol…"**: "como está meu dia?", "o que a Marina pediu?", "pesquisa o horário do voo LA3040", "cria uma tarefa de ligar pro contador até sexta", "terminei a proposta", "deixa o relatório para amanhã", "estou sobrecarregado", "fecha o dia".
  - Para trocar a frase de chamada: app › Ajustes › *Frase de chamada*.
  - A frase é reconhecida **dentro do celular**. Nenhum áudio sai dele até você chamar.
- **Alertas**:
  - **Alta**: tela cheia vermelha com um som curto, mesmo no silencioso.
  - **Média e baixa**: notificação comum.
  - Lembrete 1 hora antes de cada prazo, bom dia às 07:30 e fechamento do dia às 17:30.
- **Nada passa**: o que não for feito nem adiado por você volta no lembrete e no fechamento do dia.
- **Modo folga**: desligue a chave no topo do app. Nada é lido nem avisado até você religar.
- **Painel semanal** (desktop): entregas, % no prazo, pendências, horas de reunião e de foco, evidências para apresentações, dicas da Sol e exportação em CSV, JSON ou resumo pronto.

## Atualizar e manter

| O quê | Como |
|---|---|
| Atualizar o servidor | `sudo /opt/orbita-sol/atualizar.sh` |
| Mudar configurações (voz, horários, WhatsApp) | `sudo nano /opt/orbita-sol/.env` e depois `sudo /opt/orbita-sol/atualizar.sh` |
| Ver o que está acontecendo | `cd /opt/orbita-sol && sudo docker compose logs --tail 100 sol` |
| Atualizar o app | App › Ajustes › *Baixar a versão mais nova* (instale por cima) |
| Backup | `sudo tar czf backup.tgz -C /opt/orbita-sol dados .env` |
| Voz neural (opcional) | Crie um recurso **Speech** no portal Azure (plano gratuito F0) e preencha `AZURE_SPEECH_KEY` e `AZURE_SPEECH_REGIAO` no `.env`. |

## Problemas comuns

| Sintoma | O que fazer |
|---|---|
| A Microsoft pede "aprovação de um administrador" | Sua empresa bloqueia que funcionários autorizem apps. Só a TI libera o app **Sol (Orbita)**. |
| A Microsoft desconectou | Painel › Conexões › *Conectar com minha conta* de novo. |
| O WhatsApp desconectou | Leia o QR Code de novo no painel. Se o número for bloqueado, desligue com `WHATSAPP_ATIVO=nao`. |
| O alerta alto não abre em tela cheia | App › Ajustes › *Permitir alerta em tela cheia* (Android 14 ou mais novo). |
| "Ei, Sol" parou depois de reiniciar o celular | Abra o app uma vez: o Android só deixa religar o microfone com o app aberto. Os alertas continuam chegando mesmo assim. |
| O painel não abre | Confira se as portas 80 e 443 estão liberadas no provedor e rode `sudo /opt/orbita-sol/atualizar.sh`. |

## Privacidade e riscos

- Seus dados ficam no **seu** servidor (`/opt/orbita-sol/dados`). O texto das mensagens vai para a API do Claude, para a triagem e a conversa. Confira se a política da sua empresa permite isso para emails corporativos.
- A ponte do **WhatsApp não é oficial**: viola os termos de uso do WhatsApp e pode levar ao bloqueio do número.
- O painel tem login, senha e bloqueio após 5 tentativas erradas. O celular usa um token próprio, entregue pelo QR Code.

## Como é feito (para quem for mexer no código)

| Pasta | Conteúdo |
|---|---|
| `servidor/` | Node.js 22, sem banco externo (SQLite embutido). Faz a leitura a cada 10 minutos (Microsoft Graph com login delegado e WhatsApp Web), a triagem e a conversa com o Claude (incluindo busca na web), os avisos por conexão longa com o app e o painel. |
| `android/` | Kotlin + Compose. Tem um serviço em primeiro plano para os avisos e a frase de chamada (Vosk, offline), fala do Android e alerta em tela cheia. O GitHub compila e publica o `Sol.apk` a cada mudança. |
| `instalar.sh` / `atualizar.sh` | Instalação e atualização do servidor com Docker e HTTPS automático (Caddy). |
