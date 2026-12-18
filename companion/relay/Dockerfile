FROM node:24-bookworm-slim@sha256:115c0283a4266dd3efe6c0cd3841738842d8fd66fb8b4fd2eebbaee2ff7d27b8
WORKDIR /opt/relay
COPY container.js files.js revocations.js self-host.js server.js ./
USER 1000:1000
EXPOSE 8443
HEALTHCHECK --interval=30s --timeout=5s --start-period=5s --retries=3 CMD ["node", "container.js", "health"]
ENTRYPOINT ["node", "container.js", "serve"]
