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

## No server? Use a cloud folder

The players can also sync through a folder in your own cloud storage, over WebDAV: Nextcloud,
ownCloud, Yandex Disk, Koofr, a NAS's WebDAV share. Choose **Settings → Progress sync → WebDAV
folder** in each player and enter the same folder address, user name and password (an app
password, where the service offers them). The folder is created if it isn't there. Each device
keeps its own small file in it (`progress-<device>.json`) and reads the others', so devices never
overwrite each other; changes show up on the other devices within a minute or so rather than at
once. The TV's online library travels the same way.

To try it without an account, `scripts/webdav_test_server.py` is a tiny WebDAV server for your
own network.

### Google Drive (TV)

With **Settings → Progress sync → Google Drive**, the TV shows a short code; enter it at
google.com/device on a phone or computer and pick your Google account. Progress goes into a
**Player Sync** folder the app makes in your Drive, in the same per-device files as above. The
app asks only for files it makes itself (the `drive.file` scope), so it can't see the rest of
your Drive. (Google doesn't allow the hidden app folder, `drive.appdata`, in TV sign-in.)

Whoever builds the app needs a Google OAuth client for it, once:

1. In [Google Cloud console](https://console.cloud.google.com/), create a project.
2. **APIs & Services → Library**: enable the **Google Drive API**.
3. **Google Auth Platform**: set it up as an **External** app with a name and a support email.
   Under **Data access**, add the scopes `openid`, `.../auth/userinfo.email` and
   `.../auth/drive.file`. All three are non-sensitive, so no review beyond the basic checks.
4. **Audience**: while the app is in *Testing*, only the test users you add can sign in, and
   Google ends their sign-in after 7 days. **Publish app** lifts both limits, but first wants a
   home page and privacy policy on a domain you own (filled in under **Branding**).
5. **Clients → Create client**, type **TVs and Limited Input devices**. Put its ID and secret in
   `android/local.properties` (not in git):

   ```
   google.clientId=1234-abc.apps.googleusercontent.com
   google.clientSecret=GOCSPX-…
   ```

Every device that syncs through Drive must use a client from the same Google Cloud project: what
the app may see in Drive belongs to the project, not to one client.

## Online catalog (optional, TV)

The same service can also be the TV's online catalog: give it a Lampac provider with
`--catalog-upstream` (or `PLAYER_CATALOG_UPSTREAM`), for example
`--catalog-upstream http://127.0.0.1:9118/lite/rezka`. In the TV app it's a separate setting,
**Settings → Online catalog**, with its own address, so the two can live on different machines:

```bash
# sync and the catalog on one server
python3 player_sync.py --port 8095 --db ./progress.db --catalog-upstream http://127.0.0.1:9118/lite/rezka
# a catalog-only server (no database; progress stays on each device, or syncs elsewhere)
python3 player_sync.py --port 8096 --no-sync --catalog-upstream http://127.0.0.1:9118/lite/rezka
```

`/v1/health` says which of the two a server runs (`"sync"`, `"catalog"`). Online titles saved
to the library stay on the TV, and travel to other devices with progress when sync (a server or a
folder) is set up.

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
