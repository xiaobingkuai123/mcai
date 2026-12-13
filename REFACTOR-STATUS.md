# McAI 1.0.4 implementation and acceptance notes

## Configuration and compatibility

Runtime configuration uses exactly five business files: `config.yml`, `groups.yml`, `permissions.yml`, `gui/java.yml`, and `gui/bedrock.yml`. Defaults are generated together only for an empty installation directory. Existing administrator files are preserved. Previous-schema files and keys are not migrated automatically; administrators must manually prepare the current configuration set when upgrading.

The daily accounting model still uses the server JVM local date. Purchased and consumed points reset daily; current balance is the effective plan's free allowance plus today's purchases minus today's usage. No message cleanup or historical point reconstruction is introduced.

## Implementation

- Native protocol parameters replace built-in model capability mappings. Known thinking controls and JSON types are validated, while arbitrary model IDs and unrelated extension fields pass through. A typed optional `thinking-control` declaration supports unknown gateway switches.
- Player plans use unique priorities, optional single-parent inheritance, explicit group/option access, and independent quota, purchase, request, context, and session-operation settings.
- Private requests restore authoritative stored history before checking sliding/accumulate limits. A zero-round sliding limit sends no history; a zero-round accumulate limit rejects new rounds. Stored messages remain intact.
- Reload prepares and validates a candidate before publishing the runtime reference. Failed candidates preserve the accepted state. In-flight requests retain their accepted transport, model, policy, language, sound, and output resources. Old generations remain retained until shutdown, so repeated reloads retain resources until plugin stop. Database filename and busy timeout require restart.
- Menu actions retain configuration versions. Java actions follow inventory lifetime, confirmations claim once, and Bedrock responses consume tokens once. Navigation and pagination use stable IDs; Java content rows are centered and stay within six inventory rows.
- Title parameters merge shared and per-protocol settings. The configured positive output budget becomes the actual protocol limit. Native DeepSeek titles reuse the conversation response where supported; separate title calls have timeout and local fallback behavior.
- SQLite creates `round_audits` incrementally and writes each audit with its messages transactionally. Audits retain configuration identity, target, cost, and allowlisted parameters, excluding credentials, headers, and arbitrary extensions. Existing rounds are preserved without invented audit data.
- Opaque provider replay is scoped by connection ID, exact model, and an endpoint/protocol/API-version digest. Ordinary conversation text and stored source metadata remain available after endpoint changes.

Protocol completion checks, provider parsers, streaming buffers, cancellation/retry visibility constraints, idempotent charging/refunds, SQLite ownership, public/console sessions, title claims, usage reporting, credential redaction, locale selection, and scheduler abstractions remain covered by regression tests.

## Verification

Release 1.0.4 verification passed all four zh_CN/en_US and bundled/Paper combinations: each ran 182 tests with zero failures, errors, or skips. Run `validate-variants.ps1` to repeat these builds and tests. It checks that all five selected business configurations match their source exactly, all eight required resources occur once, and Gson/SQLite packaging matches the selected dependency mode. Logs, artifacts, and the summary are retained locally under ignored `validation-artifacts/`.

The release contains the two Paper plugin variants, a sources JAR, and a Javadoc JAR. Self-contained dependency variants can be compiled locally using `build.bat <language> bundled` or `bash build.sh <language> bundled`.

## Real-environment boundaries

Local regression tests and mock HTTP/scheduler fixtures do not establish live Paper/Folia server, Java/Bedrock client, Vault/Floodgate, or provider-model acceptance. Test on disposable servers for inventory click/drag behavior, permission changes, reload during streaming, quit/stop/disable, missing optional integrations, and old/duplicate form replies. Bash execution is unverified in the Windows build environment. No live paid provider request is required for the release build.
