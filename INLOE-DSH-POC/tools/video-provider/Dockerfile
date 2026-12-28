FROM docker.m.daocloud.io/library/python:3.11-slim

ENV PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    VP_PORT=18100 \
    VP_HOST=0.0.0.0 \
    VP_MODEL_DIR=/app/model \
    VP_FFMPEG=ffmpeg \
    VP_OCR_BIN=/app/ocr-vision \
    VP_XIAOE_URL=http://10.0.53.71:8847/apis/ais

RUN sed -i 's|http://deb.debian.org|http://mirrors.tuna.tsinghua.edu.cn|g' /etc/apt/sources.list.d/debian.sources \
    && apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg ca-certificates libgomp1 \
    && rm -rf /var/lib/apt/lists/*

RUN pip install --no-cache-dir -i https://pypi.tuna.tsinghua.edu.cn/simple faster-whisper==1.2.1

WORKDIR /app
COPY server.py /app/server.py
COPY model/ /app/model/

EXPOSE 18100
CMD ["python", "/app/server.py"]
