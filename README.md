# MiniCommands
Create custom text commands on velocity.

Edit `plugins/minicommands/config.toml` and run `minicommands reload` from the proxy console or as staff with the `minicommands.reload` permission. This updates replies, command names, and any `aliases` listed in each command. A config error leaves the previous commands active and reports the error to the sender and proxy log. The optional `[reload]` table's `success` setting controls the confirmation text.

## Contributing and support

Read [the contribution guide](CONTRIBUTING.md) for development and review.
Use [the support guide](SUPPORT.md) for questions and issue routing.

## Java requirements

Build and run MiniCommands with Java 25 or newer and Velocity 4.
Use the latest Java LTS release (currently 25) for development.
