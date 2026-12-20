package com.combatmastery;

import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class CombatMastery implements ModInitializer {
	public static final String MOD_ID = "combatmastery";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	private final MasteryManager manager = new MasteryManager();

	@Override
	public void onInitialize() {
		ServerLifecycleEvents.SERVER_STARTED.register(server -> {
			manager.server = server;
			manager.load();
			manager.applyAll();
		});
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> manager.save());

		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> manager.applyTag(handler.getPlayer()));

		ServerLivingEntityEvents.AFTER_DAMAGE.register(
			(entity, source, baseDamageTaken, damageTaken, blocked) -> manager.onDamage(entity, source));
		ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> manager.onDeath(entity, source));

		// A player who hits a TNT minecart, or lights it with flint and steel / a fire charge, "owns" its explosion.
		AttackEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
			if (player instanceof ServerPlayer sp) manager.markMinecartOwner(entity, sp);
			return InteractionResult.PASS;
		});
		UseEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
			if (player instanceof ServerPlayer sp) {
				var held = player.getItemInHand(hand);
				if (held.is(Items.FLINT_AND_STEEL) || held.is(Items.FIRE_CHARGE)) {
					manager.markMinecartOwner(entity, sp);
				}
			}
			return InteractionResult.PASS;
		});

		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
			dispatcher.register(Commands.literal("mastery")
				.executes(ctx -> {
					ServerPlayer player = ctx.getSource().getPlayerOrException();
					for (var line : manager.statsLines(player.getUUID())) {
						player.sendSystemMessage(line);
					}
					return 1;
				})
				// Testing commands: only work in singleplayer, never on a real server.
				.then(Commands.literal("add")
					.then(Commands.argument("weapon", StringArgumentType.word())
						.then(Commands.argument("amount", IntegerArgumentType.integer(-1000, 1000))
							.executes(ctx -> {
								ServerPlayer player = ctx.getSource().getPlayerOrException();
								if (!isSingleplayerGame()) {
									player.sendSystemMessage(Component.literal("Test commands only work in singleplayer."));
									return 0;
								}
								Weapon weapon = parseWeapon(StringArgumentType.getString(ctx, "weapon"));
								if (weapon == null) {
									player.sendSystemMessage(Component.literal("Weapon must be: sword, axe, mace, spear or tnt"));
									return 0;
								}
								manager.testAdd(player, weapon, IntegerArgumentType.getInteger(ctx, "amount"));
								for (var line : manager.statsLines(player.getUUID())) {
									player.sendSystemMessage(line);
								}
								return 1;
							}))))
				.then(Commands.literal("reset")
					.executes(ctx -> {
						ServerPlayer player = ctx.getSource().getPlayerOrException();
						if (!isSingleplayerGame()) {
							player.sendSystemMessage(Component.literal("Test commands only work in singleplayer."));
							return 0;
						}
						manager.testReset(player);
						player.sendSystemMessage(Component.literal("Your mastery progress was reset."));
						return 1;
					}))));
	}

	/** True only when running inside the Minecraft client (singleplayer/LAN host). Always false on a dedicated server. */
	private static boolean isSingleplayerGame() {
		return FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT;
	}

	private static Weapon parseWeapon(String text) {
		String t = text.toLowerCase();
		if (t.equals("tnt") || t.equals("tnt_minecart")) return Weapon.TNT_MINECART;
		for (Weapon w : Weapon.values()) {
			if (w.name().toLowerCase().equals(t)) return w;
		}
		return null;
	}
}
