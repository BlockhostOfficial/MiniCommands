package net.blockhost.minicommands;

import com.google.inject.Inject;
import com.moandjiezana.toml.Toml;
import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.ProxyServer;
import lombok.Getter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Formatter;
import java.util.IllegalFormatException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

@Plugin(
        id = "minicommands",
        name = "MiniCommands",
        version = "1.0.2",
        description = "Simple text based responses.",
        authors = {"lewisakura"},
        dependencies = {
                @Dependency(id = "miniplaceholders", optional = true)
        }
)
public class MiniCommand {
    private static final String ADMIN_COMMAND = "minicommands";
    private static final Toml DEFAULT_CONFIG = readDefaultConfig();
    private static final ReplyConfig EMPTY_CONFIG = new ReplyConfig(Map.of(), readMessages(Map.of(), error -> {
        throw error;
    }));

    @Getter
    private final ProxyServer server;
    private final Logger logger;
    private final Path dataDirectory;
    private final MiniCommandRegistration replyCommand = new MiniCommandRegistration(this);
    private volatile ReplyConfig replyConfig = EMPTY_CONFIG;

    @Inject
    public MiniCommand(ProxyServer server, Logger logger, @DataDirectory Path dataDirectory) {
        this.server = server;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe(priority = Short.MIN_VALUE)
    public void onProxyInitialization(ProxyInitializeEvent e) {
        var manager = server.getCommandManager();
        var admin = new BrigadierCommand(BrigadierCommand.literalArgumentBuilder(ADMIN_COMMAND)
                .requires(source -> source instanceof ConsoleCommandSource || source.hasPermission("minicommands.reload"))
                .then(BrigadierCommand.literalArgumentBuilder("reload")
                        .executes(context -> reload(context.getSource()))));
        manager.register(manager.metaBuilder(admin).plugin(this).build(), admin);

        try {
            Files.createDirectories(dataDirectory);
            Path configPath = dataDirectory.resolve("config.toml");
            if (Files.notExists(configPath)) {
                try (InputStream stream = defaultConfig()) {
                    Files.copy(stream, configPath);
                }
            }
            loadConfig(true);
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.SEVERE, "Could not load config.toml: " + describeError(ex), ex);
        }
    }

    private int reload(CommandSource source) {
        String success;
        try {
            success = loadConfig(false);
        } catch (IOException | RuntimeException ex) {
            String error = describeError(ex);
            logger.log(Level.WARNING, "Could not reload config.toml: " + error);
            source.sendMessage(Component.text(error, NamedTextColor.RED));
            return 0;
        }
        source.sendPlainMessage(success);
        return 1;
    }

    private synchronized String loadConfig(boolean startup) throws IOException {
        var config = new Toml().read(Files.readString(dataDirectory.resolve("config.toml"))).toMap();
        var messages = readMessages(config, error -> {
            if (!startup) {
                throw error;
            }
            logger.warning(error.getMessage() + " (using bundled defaults)");
        });
        String success = readText(optionalTable(config, "reload"), "reload", "success");
        Map<String, String> skipped = new LinkedHashMap<>();
        BiConsumer<String, String> onClash = (alias, reason) -> {
            if (!startup) {
                throw new IllegalArgumentException(reason);
            }
            skipped.put(alias, reason);
        };
        var next = readReplies(config.getOrDefault("commands", List.of()), onClash);

        var manager = server.getCommandManager();
        List<CommandMeta> additions = new ArrayList<>();
        for (var aliases = next.keySet().iterator(); aliases.hasNext();) {
            String alias = aliases.next();
            if (manager.hasCommand(alias)) {
                var meta = manager.getCommandMeta(alias);
                if (meta != null && this.equals(meta.getPlugin())) {
                    continue;
                }
                // If this label was also duplicated in the file, report why it could not register at all.
                onClash.accept(alias, "Command already registered on the proxy: " + alias);
                aliases.remove();
            } else {
                additions.add(manager.metaBuilder(alias).plugin(this).build());
            }
        }
        skipped.values().forEach(reason -> logger.warning(reason + " (skipped)"));

        // Prepare new aliases before removing old ones so a rejected registration can be rolled back.
        List<CommandMeta> added = new ArrayList<>();
        try {
            for (CommandMeta meta : additions) {
                manager.register(meta, replyCommand);
                added.add(meta);
            }
        } catch (RuntimeException ex) {
            added.forEach(manager::unregister);
            throw ex;
        }

        for (String alias : replyConfig.replies().keySet()) {
            if (!next.containsKey(alias)) {
                var meta = manager.getCommandMeta(alias);
                if (meta != null && this.equals(meta.getPlugin())) {
                    boolean wasRegistered = manager.hasCommand(alias);
                    manager.unregister(meta);
                    if (wasRegistered && !manager.hasCommand(alias)) {
                        logger.log(Level.INFO, "Unregistered command " + alias);
                    }
                }
            }
        }
        replyConfig = new ReplyConfig(Map.copyOf(next), messages);
        for (String alias : next.keySet()) {
            logger.log(Level.INFO, "Defined command " + alias);
        }
        return success;
    }

    ReplyConfig getReplyConfig(String alias) {
        var current = replyConfig;
        if (current.replies().containsKey(alias)) {
            return current;
        }
        // A newly registered alias can be invoked before the reload publishes its reply.
        synchronized (this) {
            return replyConfig;
        }
    }

    private static Map<String, CommandReply> readReplies(Object value, BiConsumer<String, String> onClash) {
        if (!(value instanceof List<?> commands)) {
            throw new IllegalArgumentException("commands must be an array of tables");
        }
        List<ConfiguredCommand> configured = new ArrayList<>();
        for (int i = 0; i < commands.size(); i++) {
            String path = "commands[" + i + "]";
            var command = requireTable(commands.get(i), path);
            String name = requireString(command.get("name"), path + ".name");
            var messages = readTable(command.get("servers"), path + ".servers", (languages, serverPath) ->
                    readTable(languages, serverPath, (variants, languagePath) ->
                            readTable(variants, languagePath, MiniCommand::readStrings)));
            var aliases = command.containsKey("aliases")
                    ? readStrings(command.get("aliases"), path + ".aliases") : List.<String>of();
            configured.add(new ConfiguredCommand(name, aliases, new CommandReply(messages)));
        }

        // A primary name takes precedence over an alias, regardless of their order in the file.
        Map<String, CommandReply> result = new LinkedHashMap<>();
        for (var command : configured) {
            addReply(result, command.name(), command.reply(), onClash);
        }
        for (var command : configured) {
            for (String alias : command.aliases()) {
                addReply(result, alias, command.reply(), onClash);
            }
        }
        return result;
    }

    private static void addReply(Map<String, CommandReply> replies, String name, CommandReply reply,
                                 BiConsumer<String, String> onClash) {
        String alias = name.toLowerCase(Locale.ENGLISH);
        if (alias.isEmpty() || alias.startsWith("/") || alias.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Invalid command name or alias: " + name);
        }
        if (alias.equals(ADMIN_COMMAND)) {
            onClash.accept(alias, "Reserved command name or alias: " + name);
        } else if (replies.putIfAbsent(alias, reply) != null) {
            onClash.accept(alias, "Duplicate command name or alias: " + name);
        }
    }

    private static <T> Map<String, T> readTable(Object value, String path, BiFunction<Object, String, T> readValue) {
        Map<String, T> result = new LinkedHashMap<>();
        requireTable(value, path).forEach((key, entry) -> {
            String name = (String) key;
            result.put(name, readValue.apply(entry, path + "." + name));
        });
        return Map.copyOf(result);
    }

    private static Map<?, ?> requireTable(Object value, String path) {
        if (value instanceof Map<?, ?> table) {
            return table;
        }
        throw new IllegalArgumentException(path + " must be a table");
    }

    private static List<String> readStrings(Object value, String path) {
        if (value instanceof List<?> strings) {
            return strings.stream().map(entry -> requireString(entry, path)).toList();
        }
        throw new IllegalArgumentException(path + " must be an array of strings");
    }

    private static String requireString(Object value, String path) {
        if (value instanceof String string) {
            return string;
        }
        throw new IllegalArgumentException(path + " must be a string");
    }

    private static Messages readMessages(Map<String, Object> config, Consumer<IllegalArgumentException> onError) {
        Map<?, ?> messages = Map.of();
        try {
            messages = optionalTable(config, "messages");
        } catch (IllegalArgumentException ex) {
            onError.accept(ex);
        }
        return new Messages(readMessage(messages, "unknown_message", onError),
                readMessage(messages, "missing_translation", onError), readMessage(messages, "console_name", onError));
    }

    private static String readMessage(Map<?, ?> messages, String key, Consumer<IllegalArgumentException> onError) {
        try {
            String text = readText(messages, "messages", key);
            if (key.equals("unknown_message")) {
                try (var formatter = new Formatter()) {
                    formatter.format(text, "command");
                }
            }
            return text;
        } catch (IllegalFormatException ex) {
            onError.accept(new IllegalArgumentException("Invalid messages." + key + ": " + ex.getMessage(), ex));
        } catch (IllegalArgumentException ex) {
            onError.accept(ex);
        }
        return DEFAULT_CONFIG.getString("messages." + key);
    }

    private static Map<?, ?> optionalTable(Map<String, Object> config, String name) {
        return config.containsKey(name) ? requireTable(config.get(name), name) : Map.of();
    }

    private static String readText(Map<?, ?> table, String tableName, String key) {
        String path = tableName + "." + key;
        return table.containsKey(key) ? requireString(table.get(key), path) : DEFAULT_CONFIG.getString(path);
    }

    private static String describeError(Exception ex) {
        return ex instanceof IOException ? ex.toString() : Objects.toString(ex.getMessage(), ex.getClass().getSimpleName());
    }

    private static Toml readDefaultConfig() {
        try (InputStream stream = defaultConfig()) {
            return new Toml().read(stream);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static InputStream defaultConfig() {
        return Objects.requireNonNull(MiniCommand.class.getResourceAsStream("/config.toml"));
    }

    private record ConfiguredCommand(String name, List<String> aliases, CommandReply reply) {}

    record ReplyConfig(Map<String, CommandReply> replies, Messages messages) {}

    record Messages(String unknownMessage, String missingTranslation, String consoleName) {}

    // <server -> <locale -> <premium/cracked -> lines>>>
    record CommandReply(Map<String, Map<String, Map<String, List<String>>>> messages) {
        CommandReply {
            messages = Map.copyOf(messages);
        }
    }
}
