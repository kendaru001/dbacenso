FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1

WORKDIR /app

COPY pyproject.toml alembic.ini ./
RUN pip install --upgrade pip && pip install .

COPY app ./app
COPY migrations ./migrations
COPY sql ./sql
COPY scripts ./scripts
COPY static ./static
COPY entrypoint.sh /app/entrypoint.sh

RUN mkdir -p /app/static/maps \
    && chmod +x /app/entrypoint.sh \
    && groupadd --system dbacenso \
    && useradd --system --gid dbacenso --home-dir /app --shell /usr/sbin/nologin dbacenso \
    && chown -R dbacenso:dbacenso /app

USER dbacenso

EXPOSE 8000

HEALTHCHECK --interval=15s --timeout=5s --start-period=25s --retries=5 \
    CMD python -c "import os, urllib.request; port = os.getenv('PORT', '8000'); urllib.request.urlopen(f'http://127.0.0.1:{port}/health/ready', timeout=3)" || exit 1

ENTRYPOINT ["/app/entrypoint.sh"]
