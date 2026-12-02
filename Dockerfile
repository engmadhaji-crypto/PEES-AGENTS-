FROM node:22-bookworm-slim
WORKDIR /app
ENV NODE_ENV=production
COPY package*.json ./
RUN npm ci --omit=dev
COPY server.js schema.sql index.html manifest.json sw.js ./
RUN mkdir -p /data
ENV PORT=3000
ENV PESS_DB=/data/pess.db
EXPOSE 3000
USER node
CMD ["node", "--no-warnings", "server.js"]
