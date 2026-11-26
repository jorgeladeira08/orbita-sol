#!/usr/bin/env bash
# Cria o app "Sol" na Microsoft (Outlook + Teams, só leitura, com o seu login).
# Rode no Azure Cloud Shell (portal.azure.com › ícone >_ › Bash):
#   curl -fsSL https://raw.githubusercontent.com/jorgeladeira08/orbita-sol/main/microsoft-app.sh | bash
set -e
GRAPH=00000003-0000-0000-c000-000000000000
APP=$(az ad app create --display-name "Sol (Orbita)" --sign-in-audience AzureADMultipleOrgs \
      --is-fallback-public-client true --query appId -o tsv)
for P in User.Read Mail.Read Calendars.Read Chat.Read; do
  ID=$(az ad sp show --id $GRAPH --query "oauth2PermissionScopes[?value=='$P'].id | [0]" -o tsv)
  az ad app permission add --id "$APP" --api $GRAPH --api-permissions "$ID=Scope" >/dev/null 2>&1 || true
done
echo
echo "================================================================"
echo " App criado. Cole este ID no painel da Sol › Conexões:"
echo "   $APP"
echo "================================================================"
