# Órbita: a Sol, sua assistente pessoal

A Sol lê seu Outlook, Teams e WhatsApp a cada 10 minutos, mesmo com o computador desligado. Ela organiza tarefas e prazos, avisa o celular por importância e conversa com você por voz.

Tudo roda de graça e sem cartão de crédito:
- **Servidor e banco**: no seu Supabase (projeto `arsnelcgtsvxwkunvvoy`, esquema `sol`). O que já existia no projeto não foi tocado.
- **Painel**: https://jorgeladeira08.github.io/orbita-sol/
- **App Android**: https://github.com/jorgeladeira08/orbita-sol/releases/latest/download/Sol.apk

## O que você faz (o resto já está pronto)

### 1. Pegue a chave gratuita da IA (≈ 2 min)

Em **console.groq.com/keys**, entre com sua conta Google, clique em *Create API Key* e copie o texto que começa com `gsk_`. É grátis e não pede cartão: se o limite do dia acabar, a Sol só espera o próximo ciclo, sem cobrança. A Groq não usa seus dados para treinar modelos.

> Quer mais qualidade e aceita pagar? Uma chave do Claude (`sk-ant-…`) também funciona no mesmo campo.

### 2. Primeiro acesso ao painel (≈ 1 min)

1. Abra **https://jorgeladeira08.github.io/orbita-sol/** no computador.
2. Preencha seu nome, crie uma senha e cole a chave da IA.
3. Para entrar depois, o usuário é **admin** e a senha é a que você criou.

### 3. Crie o app da Microsoft: um comando (≈ 3 min)

1. Entre em **portal.azure.com** com sua conta. Se a conta da empresa não deixar criar apps, use uma conta pessoal.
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

### 4. Conecte o Outlook e o Teams (≈ 2 min)

1. No painel, vá em **Conexões › Outlook e Teams**.
2. Cole o ID do passo 3 e clique em *Conectar com minha conta*.
3. Abra o link que aparecer, digite o código e entre com a conta da empresa. O painel atualiza sozinho.

### 5. Instale o app no celular (≈ 5 min)

1. No celular, abra o link do **Sol.apk** (está no topo deste guia e no painel › Conexões).
2. Instale o arquivo. Se o Android perguntar, permita instalar apps desta fonte.
3. Abra o app e aceite **microfone** e **notificações**.
4. Em **Ajustes › Escanear QR do painel**, aponte para o QR Code do painel › Conexões.
5. Ainda em Ajustes:
   - **Permitir leitura das notificações**: ative "Sol". É assim que ela lê o WhatsApp.
     > Se o Android avisar que é uma "configuração restrita": *Configurações › Apps › Sol › ⋮ › Permitir configurações restritas*, e tente de novo.
   - **Permitir alerta em tela cheia**.
   - **Não economizar bateria com a Sol**.
   - **Testar alerta alto**.

Pronto. A partir daqui a Sol trabalha sozinha a cada 10 minutos.

---

## No dia a dia

- **Como o JARVIS**: diga "Me escuta, Sol", espere o bip e fale. Ela responde e continua ouvindo até você dizer "obrigado" ou ficar quieto. Funciona com a tela bloqueada.
- **Só a sua voz**: em app › Ajustes › *Cadastrar minha voz*, diga a frase 5 vezes. A partir daí ela só acorda com você (a impressão de voz fica no celular).
- **Recados falados**: com fone ou no carro, ela conta as novidades importantes e as mensagens individuais do WhatsApp em voz alta, e você responde na hora ("responde que chego em 10 minutos").
- **Aprende com você**: parte do seu papel de coordenador da Base Parelheiros (Enel SP), com atenção redobrada a tudo da base. Ela observa o que você conclui, adia, ignora e responde, e revisa a sua rotina todo dia às 19h30. Ensine pela voz ("lembra que o Carlos é meu gerente", "esse grupo pode ignorar") ou no painel › Conexões › *O que a Sol aprendeu*.
- **Voz**: neural e feminina (Gemini, grátis), com tom que muda conforme a importância. Escolha entre 8 vozes em Ajustes. Se o limite grátis do dia acabar, ela usa a voz do Android.

- **"Me escuta, Sol…"**: "como está meu dia?", "o que a Marina pediu?", "pesquisa o horário do voo LA3040", "cria uma tarefa de ligar pro contador até sexta", "terminei a proposta", "deixa o relatório para amanhã", "estou sobrecarregado", "fecha o dia".
  - Para trocar a frase de chamada: app › Ajustes › *Frase de chamada*.
  - A frase é reconhecida **dentro do celular**. Nenhum áudio sai dele até você chamar.
- **Alertas**:
  - **Alta**: tela cheia com um som curto, mesmo no silencioso. A Sol não fala o alerta.
  - **Média e baixa**: notificação comum.
  - Lembrete 1 hora antes de cada prazo, bom dia às 07:30 e fechamento do dia às 17:30 (dias úteis).
- **Nada passa**: o que não for feito nem adiado por você volta no lembrete e no fechamento do dia.
- **Modo folga**: desligue a chave no topo do app. Nada é lido nem avisado até você religar.
- **Painel semanal** (desktop): entregas, % no prazo, pendências, horas de reunião e de foco, evidências para apresentações, dicas da Sol e exportação em CSV, JSON ou resumo pronto.

## Problemas comuns

| Sintoma | O que fazer |
|---|---|
| A Microsoft pede "aprovação de um administrador" | Sua empresa bloqueia que funcionários autorizem apps. Só a TI libera o app **Sol (Orbita)**. |
| A Microsoft desconectou | Painel › Conexões › *Conectar com minha conta* de novo. |
| Grupo silenciado no WhatsApp | Grupo silenciado não gera notificação, então a Sol não tem o que ler. No grupo, desative *Silenciar* e escolha *Todas as mensagens*. Em *WhatsApp › Configurações › Notificações › Grupos*, coloque Tom = Nenhum e Vibrar = Desativado. No app Sol, ligue **Silenciar grupos pela Sol**: ela lê e tira a notificação da tela. |
| O WhatsApp não aparece | Confira em app › Ajustes se a leitura das notificações está ligada e se as notificações do WhatsApp estão ativas. Conversas silenciadas e mensagens lidas antes da notificação não chegam. |
| O alerta alto não abre em tela cheia | App › Ajustes › *Permitir alerta em tela cheia* (Android 14 ou mais novo). |
| "Me escuta, Sol" parou depois de reiniciar o celular | Abra o app uma vez: o Android só deixa religar o microfone com o app aberto. Os alertas continuam chegando mesmo assim. |
| Atualizar o app | App › Ajustes › *Baixar a versão mais nova* (instale por cima). |
| Voz neural (opcional) | Crie um recurso **Speech** no portal Azure (plano gratuito F0). A chave entra pela rota `/api/painel/voz`. Sem ela, a Sol usa a voz do Android. |

## Privacidade e riscos

- Seus dados ficam no **seu** Supabase, num esquema separado (`sol`), sem acesso pela API pública. O texto das mensagens vai para a IA escolhida (Groq ou Claude), para a triagem e a conversa. Confira se a política da sua empresa permite isso para emails corporativos.
- O WhatsApp é lido pelas notificações do próprio celular. Nenhum aparelho é conectado à sua conta, então não há risco de bloqueio do número.
- O painel tem login, senha e bloqueio após 5 tentativas erradas. O celular usa um token próprio, entregue pelo QR Code.

## Como é feito (para quem for mexer no código)

| Pasta | Conteúdo |
|---|---|
| `supabase/functions/sol/` | Servidor (Deno, Edge Function `sol`). Lê o Microsoft Graph com login delegado, faz a triagem e a conversa com a IA (Groq grátis ou Claude, com busca na web), guarda tudo no Postgres e entrega os avisos ao app por conexão longa. |
| `supabase/migrations/` | Relógio de 10 minutos (pg_cron + pg_net). |
| `painel/` | Painel estático, publicado no GitHub Pages a cada mudança. |
| `android/` | Kotlin + Compose. Tem um serviço em primeiro plano para avisos e frase de chamada (Vosk, offline), leitura do WhatsApp por notificações, fala e alerta em tela cheia. O GitHub compila e publica o `Sol.apk` a cada mudança. |
| `servidor/`, `instalar.sh` | Versão anterior para servidor próprio (Node + Docker), caso um dia você prefira uma VPS. |
