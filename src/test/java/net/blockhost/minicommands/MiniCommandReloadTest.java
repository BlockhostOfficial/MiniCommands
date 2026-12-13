package net.blockhost.minicommands;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.CommandNode;
import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.Command;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.RawCommand;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.permission.Tristate;
import com.velocitypowered.api.plugin.PluginManager;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.ProxyServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentIteratorType;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

public final class MiniCommandReloadTest {
    private static final String SHOP = """
            [[commands]]
            name = "shop"
            aliases = ["buy"]
            [commands.servers.default]
            en = { premium = ["Hi <name>", "<click:open_url:'https://old.example.test'>Open shop</click>"] }
            """;
    private static final String DISCORD = """
            [[commands]]
            name = "discord"
            [commands.servers.default]
            en = { premium = ["Discord"] }
            """;

    public static void main(String[] args) throws Exception {
        Map<String, TestCase> cases = Map.ofEntries(
                Map.entry("swapsReply", MiniCommandReloadTest::swapsReply),
                Map.entry("updatesRegisteredCommands", MiniCommandReloadTest::updatesRegisteredCommands),
                Map.entry("keepsCommandsOnError", MiniCommandReloadTest::keepsCommandsOnError),
                Map.entry("skipsAliasMatchingName", MiniCommandReloadTest::skipsAliasMatchingName),
                Map.entry("skipsForeignName", MiniCommandReloadTest::skipsForeignName),
                Map.entry("skipsDuplicateName", MiniCommandReloadTest::skipsDuplicateName),
                Map.entry("skipsDuplicateForeignName", MiniCommandReloadTest::skipsDuplicateForeignName),
                Map.entry("skipsReservedName", MiniCommandReloadTest::skipsReservedName),
                Map.entry("reloadsMessages", MiniCommandReloadTest::reloadsMessages),
                Map.entry("startsWithInvalidMessages", MiniCommandReloadTest::startsWithInvalidMessages),
                Map.entry("logsStartupFailure", MiniCommandReloadTest::logsStartupFailure),
                Map.entry("logsOnlyOwnedRemovals", MiniCommandReloadTest::logsOnlyOwnedRemovals));
        for (String name : args.length == 0 ? cases.keySet() : List.of(args)) {
            try (Fixture fixture = new Fixture()) {
                cases.get(name).run(fixture);
            }
            System.out.println("PASS " + name);
        }
    }

    private static void swapsReply(Fixture fixture) throws Exception {
        fixture.start(SHOP.replace("Open shop", "Open shop <name>") + DISCORD);
        check(fixture.executeReply("shop").stream().anyMatch(reply -> hasUrl(reply, "https://old.example.test")),
                "initial shop URL missing");
        fixture.write(SHOP.replace("old.example.test", "new.example.test").replace("Hi <name>", "New <name>")
                + "\n[reload]\nsuccess = \"Config updated\"\n[messages]\nconsole_name = \"Proxy\"\n");
        try {
            fixture.reload(new Recipient(Tristate.FALSE));
            throw new AssertionError("reload is visible to an unprivileged source");
        } catch (CommandSyntaxException expected) {
            // Brigadier hides commands whose requirement is false.
        }
        fixture.executeReply("shop", new Console() {
            @Override
            public void sendMessage(Component message) {
                super.sendMessage(message);
                if (messages.size() == 1) {
                    var staff = new Recipient(Tristate.TRUE);
                    try {
                        check(fixture.reload(staff) == 1, "staff reload did not succeed");
                    } catch (CommandSyntaxException ex) {
                        throw new AssertionError(ex);
                    }
                    check(staff.text().equals(List.of("Config updated")), "reload did not reread confirmation text");
                } else {
                    check(hasUrl(message, "https://old.example.test"), "an in-flight reply mixed configs");
                    check(plain(message).equals("Open shop Console"), "an in-flight reply changed the console name");
                }
            }
        });
        var after = fixture.executeReply("shop");
        check(plain(after.getFirst()).equals("New Proxy"), "new reply or name placeholder missing");
        check(hasUrl(after.getLast(), "https://new.example.test"), "reply still has the old URL");
    }

    private static void updatesRegisteredCommands(Fixture fixture) throws Exception {
        fixture.start(SHOP + DISCORD);
        check(fixture.registered("discord"), "discord was not initially registered");
        fixture.write(SHOP.replace("\"buy\"", "\"store\"") + DISCORD.replace("discord", "website"));
        var console = new Console();
        check(fixture.reload(console) == 1, "console with no permission could not reload");
        check(console.text().equals(List.of("MiniCommands reloaded.")), "default confirmation missing");
        check(!fixture.registered("discord") && !fixture.registered("buy"), "removed command or alias is still registered");
        check(hasUrl(fixture.executeReply("store").getLast(), "https://old.example.test"), "new alias failed to reply");
        check(plain(fixture.executeReply("website").getFirst()).equals("Discord"), "new command failed to reply");
        fixture.write("# All commands disabled\n");
        check(fixture.reload(new Console()) == 1 && fixture.commands.keySet().equals(Set.of("minicommands")),
                "empty config did not unregister all reply commands");
    }

    private static void keepsCommandsOnError(Fixture fixture) throws Exception {
        fixture.start(SHOP + DISCORD);
        var oldShop = fixture.executeReply("shop");
        var oldCommands = Set.copyOf(fixture.commands.keySet());
        for (String invalid : List.of("[commands.servers.default\n", """
                [[commands]]
                name = "website"
                [commands.servers.default]
                en = { premium = [42] }
                """)) {
            fixture.write(SHOP.replace("old.example.test", "new.example.test") + invalid);
            fixture.warnings.clear();
            var console = new Console();
            check(fixture.reload(console) == 0, "bad config was accepted");
            check(fixture.warnings.size() == 1, "expected one warning, got " + fixture.warnings);
            String warning = fixture.warnings.getFirst();
            check(console.text().size() == 1 && warning.endsWith(console.text().getFirst()),
                    "sender did not receive the config error");
            check(warning.contains("line") || warning.contains("servers.default.en.premium must be a string"),
                    "missing parse diagnostic: " + warning);
            check(fixture.commands.keySet().equals(oldCommands), "bad config changed registrations");
            check(fixture.executeReply("shop").equals(oldShop), "bad config changed replies");
        }
    }

    private static void skipsAliasMatchingName(Fixture fixture) throws Exception {
        String config = SHOP.replace("\"buy\"", "\"buy\", \"dIsCoRd\"") + DISCORD;
        fixture.start(config);
        check(fixture.executeReply("buy").equals(fixture.executeReply("shop")), "buy did not keep the shop reply");
        check(plain(fixture.executeReply("discord").getFirst()).equals("Discord"), "alias hid the discord command");
        checkClash(fixture, config, "dIsCoRd", "Duplicate");
    }

    private static void skipsForeignName(Fixture fixture) throws Exception {
        String config = SHOP + DISCORD;
        fixture.start(config, "shop");
        check(plain(fixture.executeReply("shop").getFirst()).equals("Foreign shop"), "foreign command was replaced");
        check(plain(fixture.executeReply("buy").getFirst()).equals("Hi Console"), "free alias lost its reply");
        check(plain(fixture.executeReply("discord").getFirst()).equals("Discord"), "discord did not register");
        checkClash(fixture, config, "shop", "already registered");
    }

    private static void skipsDuplicateName(Fixture fixture) throws Exception {
        String config = SHOP + SHOP.replace("\"shop\"", "\"SHOP\"").replace("\"buy\"", "\"market\"")
                .replace("Hi <name>", "Market <name>") + DISCORD;
        fixture.start(config);
        check(plain(fixture.executeReply("shop").getFirst()).equals("Hi Console"), "duplicate hid the first command");
        check(fixture.executeReply("buy").equals(fixture.executeReply("shop")), "buy did not keep the first reply");
        check(plain(fixture.executeReply("market").getFirst()).equals("Market Console"), "duplicate lost its free alias");
        check(plain(fixture.executeReply("discord").getFirst()).equals("Discord"), "discord did not register");
        checkClash(fixture, config, "SHOP", "Duplicate");
    }

    private static void skipsDuplicateForeignName(Fixture fixture) throws Exception {
        String config = SHOP + DISCORD.replace("name = \"discord\"", "name = \"SHOP\"\naliases = [\"market\"]");
        fixture.start(config, "shop");
        check(plain(fixture.executeReply("shop").getFirst()).equals("Foreign shop"), "foreign command was replaced");
        check(plain(fixture.executeReply("buy").getFirst()).equals("Hi Console"), "first free alias lost its reply");
        check(plain(fixture.executeReply("market").getFirst()).equals("Discord"), "second free alias lost its reply");
        check(fixture.warnings.size() == 1 && fixture.warnings.getFirst().contains("already registered on the proxy: shop"),
                "expected one warning identifying the foreign command: " + fixture.warnings);
    }

    private static void skipsReservedName(Fixture fixture) throws Exception {
        String config = SHOP.replace("\"shop\"", "\"MINICOMMANDS\"") + DISCORD;
        fixture.start(config);
        check(plain(fixture.executeReply("buy").getFirst()).equals("Hi Console"), "reserved name lost its free alias");
        check(plain(fixture.executeReply("discord").getFirst()).equals("Discord"), "discord did not register");
        checkClash(fixture, config, "MINICOMMANDS", "Reserved");
    }

    private static void checkClash(Fixture fixture, String config, String label, String reason) throws Exception {
        check(fixture.warnings.size() == 1, "expected one startup warning, got " + fixture.warnings);
        String warning = fixture.warnings.getFirst();
        check(warning.contains(label) && warning.contains(reason), "startup warning did not identify clash: " + warning);

        var oldCommands = Map.copyOf(fixture.commands);
        var oldReply = fixture.executeReply("buy");
        fixture.write(config.replace("old.example.test", "new.example.test") + DISCORD.replace("discord", "website"));
        fixture.warnings.clear();
        var console = new Console();
        check(fixture.reload(console) == 0, "reload accepted a clash");
        check(console.text().size() == 1 && console.text().getFirst().contains(label)
                && console.text().getFirst().contains(reason), "sender did not receive the clash: " + console.text());
        check(fixture.warnings.size() == 1, "expected one reload warning, got " + fixture.warnings);
        check(fixture.commands.equals(oldCommands), "rejected reload changed registrations");
        check(fixture.executeReply("buy").equals(oldReply), "rejected reload changed replies");
    }

    private static void reloadsMessages(Fixture fixture) throws Exception {
        String commands = SHOP + DISCORD.replace("en =", "es =");
        fixture.start(commands);
        checkMessages(fixture, "Unknown message gone",
                "Failed to get message (No base translation specified for English?)", "Console");
        fixture.write(commands + """
                [messages]
                unknown_message = "100%% sure there is no reply for %s"
                missing_translation = "English reply unavailable"
                console_name = "Proxy"
                """);
        check(fixture.reload(new Console()) == 1, "reload rejected messages");
        checkMessages(fixture, "100% sure there is no reply for gone", "English reply unavailable", "Proxy");

        fixture.write(commands + "\n[messages]\nconsole_name = 42\n");
        check(fixture.reload(new Console()) == 0, "reload accepted a non-string message");
        checkMessages(fixture, "100% sure there is no reply for gone", "English reply unavailable", "Proxy");

        fixture.write(commands + "\n[messages]\nunknown_message = \"Broken %d\"\n");
        check(fixture.reload(new Console()) == 0, "reload accepted an invalid unknown message format");
        checkMessages(fixture, "100% sure there is no reply for gone", "English reply unavailable", "Proxy");

        fixture.write(commands + "\n[messages]\nconsole_name = \"Operator\"\n");
        check(fixture.reload(new Console()) == 1, "reload rejected partial messages");
        checkMessages(fixture, "Unknown message gone",
                "Failed to get message (No base translation specified for English?)", "Operator");
    }

    private static void startsWithInvalidMessages(Fixture fixture) throws Exception {
        fixture.start(SHOP + DISCORD.replace("en =", "es =") + """
                [messages]
                unknown_message = "50% off %s"
                missing_translation = 42
                console_name = "Proxy"
                """);
        checkMessages(fixture, "Unknown message gone",
                "Failed to get message (No base translation specified for English?)", "Proxy");
        check(fixture.warnings.size() == 2 && fixture.warnings.getFirst().contains("messages.unknown_message")
                && fixture.warnings.getLast().contains("messages.missing_translation"),
                "startup warnings did not identify invalid message keys: " + fixture.warnings);

        var console = new Console();
        check(fixture.reload(console) == 0, "reload accepted the invalid messages");
        check(console.text().getFirst().contains("messages.unknown_message"), "reload did not identify the invalid key");
        checkMessages(fixture, "Unknown message gone",
                "Failed to get message (No base translation specified for English?)", "Proxy");
    }

    private static void checkMessages(Fixture fixture, String unknown, String missingTranslation, String consoleName) {
        var console = new Console();
        ((RawCommand) fixture.commands.get("shop").command()).execute(new ReplyInvocation(console, "gone", ""));
        check(console.text().equals(List.of(unknown)), "wrong unknown message: " + console.text());
        check(plain(fixture.executeReply("discord").getFirst()).equals(missingTranslation), "wrong missing translation");
        check(plain(fixture.executeReply("shop").getFirst()).equals("Hi " + consoleName), "wrong console name");
    }

    private static void logsStartupFailure(Fixture fixture) throws Exception {
        Files.createDirectory(fixture.config);
        fixture.plugin.onProxyInitialization(new ProxyInitializeEvent());
        var failure = fixture.logs.stream().filter(record -> record.getLevel().equals(Level.SEVERE)).findFirst().orElseThrow();
        check(failure.getThrown() instanceof IOException, "startup failure lost its stack trace");
        check(failure.getMessage().contains("IOException"), "startup failure omitted the exception type");
    }

    private static void logsOnlyOwnedRemovals(Fixture fixture) throws Exception {
        fixture.start(SHOP + DISCORD);
        Files.delete(fixture.config);
        var console = new Console();
        check(fixture.reload(console) == 0, "reload accepted a missing file");
        check(console.text().getFirst().contains("NoSuchFileException"), "reload failure omitted the exception type");
        fixture.registerForeign("discord");
        fixture.write(SHOP + DISCORD);
        check(fixture.reload(new Console()) == 0, "reload accepted a foreign takeover");
        fixture.commands.remove("buy");
        fixture.write("# All commands disabled\n");
        check(fixture.reload(new Console()) == 1, "reload could not remove old commands");
        check(plain(fixture.executeReply("discord").getFirst()).equals("Foreign discord"), "unregistered a foreign command");
        var removals = fixture.logs.stream().map(LogRecord::getMessage).filter(message -> message.startsWith("Unregistered")).toList();
        check(removals.equals(List.of("Unregistered command shop")), "incorrect removal logs: " + removals);
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    private static boolean hasUrl(Component component, String url) {
        for (Component part : component.iterable(ComponentIteratorType.DEPTH_FIRST)) {
            if (ClickEvent.openUrl(url).equals(part.clickEvent())) {
                return true;
            }
        }
        return false;
    }

    private static void check(boolean condition, String reason) {
        if (!condition) {
            throw new AssertionError(reason);
        }
    }

    @FunctionalInterface
    private interface TestCase {
        void run(Fixture fixture) throws Exception;
    }

    private static class Recipient implements CommandSource {
        final List<Component> messages = new ArrayList<>();
        private final Tristate reloadPermission;

        Recipient(Tristate reloadPermission) {
            this.reloadPermission = reloadPermission;
        }

        @Override
        public Tristate getPermissionValue(String permission) {
            return permission.equals("minicommands.reload") ? reloadPermission : Tristate.FALSE;
        }

        @Override
        public void sendMessage(Component message) {
            messages.add(message);
        }

        List<String> text() {
            return messages.stream().map(MiniCommandReloadTest::plain).toList();
        }
    }

    private static class Console extends Recipient implements ConsoleCommandSource {
        Console() {
            super(Tristate.FALSE);
        }
    }

    private static final class Fixture implements AutoCloseable {
        final Map<String, Registration> commands = new HashMap<>();
        final List<String> warnings = new ArrayList<>();
        final List<LogRecord> logs = new ArrayList<>();
        private final Path directory = Files.createTempDirectory("reload-test-");
        private final Path config = directory.resolve("config.toml");
        private final MiniCommand plugin;

        Fixture() throws IOException {
            var manager = stub(CommandManager.class, (_, method, args) -> switch (method.getName()) {
                case "metaBuilder" -> new MetaBuilder(args[0] instanceof BrigadierCommand command
                        ? command.getNode().getName() : (String) args[0]);
                case "register" -> {
                    var meta = (CommandMeta) args[0];
                    meta.getAliases().forEach(alias -> commands.put(alias, new Registration(meta, (Command) args[1])));
                    yield null;
                }
                case "unregister" -> {
                    var meta = (CommandMeta) args[0];
                    commands.entrySet().removeIf(entry -> entry.getValue().meta().equals(meta));
                    yield null;
                }
                case "hasCommand" -> registered((String) args[0]);
                case "getCommandMeta" -> {
                    var registration = commands.get((String) args[0]);
                    yield registration == null ? null : registration.meta();
                }
                default -> throw new UnsupportedOperationException(method.getName());
            });
            var plugins = stub(PluginManager.class, (_, method, args) -> {
                check(method.getName().equals("isLoaded") && args[0].equals("miniplaceholders"), "unexpected plugin lookup");
                return false;
            });
            var server = stub(ProxyServer.class, (_, method, args) -> switch (method.getName()) {
                case "getCommandManager" -> manager;
                case "getPluginManager" -> plugins;
                default -> throw new UnsupportedOperationException(method.getName());
            });
            var logger = Logger.getAnonymousLogger();
            logger.setUseParentHandlers(false);
            logger.addHandler(new Handler() {
                @Override
                public void publish(LogRecord record) {
                    logs.add(record);
                    if (record.getLevel().equals(Level.WARNING)) {
                        warnings.add(record.getMessage());
                    }
                }

                @Override
                public void flush() {}

                @Override
                public void close() {}
            });
            plugin = new MiniCommand(server, logger, directory);
        }

        void start(String text, String... foreign) throws IOException {
            write(text);
            for (String alias : foreign) {
                registerForeign(alias);
            }
            plugin.onProxyInitialization(new ProxyInitializeEvent());
        }

        void registerForeign(String alias) {
            var meta = new MetaBuilder(alias).plugin(new Object()).build();
            RawCommand command = invocation -> invocation.source().sendPlainMessage("Foreign " + alias);
            commands.put(alias, new Registration(meta, command));
        }

        boolean registered(String alias) {
            return commands.containsKey(alias);
        }

        void write(String text) throws IOException {
            Files.writeString(config, text);
        }

        int reload(CommandSource source) throws CommandSyntaxException {
            check(registered("minicommands"), "minicommands reload is not registered");
            var dispatcher = new CommandDispatcher<CommandSource>();
            dispatcher.getRoot().addChild(((BrigadierCommand) commands.get("minicommands").command()).getNode());
            return dispatcher.execute("minicommands reload", source);
        }

        List<Component> executeReply(String alias) {
            var console = new Console();
            executeReply(alias, console);
            return console.messages;
        }

        void executeReply(String alias, Console console) {
            check(registered(alias), alias + " is not registered");
            ((RawCommand) commands.get(alias).command()).execute(new ReplyInvocation(console, alias, ""));
        }

        @Override
        public void close() throws IOException {
            Files.deleteIfExists(config);
            Files.delete(directory);
        }
    }

    private static <T> T stub(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }

    private record Registration(CommandMeta meta, Command command) {}

    private record ReplyInvocation(CommandSource source, String alias, String arguments) implements RawCommand.Invocation {}

    private record Meta(List<String> aliases, Object getPlugin) implements CommandMeta {
        private Meta {
            aliases = List.copyOf(aliases);
        }

        @Override
        public Collection<String> getAliases() {
            return aliases;
        }

        @Override
        public Collection<CommandNode<CommandSource>> getHints() {
            return List.of();
        }
    }

    private static final class MetaBuilder implements CommandMeta.Builder {
        private final List<String> aliases = new ArrayList<>();
        private Object plugin;

        MetaBuilder(String alias) {
            aliases.add(alias);
        }

        @Override
        public CommandMeta.Builder aliases(String... names) {
            aliases.addAll(Arrays.asList(names));
            return this;
        }

        @Override
        public CommandMeta.Builder hint(CommandNode<CommandSource> node) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CommandMeta.Builder plugin(Object owner) {
            plugin = owner;
            return this;
        }

        @Override
        public CommandMeta build() {
            return new Meta(aliases, plugin);
        }
    }
}
