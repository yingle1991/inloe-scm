FROM inloe-gateway:k8s-ask-p2

COPY entrypoint.mjs modelPatch.mjs /opt/dsh-web/
COPY profile /opt/dsh-seed-home/profiles/web
COPY inloe-config.json /opt/dsh-seed-home/inloe/config.json
COPY inloe-0.5.37.tgz /opt/dsh/plugins/inloe-0.5.37.tgz

ENV DSH_SEED_HOME=/opt/dsh-seed-home \
    DSH_BIND_HOST=127.0.0.1 \
    INLOE_DSH_LISTEN_PORT=3080 \
    INLOE_API_BASE_URL=http://api:8080 \
    INLOE_DSH_GATEWAY_URL=http://inloe-gateway:8090 \
    INLOE_DSH_TENANT_ID=tenant_001 \
    INLOE_TENANT=tenant_001 \
    DSH_FALLBACK_BASE_URL=http://10.66.11.94:18080/apis/v1 \
    DSH_FALLBACK_PROVIDER=baidu \
    DSH_FALLBACK_DISPLAY_NAME=百度底座-27B \
    DSH_FALLBACK_MODEL=qwen38-27b

WORKDIR /opt/dsh-web
CMD ["node", "/opt/dsh-web/entrypoint.mjs"]
