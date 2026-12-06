# player-sync: progress sync for the Player apps. One Python file, no dependencies; data in /data.
FROM python:3.12-alpine
WORKDIR /app
COPY player_sync.py .
# /data belongs to the user the server runs as, so a new volume there is writable.
RUN mkdir /data && chown nobody:nobody /data
ENV PLAYER_SYNC_PORT=8095 \
    PLAYER_SYNC_DB=/data/progress.db \
    PYTHONDONTWRITEBYTECODE=1
VOLUME /data
EXPOSE 8095
USER nobody
HEALTHCHECK --interval=1m --timeout=5s --start-period=10s \
    CMD python3 -c "import os, urllib.request; urllib.request.urlopen('http://127.0.0.1:%s/v1/health' % os.environ.get('PLAYER_SYNC_PORT', '8095'), timeout=4)"
CMD ["python3", "-u", "player_sync.py"]
