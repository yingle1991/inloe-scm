FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1

WORKDIR /app

RUN pip install --no-cache-dir "pymysql>=1.1,<3"

COPY zc_gateway ./zc_gateway
COPY admin-ui/dist ./admin-ui/dist

RUN mkdir -p /data/config /data/logs /data/packages

EXPOSE 8710 8711

CMD ["python", "-m", "zc_gateway.cli", "serve", \
     "--host", "0.0.0.0", "--port", "8710", \
     "--admin-host", "0.0.0.0", "--admin-port", "8711"]
