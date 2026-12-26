# McAI 1.0.5

Private and public AI conversations for Minecraft Paper and Folia, with persistent SQLite sessions, Java inventory menus, and Floodgate Bedrock forms. Supports Chat Completions, OpenAI Responses, Anthropic Messages, and Gemini GenerateContent protocols.

## Features

- **Chat privately or in public.** Choose an AI group and model option with `/ai chat deepseek low explain redstone`, or broadcast a shared answer with `/ai public chat explain redstone`.
- **Keep separate conversations.** Create, rename, switch and review numbered SQLite sessions. Configure context limits and automatic titles.
- **Control access and costs.** Assign plans by permission, set daily allowances and per-option prices, and offer point purchases through Vault.
- **Customize the interface.** Configure Java inventory layouts and Bedrock forms separately. Both support English and Chinese player messages.

[Download McAI 1.0.5](https://github.com/xiaobingkuai123/mcai/releases/tag/v1.0.5)


## Requirements and downloads

- Java 21 or later and Paper/Folia 1.21 API compatibility.
- An API service implementing your selected protocol and valid credentials when required. Local unauthenticated services may use a blank API key.
- Optional: Vault plus an economy plugin for point purchases, Floodgate for Bedrock forms, and PlaceholderAPI for player context.

The release provides:

| File | Purpose |
| --- | --- |
| `mcai-1.0.5-paper-zh_CN.jar` | Plugin with Chinese configuration comments/default templates; Paper/Folia loads Gson and SQLite JDBC |
| `mcai-1.0.5-paper-en_US.jar` | Plugin with English configuration comments/default templates; Paper/Folia loads Gson and SQLite JDBC |
| `mcai-1.0.5-sources.jar` | Java source archive |
| `mcai-1.0.5-javadoc.jar` | Generated Java API documentation |

Install **one** plugin JAR. Both plugin variants contain Chinese and English player messages. Configuration template language is selected at build time; player language uses `language: auto` and `default-language` at runtime. Paper/Folia needs network access to download dependencies missing from its local cache.

For a self-contained dependency build, download the source and run the build scripts with `bundled`; see [Build and validation](#build-and-validation).

## Installation and upgrade

1. Stop the server and back up the entire `plugins/McAI/` directory, especially the configured database (`sessions.db` on 1.0.4 or `conversations.db` on new installations) and `dayuse.yml`.
2. Replace the plugin JAR, leaving only one McAI plugin JAR in `plugins/`.
3. For a new installation, start with an empty McAI data directory; the plugin generates all five configuration files together.
4. **Upgrading from 1.0.4:** keep your five configuration files and point data. Set `ai.sessions.database.file` to an unused filename (new default: `conversations.db`). Do not rename the old database to this path. The schema has changed: incompatible databases prevent startup, and history is not migrated. Keep the old database for rollback. Compare the [Chinese](src/main/resources) or [English](src/main/config/en_US) templates to enable optional menu features.
5. Restart and review startup validation errors before use. Later supported changes can use `/ai reload`; database filename and busy timeout require a restart.

Existing configuration files are never overwritten. A nonempty installation missing any required configuration file is rejected. If upgrading from 1.0.3 or earlier, first review the [1.0.4 configuration changes](https://github.com/xiaobingkuai123/mcai/releases/tag/v1.0.4).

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

### Inventory layout and Bedrock routing

In `gui/java.yml`, `defaults.layout` is inherited field by field by `menus.<id>.layout`, including `options` → `options-<group>`. Existing files need no rewrite: without layout settings the symmetric seven-column layout remains. Local `rows.min/max` win over local `min-rows/max-rows`; a more specific menu wins over defaults. Example under `menus.main`:

```yaml
layout:
  rows: {mode: FIXED, fixed: 5}
  order: CENTER_OUT
  alignment: {horizontal: CENTER, vertical: CENTER, align-incomplete-lines: true}
  spacing: {horizontal: 1, vertical: 0}
  fixed-slots: {chat: 10, back: 40}
```

`AUTO` uses the smallest fitting height (1–6 rows). `page-size` caps automatic entries; `stable-page-height` keeps the last page full height. `button-order` uses existing IDs.

`order` controls placement sequence; `alignment.horizontal` and `alignment.vertical` position content independently. `CENTER_OUT` starts from the center of the aligned line, not the entire chest. For three buttons in seven usable slots, with no gaps or obstacles and `align-incomplete-lines: true`:

```text
ROW        + LEFT    1 2 3 · · · ·
ROW        + CENTER  · · 1 2 3 · ·
CENTER_OUT + LEFT    3 1 2 · · · ·
CENTER_OUT + CENTER  · · 3 1 2 · ·
CENTER_OUT + RIGHT   · · · · 3 1 2
```

For centered content, use `CENTER` on both axes with `CENTER_OUT` as above. `align-incomplete-lines` controls whether short lines align independently. The center choice is deterministic even when symmetry is impossible (left-middle first for an even grid). Fixed slots, navigation, padding and available space can shift the result away from the geometric center of the chest.

Spacing counts empty slots: 0 is compact, 1 leaves one slot, and 2 leaves two. Within a row the grid uses a fixed stride, so fixed or reserved slots can skip grid positions and lower page capacity even if other free slots meet the minimum gap. Gaps between rows may grow around obstacles. In `COLUMN` mode the same rules apply within and between columns.

Known zero-based fixed buttons repeat outside pagination, reserve space even when hidden and never grant access. Global fixed IDs apply only to menus supporting them; unknown IDs are configuration errors. Use `previous`, `next`, `back`, `close` for navigation. In `menus.sessions-book-volumes.layout.fixed-slots`, `session-entry: 13` fixes the current volume's book button on every volume. Dynamic session and message rows cannot be fixed. Decoration fills only unused borders.

A layout may have zero automatic slots when every possible content button for that menu has a fixed slot; navigation still needs room. Menus with dynamic session or message rows still require automatic slots. The main menu shows Close when enabled but has no Back button; Previous appears only after the first page.

In `gui/bedrock.yml` set `gui-selection.enabled: true` to use inventories for `KEYBOARD_MOUSE` and, only for unknown input, `WINDOWS` (UWP/WIN32). `INPUT` and `DEVICE` inspect one field; `ANY` needs one match, `ALL` needs both. Only inconclusive decisions use `fallback` (`BEDROCK` or `JAVA`). Floodgate reports may not track live device changes. Identity, language and native text prompts remain independent. Reload with `/ai reload` and reopen menus.

### Request audits

Each stored round writes a `round_audits` row in the same transaction as its messages. Audits record group/option, connection, protocol, model, configuration version, listed/charged points, and allowlisted thinking/output parameters. Credentials, authentication, arbitrary headers, and unknown extension parameters are excluded.

Administrators can inspect the database with a read-only SQLite connection:

```sql
SELECT c.owner_type,c.owner_key,c.session_no,a.first_sequence,a.last_sequence,
       a.group_id,a.option_id,a.connection_id,a.protocol,a.model,a.config_version,
       a.listed_points,a.charged_points,a.parameters_json
FROM round_audits a JOIN conversations c USING(owner_type,owner_key,session_no)
ORDER BY a.created_at DESC LIMIT 100;
```

## Commands and permissions

Use `/ai` for the main menu and `/ai help` for current command help. For example, `/ai chat deepseek low explain redstone` selects a configured group/option. Omitting the message enters interactive input after selection. Enter `c` or `cancel` to cancel input.

```text
/ai chat <group> <option> [message]
/ai stop
/ai session
/ai session list [page]
/ai session new
/ai session open <number>
/ai session rename <number> <name>
/ai session delete <number>
/ai session view <number>
/ai session clear
/ai session view <number> <player|UUID|@public|@console> [page]
/ai session open <number> <player|UUID>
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
| `mcai.group.vip` | Disabled | Match the example VIP plan |
| `mcai.group.admin` | Operators | Match the example administrator plan |

## Session numbers, review and switching

`/ai session open 1` switches your active session. `/ai session view 1` shows its messages without switching. `rename 1 <name>` and `delete 1` operate on your own sessions only. Use positive decimal numbers. Personal operations follow the effective permission plan.

SQLite uses `(owner_type, owner_key, session_no)` as the primary key. Players (UUID), the console and Public AI each receive the lowest unused number starting at 1. Messages and round audits extend this key with their sequence. Deferred actions carry a generation guard so a reused number cannot receive a stale reply, title or deletion.

Only `mcai.admin` and the server console can specify a target. Use an exact online name or a full UUID (including offline players). `/ai session view 2 Steve [page]` reviews eight messages per page without creating or activating a session. `@public` and `@console` select server sessions for review. `/ai session open 2 Steve` changes **Steve’s** active session, not the administrator’s. Busy players cannot be switched. The console may omit the target to view or open its own session.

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

`paper` produces `target/mcai-1.0.5-paper.jar`, declaring Gson and SQLite JDBC for server loading. **For a self-contained dependency version, run either script with `bundled`** to produce `target/mcai-1.0.5.jar` with both libraries included. Paper API and optional server integrations remain provided by the server. Each build cleans `target/`; copy artifacts before building another combination. The release publishes the two Paper plugin variants, sources, and Javadoc; bundled plugin variants are built locally as needed.

For direct Maven builds:

```text
mvn -B -ntp clean verify
mvn -B -ntp -Ppaper-libraries -Dmcai.config.directory=src/main/config/en_US clean package
```

`validate-variants.ps1` builds all four language/dependency combinations, runs the regression suite for each, and checks resource uniqueness, exact configuration contents, and dependency packaging. Generated logs and artifacts stay under `validation-artifacts/` locally.

Automated regression tests cover protocol bodies, configuration, accounting, storage, reload behavior, and menu logic.

## License

[GNU General Public License v3.0](LICENSE).

## McAI 1.0.5 — changes since 1.0.4

McAI 1.0.5 has been tested on a live Minecraft server.

**Before upgrading:** stop the server and back up `plugins/McAI/`, including `sessions.db` (or your custom database) and `dayuse.yml`. Set `ai.sessions.database.file` to a new, unused filename such as `conversations.db`. Keep the old database for rollback. The plugin rejects incompatible schemas and does not migrate history. Existing configuration files are not overwritten.

- **Sessions:** storage now identifies a conversation by owner type, owner key and session number instead of a global ID. Each owner still gets the lowest free positive number. Delayed replies, titles and menu actions cannot affect a replacement session that reuses a number.
- **Administration:** replace `/ai admin session view --id …` with `/ai session view <number> <player|UUID|@public|@console> [page]`. Viewing does not switch sessions. `/ai session open <number> <player|UUID>` switches the target player's active session. Both targeted commands require `mcai.admin` or the console. The separate `mcai.admin.session.view` permission was removed; do not grant full admin access just to restore read-only review.
- **Java menus:** configure row count, alignment, placement order, spacing, fixed buttons and pagination in `gui/java.yml`. Layouts inherit defaults and can be customized per menu or AI group.
- **Bedrock menus:** opt into `gui-selection` in `gui/bedrock.yml` to choose inventory menus or forms by Floodgate input method and device, with a fallback for missing metadata.
- **Messages:** English and Chinese messages now use consistent colors to distinguish results, warnings and errors.

[Full comparison: v1.0.4 → v1.0.5](https://github.com/xiaobingkuai123/mcai/compare/v1.0.4...v1.0.5)
