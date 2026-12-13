# MiniCommands
Create custom text commands on velocity.

Edit `plugins/minicommands/config.toml` and run `minicommands reload` from the proxy console or as staff with the `minicommands.reload` permission. This updates replies, command names, and any `aliases` listed in each command. Online players see new or removed commands in tab-complete only after they switch servers or reconnect. A config error or command clash leaves the previous configuration active and reports the error to the sender and proxy log.

At startup, MiniCommands warns about and skips duplicated, reserved, and already registered command names and aliases. The remaining names and aliases register independently. Primary command names take priority over aliases, and the first occurrence of a duplicate primary name or alias wins. Remove or rename a skipped name or alias before running `minicommands reload`.

Staff can add `[reload].success` and the `[messages]` table to an existing `config.toml` to customize the text. MiniCommands leaves existing files as written and uses the bundled defaults for omitted keys. The `[messages]` settings are `unknown_message` (use `%s` for the command label and `%%` for a literal percent sign), `missing_translation`, and `console_name` (the console's `<name>` value). At startup, invalid `[messages]` settings use the bundled defaults and produce a warning.

## Contributing and support

Read [the contribution guide](CONTRIBUTING.md) for development and review.
Use [the support guide](SUPPORT.md) for questions and issue routing.

## Java requirements

Build and run MiniCommands with Java 25 or newer and Velocity 4.
Use the latest Java LTS release (currently 25) for development.
