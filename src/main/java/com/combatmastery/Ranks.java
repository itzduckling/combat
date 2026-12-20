package com.combatmastery;

import net.minecraft.ChatFormatting;

public final class Ranks {
	private Ranks() {}

	/** Kills needed for each rank, in order. */
	public static final int[] THRESHOLDS = {5, 10, 20, 40, 80, 160};
	public static final String[] NAMES = {"Rookie", "Apprentice", "Specialist", "Ace", "Master", "Grandmaster"};
	public static final ChatFormatting[] COLORS = {
		ChatFormatting.GRAY, ChatFormatting.WHITE, ChatFormatting.GREEN,
		ChatFormatting.AQUA, ChatFormatting.GOLD, ChatFormatting.RED
	};
	public static final int GRANDMASTER = 5;

	/** Returns -1 for no rank yet, otherwise the index of the highest rank reached. */
	public static int rankIndex(int kills) {
		int rank = -1;
		for (int i = 0; i < THRESHOLDS.length; i++) {
			if (kills >= THRESHOLDS[i]) rank = i;
		}
		return rank;
	}
}
