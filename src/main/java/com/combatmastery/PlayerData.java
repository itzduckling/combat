package com.combatmastery;

/** One player's saved progress. Indexed by Weapon.ordinal(). */
public class PlayerData {
	public int[] kills = new int[Weapon.values().length];
	/** Epoch millis when the player reached their current rank with each weapon. */
	public long[] reachedAt = new long[Weapon.values().length];
}
