## ADDED Requirements

### Requirement: Keys that fail authentication are permanently marked exhausted

A pooled key that gets HTTP 401/403 (invalid key, banned) is marked exhausted (Exhausted), instead of reviving automatically after a rate-limit cooldown expires and taking part in rotation again and again.

#### Scenario: An invalid key no longer revives and poisons rotation
- **WHEN** the pool holds keyA (invalid, requests return 401) and keyB (valid), and a task keeps running for longer than the rate-limit cooldown (60 seconds)
- **THEN** keyA is marked exhausted right after its first 401, and from then on rotation only picks keyB; the loop "keyA revives when its cooldown expires → is picked → 401 → cooldown again" no longer occurs

#### Scenario: The 401 callback carries the status code so the wiring can route it
- **WHEN** a model request returns any of the statuses 401/403/429
- **THEN** the model callback hands the HTTP status code, together with the key and Retry-After, to the key pool wiring, which chooses by status between "rate-limit cooldown (429)" and "mark exhausted (401/403)"

### Requirement: Rate-limit cooldown behavior stays unchanged

A key that gets HTTP 429 is still avoided temporarily according to Retry-After (or the default cooldown duration), and returns to rotation automatically when the cooldown expires.

#### Scenario: 429 is still only a cooldown
- **WHEN** a request with a pooled key returns 429 (with or without Retry-After)
- **THEN** the key is marked rate-limited with a cooldown duration, and when the cooldown expires it thaws automatically and takes part in rotation; a key whose cooldown has not expired is not picked

#### Scenario: A single-key pool still fails truthfully on 401
- **WHEN** a request with the only key in the pool returns 401
- **THEN** the key is marked exhausted, and this request throws the authentication error along the original path (having no other key to switch to does not cause the error to be swallowed or an endless loop)

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
