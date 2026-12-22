package com.luminavk.rt;

import com.luminavk.pipeline.HandLight;
import java.io.IOException;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;

record BlockMaterial(int id, int tile, int top, int emission, HandLight light) {
	static final BlockMaterial EMPTY = new BlockMaterial(0, 0, 0, 0, null);
	private static final Properties IDS = load("materials"), TILES = load("tiles");
	private static final ConcurrentHashMap<BlockState, BlockMaterial> CACHE = new ConcurrentHashMap<>();

	private static Properties load(String name) {
		Properties props = new Properties();
		try (var in = BlockMaterial.class.getResourceAsStream("/assets/luminavk/" + name + ".properties")) {
			props.load(in);
			return props;
		} catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

	static BlockMaterial of(BlockState state) {
		return CACHE.computeIfAbsent(state, key -> {
			var name = BuiltInRegistries.BLOCK.getKey(key.getBlock());
			if (!name.getNamespace().equals("minecraft")) return EMPTY;
			String path = name.getPath();
			int id = Integer.parseInt(IDS.getProperty(path, "0"));
			int side = Integer.parseInt(TILES.getProperty(path, TILES.getProperty(path + "_side", "0")));
			int top = Integer.parseInt(TILES.getProperty(path + "_top", Integer.toString(side)));
			int emission = key.getLightEmission();
			HandLight light = emission == 0 ? null : HandLight.named(path.replace("wall_torch", "torch"));
			if (emission > 0 && light == null) light = new HandLight(1, .56f, .25f, emission * .4f, emission);
			return new BlockMaterial(id, side, top, emission, light);
		});
	}

	static RtAllocator.GpuBuffer upload(int usage) {
		try (var in = BlockMaterial.class.getResourceAsStream("/assets/luminavk/tiles.bin")) {
			byte[] bytes = in.readAllBytes();
			if (bytes.length != TILES.size() * 32768) throw new IOException("Invalid PBR map size");
			var buffer = RtAllocator.createMappedUploadBuffer(null, bytes.length, usage, "LuminaPBR");
			org.lwjgl.system.MemoryUtil.memByteBuffer(buffer.mappedPtr, bytes.length).put(bytes);
			RtAllocator.flush(buffer, 0, bytes.length);
			return buffer;
		} catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}
}
