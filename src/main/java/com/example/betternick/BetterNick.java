package com.example.betternick;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.minimessage.tag.standard.StandardTags;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.*;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.Team;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class BetterNick extends JavaPlugin implements Listener {

    private static final int MAX_LENGTH = 24;

    private NamespacedKey nickKey;
    private Team hiddenTeam;
    private final Map<UUID, TextDisplay> tags = new HashMap<>();

    private final MiniMessage mm = MiniMessage.builder().tags(TagResolver.builder().resolvers(
            StandardTags.color(), StandardTags.decorations(),
            StandardTags.gradient(), StandardTags.rainbow(), StandardTags.reset()
    ).build()).build();

    @Override
    public void onEnable() {
        nickKey = new NamespacedKey(this, "nick");

        var board = Bukkit.getScoreboardManager().getMainScoreboard();
        hiddenTeam = board.getTeam("bn_hidden");
        if (hiddenTeam == null) hiddenTeam = board.registerNewTeam("bn_hidden");
        hiddenTeam.setOption(Team.Option.NAME_TAG_VISIBILITY, Team.OptionStatus.NEVER);

        Bukkit.getPluginManager().registerEvents(this, this);

        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event ->
                event.registrar().register(buildCommand(), "Set your nickname"));

        Bukkit.getOnlinePlayers().forEach(this::apply);

        // Every 2 seconds: put nicked players back into the hidden team
        // if another plugin removed them from it.
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.getPersistentDataContainer().has(nickKey, PersistentDataType.STRING)
                        && !hiddenTeam.hasEntry(p.getName())) {
                    hiddenTeam.addEntry(p.getName());
                }
            }
        }, 40L, 40L);
    }

    @Override
    public void onDisable() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            hiddenTeam.removeEntry(p.getName());
        }
        tags.values().forEach(TextDisplay::remove);
        tags.clear();
    }

    // ---------- Command ----------

    private com.mojang.brigadier.tree.LiteralCommandNode<CommandSourceStack> buildCommand() {
        return Commands.literal("nick")
                .requires(src -> src.getSender().hasPermission("betternick.use"))
                .then(Commands.literal("off").executes(ctx -> {
                    if (ctx.getSource().getExecutor() instanceof Player p) {
                        p.getPersistentDataContainer().remove(nickKey);
                        apply(p);
                        p.sendMessage(Component.text("Nickname removed.", NamedTextColor.GREEN));
                    }
                    return Command.SINGLE_SUCCESS;
                }))
                .then(Commands.argument("name", StringArgumentType.greedyString()).executes(ctx -> {
                    if (!(ctx.getSource().getExecutor() instanceof Player p)) return 0;
                    String raw = StringArgumentType.getString(ctx, "name");

                    if (!p.hasPermission("betternick.color")) raw = mm.escapeTags(raw);

                    Component parsed = mm.deserialize(raw);
                    int len = PlainTextComponentSerializer.plainText().serialize(parsed).length();
                    if (len < 1 || len > MAX_LENGTH) {
                        p.sendMessage(Component.text("Nickname must be 1-" + MAX_LENGTH + " characters.", NamedTextColor.RED));
                        return 0;
                    }
                    p.getPersistentDataContainer().set(nickKey, PersistentDataType.STRING, raw);
                    apply(p);
                    p.sendMessage(Component.text("Nickname set to ", NamedTextColor.GREEN).append(parsed));
                    return Command.SINGLE_SUCCESS;
                }))
                .build();
    }

    // ---------- Core logic ----------

    private void apply(Player p) {
        removeTag(p);
        String raw = p.getPersistentDataContainer().get(nickKey, PersistentDataType.STRING);

        if (raw == null) {
            p.displayName(null);
            p.playerListName(null);
            hiddenTeam.removeEntry(p.getName());
            return;
        }

        Component name = mm.deserialize(raw);
        p.displayName(name);
        p.playerListName(name);
        hiddenTeam.addEntry(p.getName());

        TextDisplay td = p.getWorld().spawn(p.getLocation(), TextDisplay.class, d -> {
            d.text(name);
            d.setBillboard(Display.Billboard.CENTER);
            d.setPersistent(false);
            d.setVisibleByDefault(false);
            d.setTransformation(new Transformation(
                    new Vector3f(0f, 0.5f, 0f), new AxisAngle4f(),
                    new Vector3f(1f, 1f, 1f), new AxisAngle4f()));
        });
        p.addPassenger(td);
        tags.put(p.getUniqueId(), td);

        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (!viewer.equals(p)) viewer.showEntity(this, td);
        }
    }

    private void removeTag(Player p) {
        TextDisplay old = tags.remove(p.getUniqueId());
        if (old != null) old.remove();
    }

    private void reapplyNextTick(Player p) {
        Bukkit.getScheduler().runTask(this, () -> { if (p.isOnline()) apply(p); });
    }

    // ---------- Events ----------

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player joiner = e.getPlayer();
        tags.forEach((uuid, td) -> {
            if (!uuid.equals(joiner.getUniqueId())) joiner.showEntity(this, td);
        });
        apply(joiner);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) { removeTag(e.getPlayer()); }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) { removeTag(e.getPlayer()); }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) { reapplyNextTick(e.getPlayer()); }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent e) { reapplyNextTick(e.getPlayer()); }

    @EventHandler
    public void onTeleport(PlayerTeleportEvent e) { reapplyNextTick(e.getPlayer()); }

    @EventHandler
    public void onSneak(PlayerToggleSneakEvent e) {
        TextDisplay td = tags.get(e.getPlayer().getUniqueId());
        if (td != null) td.setTextOpacity(e.isSneaking() ? (byte) 90 : (byte) -1);
    }
}
