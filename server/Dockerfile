FROM node:24-alpine
WORKDIR /opt/luma
RUN mkdir -p /var/lib/luma && chown node:node /var/lib/luma
COPY server.mjs ./
COPY public/ ./public/
USER node
ENV LUMA_BIND=0.0.0.0 LUMA_DATA=/var/lib/luma
CMD ["node", "server.mjs"]
