/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.chunk;

import lombok.extern.slf4j.Slf4j;
import tectonicus.RegionCoord;
import tectonicus.raw.RawChunk;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Records the blocks, entities and chunks whose geometry could not be built, so that one bad block or entity
 * leaves only itself out of the map instead of ending the render.
 * <p>
 * Each distinct failure, meaning the same block or entity name failing with the same exception type, is logged
 * once with its location and stack trace. Repeats are logged at debug level and counted, and {@link #summary()}
 * lists them so that a block type that fails everywhere is still plain to see. Only {@link RuntimeException}s
 * are recorded: errors such as running out of memory are never caught and still stop the render.
 * <p>
 * Safe to use from several geometry-building threads at once.
 */
@Slf4j
public class GeometryFailures
{
	/** Failure kinds listed in the summary before the rest are counted as "more". */
	static final int SUMMARY_LIMIT = 10;

	/**
	 * Failed blocks and entity passes after which a chunk is given up on and left out whole. A chunk where
	 * nearly everything fails would otherwise try, and fail, every one of its blocks.
	 */
	public static final int MAX_FAILURES_PER_CHUNK = 64;

	/** Thrown to leave out a chunk in which too many blocks or entities failed to draw. */
	public static class TooManyFailuresException extends RuntimeException
	{
		public TooManyFailuresException(int failures, RuntimeException last)
		{
			super(String.format(Locale.ROOT, "Gave up on this chunk after %d blocks or entities in it failed to draw", failures), last);
		}
	}

	// Chunks drawn with at least one block or entity left out, or left out whole.
	private final Set<ChunkCoord> incompleteChunks = ConcurrentHashMap.newKeySet();

	public enum Kind
	{
		BLOCK("block"),
		ENTITY("entity"),
		CHUNK("chunk");

		private final String label;

		Kind(String label) { this.label = label; }
	}

	private record Key(Kind kind, String name, String exception) {}

	private static final class Tally
	{
		private final LongAdder count = new LongAdder();
		private final String firstLocation;

		private Tally(String firstLocation) { this.firstLocation = firstLocation; }
	}

	private final ConcurrentHashMap<Key, Tally> tallies = new ConcurrentHashMap<>();
	private final LongAdder blocks = new LongAdder();
	private final LongAdder entities = new LongAdder();
	private final LongAdder chunks = new LongAdder();

	/**
	 * Records a block whose geometry failed. The block is left out of the map.
	 *
	 * @param x the block's x within the chunk
	 * @param y the block's index in the chunk's height, as used by {@link RawChunk}
	 * @param z the block's z within the chunk
	 */
	public void blockFailed(String blockName, RawChunk rawChunk, int x, int y, int z, RuntimeException e)
	{
		blocks.increment();
		markIncomplete(rawChunk.getChunkCoord());
		record(Kind.BLOCK, blockName, location(rawChunk, x, y, z), e);
	}

	/**
	 * Records an entity, such as a painting, item frame or armor stand, whose geometry failed. The entity is
	 * left out of the map.
	 *
	 * @param x the entity's block x within the chunk
	 * @param y the entity's block index in the chunk's height, as used by {@link RawChunk}
	 * @param z the entity's block z within the chunk
	 */
	public void entityFailed(String entityName, RawChunk rawChunk, int x, int y, int z, RuntimeException e)
	{
		entities.increment();
		markIncomplete(rawChunk.getChunkCoord());
		record(Kind.ENTITY, entityName, location(rawChunk, x, y, z), e);
	}

	/** Records a pass over every entity of one kind in a chunk that failed outside any single entity. */
	public void entitiesFailed(String entityName, ChunkCoord coord, RuntimeException e)
	{
		entities.increment();
		markIncomplete(coord);
		record(Kind.ENTITY, entityName, location(coord), e);
	}

	/** Records a chunk whose geometry could not be built at all. The whole chunk is left out of the map. */
	public void chunkFailed(ChunkCoord coord, RuntimeException e)
	{
		chunks.increment();
		markIncomplete(coord);
		record(Kind.CHUNK, "chunk", location(coord), e);
	}

	private void markIncomplete(ChunkCoord coord)
	{
		if (coord != null)
			incompleteChunks.add(new ChunkCoord(coord));
	}

	/**
	 * Whether any of these chunks is drawn with something missing. An image that shows one should not be
	 * cached as up to date: the world data is unchanged, so a later run would otherwise never redraw it.
	 */
	public boolean anyIncomplete(Collection<ChunkCoord> coords)
	{
		if (incompleteChunks.isEmpty())
			return false;
		for (ChunkCoord coord : coords)
			if (incompleteChunks.contains(coord))
				return true;
		return false;
	}

	private void record(Kind kind, String name, String location, RuntimeException e)
	{
		Key key = new Key(kind, name == null ? "unknown" : name, e.getClass().getName());
		Tally tally = tallies.get(key);
		boolean first = false;
		if (tally == null) {
			Tally created = new Tally(location);
			tally = tallies.putIfAbsent(key, created);
			if (tally == null) {
				tally = created;
				first = true;
			}
		}
		tally.count.increment();

		if (first) {
			log.warn("Could not draw {} {} at {}; it is left out of this render. Further {} failures like this are counted in the summary at the end.",
					kind.label, key.name(), location, key.name(), e);
		} else if (kind == Kind.CHUNK) {
			// Losing a whole chunk is worth a line each time, without repeating the stack trace.
			log.warn("Could not draw chunk at {} ({}); it is left out of this render", location, e.toString());
		} else if (log.isDebugEnabled()) {
			log.debug("Could not draw {} {} at {}: {}", kind.label, key.name(), location, e.toString());
		}
	}

	public long getBlockCount() { return blocks.sum(); }

	public long getEntityCount() { return entities.sum(); }

	public long getChunkCount() { return chunks.sum(); }

	public long getTotal() { return getBlockCount() + getEntityCount() + getChunkCount(); }

	public boolean isEmpty() { return getTotal() == 0; }

	/**
	 * Describes every recorded failure, most frequent first, or returns an empty string when there were none.
	 * The first line gives the totals; each further line one kind of failure with its count and first location.
	 */
	public String summary()
	{
		if (isEmpty())
			return "";

		List<String> parts = new ArrayList<>();
		if (getBlockCount() > 0)
			parts.add(count(getBlockCount(), "block"));
		if (getEntityCount() > 0)
			parts.add(count(getEntityCount(), "entity", "entities"));
		if (getChunkCount() > 0)
			parts.add(count(getChunkCount(), "whole chunk"));

		StringBuilder summary = new StringBuilder("Could not draw ")
				.append(String.join(", ", parts))
				.append("; they are missing from this render:");

		List<Map.Entry<Key, Tally>> sorted = new ArrayList<>(tallies.entrySet());
		sorted.sort(Comparator.<Map.Entry<Key, Tally>>comparingLong(entry -> entry.getValue().count.sum()).reversed()
				.thenComparing(entry -> entry.getKey().name()));
		int shown = 0;
		for (Map.Entry<Key, Tally> entry : sorted) {
			if (shown == SUMMARY_LIMIT) {
				summary.append(String.format(Locale.ROOT, "%n  ...and %d more kinds of failure", sorted.size() - SUMMARY_LIMIT));
				break;
			}
			Key key = entry.getKey();
			summary.append(String.format(Locale.ROOT, "%n  %s %s: %,d (%s), first at %s",
					key.kind().label, key.name(), entry.getValue().count.sum(), simpleName(key.exception()), entry.getValue().firstLocation));
			shown++;
		}
		return summary.toString();
	}

	/** Logs {@link #summary()} as a warning, prefixed with the given label, if anything failed. */
	public void logSummary(String label)
	{
		if (!isEmpty())
			log.warn("{}: {}", label, summary());
	}

	private static String count(long n, String singular)
	{
		return count(n, singular, singular + "s");
	}

	private static String count(long n, String singular, String plural)
	{
		return String.format(Locale.ROOT, "%,d %s", n, n == 1 ? singular : plural);
	}

	private static String simpleName(String className)
	{
		return className.substring(className.lastIndexOf('.') + 1);
	}

	static String location(RawChunk rawChunk, int x, int y, int z)
	{
		ChunkCoord coord = rawChunk.getChunkCoord();
		long worldX = coord.x * RawChunk.WIDTH + x;
		long worldZ = coord.z * RawChunk.DEPTH + z;
		return String.format(Locale.ROOT, "%d, %d, %d (region file %s)", worldX, rawChunk.getWorldY(y), worldZ,
				RegionCoord.getFilenameFromChunkCoord(coord));
	}

	static String location(ChunkCoord coord)
	{
		return String.format(Locale.ROOT, "chunk %d, %d (region file %s)", coord.x, coord.z,
				RegionCoord.getFilenameFromChunkCoord(coord));
	}
}
