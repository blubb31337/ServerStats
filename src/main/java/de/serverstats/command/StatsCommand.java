package de.serverstats.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;
import de.serverstats.ServerStatsPlugin;
import de.serverstats.config.Messages;
import de.serverstats.config.PluginConfig;
import de.serverstats.database.StatsRepository;
import de.serverstats.stats.Category;
import de.serverstats.stats.PlayerStats;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** Brigadier-Baum für /stats (Alias /serverstats). Handler laufen im Main-Thread, DB-Zugriffe asynchron. */
public final class StatsCommand {

    private static final int PAGE_SIZE = 10;
    private static final int MAX_SUGGESTIONS = 50;
    private static final String CACHE_COUNT = "count";
    private static final String CACHE_OVERVIEW = "overview";

    private record TopOverview(Map<Category, Optional<StatsRepository.RankEntry>> firsts,
                               StatsRepository.ServerTotals totals) {
    }

    private enum OwnState { NONE, HIDDEN, RANKED }

    private record OwnRank(OwnState state, long rank, long value) {
    }

    private record PageResult(int page, int pages, List<StatsRepository.RankEntry> entries, OwnRank own) {
    }

    private final ServerStatsPlugin plugin;
    private final Map<UUID, Long> cooldowns = new ConcurrentHashMap<>();

    public StatsCommand(ServerStatsPlugin plugin) {
        this.plugin = plugin;
    }

    public LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal("stats")
                .requires(src -> hasAny(src.getSender(), ServerStatsPlugin.PERM_USE, ServerStatsPlugin.PERM_TOP,
                        ServerStatsPlugin.PERM_OTHERS, ServerStatsPlugin.PERM_ADMIN_IMPORT,
                        ServerStatsPlugin.PERM_ADMIN_SYNC, ServerStatsPlugin.PERM_ADMIN_RELOAD))
                .executes(ctx -> run(() -> overviewSelf(sender(ctx))))
                .then(helpNode("hilfe"))
                .then(helpNode("help"))
                .then(blocksNode("blöcke"))
                .then(blocksNode("bloecke"))
                .then(Commands.literal("top")
                        .requires(src -> src.getSender().hasPermission(ServerStatsPlugin.PERM_TOP))
                        .executes(ctx -> run(() -> topOverview(sender(ctx))))
                        .then(Commands.argument("kategorie", StringArgumentType.word())
                                .suggests(this::suggestCategories)
                                .executes(ctx -> run(() -> topPage(sender(ctx),
                                        StringArgumentType.getString(ctx, "kategorie"), 1)))
                                .then(Commands.argument("seite", IntegerArgumentType.integer(1))
                                        .suggests(this::suggestPages)
                                        .executes(ctx -> run(() -> topPage(sender(ctx),
                                                StringArgumentType.getString(ctx, "kategorie"),
                                                IntegerArgumentType.getInteger(ctx, "seite")))))))
                .then(Commands.literal("ansage")
                        .requires(src -> src.getSender().hasPermission(ServerStatsPlugin.PERM_USE))
                        .executes(ctx -> run(() -> toggleAnnounce(sender(ctx)))))
                .then(Commands.literal("admin")
                        .requires(src -> hasAny(src.getSender(), ServerStatsPlugin.PERM_ADMIN_IMPORT,
                                ServerStatsPlugin.PERM_ADMIN_SYNC, ServerStatsPlugin.PERM_ADMIN_RELOAD))
                        .then(Commands.literal("import")
                                .requires(src -> src.getSender().hasPermission(ServerStatsPlugin.PERM_ADMIN_IMPORT))
                                .executes(ctx -> run(() -> adminImport(sender(ctx)))))
                        .then(Commands.literal("sync")
                                .requires(src -> src.getSender().hasPermission(ServerStatsPlugin.PERM_ADMIN_SYNC))
                                .executes(ctx -> run(() -> adminSync(sender(ctx)))))
                        .then(Commands.literal("reload")
                                .requires(src -> src.getSender().hasPermission(ServerStatsPlugin.PERM_ADMIN_RELOAD))
                                .executes(ctx -> run(() -> adminReload(sender(ctx))))))
                .then(Commands.argument("spieler", StringArgumentType.word())
                        .requires(src -> src.getSender().hasPermission(ServerStatsPlugin.PERM_OTHERS))
                        .suggests(this::suggestPlayers)
                        .executes(ctx -> run(() -> overviewOther(sender(ctx),
                                StringArgumentType.getString(ctx, "spieler")))))
                .build();
    }

    private LiteralArgumentBuilder<CommandSourceStack> helpNode(String literal) {
        return Commands.literal(literal)
                .executes(ctx -> run(() -> showHelp(sender(ctx), null)))
                .then(Commands.argument("thema", StringArgumentType.word())
                        .suggests(this::suggestHelpTopics)
                        .executes(ctx -> run(() -> showHelp(sender(ctx),
                                StringArgumentType.getString(ctx, "thema")))));
    }

    private LiteralArgumentBuilder<CommandSourceStack> blocksNode(String literal) {
        return Commands.literal(literal)
                .requires(src -> src.getSender().hasPermission(ServerStatsPlugin.PERM_USE))
                .executes(ctx -> run(() -> topBlocks(sender(ctx), false)))
                .then(Commands.literal("platziert")
                        .executes(ctx -> run(() -> topBlocks(sender(ctx), true))));
    }

    private static CommandSender sender(CommandContext<CommandSourceStack> ctx) {
        return ctx.getSource().getSender();
    }

    private int run(Runnable handler) {
        handler.run();
        return Command.SINGLE_SUCCESS;
    }

    private static boolean hasAny(CommandSender sender, String... permissions) {
        for (String permission : permissions) {
            if (sender.hasPermission(permission)) {
                return true;
            }
        }
        return false;
    }

    // ---------- Übersicht ----------

    private void overviewSelf(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            msg(sender, "error.players-only");
            return;
        }
        if (!player.hasPermission(ServerStatsPlugin.PERM_USE)) {
            msg(sender, "error.no-permission");
            return;
        }
        if (onCooldown(player)) {
            return;
        }
        UUID uuid = player.getUniqueId();
        handle(sender, plugin.database().read(c -> plugin.repository().findByUuid(c, uuid)), row -> {
            if (row.isEmpty()) {
                msg(sender, "self.no-data");
            } else {
                showOverview(sender, row.get());
            }
        });
    }

    private void overviewOther(CommandSender sender, String name) {
        if (sender instanceof Player player && onCooldown(player)) {
            return;
        }
        handle(sender, plugin.database().read(c -> plugin.repository().findByName(c, name)), row -> {
            if (row.isPresent()) {
                showOverview(sender, row.get());
            } else if (Bukkit.getOfflinePlayerIfCached(name) != null) {
                msg(sender, "others.not-imported", Placeholder.unparsed("name", name));
            } else {
                msg(sender, "others.unknown", Placeholder.unparsed("name", name));
            }
        });
    }

    private void showOverview(CommandSender sender, StatsRepository.PlayerRow row) {
        Messages m = plugin.messages();
        PluginConfig.BlockNames mode = plugin.config().blockNames();
        PlayerStats.Totals t = row.totals();
        var f = m.format();
        msg(sender, "overview.header", Placeholder.unparsed("name", row.name()));
        msg(sender, "overview.mined",
                Placeholder.unparsed("mined", f.blocks(t.blocksMined())),
                Placeholder.component("top_mined", m.blockName(t.topMinedKey(), mode)));
        msg(sender, "overview.placed",
                Placeholder.unparsed("placed", f.blocks(t.blocksPlaced())),
                Placeholder.component("top_placed", m.blockName(t.topPlacedKey(), mode)));
        msg(sender, "overview.distance",
                Placeholder.unparsed("distance", f.km(t.distanceCm())),
                Placeholder.unparsed("elytra", f.km(t.distElytraCm())),
                Placeholder.unparsed("walk", f.km(t.distWalkCm())),
                Placeholder.unparsed("swim", f.km(t.distSwimCm())),
                Placeholder.unparsed("boat", f.km(t.distBoatCm())),
                Placeholder.unparsed("mount", f.km(t.distMountCm())),
                Placeholder.unparsed("other", f.km(t.distOtherCm())));
        msg(sender, "overview.mobs",
                Placeholder.unparsed("mobs", f.count(t.mobKills())),
                Placeholder.unparsed("animals", f.count(t.animalKills())));
        msg(sender, "overview.pvp",
                Placeholder.unparsed("kills", f.count(t.playerKills())),
                Placeholder.unparsed("deaths", f.count(t.deaths())));
        msg(sender, "overview.playtime", Placeholder.unparsed("playtime", f.playTime(t.playTimeTicks())));
        if (sender instanceof Player) {
            msg(sender, "overview.footer");
        }
    }

    // ---------- Hilfe ----------

    private static final List<String> HELP_TOPICS = List.of("meine", "ranglisten", "admin");

    private static boolean isAdmin(CommandSender sender) {
        return hasAny(sender, ServerStatsPlugin.PERM_ADMIN_IMPORT, ServerStatsPlugin.PERM_ADMIN_SYNC,
                ServerStatsPlugin.PERM_ADMIN_RELOAD);
    }

    /** /stats hilfe [thema]: ohne (oder mit unbekanntem) Thema die Themenübersicht. */
    private void showHelp(CommandSender sender, String topic) {
        String key = topic == null ? "" : topic.toLowerCase(java.util.Locale.ROOT);
        boolean use = sender.hasPermission(ServerStatsPlugin.PERM_USE);
        boolean top = sender.hasPermission(ServerStatsPlugin.PERM_TOP);
        switch (key) {
            case "meine" -> {
                msg(sender, "help.meine.header");
                if (use) {
                    msg(sender, "help.meine.overview");
                    msg(sender, "help.meine.blocks");
                    msg(sender, "help.meine.blocks-placed");
                    msg(sender, "help.meine.announce");
                }
                if (sender.hasPermission(ServerStatsPlugin.PERM_OTHERS)) {
                    msg(sender, "help.meine.others");
                }
                msg(sender, "help.meine.footer");
                return;
            }
            case "ranglisten" -> {
                msg(sender, "help.ranglisten.header");
                if (top) {
                    msg(sender, "help.ranglisten.top");
                    msg(sender, "help.ranglisten.top-category");
                    msg(sender, "help.ranglisten.categories-label");
                    msg(sender, "help.ranglisten.categories", categoryChips());
                }
                msg(sender, "help.ranglisten.footer");
                return;
            }
            case "admin" -> {
                if (isAdmin(sender)) {
                    msg(sender, "help.admin.header");
                    if (sender.hasPermission(ServerStatsPlugin.PERM_ADMIN_IMPORT)) {
                        msg(sender, "help.admin.import");
                    }
                    if (sender.hasPermission(ServerStatsPlugin.PERM_ADMIN_SYNC)) {
                        msg(sender, "help.admin.sync");
                    }
                    if (sender.hasPermission(ServerStatsPlugin.PERM_ADMIN_RELOAD)) {
                        msg(sender, "help.admin.reload");
                    }
                    msg(sender, "help.admin.footer");
                    return;
                }
            }
            default -> {
            }
        }
        msg(sender, "help.header");
        msg(sender, "help.subheader");
        if (use) {
            msg(sender, "help.topic-meine");
        }
        if (top) {
            msg(sender, "help.topic-ranglisten");
        }
        if (isAdmin(sender)) {
            msg(sender, "help.topic-admin");
        }
        msg(sender, "help.note",
                Placeholder.unparsed("minutes", Integer.toString(plugin.config().sync().intervalMinutes())));
    }

    private CompletableFuture<Suggestions> suggestHelpTopics(CommandContext<CommandSourceStack> ctx,
                                                            SuggestionsBuilder builder) {
        String remaining = builder.getRemainingLowerCase();
        for (String topic : HELP_TOPICS) {
            if (topic.startsWith(remaining) && (!topic.equals("admin") || isAdmin(ctx.getSource().getSender()))) {
                builder.suggest(topic);
            }
        }
        return builder.buildFuture();
    }

    /** Kategorien als zwei anklickbare Zeilen: {@code <categories_1>}, {@code <categories_2>}. */
    private TagResolver categoryChips() {
        Category[] all = Category.values();
        int half = (all.length + 1) / 2;
        return TagResolver.resolver(
                Placeholder.component("categories_1", chips(all, 0, half)),
                Placeholder.component("categories_2", chips(all, half, all.length)));
    }

    private Component chips(Category[] all, int from, int to) {
        Messages m = plugin.messages();
        List<Component> parts = new ArrayList<>();
        for (int i = from; i < to; i++) {
            parts.add(m.get("help.category-chip", link("/stats top " + all[i].id()),
                    Placeholder.unparsed("id", all[i].id()), accent(all[i])));
        }
        return Component.join(JoinConfiguration.separator(m.get("help.category-separator")), parts);
    }

    private Component rank(long rank) {
        Messages m = plugin.messages();
        if (rank >= 1 && rank <= 3) {
            return m.get("common.rank-" + rank);
        }
        return m.get("common.rank", Placeholder.unparsed("rank", m.format().count(rank)));
    }

    // ---------- Blöcke ----------

    private void topBlocks(CommandSender sender, boolean placed) {
        if (!(sender instanceof Player player)) {
            msg(sender, "error.players-only");
            return;
        }
        if (onCooldown(player)) {
            return;
        }
        UUID uuid = player.getUniqueId();
        CompletableFuture<Optional<List<StatsRepository.BlockEntry>>> future = plugin.database().read(c -> {
            Optional<StatsRepository.PlayerRow> row = plugin.repository().findByUuid(c, uuid);
            if (row.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(plugin.repository().topBlocks(c, row.get().id(), placed, PAGE_SIZE));
        });
        handle(sender, future, entries -> {
            if (entries.isEmpty()) {
                msg(sender, "self.no-data");
                return;
            }
            Messages m = plugin.messages();
            msg(sender, placed ? "blocks.header-placed" : "blocks.header-mined");
            if (entries.get().isEmpty()) {
                msg(sender, "blocks.empty");
            }
            int rank = 1;
            for (StatsRepository.BlockEntry entry : entries.get()) {
                msg(sender, "blocks.entry",
                        Placeholder.component("rank", rank(rank++)),
                        Placeholder.component("block", m.blockName(entry.key(), plugin.config().blockNames())),
                        Placeholder.unparsed("count", m.format().blocks(entry.count())));
            }
            msg(sender, placed ? "blocks.footer-placed" : "blocks.footer-mined");
        });
    }

    // ---------- Ranglisten ----------

    private void topOverview(CommandSender sender) {
        if (sender instanceof Player player && onCooldown(player)) {
            return;
        }
        CompletableFuture<TopOverview> future = plugin.rankingCache().get(CACHE_OVERVIEW, () ->
                plugin.database().read(c -> {
                    Map<Category, Optional<StatsRepository.RankEntry>> firsts = new EnumMap<>(Category.class);
                    for (Category category : Category.values()) {
                        firsts.put(category, plugin.repository().ranking(c, category, 0, 1).stream().findFirst());
                    }
                    return new TopOverview(firsts, plugin.repository().totals(c));
                }));
        handle(sender, future, overview -> {
            Messages m = plugin.messages();
            msg(sender, "top.header");
            msg(sender, "top.subheader");
            for (Category category : Category.values()) {
                TagResolver link = link("/stats top " + category.id());
                TagResolver name = Placeholder.unparsed("category", m.raw("category." + category.id()));
                Optional<StatsRepository.RankEntry> first = overview.firsts().get(category);
                if (first.isEmpty() || first.get().value() <= 0) {
                    msg(sender, "top.entry-empty", link, name, accent(category));
                } else {
                    msg(sender, "top.entry", link, name, accent(category),
                            Placeholder.unparsed("name", first.get().name()),
                            Placeholder.unparsed("value", formatValue(category, first.get().value())));
                }
            }
            StatsRepository.ServerTotals totals = overview.totals();
            var f = m.format();
            msg(sender, "top.totals",
                    Placeholder.unparsed("players", f.count(totals.players())),
                    Placeholder.unparsed("mined", f.compactBlocks(totals.blocksMined())),
                    Placeholder.unparsed("placed", f.compactBlocks(totals.blocksPlaced())),
                    Placeholder.unparsed("distance", f.km(totals.distanceCm())),
                    Placeholder.unparsed("mobs", f.compact(totals.mobKills())),
                    Placeholder.unparsed("playtime", f.playTime(totals.playTimeTicks())));
            if (sender instanceof Player) {
                msg(sender, "top.footer");
            }
        });
    }
    private void topPage(CommandSender sender, String input, int requestedPage) {
        Optional<Category> parsed = Category.byId(input);
        if (parsed.isEmpty()) {
            msg(sender, "top.unknown-category", Placeholder.unparsed("input", input), categoryChips());
            return;
        }
        if (sender instanceof Player player && onCooldown(player)) {
            return;
        }
        Category category = parsed.get();
        UUID own = sender instanceof Player player ? player.getUniqueId() : null;

        CompletableFuture<Integer> count = plugin.rankingCache().get(CACHE_COUNT,
                () -> plugin.database().read(c -> plugin.repository().rankedCount(c)));
        CompletableFuture<PageResult> result = count.thenCompose(total -> {
            int pages = Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE);
            int page = Math.min(requestedPage, pages);
            CompletableFuture<List<StatsRepository.RankEntry>> entries = plugin.rankingCache().get(
                    "page:" + category.id() + ":" + page,
                    () -> plugin.database().read(c -> plugin.repository().ranking(c, category,
                            (page - 1) * PAGE_SIZE, PAGE_SIZE)));
            CompletableFuture<OwnRank> ownRank = own == null
                    ? CompletableFuture.completedFuture(new OwnRank(OwnState.NONE, 0, 0))
                    : plugin.database().read(c -> {
                        Optional<StatsRepository.PlayerRow> row = plugin.repository().findByUuid(c, own);
                        if (row.isEmpty()) {
                            return new OwnRank(OwnState.NONE, 0, 0);
                        }
                        if (row.get().hidden()) {
                            return new OwnRank(OwnState.HIDDEN, 0, 0);
                        }
                        long value = category.value(row.get().totals());
                        return new OwnRank(OwnState.RANKED, plugin.repository().rankOf(c, category, value), value);
                    });
            return entries.thenCombine(ownRank, (list, ownResult) -> new PageResult(page, pages, list, ownResult));
        });

        handle(sender, result, data -> {
            int page = data.page();
            int pages = data.pages();
            List<StatsRepository.RankEntry> list = data.entries();
            OwnRank ownRank = data.own();
            Messages m = plugin.messages();
            TagResolver categoryName = Placeholder.unparsed("category", m.raw("category." + category.id()));
            msg(sender, "top.page-header", categoryName, accent(category),
                    Placeholder.unparsed("page", Integer.toString(page)),
                    Placeholder.unparsed("pages", Integer.toString(pages)));
            if (list.isEmpty()) {
                msg(sender, "top.page-empty");
            }
            String ownName = sender instanceof Player player ? player.getName() : null;
            int rank = (page - 1) * PAGE_SIZE + 1;
            for (StatsRepository.RankEntry entry : list) {
                boolean self = entry.name().equalsIgnoreCase(ownName);
                msg(sender, self ? "top.page-entry-self" : "top.page-entry",
                        Placeholder.component("rank", rank(rank++)),
                        Placeholder.unparsed("name", entry.name()),
                        Placeholder.unparsed("value", formatValue(category, entry.value())));
            }
            if (pages > 1) {
                String base = "/stats top " + category.id() + " ";
                Component prev = page > 1 ? m.get("top.nav-prev", link(base + (page - 1))) : m.get("top.nav-prev-disabled");
                Component next = page < pages ? m.get("top.nav-next", link(base + (page + 1))) : m.get("top.nav-next-disabled");
                msg(sender, "top.nav", Placeholder.component("prev", prev), Placeholder.component("next", next),
                        Placeholder.unparsed("page", Integer.toString(page)),
                        Placeholder.unparsed("pages", Integer.toString(pages)));
            }
            switch (ownRank.state()) {
                case RANKED -> msg(sender, "top.own-rank",
                        Placeholder.unparsed("rank", m.format().count(ownRank.rank())),
                        Placeholder.unparsed("value", formatValue(category, ownRank.value())));
                case HIDDEN -> msg(sender, "top.own-hidden");
                case NONE -> {
                    if (own != null) {
                        msg(sender, "top.own-none");
                    }
                }
            }
            if (own != null) {
                msg(sender, "top.page-footer");
            }
        });
    }

    private String formatValue(Category category, long value) {
        var f = plugin.messages().format();
        return switch (category.kind()) {
            case COUNT -> category == Category.MINED || category == Category.PLACED ? f.blocks(value) : f.count(value);
            case DISTANCE -> f.km(value);
            case TIME -> f.playTime(value);
        };
    }

    /** {@code <accent>}: Farbe der Kategorie aus {@code color.<id>} der messages.yml (ungültig → weiß). */
    private TagResolver accent(Category category) {
        TextColor color = TextColor.fromHexString(plugin.messages().raw("color." + category.id()).trim());
        return Placeholder.styling("accent", color != null ? color : NamedTextColor.WHITE);
    }

    private TagResolver link(String command) {
        return Placeholder.styling("link", ClickEvent.runCommand(command),
                HoverEvent.showText(plugin.messages().get("common.click-hint")));
    }

    // ---------- Ansage ----------

    private void toggleAnnounce(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            msg(sender, "error.players-only");
            return;
        }
        boolean enabled = plugin.announcer().toggle(player);
        msg(sender, enabled ? "announce.toggled-on" : "announce.toggled-off");
    }

    // ---------- Admin ----------

    private void adminImport(CommandSender sender) {
        if (!plugin.database().isReady()) {
            msg(sender, "error.database");
            return;
        }
        if (!plugin.importer().start(sender)) {
            msg(sender, "import.already-running");
        }
    }

    private void adminSync(CommandSender sender) {
        int count = plugin.sync().requestAll(false);
        msg(sender, "admin.sync", Placeholder.unparsed("count", Integer.toString(count)));
    }

    private void adminReload(CommandSender sender) {
        if (plugin.importer().isRunning()) {
            msg(sender, "admin.reload-locked");
            return;
        }
        plugin.reload(sender);
    }

    // ---------- Tab-Completion ----------

    private CompletableFuture<Suggestions> suggestCategories(CommandContext<CommandSourceStack> ctx,
                                                            SuggestionsBuilder builder) {
        String remaining = builder.getRemainingLowerCase();
        for (Category category : Category.values()) {
            if (category.id().startsWith(remaining)) {
                builder.suggest(category.id());
            }
            for (String alias : category.aliases()) {
                if (alias.startsWith(remaining)) {
                    builder.suggest(alias);
                }
            }
        }
        return builder.buildFuture();
    }

    private CompletableFuture<Suggestions> suggestPages(CommandContext<CommandSourceStack> ctx,
                                                       SuggestionsBuilder builder) {
        int total = plugin.rankingCache().<Integer>peek(CACHE_COUNT).orElse(PAGE_SIZE);
        int pages = Math.min(MAX_SUGGESTIONS, Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE));
        String remaining = builder.getRemaining();
        for (int page = 1; page <= pages; page++) {
            String value = Integer.toString(page);
            if (value.startsWith(remaining)) {
                builder.suggest(page);
            }
        }
        return builder.buildFuture();
    }

    private CompletableFuture<Suggestions> suggestPlayers(CommandContext<CommandSourceStack> ctx,
                                                         SuggestionsBuilder builder) {
        String remaining = builder.getRemainingLowerCase();
        List<String> names = new ArrayList<>(plugin.nameIndex().startingWith(remaining, MAX_SUGGESTIONS));
        for (String name : names) {
            builder.suggest(name);
        }
        return builder.buildFuture();
    }

    // ---------- Hilfen ----------

    private boolean onCooldown(Player player) {
        int seconds = plugin.config().cooldownSeconds();
        if (seconds <= 0 || player.hasPermission(ServerStatsPlugin.PERM_BYPASS_COOLDOWN)) {
            return false;
        }
        long now = System.currentTimeMillis();
        Long last = cooldowns.get(player.getUniqueId());
        long waitMillis = last == null ? 0 : last + seconds * 1000L - now;
        if (waitMillis > 0) {
            msg(player, "error.cooldown",
                    Placeholder.unparsed("seconds", Long.toString((waitMillis + 999) / 1000)));
            return true;
        }
        cooldowns.put(player.getUniqueId(), now);
        return false;
    }

    /** Ergebnis im Main-Thread verarbeiten; Fehler als Meldung an den Absender. */
    private <T> void handle(CommandSender sender, CompletableFuture<T> future, java.util.function.Consumer<T> onSuccess) {
        future.whenComplete((value, error) -> plugin.runOnMain(() -> {
            if (error != null) {
                plugin.debug("Datenbankabfrage fehlgeschlagen: " + error);
                msg(sender, "error.database");
            } else {
                onSuccess.accept(value);
            }
        }));
    }

    private void msg(CommandSender sender, String key, TagResolver... resolvers) {
        plugin.messages().send(sender, key, resolvers);
    }
}
