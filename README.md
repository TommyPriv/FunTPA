# FunTPA

A standalone Paper plugin for interactive player-to-player teleport requests. It uses Adventure/MiniMessage chat components and has no Vault or FunSMP-plugin dependency.

## Requirements

- Paper 26.4.1 (API snapshot configured in `pom.xml`)
- Java 25
- Maven 3.9+

## Build

```bash
mvn clean package
```

The shaded-free, self-contained plugin artifact is `target/FunTPA.jar`. Paper supplies its API at runtime.

## Commands

| Command | Description |
|---|---|
| `/tpa <player>` | Request to teleport to a player |
| `/tpahere <player>` | Ask a player to teleport to you |
| `/tpaccept [player]` | Accept the newest or named player's request |
| `/tpadeny [player]` | Deny the newest or named player's request |
| `/tpadelete [player]` | Withdraw one or all outgoing requests |
| `/funtpa reload` | Reload `config.yml` |
| `/funtpa status` | Show enabled state and live request/task counts |

Incoming requests are displayed with clickable accept, deny and details actions. The sender receives a clickable withdraw action. The regular commands remain available for Bedrock/Geyser users and clients that do not support chat interactions.

## Permissions

- `funtpa.use` — all player commands (default: true)
- `funtpa.bypass.cooldown` — bypass request cooldown (default: op)
- `funtpa.bypass.limit` — bypass request limits (default: op)
- `funtpa.admin` — `/funtpa reload` and `/funtpa status` (default: op)

Use LuckPerms to assign permissions and ranks.

## Configuration

`config.yml` controls enablement, request expiry, cooldown, outgoing/incoming limits, teleport delay, movement/damage cancellation, cross-world rules, chat-button labels and sounds. `messages.yml` contains MiniMessage templates and the FunTPA prefix. Edit either file and run `/funtpa reload` to apply changes.

## Behaviour

Requests are kept in memory and uniquely identified. Duplicate sender/recipient requests replace the previous request. Expiry is checked once per second. Requests involving a player are cleared on disconnect. A teleport only occurs after explicit acceptance; delayed teleports are cancelled on movement, configured damage, death or disconnect. No database or external plugin is required.

## Compatibility

The plugin uses standard Bukkit/Paper player APIs and Adventure components. Geyser/Floodgate clients can use all command flows; the clickable chat affordances depend on client support, so commands are always available as a fallback.
