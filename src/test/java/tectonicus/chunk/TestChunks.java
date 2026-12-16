/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.chunk;

import org.tectonicus.jnbt.ByteTag;
import org.tectonicus.jnbt.CompoundTag;
import org.tectonicus.jnbt.IntArrayTag;
import org.tectonicus.jnbt.IntTag;
import org.tectonicus.jnbt.ListTag;
import org.tectonicus.jnbt.NBTCompression;
import org.tectonicus.jnbt.NBTOutputStream;
import org.tectonicus.jnbt.StringTag;
import org.tectonicus.jnbt.Tag;
import tectonicus.Version;
import tectonicus.raw.RawChunk;
import tectonicus.world.WorldInfo;
import tectonicus.world.filter.NullBlockFilter;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;

/** Builds small modern (1.18+) chunks with no blocks for tests, optionally holding entities. */
public final class TestChunks {
	private TestChunks() {}

	/** An empty chunk at the given coordinate whose lowest section is at y -64. Needs a chunk height of 384. */
	public static RawChunk load(ChunkCoord coord, CompoundTag... entities) {
		try {
			ChunkData blocks = data(Map.of("sections", new ListTag("sections", CompoundTag.class, List.of()),
					"block_entities", new ListTag("block_entities", CompoundTag.class, List.of()),
					"xPos", new IntTag("xPos", (int) coord.x), "zPos", new IntTag("zPos", (int) coord.z),
					"yPos", new IntTag("yPos", -4)));
			ChunkData entityData = data(Map.of("Entities", new ListTag("Entities", CompoundTag.class, List.of(entities))));
			Chunk chunk = new Chunk(coord, null);
			chunk.loadRaw(blocks, entityData, new NullBlockFilter(), null, new WorldInfo(Version.VERSION_26_3, false));
			return chunk.getRawChunk();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** A painting facing south at the given world block position. */
	public static CompoundTag painting(int x, int y, int z, String motive) {
		return new CompoundTag("", Map.of("id", new StringTag("id", "minecraft:painting"),
				"Direction", new ByteTag("Direction", (byte) 0), "Facing", new ByteTag("Facing", (byte) 3),
				"block_pos", new IntArrayTag("block_pos", new int[] {x, y, z}),
				"variant", new StringTag("variant", motive)));
	}

	private static ChunkData data(Map<String, Tag> tags) throws IOException {
		var bytes = new ByteArrayOutputStream();
		try (NBTOutputStream out = new NBTOutputStream(bytes)) {
			out.writeTag(new CompoundTag("", tags));
		}
		return new ChunkData(bytes.toByteArray(), NBTCompression.GZIP);
	}
}
