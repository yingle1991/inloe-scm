FROM nginx:1.27-alpine
COPY deploy/app-runtime/nginx.conf /etc/nginx/nginx.conf
RUN chmod 644 /etc/nginx/nginx.conf && mkdir -p /usr/share/nginx/html /tmp
USER 101
EXPOSE 8080
