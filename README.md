# McAI 1.0.4

Private and public AI conversations for Minecraft Paper and Folia, with persistent SQLite sessions, Java inventory menus, and Floodgate Bedrock forms. Supports Chat Completions, OpenAI Responses, Anthropic Messages, and Gemini GenerateContent protocols.

[Download 1.0.4](https://github.com/xiaobingkuai123/mcai/releases/tag/v1.0.4) · [Changes since 1.0.3](https://github.com/xiaobingkuai123/mcai/compare/v1.0.3...v1.0.4)

## What's new since the 1.0.3 release

| Area | 1.0.3 release | 1.0.4 |
| --- | --- | --- |
| Configuration | Most settings in `config.yml` | Five dedicated files for connections/runtime, AI groups, player plans, Java menus, and Bedrock forms |
| Private AI selection | Fixed normal/advanced modes and thinking commands | Configurable groups/options with independent models, native parameters, display, and point costs; `/ai chat <group> <option> <message>` |
| Model parameters | Built-in model capability rules and normalized thinking strengths | Native JSON parameters, typed thinking-control validation, arbitrary model IDs, and optional custom gateway controls |
| Player benefits | Permission groups matched in file order | Unique priorities, single-parent inheritance, explicit group/option access, and plan-specific purchases, quotas, context, and session operations |
| Menus | Fixed mode/session menus | Configurable Java and Bedrock appearance, stable action IDs, navigation, pagination, and protection against stale/duplicate actions |
| Reload | Shared mutable settings | Validated configuration candidates; failed reloads preserve the accepted configuration and in-flight requests retain their accepted settings |
| Storage | SQLite sessions and provider metadata | Transactional per-round request audits and endpoint-scoped opaque replay, while retaining existing stored messages |
| Titles and streaming | Separate title behavior and earlier stream settings | Native DeepSeek titles, independent title parameters and protocol budgets, private newline/threshold thinking buffering, and public preview controls |

The comparison is against the **published `v1.0.3` tag**, including the follow-up changes previously available only on `main`. Configuration requires manual transfer when upgrading; see below.

## Requirements and downloads

- Java 21 or later and Paper/Folia 1.21 API compatibility.
- An API service implementing your selected protocol and valid credentials when required. Local unauthenticated services may use a blank API key.
- Optional: Vault plus an economy plugin for point purchases, Floodgate for Bedrock forms, and PlaceholderAPI for player context.

The release provides:

| File | Purpose |
| --- | --- |
| `mcai-1.0.4-paper-zh_CN.jar` | Plugin with Chinese configuration comments/default templates; Paper/Folia loads Gson and SQLite JDBC |
| `mcai-1.0.4-paper-en_US.jar` | Plugin with English configuration comments/default templates; Paper/Folia loads Gson and SQLite JDBC |
| `mcai-1.0.4-sources.jar` | Java source archive |
| `mcai-1.0.4-javadoc.jar` | Generated Java API documentation |

Install **one** plugin JAR. Both plugin variants contain Chinese and English player messages. Configuration template language is selected at build time; player language uses `language: auto` and `default-language` at runtime. Paper/Folia needs network access to download dependencies missing from its local cache.

For a self-contained dependency build, download the source and run the build scripts with `bundled`; see [Build and validation](#build-and-validation).

## Installation and upgrade

1. Stop the server and back up the entire `plugins/McAI/` directory, especially `sessions.db` and `dayuse.yml`.
2. Replace the plugin JAR, leaving only one McAI plugin JAR in `plugins/`.
3. For a new installation, start with an empty McAI data directory; the plugin generates all five configuration files together.
4. For an existing installation, manually prepare all five current configuration files using either the [Chinese templates](src/main/resources) or the [English templates](src/main/config/en_US). Transfer credentials, endpoints, models, prompts, costs, permissions, and appearance settings from your backup. Preserve the database and point data.
5. Restart and review startup validation errors before use. Later supported changes can use `/ai reload`; database filename and busy timeout require a restart.

**Upgrading from 1.0.3:** move fixed private modes and `points.*-cost` into `groups.yml` options and their `cost-points`. Move `permissions.groups`, daily allowances, purchase rules, private context limits, and session permissions into `permissions.yml` plans. Global transport settings now live under `ai.request`, and menu settings live exclusively in `gui/java.yml` and `gui/bedrock.yml`. Replace old normalized thinking settings with explicit native protocol parameters. Update player commands to `/ai chat <group> <option> <message>`.

There is no automatic conversion or migration of old files/keys. Existing administrator files are never overwritten. A nonempty installation missing any of the five required files is rejected with the missing filenames. SQLite messages are retained and the audit table is created incrementally; historical rounds are not assigned fabricated audit data. Legacy YAML histories from versions before SQLite are not imported automatically.

## Configuration

| File | Purpose |
| --- | --- |
| [config.yml](src/main/resources/config.yml) | Connections, authentication, transport, public AI, database, titles, language, and global runtime |
| [groups.yml](src/main/resources/groups.yml) | AI groups/options, actual model IDs, native parameters, thinking display, and per-request costs |
| [permissions.yml](src/main/resources/permissions.yml) | Player plans, daily points, purchases, access, request limits, and session operations |
| [gui/java.yml](src/main/resources/gui/java.yml) | Java inventory menus, styles, actions, decoration, and pagination |
| [gui/bedrock.yml](src/main/resources/gui/bedrock.yml) | Bedrock forms, text, images, actions, and pagination |

Connection IDs may be arbitrary lowercase IDs. `api-type` selects `chat`, `responses`, `messages`, or `generate-content`. Known provider names/prefixes supply provider identity; an optional `provider` overrides it. A generic gateway does not need a recognized provider name. Optional authentication modes are `default`, `none`, `bearer`, `x-api-key`, and `x-goog-api-key`; custom headers override matching automatic headers.

| Protocol | Example base URL | Request path |
| --- | --- | --- |
| OpenAI Responses | `https://api.openai.com` | `/v1/responses` |
| OpenAI Chat | `https://api.openai.com` | `/v1/chat/completions` |
| DeepSeek Chat | `https://api.deepseek.com` | `/chat/completions` |
| Anthropic Messages | `https://api.anthropic.com` | `/v1/messages` |
| Gemini GenerateContent | `https://generativelanguage.googleapis.com` | `/v1beta/models/<model>:generateContent` |

Do not put the complete request path in a base URL. A gateway must implement the chosen protocol. Optional Gemini explicit caching is disabled by default and may incur provider charges when enabled.

### AI options and thinking

Each enabled option defines `adapter`, `model`, nonnegative integer `cost-points`, `thinking-state`, `thinking-display`, and native `parameters`. Objects merge recursively; arrays and scalars replace. Request structure and replay fields managed by the plugin cannot be overridden.

`thinking-state` is `enabled`, `disabled`, or `provider-default`. Disabled thinking requires an explicit native disabled value; a low effort does not imply disabled thinking. `provider-default` omits explicit thinking controls. Display is independently `none`, `summary`, or `reasoning` and only shows content actually supplied by the provider. The plugin validates known native fields and JSON types, without a model whitelist, effort alias conversion, or automatic substitution for unsupported disabled thinking.

Set an explicit output budget appropriate to the protocol: Chat `max_tokens` or model-supported `max_completion_tokens`, Responses `max_output_tokens`, Messages `max_tokens`, or GenerateContent `generationConfig.maxOutputTokens`. Native parameters and model capabilities must match the provider documentation. Unknown model IDs and unrelated extension parameters pass through.

A gateway with an unknown thinking switch may declare `thinking-control: {parameter: gateway.reasoning, enabled-value: true, disabled-value: false}` beside `parameters`. The actual parameter must match the declared state and JSON type. This validation declaration is never sent to the API and cannot redefine known native controls.

Default ordinary-player options are DeepSeek `off` (1 point), DeepSeek `low` (2 points), and OpenAI `fast` (2 points). Higher-cost options require plan access. The supplied enabled examples use `deepseek-flash` and `gpt-6.1-terra`; configure keys and confirm account/model availability. Gemini, Anthropic, and local examples remain disabled until configured. Public AI defaults to DeepSeek with explicit disabled thinking and 4096 output tokens. No AI request is made merely by loading the plugin.

### Plans, points, and context

The highest unique-priority plan matching a player's permission wins, with `default-plan` as fallback. Plans support one parent: maps merge and lists replace. Explicit group allowlists avoid opening newly added costly groups. `*` includes future entries; `!id` excludes; option access cannot open an unauthorized group. Command permissions such as `mcai.use` and `mcai.admin` remain separate from plan benefits. `/ai plan <online-player>` displays the effective plan for administrators.

Daily balance is the current plan's free allowance plus today's purchased points minus today's used points. The server JVM local date resets both purchases and usage; purchased points do not carry into the next day. Default players receive 10 daily free points and may buy up to 20 daily at 100 server currency per point. Purchases need Vault and an economy provider. Existing request lifecycle and idempotent refund handling remain in place.

Private context and session operations come from the effective plan. `sliding` replays the latest configured rounds; `accumulate` refuses new rounds at the limit. With `context-rounds: 0`, sliding sends no historical rounds and accumulate refuses new rounds. These limits do not delete stored messages. Public AI and console have independent context settings.

### Sessions, titles, streaming, and reload

SQLite stores independent private, console, and public conversations. Back up the database with the server stopped. Provider source metadata remains separate from visible text. Opaque replay is scoped to the exact model and a connection/endpoint/protocol/API-version identity; changing an endpoint invalidates old opaque replay while retaining ordinary messages.

Title modes are `none` (default), `same-model`, and `connection`. DeepSeek native titles reuse the conversation response where supported. Separate title calls may cost extra and use a 15-second timeout with local fallback. Independent `parameters` and per-protocol `protocol-parameters` configure title requests; `max-output-tokens` controls their actual protocol budget.

Private streams use BossBar previews and optional buffered thinking text. Public deltas update previews and the completed answer is broadcast; `audience: asker` only restricts previews. Completion checks, incomplete-response handling, usage logs, stop/cancel/timeout, and refunds remain active.

Reload validates a complete candidate before publishing it. Invalid candidates retain the previous configuration. Accepted requests keep their transport, model, parameters, quota/context policy, and output resources. Stale menus/inputs ask the player to refresh. Retired resource generations are released after their active requests and background tasks finish.

Java layouts center content rows and support up to six rows; decoration fills unused border slots. Styles cascade from defaults through category/menu/action/navigation/group/option/button overrides. `button-order` uses stable action IDs. Bedrock uses native single-column forms. Fixed content slots are unsupported.

### Request audits

Each stored round writes a `round_audits` row in the same transaction as its messages. Audits record group/option, connection, protocol, model, configuration version, listed/charged points, and allowlisted thinking/output parameters. Credentials, authentication, arbitrary headers, and unknown extension parameters are excluded.

Administrators can inspect the database with a read-only SQLite connection:

```sql
SELECT c.owner_type,c.owner_key,c.history_no,a.first_sequence,a.last_sequence,
       a.group_id,a.option_id,a.connection_id,a.protocol,a.model,a.config_version,
       a.listed_points,a.charged_points,a.parameters_json
FROM round_audits a JOIN conversations c ON c.id=a.conversation_id
ORDER BY a.id DESC LIMIT 100;
```

## Commands and permissions

Use `/ai` for the main menu and `/ai help` for current command help. For example, `/ai chat deepseek low explain redstone` selects a configured group/option. Omitting the message enters interactive input after selection. Enter `c` or `cancel` to cancel input.

```text
/ai chat <group> <option> [message]
/ai stop
/ai session
/ai session list [page]
/ai session new
/ai session open [--id] <number>
/ai session rename [--id] <number> <name>
/ai session delete [--id] <number>
/ai session view [--id] <number>
/ai session clear
/ai admin session view --id <ID> [page]
/ai buy [amount]
/ai clear
/ai public chat <message>
/ai public clear
/ai public setname <name>
/ai plan <online-player>
/ai give <player> <amount>
/ai take <player> <amount>
/ai reload
```

| Permission | Default | Purpose |
| --- | --- | --- |
| `mcai.use` | Everyone | Plugin/private AI commands |
| `mcai.public.use` | Everyone | Public AI, also subject to plan access |
| `mcai.admin` | Operators | Administrative commands |
| `mcai.admin.session.view` | Operators | Read-only review of any session by internal ID |
| `mcai.group.vip` | Disabled | Match the example VIP plan |
| `mcai.group.admin` | Operators | Match the example administrator plan |

## Build and validation

Use Java 21 or later and Maven. Run `build.bat` on Windows or `bash build.sh` on Linux/macOS. The interactive scripts select configuration language and dependency mode, with English preselected. Use arrow keys and Enter, B to go back, or Q to quit.

Scripted examples:

```bat
build.bat zh_CN paper
build.bat en_US paper
build.bat zh_CN bundled
build.bat en_US bundled
```

```bash
bash build.sh zh_CN paper
bash build.sh en_US paper
bash build.sh zh_CN bundled
bash build.sh en_US bundled
```

`paper` produces `target/mcai-1.0.4-paper.jar`, declaring Gson and SQLite JDBC for server loading. **For a self-contained dependency version, run either script with `bundled`** to produce `target/mcai-1.0.4.jar` with both libraries included. Paper API and optional server integrations remain provided by the server. Each build cleans `target/`; copy artifacts before building another combination. The release publishes the two Paper plugin variants, sources, and Javadoc; bundled plugin variants are built locally as needed.

For direct Maven builds:

```text
mvn -B -ntp clean verify
mvn -B -ntp -Ppaper-libraries -Dmcai.config.directory=src/main/config/en_US clean package
```

`validate-variants.ps1` builds all four language/dependency combinations, runs the regression suite for each, and checks resource uniqueness, exact configuration contents, and dependency packaging. Generated logs and artifacts stay under `validation-artifacts/` locally.

This version has passed real-server testing. Automated regression tests also cover protocol bodies, configuration, accounting, storage, reload behavior, and menu logic.

## Session numbers and read-only review

`/ai session open 1`, `view 1`, `rename 1 <name>`, and `delete 1` address the current player's **display number**. `#1` means exactly the same thing. A missing display number never falls back to a database ID. `open` switches the active session; `view` only displays messages. The normal commands, including those executed by administrators, remain restricted to the caller's own sessions and the applicable session-operation permissions.

For a stable reference, all players can use `/ai session open --id 105`, `view --id 105`, `rename --id 105 <name>`, or `delete --id 105`. Only this position of `--id` is supported. **Compatibility change:** older plain numeric arguments could mean database IDs; update scripts that depend on this behavior to use `--id` explicitly.

Display numbers are unique within `(owner_type, owner_key)` and new sessions receive the smallest unused positive number. Existing numbers and database relationships are preserved. Global internal IDs keep SQLite AUTOINCREMENT semantics and are never reused. Confirmations, GUI actions, request tokens, title tasks, and chat context references retain internal IDs, so reuse of a display number cannot redirect an old action to a new session.

Ordinary help and completion emphasize display numbers. Any player can use `--id` for their own sessions, subject to operation permissions. Completion hints may briefly be stale; execution checks ownership and permissions again.

Administrators and the console can run `/ai admin session view --id 105 [page]`. Permission `mcai.admin.session.view` defaults to operators and is a child of `mcai.admin`; explicit denial is respected. This independent entry reviews player, Public AI, and console sessions by global internal ID. It prints scope, available online player name plus UUID, display number, internal ID, title, timestamps, provider/model/title status and messages (eight records per page). Offline players retain their UUID without an offline profile lookup. This text view has no write actions and never creates or activates a session or loads chat context. It does not grant cross-owner editing or deletion.


## License

[GNU General Public License v3.0](LICENSE).
