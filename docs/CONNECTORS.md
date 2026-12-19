# Connectors

Settings → Connectors lets the user sign in to an online service (Google Drive, YouTube, Canva, Pinterest, WPS Office,
Picsart, Dropbox, Notion, GitHub). Once one is connected, every chat session gets two tools:

- `connectors_list`: the connected services, their API base URL and the endpoints worth knowing.
- `connector_request`: an HTTPS call to that service's API, signed with the user's token. The model never sees the token.

Anything that changes data (every method but GET/HEAD, unless the call says `read_only`) is shown to the user as a
question first ("Allow" / "Don't allow"); nothing is sent without a yes. A request can only go to the connector's own
hosts (`hosts` in `connectors.json`), over HTTPS.

## How sign-in works

OAuth 2.0 authorization-code flow in the user's browser, with PKCE where the service supports it. The browser comes
back to a short-lived listener on `http://127.0.0.1:53682/callback` (`Connectors.REDIRECT`); if the app was not there
to hear it, the user pastes the address the browser ended on. Access tokens are refreshed automatically when the
service gives a refresh token. Client IDs, secrets and tokens are stored in `SecureStore` (AES-GCM, key in the Android
Keystore), never in the repository and never in the model's context.

SuiAssist ships no client IDs: each service wants an app registered in its developer console (free). The user does it
once, adds `http://127.0.0.1:53682/callback` as a redirect URL, and pastes the client ID (and secret) into Settings.

| Connector | Register the app at | Client type / notes |
| --- | --- | --- |
| Google Drive, YouTube | console.cloud.google.com → Credentials | "Desktop app" OAuth client. Enable the Drive / Docs / Sheets / Slides / YouTube Data APIs. Unverified apps work for up to 100 test users. |
| Canva | canva.com/developers → Integrations | Connect API integration; redirect URL above; the user's Canva plan decides what the API allows. |
| Pinterest | developers.pinterest.com/apps | New apps start in Trial access: some writes are limited until Pinterest approves the app. |
| WPS Office | open.wps.cn | WPS 365 open platform. The token URL is from its docs; the authorize URL, scopes and API base are best guesses (see below). |
| Picsart | picsart.io | No user sign-in exists: paste an API key. |
| Dropbox | dropbox.com/developers/apps | PKCE, no secret needed. |
| Notion | notion.so/profile/integrations | Public integration. Only pages shared with it are visible. |
| GitHub | github.com/settings/developers | OAuth app. |

## Adding or fixing a connector

Everything about a service is data in `agent/src/main/resources/com/lanqi/weiassist/agent/connectors.json`: endpoints,
scopes, how the token request authenticates (`clientAuth`: `body` or `basic`, `tokenFormat`: `form` or `json`), the
hosts its token may go to, extra headers, and a `hint` the model reads. A service with no sign-in uses `"kind": "apikey"`
and an `apiKeyHeader`. Entries with `"verified": false` have endpoints that could not be checked against the service's
documentation: fix them there if sign-in or calls fail.

## Known limits

- `save_to` and `upload_from` use the session's folder in the app (the one the file tools use without Termux), up to
  100 MB; a file that lives in Termux's folder has to be copied there first.
- The listener port (53682) is fixed because services match redirect URLs exactly; two sign-ins at once are refused.
- If Android ends the app while the browser is open, the listener is gone: paste the address instead.
