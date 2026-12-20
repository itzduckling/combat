package com.combatmastery;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class MasteryManager {
	/** How long after your last hit a death still counts as your kill (10 seconds). */
	private static final long CREDIT_WINDOW_NANOS = 10_000_000_000L;
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Type SAVE_TYPE = new TypeToken<Map<String, PlayerData>>() {}.getType();

	private record LastHit(UUID attacker, Weapon weapon, long timeNanos) {}

	private record Tag(String text, ChatFormatting color, boolean bold, String teamName) {}

	public MinecraftServer server;
	private final Map<UUID, PlayerData> data = new HashMap<>();
	private final Map<UUID, LastHit> lastHits = new HashMap<>();
	/** TNT minecart entity -> player who last lit or hit it. */
	private final Map<UUID, UUID> minecartOwners = new HashMap<>();

	// ---------- saving / loading (lives in the config folder, NOT the world folder) ----------

	private Path saveFile() {
		return FabricLoader.getInstance().getConfigDir().resolve("combatmastery").resolve("progress.json");
	}

	public void load() {
		data.clear();
		Path file = saveFile();
		if (!Files.exists(file)) return;
		try {
			Map<String, PlayerData> loaded = GSON.fromJson(Files.readString(file), SAVE_TYPE);
			if (loaded == null) return;
			for (Map.Entry<String, PlayerData> e : loaded.entrySet()) {
				PlayerData d = e.getValue();
				if (d == null) continue;
				int n = Weapon.values().length;
				if (d.kills == null || d.kills.length != n) d.kills = new int[n];
				if (d.reachedAt == null || d.reachedAt.length != n) d.reachedAt = new long[n];
				data.put(UUID.fromString(e.getKey()), d);
			}
		} catch (Exception ex) {
			CombatMastery.LOGGER.error("Could not read progress file", ex);
		}
	}

	public void save() {
		Path file = saveFile();
		try {
			Files.createDirectories(file.getParent());
			Map<String, PlayerData> out = new HashMap<>();
			for (Map.Entry<UUID, PlayerData> e : data.entrySet()) {
				out.put(e.getKey().toString(), e.getValue());
			}
			Path tmp = file.resolveSibling("progress.json.tmp");
			Files.writeString(tmp, GSON.toJson(out));
			Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException ex) {
			CombatMastery.LOGGER.error("Could not save progress file", ex);
		}
	}

	public PlayerData getData(UUID id) {
		return data.computeIfAbsent(id, k -> new PlayerData());
	}

	// ---------- TNT minecart ownership ----------

	public void markMinecartOwner(Entity minecart, ServerPlayer player) {
		if (minecart.getType() != EntityType.TNT_MINECART) return;
		if (minecartOwners.size() > 512) minecartOwners.clear();
		minecartOwners.put(minecart.getUUID(), player.getUUID());
	}

	private static boolean isTntMinecart(Entity e) {
		return e != null && e.getType() == EntityType.TNT_MINECART;
	}

	// ---------- hit + kill tracking ----------

	private static Weapon weaponOf(ItemStack stack) {
		String path = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
		return Weapon.fromItemPath(path);
	}

	/** Remembers who last hit a player, and with what. Safe to call more than once per hit. */
	public void onDamage(LivingEntity entity, DamageSource source) {
		if (!(entity instanceof ServerPlayer victim)) return;
		Entity direct = source.getDirectEntity();
		Entity cause = source.getEntity();
		long now = System.nanoTime();

		if (isTntMinecart(direct) || isTntMinecart(cause)) {
			Entity cart = isTntMinecart(direct) ? direct : cause;
			// When an arrow sets the minecart off, the explosion's cause is the player who shot it,
			// so prefer that. Otherwise fall back to whoever hit or lit the minecart.
			UUID owner = (cause instanceof ServerPlayer shooter)
				? shooter.getUUID()
				: minecartOwners.get(cart.getUUID());
			if (owner != null && !owner.equals(victim.getUUID())) {
				lastHits.put(victim.getUUID(), new LastHit(owner, Weapon.TNT_MINECART, now));
			}
			return;
		}

		if (cause instanceof ServerPlayer attacker && !attacker.getUUID().equals(victim.getUUID())) {
			// Only a direct melee hit counts as a weapon hit. Arrows etc. count as "no weapon",
			// which still replaces the previous hit (the weapon you LAST hit them with).
			Weapon weapon = (direct == attacker) ? weaponOf(attacker.getMainHandItem()) : null;
			lastHits.put(victim.getUUID(), new LastHit(attacker.getUUID(), weapon, now));
		}
	}

	public void onDeath(LivingEntity entity, DamageSource source) {
		if (!(entity instanceof ServerPlayer victim)) return;
		onDamage(entity, source); // make sure the killing blow is recorded
		LastHit hit = lastHits.remove(victim.getUUID());
		if (hit == null || hit.weapon() == null) return;
		if (System.nanoTime() - hit.timeNanos() > CREDIT_WINDOW_NANOS) return;
		credit(hit.attacker(), hit.weapon());
	}

	private void credit(UUID attackerId, Weapon weapon) {
		PlayerData d = getData(attackerId);
		int i = weapon.ordinal();
		int before = Ranks.rankIndex(d.kills[i]);
		d.kills[i]++;
		int after = Ranks.rankIndex(d.kills[i]);
		if (after > before) d.reachedAt[i] = System.currentTimeMillis();
		save();

		ServerPlayer attacker = server == null ? null : server.getPlayerList().getPlayer(attackerId);
		if (attacker == null) return;

		if (after > before) {
			attacker.sendSystemMessage(
				Component.literal("You reached " + weapon.displayName + " " + Ranks.NAMES[after] + "!")
					.withStyle(ChatFormatting.GREEN));
		}
		if (after > before && isCombatGrandmaster(d)) {
			server.getPlayerList().broadcastSystemMessage(
				Component.literal(attacker.getScoreboardName() + " is now a Combat Grandmaster!")
					.withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD),
				false);
		}
		applyTag(attacker);
	}

	// ---------- which tag to show ----------

	private static boolean isCombatGrandmaster(PlayerData d) {
		for (Weapon w : Weapon.values()) {
			if (Ranks.rankIndex(d.kills[w.ordinal()]) < Ranks.GRANDMASTER) return false;
		}
		return true;
	}

	/** Highest rank wins; tie -> more kills; tie -> reached that rank earlier. Combat Grandmaster beats all. */
	private Tag computeTag(PlayerData d) {
		if (isCombatGrandmaster(d)) {
			return new Tag("Combat Grandmaster", ChatFormatting.LIGHT_PURPLE, true, "cm_cg");
		}
		Weapon best = null;
		for (Weapon w : Weapon.values()) {
			int i = w.ordinal();
			int rank = Ranks.rankIndex(d.kills[i]);
			if (rank < 0) continue;
			if (best == null) {
				best = w;
				continue;
			}
			int b = best.ordinal();
			int bestRank = Ranks.rankIndex(d.kills[b]);
			boolean better = rank > bestRank
				|| (rank == bestRank && d.kills[i] > d.kills[b])
				|| (rank == bestRank && d.kills[i] == d.kills[b] && d.reachedAt[i] < d.reachedAt[b]);
			if (better) best = w;
		}
		if (best == null) return null;
		int rank = Ranks.rankIndex(d.kills[best.ordinal()]);
		return new Tag(best.displayName + " " + Ranks.NAMES[rank], Ranks.COLORS[rank], false,
			"cm_" + best.code + rank);
	}

	/**
	 * Shows the tag using a scoreboard team prefix. That puts it before the name in chat,
	 * above the head, and in the tab list, with no client mod needed.
	 * Players who are on some other team are left alone so we never break your own teams.
	 */
	public void applyTag(ServerPlayer player) {
		if (server == null) return;
		Scoreboard scoreboard = server.getScoreboard();
		String name = player.getScoreboardName();
		PlayerTeam current = scoreboard.getPlayersTeam(name);
		if (current != null && !current.getName().startsWith("cm_")) return;

		Tag tag = computeTag(getData(player.getUUID()));
		if (tag == null) {
			if (current != null) scoreboard.removePlayerFromTeam(name, current);
			return;
		}

		PlayerTeam team = scoreboard.getPlayerTeam(tag.teamName());
		if (team == null) team = scoreboard.addPlayerTeam(tag.teamName());
		Component prefix = Component.literal("[" + tag.text() + "] ").withStyle(tag.color());
		if (tag.bold()) prefix = ((net.minecraft.network.chat.MutableComponent) prefix).withStyle(ChatFormatting.BOLD);
		team.setPlayerPrefix(prefix);

		if (current != null && current != team) scoreboard.removePlayerFromTeam(name, current);
		if (current != team) scoreboard.addPlayerToTeam(name, team);
	}

	public void applyAll() {
		if (server == null) return;
		for (ServerPlayer p : server.getPlayerList().getPlayers()) applyTag(p);
	}

	// ---------- singleplayer testing helpers ----------

	public void testAdd(ServerPlayer player, Weapon weapon, int amount) {
		PlayerData d = getData(player.getUUID());
		int i = weapon.ordinal();
		int before = Ranks.rankIndex(d.kills[i]);
		d.kills[i] = Math.max(0, d.kills[i] + amount);
		int after = Ranks.rankIndex(d.kills[i]);
		if (after > before) d.reachedAt[i] = System.currentTimeMillis();
		save();
		applyTag(player);
	}

	public void testReset(ServerPlayer player) {
		data.put(player.getUUID(), new PlayerData());
		save();
		applyTag(player);
	}

	// ---------- /mastery output ----------

	public java.util.List<Component> statsLines(UUID id) {
		PlayerData d = getData(id);
		java.util.List<Component> lines = new java.util.ArrayList<>();
		lines.add(Component.literal("Your combat mastery:").withStyle(ChatFormatting.YELLOW));
		for (Weapon w : Weapon.values()) {
			int kills = d.kills[w.ordinal()];
			int rank = Ranks.rankIndex(kills);
			String rankText = rank < 0 ? "no rank yet" : Ranks.NAMES[rank];
			String next = "";
			if (rank < Ranks.GRANDMASTER) {
				next = " (next: " + Ranks.THRESHOLDS[rank + 1] + ")";
			}
			lines.add(Component.literal(w.displayName + ": " + kills + " kills, " + rankText + next)
				.withStyle(ChatFormatting.GRAY));
		}
		return lines;
	}
}
