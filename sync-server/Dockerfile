FROM python:3.12-alpine
WORKDIR /app
COPY player_sync.py .
ENV PLAYER_SYNC_PORT=8095 \
    PLAYER_SYNC_DB=/data/progress.db
VOLUME /data
EXPOSE 8095
USER nobody
CMD ["python3", "-u", "player_sync.py"]
