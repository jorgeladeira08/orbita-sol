#!/usr/bin/env bash
# Atualiza a Sol para a versão mais nova e aplica mudanças do .env
set -e
cd /opt/orbita-sol
git pull --ff-only
docker compose up -d --build
docker image prune -f >/dev/null
echo "Sol atualizada."
