package com.combatmastery;

public enum Weapon {
	SWORD("Sword", "sw"),
	AXE("Axe", "ax"),
	MACE("Mace", "mc"),
	SPEAR("Spear", "sp"),
	TNT_MINECART("TNT Minecart", "tn");

	public final String displayName;
	public final String code;

	Weapon(String displayName, String code) {
		this.displayName = displayName;
		this.code = code;
	}

	/** Works out the weapon type from an item's id path, e.g. "iron_sword" -> SWORD. Null if it isn't one. */
	public static Weapon fromItemPath(String path) {
		if (path.endsWith("_sword")) return SWORD;
		if (path.endsWith("_axe")) return AXE;
		if (path.equals("mace")) return MACE;
		if (path.endsWith("_spear")) return SPEAR;
		return null;
	}
}
