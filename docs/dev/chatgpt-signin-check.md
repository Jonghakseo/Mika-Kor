# Desktop check for "Sign in with ChatGPT"

Before going to the phone, get the OpenAI side working on a computer (macOS) first. This check uses the same code as the app: sign-in is in `core/src/main/kotlin/com/wangzan101/mika/core/model/chatgpt/`, the model list is `ModelCatalog`, and calls go through `ResponsesModel`; the entry point is in `core/src/chatgptCheck/` and does not go into the app.

## Command

From the repository root:

```
./gradlew :core:chatgptSignInCheck
```

Optional parameters:

- `-Ptimeout=<seconds>`: how long to wait for the browser callback, default 300 (5 minutes).
- `-Pmodel=<slug>`: which model to use; if omitted, the first reasoning model in the list is picked (or the first model if there is none).
- `-Pkeep`: save the sign-in when the run ends (see "Privacy" below).

## What happens

1. A directory is created at `~/.mika-dev/chatgpt-check/` (permissions 0700); the local identifier and the registered client_id are recorded in host.json inside it, and later runs reuse the same registration, just like the app. The first run registers a new client.
2. A callback listener is opened on 127.0.0.1, and the authorization URL is printed and opened in the default browser (if it can't be opened, copy the URL yourself).
3. Sign in to the ChatGPT account in the browser and approve the authorization. The terminal shows, in order: callback received, token exchanged, ID token verified, `chatgpt.tokens.use.direct` granted, followed by the granted scopes, the email address and the token's validity period.
4. The models are listed (slug and display name).
5. One model is sent "Reply with the single word: pong" once, and the answer and usage are printed.
6. Tool call round trip: the model calls `get_time`, the result is returned to it as function_call_output, and the final answer is printed; it also states whether encrypted reasoning was replayed along with the call (store:false).
7. The refresh token is exchanged once for a new token.
8. Finally a summary: each step gets ✓ or ✗, and if there is any ✗ the process exits with a non-zero code (Gradle shows BUILD FAILED; just read the summary above it).

Common errors are explained in plain language, for example: `subscription_sharing_user_not_eligible` (the account's plan or region does not allow using the allowance in other apps), `usage_limit_exceeded` (the allowance has hit its limit), `unsupported_capability` (it says which item in the request), `access_denied` (Cancel was tapped on the authorization page), client_id mismatch (delete clientId from host.json and try again).

To check only that startup works, use `-Ptimeout=5`: it prints the authorization URL, opens the browser, and then times out and exits after 5 seconds.

## Privacy

- Access tokens, refresh tokens, authorization codes and ID tokens are never printed. The authorization URL does not carry the ID token.
- By default the tokens live only in this run's memory and are gone when the process exits.
- Only with `-Pkeep` are they written to `~/.mika-dev/chatgpt-check/session.json` (permissions 0600); the next run uses only the email address in it as a sign-in hint. When you no longer need it, just delete the file.
- These files are all under the home directory, not in the repository.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
