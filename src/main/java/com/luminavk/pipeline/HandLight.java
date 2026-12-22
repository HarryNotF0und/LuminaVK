package com.luminavk.pipeline;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;

// Colors, intensity and range from LuminaRT item.properties and lights.glsl.
public record HandLight(float red, float green, float blue, float power, float radius) {
	static final HandLight OFF = new HandLight(0, 0, 0, 0, 1);

	public static HandLight of(ItemStack stack) {
		if (stack.isEmpty()) return OFF;
		var id = BuiltInRegistries.ITEM.getKey(stack.getItem());
		if (id.getNamespace().equals("minecraft")) {
			HandLight light = named(id.getPath());
			if (light != null) return light;
		}
		return fallback(stack);
	}

	public static HandLight named(String path) {
		return switch (path) {
			case "torch" -> new HandLight(1.00f, 0.55f, 0.22f, 6.0f, 14.0f);
			case "soul_torch", "soul_lantern", "soul_campfire" -> new HandLight(0.25f, 0.78f, 1.00f, 4.0f, 11.0f);
			case "lantern" -> new HandLight(1.00f, 0.60f, 0.28f, 6.5f, 15.0f);
			case "glowstone", "glowstone_dust" -> new HandLight(1.00f, 0.78f, 0.45f, 7.0f, 15.0f);
			case "sea_lantern", "prismarine_crystals" -> new HandLight(0.70f, 0.88f, 1.00f, 7.0f, 15.0f);
			case "shroomlight" -> new HandLight(1.00f, 0.55f, 0.28f, 6.5f, 15.0f);
			case "lava_bucket" -> new HandLight(1.00f, 0.36f, 0.08f, 9.0f, 15.0f);
			case "campfire", "fire_charge" -> new HandLight(1.00f, 0.50f, 0.16f, 6.5f, 15.0f);
			case "redstone_torch" -> new HandLight(1.00f, 0.10f, 0.04f, 2.5f, 7.0f);
			case "redstone_lamp" -> new HandLight(1.00f, 0.62f, 0.32f, 6.5f, 15.0f);
			case "jack_o_lantern" -> new HandLight(1.00f, 0.58f, 0.20f, 6.5f, 15.0f);
			case "end_rod" -> new HandLight(0.92f, 0.86f, 1.00f, 5.5f, 14.0f);
			case "beacon", "nether_star" -> new HandLight(0.70f, 0.92f, 1.00f, 8.0f, 15.0f);
			case "glow_lichen", "glow_ink_sac" -> new HandLight(0.45f, 0.95f, 0.75f, 1.2f, 7.0f);
			case "amethyst_cluster", "amethyst_shard" -> new HandLight(0.72f, 0.45f, 1.00f, 1.0f, 5.0f);
			case "magma_block", "magma_cream" -> new HandLight(1.00f, 0.30f, 0.06f, 2.0f, 6.0f);
			case "crying_obsidian" -> new HandLight(0.55f, 0.18f, 1.00f, 3.0f, 10.0f);
			case "ochre_froglight" -> new HandLight(1.00f, 0.85f, 0.55f, 7.0f, 15.0f);
			case "verdant_froglight" -> new HandLight(0.65f, 1.00f, 0.70f, 7.0f, 15.0f);
			case "pearlescent_froglight" -> new HandLight(1.00f, 0.75f, 0.95f, 7.0f, 15.0f);
			case "glow_berries" -> new HandLight(1.00f, 0.70f, 0.30f, 4.0f, 14.0f);
			case "copper_bulb", "exposed_copper_bulb", "weathered_copper_bulb", "oxidized_copper_bulb" -> new HandLight(1.00f, 0.75f, 0.45f, 6.5f, 15.0f);
			case "sea_pickle" -> new HandLight(0.55f, 0.95f, 0.65f, 1.5f, 6.0f);
			case "copper_torch", "copper_lantern", "exposed_copper_lantern", "weathered_copper_lantern", "oxidized_copper_lantern", "waxed_copper_lantern", "waxed_exposed_copper_lantern", "waxed_weathered_copper_lantern", "waxed_oxidized_copper_lantern" -> new HandLight(0.35f, 1.00f, 0.58f, 6.2f, 14.0f);
			case "open_eyeblossom" -> new HandLight(1.00f, 0.52f, 0.12f, 1.6f, 6.0f);
			case "firefly_bush" -> new HandLight(0.88f, 1.00f, 0.32f, 1.4f, 6.0f);
			case "creaking_heart" -> new HandLight(1.00f, 0.44f, 0.10f, 3.2f, 9.0f);
			case "ice_crystal" -> new HandLight(0.45f, 0.88f, 1.00f, 1.5f, 7.0f);
			case "blaze_rod", "blaze_powder" -> new HandLight(1.00f, 0.55f, 0.15f, 5.0f, 12.0f);
			case "end_crystal" -> new HandLight(1.00f, 0.60f, 0.95f, 4.0f, 12.0f);
			default -> null;
		};
	}

	private static HandLight fallback(ItemStack stack) {
		if (stack.getItem() instanceof BlockItem block) {
			int level = block.getBlock().defaultBlockState().getLightEmission();
			if (level > 0) return new HandLight(1, .55f, .22f, level * .42f, level);
		}
		return OFF;
	}
}
