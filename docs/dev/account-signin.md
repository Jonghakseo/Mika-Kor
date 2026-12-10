# Signing in with an account

At the top of "Add provider" is the group "Sign in with an account · no key needed": ChatGPT, xAI / Grok, OpenRouter. Tapping one first pops up an explanation panel (what will happen, what to watch out for), and sign-in only starts once the user taps through; after a successful sign-in the provider's details open: account, status, available models (refreshable), Set as main model, Sign out (clears this phone only).

"Sign in with ChatGPT" stays as is (`core/model/chatgpt/`, authorization code + PKCE, local callback). This page covers the other account sign-ins, and the reasons for the ones we explicitly do not do. The local callback (`core/model/oauth/LoopbackCallback.kt`) and PKCE (`core/model/oauth/Pkce.kt`) are shared by ChatGPT and OpenRouter.

Signing in, encrypted storage, refreshing, and calling each provider's own API are four separate steps. Access tokens, refresh tokens and device codes do not go into logs, do not go into diagnostics, and do not go into any text in the UI other than the user code. The session JSON and API keys are kept in the same place (`provider-keys.json`), with the same encryption.

## xAI / Grok (device code)

- Read `https://auth.x.ai/.well-known/openid-configuration`. The issuer must be `https://auth.x.ai`, and the device code and token endpoints must be https with host `auth.x.ai`. If anything doesn't match, stop; no request is sent to any other host.
- The device code (RFC 8628) scope is `openid profile email offline_access grok-cli:access api:access`. The user opens the verification page in the browser and checks the short code, and the app polls to exchange it for tokens. If the verification page's host is not on the allowlist (`auth.x.ai`, `accounts.x.ai`), a fixed official page is opened instead.
- The client is the public sign-in entry point of xAI's official command-line tool (public client_id `b1a00492-073a-47ea-816f-4c329264a828`). This is not an app that xAI registered for Mika; xAI may restrict this kind of use, and the account risks being restricted. The UI states this before sign-in, and nothing happens unless the user taps "Continue".
- Calls go through xAI's own Responses API: `https://api.x.ai/v1/responses` (`ResponsesModel`), not converted to any other protocol.
- When the access token is about to expire, the refresh token is exchanged for a new one, and only one exchange runs at a time. If the refresh is rejected and the token can no longer be used, the tokens on this phone are cleared and "sign-in has expired" is reported.
- Signed in but a call returns HTTP 403: this subscription level cannot use this API (`ModelError.AccountPlanNotAllowed`); no retry. Both the details page and the task outcome suggest switching to an xAI API key.
- Signing out only clears the tokens on this phone. The authorization in the xAI account has to be disconnected by the user in xAI's account settings (there is no usable public revocation).

## OpenRouter (official OAuth PKCE)

OpenRouter's official sign-in method for third-party apps (docs: https://openrouter.ai/docs/use-cases/oauth-pkce); what it yields is an ordinary OpenRouter API key.

- Local callback: `LoopbackCallback` opens a free port picked by the system on `127.0.0.1`, and the callback URL is written as `http://localhost:<port>/auth/callback` (OpenRouter states that any port works for a local callback).
- Open `https://openrouter.ai/auth?callback_url=…&code_challenge=…&code_challenge_method=S256&key_label=Mika&state=…` in the system browser. The verifier is newly generated each time and stays on this phone only.
- The callback brings back `code` and `state`: if the state doesn't match, respond 400 and keep waiting; a callback with neither code nor state (the user declined on the authorization page) is treated as not approved.
- `POST https://openrouter.ai/api/v1/auth/keys`, JSON `{code, code_verifier, code_challenge_method: "S256"}`, returns `key`. 403 means the code or verifier is wrong, or the code has expired (10 minutes); 400 means the challenge method doesn't match. On error only the status code is kept, not the body. The result page is returned to the browser only after the exchange is done.
- Storage: saved as an OpenAI-compatible provider following the OpenRouter preset (`https://openrouter.ai/api/v1`); the key, like other API keys, is encrypted via `KeyCipher` and stored in `provider-keys.json`; the provider records `signIn = "openrouter"` (`services[].signIn` in `providers.json`), and its details are shown in the account sign-in style. The authorized OpenRouter and the OpenRouter where the user entered a key themselves are separate providers (the authorized one is listed as "OpenRouter (signed in)"); authorization does not replace the key the user entered, and signing in again only updates the authorized one. Listing models and calling work the same as with an entered key.
- Signing out only deletes the key on this phone; the provider, models and roles stay. The UI tells the user to go to OpenRouter's Keys page (`https://openrouter.ai/settings/keys`) and delete the key named Mika.

## Not supported

### Claude subscription

Anthropic states that OAuth is only for its own apps; third-party products must use a Console API key or cloud vendor credentials, third-party apps may not offer Claude.ai sign-in, and subscription allowance may not be hooked up to their own requests. Mika keeps using the Anthropic preset with an API key.

### MiniMax account

MiniMax's official docs offer no OAuth for third-party apps: there is no way for a third party to register its own client, and no client_id published for third-party use. Every account sign-in approach that can be found borrows a client registered by someone else, and Mika does not do that. The legitimate approach for third-party tools in MiniMax's docs is a Token Plan (Coding Plan) API key; in Mika, use the MiniMax preset and enter the key.

### Google account (Gemini)

Google does not allow third-party software to borrow the OAuth client of its own tools to access the backend. Third parties must use an AI Studio or Vertex AI API key. Mika keeps using the Gemini preset with an API key.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
