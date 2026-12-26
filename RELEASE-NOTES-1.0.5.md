## McAI 1.0.5 — changes since 1.0.4

McAI 1.0.5 has been tested on a live Minecraft server.

**Before upgrading:** stop the server and back up `plugins/McAI/`, including `sessions.db` (or your custom database) and `dayuse.yml`. Set `ai.sessions.database.file` to a new, unused filename such as `conversations.db`. Keep the old database for rollback. The plugin rejects incompatible schemas and does not migrate history. Existing configuration files are not overwritten.

- **Sessions:** storage now identifies a conversation by owner type, owner key and session number instead of a global ID. Each owner still gets the lowest free positive number. Delayed replies, titles and menu actions cannot affect a replacement session that reuses a number.
- **Administration:** replace `/ai admin session view --id …` with `/ai session view <number> <player|UUID|@public|@console> [page]`. Viewing does not switch sessions. `/ai session open <number> <player|UUID>` switches the target player's active session. Both targeted commands require `mcai.admin` or the console. The separate `mcai.admin.session.view` permission was removed; do not grant full admin access just to restore read-only review.
- **Java menus:** configure row count, alignment, placement order, spacing, fixed buttons and pagination in `gui/java.yml`. Layouts inherit defaults and can be customized per menu or AI group.
- **Bedrock menus:** opt into `gui-selection` in `gui/bedrock.yml` to choose inventory menus or forms by Floodgate input method and device, with a fallback for missing metadata.
- **Messages:** English and Chinese messages now use consistent colors to distinguish results, warnings and errors.

[Full comparison: v1.0.4 → v1.0.5](https://github.com/xiaobingkuai123/mcai/compare/v1.0.4...v1.0.5)
