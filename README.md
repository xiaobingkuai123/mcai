# McAI

[![Latest release](https://img.shields.io/github/v/release/xiaobingkuai123/mcai)](https://github.com/xiaobingkuai123/mcai/releases/latest)

**Latest version: [1.0.3](https://github.com/xiaobingkuai123/mcai/releases/tag/v1.0.3)**

McAI provides private and shared public AI conversations for Minecraft Paper and Folia servers, with commands, Java Edition menus, and Floodgate Bedrock Edition forms.

## What's new in 1.0.3

- Added SQLite-backed conversations, with separate histories for each player, the console, and public AI. Saved messages and model context have separate limits.
- Added session creation, switching, renaming, message browsing, and deletion in Java menus and Bedrock forms, with `/ai session` commands for private sessions. Administrators can manage public and console sessions from the menu.
- Added automatic titles using the current model or DeepSeek, configurable visibility for provider/model and title status, and a configurable time zone for session timestamps.
- Store provider responses separately from data used for context replay, preserving supported metadata and filtering display-only fields.
- Added per-player locale detection and an administrator-configured fallback language for players, console messages, and logs. Improved point accounting and request cleanup.
- Added build options for Chinese or English configuration comments and for server-loaded or bundled dependencies. Interactive builds default to English.

[Compare v1.0.2 with v1.0.3](https://github.com/xiaobingkuai123/mcai/compare/v1.0.2...v1.0.3).

### Updates on `main` after the 1.0.3 tag

Build from `main` for DeepSeek native titles, the private AI switch, and the updated streaming settings described below. The release downloads are builds from the `v1.0.3` tag.

## Requirements

- Java 21 or later.
- Paper or Folia 1.21.
- An API key for each provider selected by your configuration.
- Optional: Vault plus an economy plugin for point purchases; Floodgate for Bedrock forms; PlaceholderAPI for public player context.

## Installation and upgrade

1. Choose one plugin JAR from the [1.0.3 release](https://github.com/xiaobingkuai123/mcai/releases/tag/v1.0.3). `mcai-1.0.3-paper-en_US.jar` has English configuration comments and `mcai-1.0.3-paper-zh_CN.jar` has Chinese configuration comments. Both contain both message translations and use the server's library loader for Gson and SQLite JDBC.
2. Stop the server and back up `plugins/McAI/`, including configuration, conversation histories, and point data.
3. Replace the old plugin JAR and keep only one McAI plugin JAR in `plugins/`. Paper or Folia needs access to its configured Maven repository to download dependencies that are missing locally.
4. Use the matching configuration template and copy over your credentials, model IDs, prompts, and preferences. For new installations, start the server to generate the configuration first. [English template](src/main/config/en_US/config.yml) · [Chinese template](src/main/resources/config.yml)
5. Restart the server. Later configuration changes can use `/ai reload`.

When upgrading from 1.0.2, move each permission group's `max-history` value to `max-context-rounds` and review the new `max-sessions` setting. Move the public history round limit to `ai.public.context.max-rounds` and the console context limit to `ai.personal.console.max-context-rounds`. Review `ai.sessions` for database, title, and display options. Keep a backup of legacy YAML history, which is not automatically imported into the SQLite database.

When upgrading from 1.0.1 or earlier, also transfer settings from the old `api.*`, `chat.*`, and `public-ai.*` sections into `ai.adapters.*`, `ai.personal.*`, and `ai.public.*`.

## Configuration

See [config.yml](src/main/resources/config.yml) for annotated settings. Edit `plugins/McAI/config.yml` on your server.

| Path | Purpose |
| --- | --- |
| `language`, `default-language` | Use `auto` to match the client locale, or choose a fixed language identifier. `default-language` supplies player fallbacks and the console and log language. |
| `ai.adapters.<provider>` | Credentials, Base URL, API type, and provider-specific options. |
| `ai.adapters.request` | Timeout, retries, global streaming switch, and sampling where supported. |
| `ai.adapters.request.log-cache-usage` | Cache-log switch, enabled by default. Does not disable caching or Token Usage logs. |
| `ai.personal.enabled` | Enable private AI requests for players and the console. Public AI has its own switch. |
| `ai.personal.modes` | Independent settings for `normal`, `normal-thinking`, `advanced`, and `advanced-thinking`. |
| `ai.personal.prompt.system` | Private system prompt. |
| `ai.sessions` | SQLite database, automatic titles, display options, and conversation defaults. |
| `ai.personal.console` | Console context limit and request/response logging. |
| `ai.personal.streaming` | Private previews, thinking display, and non-streaming answer delay. |
| `ai.public` | Public trigger, provider/model, cost, prompt, context length and thinking. |
| `points`, `rate-limit`, `daily-limit` | Private-mode charges, point purchases, request frequency, and daily quotas. |
| `permissions.groups` | Per-group daily points, question length, private context length, and session limits. |
| `sounds` | Interaction sounds. |

### Providers and endpoints

| Provider | API type | Example Base URL | Request path |
| --- | --- | --- | --- |
| `openai` | `responses` | `https://api.openai.com` | `/v1/responses` |
| `openai` | `chat` | `https://api.openai.com` | `/v1/chat/completions` |
| `deepseek` | `chat` | `https://api.deepseek.com` | `/chat/completions` |
| `anthropic` | `messages` | `https://api.anthropic.com` | `/v1/messages` |
| `gemini` | `generate-content` | `https://generativelanguage.googleapis.com` | `/v1beta/models/<model>:generateContent` |

Do not include the complete chat request path in a Base URL. An explicit DeepSeek `/v1` or proxy prefix is preserved. A gateway must implement the selected protocol; changing the URL does not convert protocols. Gemini uses the Developer API and does not implement continuationToken auto-continuation from other Google products.

### Thinking and display

Each private mode and public AI has its own `thinking.enabled`, `thinking.strength`, `thinking.display`, and `output.max-tokens`.

- `effort` is used by OpenAI, DeepSeek, and supported Anthropic models, usually with `low`, `medium`, or `high`.
- `budget` supplies a token budget for traditional Anthropic and Gemini 2.5 models; `level` is used for Gemini 3 models.
- `none` hides thinking; `summary` displays official summaries; `reasoning` displays thinking text exposed by the protocol.
- DeepSeek accepts `reasoning` or `none`. Gemini and Anthropic accept `summary` or `none`. Anthropic raw chain-of-thought is unavailable, so `reasoning` is rejected.
- OpenAI summaries require Responses API, the summary feature switch, and an exact model match in `supported-models`.
- Traditional Anthropic models use budgets; supported 4.6 and newer models use adaptive thinking. Sonnet 5.5 low thinking uses `between_tools`. Models that cannot disable thinking use a supported low-thinking configuration. Unknown capabilities produce a configuration error.
- Display choices preserve opaque Anthropic signatures and Gemini Thought Signatures for history replay; signatures are never display text.

Token limits are not character limits. Thinking may consume the output budget. Truncated answers are not saved as completed rounds.

### Streaming, completion, and usage

Private streams use BossBar previews and optional thinking text; final answers are sent after protocol completion is checked. Public stream deltas are used only for BossBar previews, followed by a broadcast of the final answer. Public `audience: asker` restricts who sees the preview. The final answer is broadcast.

- `ai.personal.streaming.reasoning-buffer-code-points` defaults to `auto`, which flushes thinking text on model newlines. A positive integer also flushes when the buffer reaches that many Unicode code points. The remaining text is sent at stream completion.
- `ai.public.streaming.buffer-code-points` sets the threshold for early BossBar refreshes as a positive integer (default `96`). `ai.public.streaming.flush-interval-ticks` sets the scheduled refresh interval (default `4`, minimum `1`).

Chat Completions `[DONE]` indicates transport termination. Model finish reasons, terminal events, and Usage are handled separately. Tool-call loops are not implemented; tool-call results cannot become ordinary completed text rounds. Failed and incomplete requests follow the existing failure/refund path. Valid refusals do not trigger empty-answer refunds.

Token Usage logs distinguish missing values from reported zeros and include input, output, total, cache, reasoning, and completeness fields. Anthropic total input includes ordinary input, cache creation, and cache reads.

## Commands and permissions

```text
/ai
/ai help
/ai session
/ai session list [page]
/ai session new
/ai session open <ID>
/ai session rename <ID> <name>
/ai session delete <ID>
/ai session view <ID>
/ai session clear
/ai chat <question>
/ai chat think <question>
/ai pro chat <question>
/ai pro chat think <question>
/ai buy [amount]
/ai clear
/ai public chat <question>
/ai public clear
/ai public setname <name>
/ai give <player> <amount>
/ai take <player> <amount>
/ai reload
```

Players open the menu with `/ai`. Enter `c` or `cancel` to cancel interactive input. The console supports conversations, history clearing, public chat, and administration, but cannot purchase points.

| Permission | Default | Purpose |
| --- | --- | --- |
| `mcai.use` | Everyone | Plugin and private AI access. |
| `mcai.public.use` | Everyone | Public AI access, also requiring `mcai.use`. |
| `mcai.admin` | Operators | Reload, point administration, and public session management. |
| `mcai.group.vip` | Disabled | VIP configuration group. |
| `mcai.group.admin` | Operators | Administrator configuration group. |

## History and public sessions

Private histories are scoped to each player. The console and public AI each have their own history. The default database is `plugins/McAI/sessions.db`. Back it up with the server stopped. `max-context-rounds` controls how many stored rounds are sent to the model. A private limit of `0` disables replay while preserving saved messages. `max-sessions` limits the number of private sessions per permission group.

Use `/ai session` or the Java or Bedrock menu to manage private conversations. `/ai session clear` opens a confirmation for clearing private history. Administrators can manage shared and console conversations from the main menu. Public AI responds to `@AI <question>` by default, and `/ai public setname <name>` changes the trigger. Public requests have separate costs, prompts, and context limits. The asker's logout does not cancel a public request. Context templates support `{player}` and optional PlaceholderAPI placeholders.

The default `ai.sessions.title.mode` is `same-model`. For a conversation handled by DeepSeek, both `same-model` and `deepseek` use the native title from the first chat response. If the title is missing or invalid, McAI uses a local fallback without a second API request. For other providers, `same-model` requests a title from the current model and `deepseek` requests it from the configured DeepSeek connection. `none` disables automatic titles. Manually assigned titles are preserved. Use `ai.sessions.display` to configure who can see provider/model and title status and which time zone is used in session views.

## Points and limits

Private modes use `points.*-cost`; public requests use `ai.public.cost-points`. Vault and an economy plugin enable point purchases. Administrators can use give/take to adjust points.

Permission groups are matched in file order; the last matching group wins, with `default` as fallback. `max-points: -1` means unlimited daily points. `max-question-length: 0` means unlimited question length. Purchase limits and request frequency are configured separately.

## Build and validation

Use Java 21 or later and Maven. On Windows, run `build.bat`. On Linux or macOS, run `bash build.sh`. Use the arrow keys and Enter to choose the configuration comment language and dependency mode. English appears first and is preselected. Press B in the dependency menu to go back or Q to quit.

For scripted builds, pass a language (`en_US` or `zh_CN`) and dependency mode (`paper` or `bundled`).

```text
build.bat en_US paper
build.bat zh_CN bundled
bash build.sh en_US paper
bash build.sh zh_CN bundled
```

The `paper` mode creates `target/mcai-1.0.3-paper.jar` and declares Gson and SQLite JDBC in `plugin.yml` for Paper or Folia to load. The `bundled` mode creates `target/mcai-1.0.3.jar` with Gson and SQLite JDBC included. Each build cleans `target/`, so copy any artifact you want to keep before selecting another combination. Both config templates expose the same settings. The scripts print the absolute path to the plugin JAR on success and the path to the retained Maven log on failure.

The GitHub release includes the two `paper` plugin JARs plus source and Javadoc JARs. Use the scripts above to build your preferred combination locally. Run `mvn clean verify` for a bundled build with Chinese configuration comments and the Maven test suite.

## License

[GNU General Public License v3.0](LICENSE).
