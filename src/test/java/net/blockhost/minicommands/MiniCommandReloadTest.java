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
        Map<String, TestCase> cases = Map.of(
                "swapsReply", MiniCommandReloadTest::swapsReply,
                "updatesRegisteredCommands", MiniCommandReloadTest::updatesRegisteredCommands,
                "keepsCommandsOnError", MiniCommandReloadTest::keepsCommandsOnError);
        for (String name : args.length == 0 ? cases.keySet() : List.of(args)) {
            try (Fixture fixture = new Fixture()) {
                cases.get(name).run(fixture);
            }
            System.out.println("PASS " + name);
        }
    }

    private static void swapsReply(Fixture fixture) throws Exception {
        check(fixture.executeReply("shop").stream().anyMatch(reply -> hasUrl(reply, "https://old.example.test")),
                "initial shop URL missing");
        fixture.write(SHOP.replace("old.example.test", "new.example.test").replace("Hi <name>", "New <name>")
                + "\n[reload]\nsuccess = \"Config updated\"\n");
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
                }
            }
        });
        var after = fixture.executeReply("shop");
        check(plain(after.getFirst()).equals("New Console"), "new reply or name placeholder missing");
        check(hasUrl(after.getLast(), "https://new.example.test"), "reply still has the old URL");
    }

    private static void updatesRegisteredCommands(Fixture fixture) throws Exception {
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
        private final Path directory = Files.createTempDirectory("reload-test-");
        private final Path config = directory.resolve("config.toml");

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
                case "getCommandMeta" -> commands.get((String) args[0]).meta();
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
                    if (record.getLevel().equals(Level.WARNING)) {
                        warnings.add(record.getMessage());
                    }
                }

                @Override
                public void flush() {}

                @Override
                public void close() {}
            });
            write(SHOP + DISCORD);
            new MiniCommand(server, logger, directory).onProxyInitialization(new ProxyInitializeEvent());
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
            Files.delete(config);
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
