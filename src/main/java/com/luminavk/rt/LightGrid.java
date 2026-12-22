package com.luminavk.rt;

import com.luminavk.pipeline.HandLight;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.LivingEntity;
import java.nio.ByteBuffer;
import java.util.Arrays;
import net.minecraft.world.phys.Vec3;

/** Eight-block cells around the camera, four strongest local lights per cell. */
final class LightGrid {
	static final int OFFSET = TlasManager.MAX_INSTANCES * Long.BYTES;
	static final int BYTES = OFFSET + 16 + 512 * 4 * 32;
	private final float[] weights = new float[512 * 4];

	void begin() {
		Arrays.fill(weights, 0);
	}

	void add(ByteBuffer table, Vec3 camera, ChunkGeometryCollector.Lamp lamp) {
		add(table, camera, lamp.x() + .5, lamp.y() + .68, lamp.z() + .5, lamp.light());
	}

	void addEntities(ByteBuffer table, Vec3 camera) {
		var client = Minecraft.getInstance();
		if (client.level == null) return;
		for (var e : client.level.entitiesForRendering()) {
			if (e.position().distanceToSqr(camera) > 48 * 48) continue;
			HandLight light = null;
			if (e.isOnFire()) light = HandLight.named("fire_charge");
			else if (e instanceof ItemEntity item) light = HandLight.of(item.getItem());
			else if (e instanceof LivingEntity mob && (mob != client.player || !client.options.getCameraType().isFirstPerson())) {
				var main = HandLight.of(mob.getMainHandItem());
				var off = HandLight.of(mob.getOffhandItem());
				light = main.power() >= off.power() ? main : off;
			}
			if (light != null && light.power() > 0)
				add(table, camera, e.getX(), e.getY(.6), e.getZ(), light);
		}
	}

	private void add(ByteBuffer table, Vec3 camera, double wx, double wy, double wz, HandLight l) {
		float x = (float)(wx - camera.x);
		float y = (float)(wy - camera.y);
		float z = (float)(wz - camera.z);
		int cx = (int)Math.floor(x / 8) + 4, cy = (int)Math.floor(y / 8) + 4, cz = (int)Math.floor(z / 8) + 4;
		for (int k = Math.max(0, cz - 2); k <= Math.min(7, cz + 2); k++)
		for (int j = Math.max(0, cy - 2); j <= Math.min(7, cy + 2); j++)
		for (int i = Math.max(0, cx - 2); i <= Math.min(7, cx + 2); i++) {
			float dx = i * 8 - 28 - x, dy = j * 8 - 28 - y, dz = k * 8 - 28 - z;
			float d2 = dx * dx + dy * dy + dz * dz;
			if (d2 > (l.radius() + 7) * (l.radius() + 7)) continue;
			int first = (i + 8 * j + 64 * k) * 4, slot = first;
			for (int n = first + 1; n < first + 4; n++) if (weights[n] < weights[slot]) slot = n;
			float score = l.power() / (1 + d2);
			if (score <= weights[slot]) continue;
			weights[slot] = score;
			table.position(OFFSET + 16 + slot * 32);
			table.putFloat(x).putFloat(y).putFloat(z).putFloat(l.radius());
			table.putFloat(l.red()).putFloat(l.green()).putFloat(l.blue()).putFloat(l.power() / 6);
		}
	}

	void finish(ByteBuffer table, long tiles) {
		table.putLong(OFFSET, tiles);
		for (int i = 0; i < weights.length; i++)
			if (weights[i] == 0) table.putFloat(OFFSET + 16 + i * 32 + 12, 0);
	}
}
