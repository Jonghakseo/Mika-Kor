## ADDED Requirements

### Requirement: Outbound HTTPS trusts CAs installed by the user

All outbound HTTPS connections of the app (model APIs, web search, downloads, the built-in browser, MCP and so on) MUST, in addition to system certificates, also trust CA certificates the user has installed in the system settings, so that self-signed endpoints on a corporate intranet (OpenAI-compatible services with certificates issued by an internal CA) can be reached directly without root. The cleartext http permission stays as it is.

#### Scenario: Connecting to an endpoint issued by an internal CA
- **WHEN** the user has installed the company's internal CA in the system settings and configured a self-signed HTTPS OpenAI-compatible endpoint as a provider
- **THEN** connecting to the model and sending and receiving conversation messages work normally, with no certificate validation failure

#### Scenario: A device without user CAs
- **WHEN** there is no user-installed CA on the device
- **THEN** all outbound HTTPS behaves exactly as before the change (public endpoints, which only need system certificates, connect as usual, and self-signed endpoints fail as usual)

#### Scenario: Public endpoints are not affected
- **WHEN** connecting to a normal endpoint issued by a public CA such as Let's Encrypt
- **THEN** certificate validation passes as usual, with no extra prompt or downgrade

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
