FROM node:22-bookworm-slim
# Chromium para a ponte do WhatsApp Web
RUN apt-get update && apt-get install -y --no-install-recommends chromium fonts-liberation ca-certificates tzdata \
 && rm -rf /var/lib/apt/lists/*
ENV PUPPETEER_SKIP_DOWNLOAD=true CHROMIUM_PATH=/usr/bin/chromium NODE_ENV=production DATA_DIR=/dados
WORKDIR /app
COPY package.json ./
RUN npm install --omit=dev && npm cache clean --force
COPY src ./src
COPY public ./public
VOLUME ["/dados"]
EXPOSE 8080
CMD ["node", "--no-warnings=ExperimentalWarning", "src/index.js"]
