# player-sync

Shares watch progress between the Mac, iPad and Google TV players. It's one Python file with no
dependencies, and it stores data in a single SQLite file. Run it on the same machine as TorrServer:
any device that can reach TorrServer can then sync too.

## Run it

Pick whichever matches how you run TorrServer.

**Docker**

```bash
docker build -t player-sync .
docker run -d --name player-sync --restart unless-stopped -p 8095:8095 -v player-sync:/data player-sync
```

Docker Compose, next to TorrServer:

```yaml
  player-sync:
    build: ./sync-server
    restart: unless-stopped
    ports: ["8095:8095"]
    volumes: ["player-sync:/data"]
    # environment: { PLAYER_SYNC_TOKEN: "change-me" }
```

**systemd (plain Linux)**

```bash
sudo mkdir -p /opt/player-sync && sudo cp player_sync.py /opt/player-sync/
sudo cp player-sync.service /etc/systemd/system/
sudo systemctl daemon-reload && sudo systemctl enable --now player-sync
```

**Anything with Python 3.9+** (NAS, Raspberry Pi, a Mac):

```bash
python3 player_sync.py --port 8095 --db ./progress.db
```

Check it from another machine:

```bash
curl http://<server>:8095/v1/health
```

Then in the player, go to **Settings → Progress sync**, enter `<server>:8095` and click Save.

## Security

- **Access token:** the service has no accounts. It's meant for your home network, like TorrServer.
  To require a token, set `PLAYER_SYNC_TOKEN` (or pass `--token`) and enter the same token in each player.
- **Data stored:** file names, torrent hashes, playback positions and device names. No video data.
- **Remote access:** expose it the same way you expose TorrServer, e.g. through Tailscale or a VPN.
  Don't publish it directly to the internet without a token and HTTPS (a reverse proxy).

## API

See the docstring at the top of `player_sync.py`. In short: `PUT /v1/progress` sends records, the
newest `updatedAt` wins, and `GET /v1/progress?since=<seq>&wait=25` waits for changes, so updates
arrive within about a second.
