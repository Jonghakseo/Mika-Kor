# Self-hosted remote CLI / MCP

Scope of the first version: one user, one device, one gateway process. The gateway provides HTTPS CLI / MCP forwarding, and the phone connects out over WSS; the phone needs no public inbound port and no extra VPN. The deployment code and the English guide are in [companions/relay/README.md](../../companions/relay/README.md).

## Deployment and pairing

Prepare a domain name pointing at the server, Docker Compose, and inbound TCP 80/443. Do not publish the gateway's HTTP port 8787 directly to the internet.

```sh
cd companions/relay
cp .env.example .env
# Edit .env and set MIKA_DOMAIN; fill in only your own domain name, without protocol or path
docker compose build
docker build --target caddy-check .
docker compose run --rm relay -init-owner-key -owner-key-file /data/owner-key
docker compose up -d
docker compose cp relay:/data/owner-key ./owner-key
chmod 600 owner-key
```

View the owner-key file privately on this machine. It is the admin key, not the MCP token, and does not go into any client configuration. Initialization never overwrites an existing key. Caddy obtains the certificate automatically and proxies WebSocket; only Caddy publishes host ports. The domain and ports must be reachable, and the data and certificate volumes must be kept.

Open the gateway's HTTPS address in a browser, enter the admin key and click Create pairing code. A pairing code is valid for five minutes and can be used only once. On the phone, fill in the address and the pairing code under Settings > Advanced > Connect a computer > Remote; after pairing, "Allow remote access" still has to be turned on explicitly. Before switching to another phone, the old pairing must be revoked.

### When the server already runs Nginx

When ports 80/443 are already used by an existing Nginx, use the separate [compose.nginx.yaml](../../companions/relay/compose.nginx.yaml) instead, and do not merge it with the default Compose file. Configure the same .env and run with a fixed project name:

```sh
docker compose -p mika-relay -f compose.nginx.yaml build
docker compose -p mika-relay -f compose.nginx.yaml run --rm relay -init-owner-key -owner-key-file /data/owner-key
docker compose -p mika-relay -f compose.nginx.yaml up -d
docker compose -p mika-relay -f compose.nginx.yaml cp relay:/data/owner-key ./owner-key
chmod 600 owner-key
```

The gateway is published only on the server's 127.0.0.1:18787; Nginx must be on the same host. Change the domain name and certificate paths in [nginx.conf.example](../../companions/relay/nginx.conf.example) to the real values, and add it to the existing http configuration as a separate virtual host. The certificate must cover that domain, and renewal and a graceful reload after renewal must already be arranged. First check that the domain name, the map name and port 18787 do not conflict, then run nginx -t, and after it passes do a graceful reload; if it fails, withdraw only the new configuration. The example keeps the WebSocket upgrade and turns off buffering, proxy retries and access logs for forwarded requests.

All later Compose commands use the same project name and -f argument. To roll back, disable the new virtual host, validate and gracefully reload Nginx, then run docker compose -p mika-relay -f compose.nginx.yaml down; keep the data volumes. Do not switch to binding the backend port publicly, and do not start the default Compose file's Caddy in this deployment.

## Clients and the unified token

The phone's existing `McpSettings` access token is used for the local network, the remote CLI and MCP alike. The gateway does not generate, verify, store a digest of or sync this token; it only forwards `Authorization` transparently, and every request is verified by `RemoteAccess` on the phone. When the local network switch is off, a remote connection that has been explicitly turned on can still use this token. The temporary USB token is still used only for the loopback entry point and cannot be used remotely.

- MCP: on the phone, choose "MCP > Remote" and copy the configuration into a client that supports a custom Authorization request header; the address is `https://<your domain>/mcp`.
- CLI: on the phone, choose "CLI / Skill > Remote", copy the access token into a private file on the computer, and run the connect command shown on the page. The command does not contain the token itself.

```sh
chmod 600 /path/to/token
mika connect --url https://mika.example.com --token-file /path/to/token
mika --url https://mika.example.com --token-file /path/to/token doctor
mika --url https://mika.example.com --token-file /path/to/token task list --limit 5
```

Every remote call must pass `--url` and `--token-file`; `mika connect` only verifies the connection and does not save the remote configuration. Both protocols reach the same task service on the phone, and creating, querying, waiting on, answering, steering and cancelling tasks behave the same as on the local network.

### Wake and unlock through the gateway: off by default

Remote wake and unlock let whoever holds the token enter the screen lock PIN/password on the phone. On the local network, only devices on the same network can reach the phone; through the gateway it is the whole internet, and the gateway itself can see the token. So by default requests that come through the gateway **cannot see** the screen capability (`mika_device_state`, `mika_wake_device`, `mika_unlock_device` and `/api/v1/device`, and the capabilities of `/api/v1` do not list `device_state` either): the tools and endpoints do not appear at all, rather than appearing and then refusing. To wake and unlock through the gateway, all three must be turned on on the phone: "Allow remote access", "Allow wake and unlock through the gateway" on the Remote page (off by default, stored in the encrypted gateway configuration, and reset to off by pairing or re-pairing), and the existing "Allow remote wake and unlock". Behaviour over the local network and USB is unchanged.

After the access token is changed on the phone, the old token stops working immediately for both the local network and remote access, with no need to sync the gateway; clients must update their configuration. Task ownership follows the token slot (`RemoteOwnership.NETWORK`) rather than the token value, so after a token change the new token can still query, download and export the earlier tasks; USB, which changes its token on every boot, is handled the same way (`RemoteOwnership.USB`). Unpairing only revokes the device channel and does not change the access token; after re-pairing, clients that hold that token can still access the phone. If those clients need to be cut off, change the token on the phone.

The gateway does not provide OAuth authorization discovery, registration, authorization or refresh. Clients that only accept an OAuth flow and cannot configure a Bearer request header are not supported for now. Browser requests with an Origin are still rejected by the phone; the existing MCP uses stateless JSON, and no SSE is added.

## Architecture and credential responsibilities

| Credential | Purpose | Where it is kept |
| --- | --- | --- |
| Phone access token | Unified authentication of CLI / MCP requests | Encrypted storage on the phone, clients configured by the user |
| Device channel credential | The paired phone establishing WSS, unpairing | Encrypted storage on the phone, a digest on the gateway |
| Admin key | Creating pairing codes, managing unpairing | A private file on the gateway, a digest in the process |

`RemoteAccess.handle` handles authentication and protocol errors in one place before entering `RemoteEndpoints`; the local listener and the remote channel share the task service. The LAN private address check is kept. Remote requests use a non-loopback source and do not get USB privileges. Failure cooldowns are counted separately per caller: the gateway passes the caller address it sees (the IPv4 address or the /64 prefix of IPv6) to the phone along with the request, and the phone counts per "gateway + caller", separately from the addresses of the local listener. A caller that guesses wrong repeatedly only puts itself into cooldown, and during the cooldown not even the correct token is let through, so "guessed right" is never revealed to it. When the gateway sits behind a reverse proxy, all connections come from the proxy, so `-trust-proxy` must be added, so that the gateway takes the caller from the last X-Forwarded-For entry appended by the proxy (read only when the direct peer is a loopback or private address); both Compose files already add it, and the Nginx example overwrites that header with `$remote_addr`. The gateway's own rate limits for the admin key, pairing and forwarding are also counted per the same caller. `McpRuntime` provides the phone's unified token for the remote channel and refuses access when remote access is off; pairing by itself does not enable remote access.

`RelayGateway` validates the HTTPS address and the pairing response, and does not follow redirects. `RelayClient` allows through, by whitelist, GET/POST/DELETE on `/mcp`, `/api/v1` and `/api/v1/…`, and separately keeps the query as well as the Authorization, Origin, X-Mika-Client and protocol headers; each endpoint's methods, parameters and task permissions are still checked by the phone. The gateway does not proxy arbitrary URLs or TCP.

`RelaySettings` saves the device configuration atomically, encrypted with a separate Keystore key, and its state flow contains only non-secret fields. `RelayNetwork` notices network changes, and `McpService` reuses the foreground service and the notification's close action. The in-app guide uses existing components and English, Simplified Chinese and Traditional Chinese resources; switching the guide does not change permissions, and the token is read only when copying.

The gateway's web UI uses Go templates and embedded local CSS/JS, with no framework, Node build or CDN. Colors, font sizes, spacing, grouped cards and button sizes map to the app's semantic values, and it adapts to light/dark mode and narrow screens. Three dictionaries, English, Simplified Chinese and Traditional Chinese, cover the interface, errors, form validation and confirmation dialogs; by default it follows the browser, a language can be chosen separately, and the cookie stores only the language. The admin key is never filled back in, pairing management does not use the browser's credential storage, and submitting and confirming also work without JS.

## Disconnection and revocation

Turning remote access off closes the channel immediately and keeps the pairing; unpairing first closes it and then asks the gateway to delete the device identity, and when the network is down, the closed state is kept so it can be retried. "Unpair phone" in the web UI runs only after confirmation.

Connections are rebuilt with backoff, and operations are not replayed; every request has its own ID, and a repeated ID on the same connection is not executed. At most eight requests at a time, a body limit of 1 MiB, limits of 8 KiB each for the query and the headers, and a timeout of 65 seconds, which covers the phone's state wait of at most 50 seconds. When a result on the phone is too large, an error is returned, and the channel is not revoked because of it.

`device_offline` means there is no usable channel, and `delivery_unknown` means the request may have been executed but the result was lost; query the task status, and do not automatically resend a task, a steer message or an unlock. The CLI conservatively reports `outcome_unknown` for an HTTP 5xx on a write request. Cancelling a wait cannot undo an action that was already executed. Commands do not pile up while offline.

## Verification and operations

```sh
cd companions/relay
go test -race ./...
go vet ./...
cd ../..
./gradlew :core:test :app:testDebugUnitTest :core:cliTest :core:relayTest
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -PdevInstall
```

The cross-language test starts a real Go gateway and calls the real Python CLI and MCP through the production Kotlin tunnel and the phone's authentication, verifying shared tasks, rotation of the unified token, rejection of the USB token and unpairing. Ordinary JVM tests do not require Go. The UI tests are `RelaySectionTest` and `ComputerAccessScreenTest`; the dev build is kept separate from the release build through `devInstall`.

`/healthz` only proves that the gateway process is available; it does not mean the phone is online. A proxy must keep Host, WebSocket and the protocol headers, overwrite X-Forwarded-For with the caller address, have a timeout longer than 65 seconds, and disable automatic request retries. By default no bodies or credentials are logged, and the reverse proxy must do the same. Backups contain the device identity, and restoring an old backup may restore a revoked device; rotating the admin key requires replacing the private file and restarting, and does not change the phone's token.

HTTPS terminates at the gateway/proxy, so technically the gateway can read request headers and task content, and a trusted gateway must be used; this scheme is transparent forwarding with authentication on the phone, not end-to-end encryption from the client to the phone. PINs/passwords are still handled only on the phone. Android background restrictions, force stop, network loss and reboots affect availability, and certificates, standby, network switching and the first-unlock restriction must be verified separately.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
