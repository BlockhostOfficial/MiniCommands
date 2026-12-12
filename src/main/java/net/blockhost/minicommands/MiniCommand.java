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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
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

    @Getter
    private final ProxyServer server;
    private final Logger logger;
    private final Path dataDirectory;
    private final MiniCommandRegistration replyCommand = new MiniCommandRegistration(this);
    private volatile Map<String, CommandReply> replies = Map.of();

    @Inject
    public MiniCommand(ProxyServer server, Logger logger, @DataDirectory Path dataDirectory) {
        this.server = server;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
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
            loadConfig();
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.SEVERE, "Could not load config.toml: " + ex.getMessage());
        }
    }

    private int reload(CommandSource source) {
        String success;
        try {
            success = loadConfig();
        } catch (IOException | RuntimeException ex) {
            String error = Objects.toString(ex.getMessage(), ex.getClass().getSimpleName());
            logger.log(Level.WARNING, "Could not reload config.toml: " + error);
            source.sendMessage(Component.text(error, NamedTextColor.RED));
            return 0;
        }
        source.sendPlainMessage(success);
        return 1;
    }

    private synchronized String loadConfig() throws IOException {
        var config = new Toml().read(Files.readString(dataDirectory.resolve("config.toml"))).toMap();
        var next = readReplies(config.getOrDefault("commands", List.of()));
        String success = readReloadSuccess(config);

        var manager = server.getCommandManager();
        List<CommandMeta> additions = new ArrayList<>();
        for (String alias : next.keySet()) {
            if (!replies.containsKey(alias)) {
                if (manager.hasCommand(alias)) {
                    throw new IllegalArgumentException("Command already registered on the proxy: " + alias);
                }
                additions.add(manager.metaBuilder(alias).plugin(this).build());
            }
        }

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

        for (String alias : replies.keySet()) {
            if (!next.containsKey(alias)) {
                var meta = manager.getCommandMeta(alias);
                if (meta != null && this.equals(meta.getPlugin())) {
                    manager.unregister(meta);
                }
                logger.log(Level.INFO, "Unregistered command " + alias);
            }
        }
        replies = Map.copyOf(next);
        for (String alias : next.keySet()) {
            logger.log(Level.INFO, "Defined command " + alias);
        }
        return success;
    }

    CommandReply getReply(String alias) {
        var reply = replies.get(alias);
        if (reply != null) {
            return reply;
        }
        // A newly registered alias can be invoked before the reload publishes its reply.
        synchronized (this) {
            return replies.get(alias);
        }
    }

    private static Map<String, CommandReply> readReplies(Object value) {
        if (!(value instanceof List<?> commands)) {
            throw new IllegalArgumentException("commands must be an array of tables");
        }
        Map<String, CommandReply> result = new LinkedHashMap<>();
        for (int i = 0; i < commands.size(); i++) {
            String path = "commands[" + i + "]";
            var command = requireTable(commands.get(i), path);
            String name = requireString(command.get("name"), path + ".name");
            var messages = readTable(command.get("servers"), path + ".servers", (languages, serverPath) ->
                    readTable(languages, serverPath, (variants, languagePath) ->
                            readTable(variants, languagePath, MiniCommand::readStrings)));
            var reply = new CommandReply(messages);
            addReply(result, name, reply);
            if (command.containsKey("aliases")) {
                for (String alias : readStrings(command.get("aliases"), path + ".aliases")) {
                    addReply(result, alias, reply);
                }
            }
        }
        return result;
    }

    private static void addReply(Map<String, CommandReply> replies, String name, CommandReply reply) {
        String alias = name.toLowerCase(Locale.ENGLISH);
        if (alias.isEmpty() || alias.startsWith("/") || alias.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Invalid command name or alias: " + name);
        }
        if (alias.equals(ADMIN_COMMAND) || replies.putIfAbsent(alias, reply) != null) {
            throw new IllegalArgumentException("Duplicate or reserved command name or alias: " + name);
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

    private static String readReloadSuccess(Map<String, Object> config) throws IOException {
        if (config.containsKey("reload")) {
            var reload = requireTable(config.get("reload"), "reload");
            if (reload.containsKey("success")) {
                return requireString(reload.get("success"), "reload.success");
            }
        }
        try (InputStream stream = defaultConfig()) {
            return new Toml().read(stream).getString("reload.success");
        }
    }

    private static InputStream defaultConfig() {
        return Objects.requireNonNull(MiniCommand.class.getResourceAsStream("/config.toml"));
    }

    // <server -> <locale -> <premium/cracked -> lines>>>
    record CommandReply(Map<String, Map<String, Map<String, List<String>>>> messages) {
        CommandReply {
            messages = Map.copyOf(messages);
        }
    }
}
