#!/usr/bin/env bash
# Instala a Sol num servidor Ubuntu/Debian com um único comando:
#   curl -fsSL https://raw.githubusercontent.com/jorgeladeira08/orbita-sol/main/instalar.sh | sudo bash
set -euo pipefail
REPO="${REPO:-jorgeladeira08/orbita-sol}"
AUTO="${AUTO:-0}"   # AUTO=1: instalação sem perguntas (a senha e a chave são criadas no painel)
DIR=/opt/orbita-sol

[ "$(id -u)" = 0 ] || { echo "Rode com sudo: curl -fsSL ... | sudo bash"; exit 1; }
export DEBIAN_FRONTEND=noninteractive
echo
echo "=============================================="
echo "   Instalando a Sol (Órbita) no seu servidor"
echo "=============================================="

if ! command -v docker >/dev/null 2>&1; then
  echo "> Instalando o Docker…"
  curl -fsSL https://get.docker.com | sh
fi
command -v git >/dev/null 2>&1 || { apt-get update -y && apt-get install -y git; }

if [ -d "$DIR/.git" ]; then git -C "$DIR" pull --ff-only; else git clone "https://github.com/$REPO.git" "$DIR"; fi
cd "$DIR"
chmod +x instalar.sh atualizar.sh 2>/dev/null || true

ask()  { local v; read -r -p "$1" v </dev/tty; printf '%s' "$v"; }
asks() { local v; read -r -s -p "$1" v </dev/tty; echo >&2; printf '%s' "$v"; }
set_env() { K="$1" V="$2" awk 'BEGIN{k=ENVIRON["K"];v=ENVIRON["V"]} index($0,k"=")==1{$0=k"="v} {print}' .env > .env.tmp && mv .env.tmp .env; }

if [ ! -f .env ]; then
  IP=$(curl -fsS https://api.ipify.org 2>/dev/null || hostname -I | awk '{print $1}')
  DOM_PADRAO="${IP//./-}.sslip.io"
fi
if [ ! -f .env ] && [ "$AUTO" = 1 ]; then
  cp .env.exemplo .env
  set_env DOMINIO "$DOM_PADRAO"; set_env REPO "$REPO"; set_env WHATSAPP_ATIVO nao
  chmod 600 .env
fi
if [ ! -f .env ]; then
  echo
  echo "Responda as perguntas (Enter aceita o valor entre colchetes)."
  NOME=$(ask "Seu nome: ")
  DOM=$(ask "Endereço do servidor [$DOM_PADRAO]: "); DOM=${DOM:-$DOM_PADRAO}
  while :; do SENHA=$(asks "Crie a senha do painel (mín. 8 caracteres): "); [ ${#SENHA} -ge 8 ] && break; echo "Senha curta demais."; done
  CLAUDE=$(asks "Cole a chave do Claude (sk-ant-…): ")
  MSID=$(ask "ID do app Microsoft [Enter = informar depois no painel]: ")
  AZK=$(asks "Chave do Azure Speech [Enter = usar a voz do Android]: ")
  AZR=""; [ -n "$AZK" ] && AZR=$(ask "Região do Azure Speech [eastus]: ")
  WA=$(ask "Ligar o WhatsApp? Ponte não oficial, risco de bloqueio do número [s/N]: ")
  cp .env.exemplo .env
  set_env SEU_NOME "$NOME"; set_env DOMINIO "$DOM"; set_env REPO "$REPO"
  set_env PAINEL_SENHA "$SENHA"; set_env ANTHROPIC_API_KEY "$CLAUDE"
  set_env MS_CLIENT_ID "$MSID"; set_env AZURE_SPEECH_KEY "$AZK"; set_env AZURE_SPEECH_REGIAO "${AZR:-eastus}"
  case "$WA" in s|S|sim|SIM) set_env WHATSAPP_ATIVO sim;; *) set_env WHATSAPP_ATIVO nao;; esac
  chmod 600 .env
fi

# Firewall local (se existir): libera HTTP/HTTPS para o certificado e o painel
if command -v ufw >/dev/null 2>&1 && ufw status | grep -q active; then ufw allow 80/tcp >/dev/null; ufw allow 443/tcp >/dev/null; fi
# Oracle Cloud: as imagens Ubuntu vêm com regras de iptables que bloqueiam 80/443
if [ -f /etc/iptables/rules.v4 ] && command -v iptables >/dev/null 2>&1; then
  for P in 80 443; do iptables -C INPUT -p tcp --dport $P -j ACCEPT 2>/dev/null || iptables -I INPUT 5 -p tcp --dport $P -j ACCEPT; done
  command -v netfilter-persistent >/dev/null 2>&1 && netfilter-persistent save >/dev/null 2>&1 || iptables-save > /etc/iptables/rules.v4
fi

# Servidores pequenos (1 GB de RAM): cria 2 GB de memória extra em disco (swap)
MEM_MB=$(awk '/MemTotal/{print int($2/1024)}' /proc/meminfo)
if [ "$MEM_MB" -lt 1800 ] && ! swapon --show | grep -q .; then
  echo "> Pouca memória (${MEM_MB} MB): criando 2 GB de swap…"
  fallocate -l 2G /swapfile && chmod 600 /swapfile && mkswap /swapfile >/dev/null && swapon /swapfile
  grep -q '^/swapfile' /etc/fstab || echo '/swapfile none swap sw 0 0' >> /etc/fstab
fi

# Atualização automática todas as madrugadas (servidor sempre na versão mais nova)
cat > /etc/cron.d/orbita-sol <<CRON
30 4 * * * root $DIR/atualizar.sh >> /var/log/orbita-atualizar.log 2>&1
CRON

mkdir -p dados
echo "> Subindo a Sol (a primeira vez leva alguns minutos)…"
docker compose up -d --build

DOM=$(grep '^DOMINIO=' .env | cut -d= -f2)
for i in $(seq 1 30); do curl -fsS "http://localhost/saude" -H "Host: $DOM" >/dev/null 2>&1 && break; sleep 4; done
echo
echo "=============================================="
echo " Pronto! A Sol está no ar."
echo " Painel (no computador): https://$DOM"
echo " Usuário: admin   Senha: a que você criou (ou crie no primeiro acesso)"
echo " Próximo passo: entre no painel › Conexões."
echo "=============================================="
