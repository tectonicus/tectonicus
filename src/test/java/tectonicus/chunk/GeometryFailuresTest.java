/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.chunk;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import tectonicus.Minecraft;
import tectonicus.raw.RawChunk;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeometryFailuresTest {
	private final Logger logger = (Logger) LoggerFactory.getLogger(GeometryFailures.class);
	private final ListAppender<ILoggingEvent> messages = new ListAppender<>();
	private Level previousLevel;
	private int previousHeight;

	@BeforeEach
	void captureLog() {
		previousLevel = logger.getLevel();
		logger.setLevel(Level.INFO);
		messages.start();
		logger.addAppender(messages);
		previousHeight = Minecraft.getChunkHeight();
		Minecraft.setChunkHeight(384);
	}

	@AfterEach
	void releaseLog() {
		logger.detachAppender(messages);
		logger.setLevel(previousLevel);
		Minecraft.setChunkHeight(previousHeight);
	}

	@Test
	void startsEmpty() {
		GeometryFailures failures = new GeometryFailures();
		assertTrue(failures.isEmpty());
		assertEquals(0, failures.getTotal());
		assertEquals("", failures.summary());
		failures.logSummary("Dimension OVERWORLD");
		assertTrue(messages.list.isEmpty());
	}

	@Test
	void countsBlocksEntitiesAndChunksSeparately() {
		GeometryFailures failures = new GeometryFailures();
		RawChunk chunk = chunkAt(2, -3);
		failures.blockFailed("minecraft:chest", chunk, 1, 70, 2, new IllegalStateException("bad"));
		failures.blockFailed("minecraft:chest", chunk, 3, 70, 4, new IllegalStateException("bad"));
		failures.entityFailed("Item Frame", chunk, 5, 80, 6, new NullPointerException());
		failures.entitiesFailed("Painting", new ChunkCoord(2, -3), new IllegalArgumentException());
		failures.chunkFailed(new ChunkCoord(7, 8), new ArrayIndexOutOfBoundsException());

		assertEquals(2, failures.getBlockCount());
		assertEquals(2, failures.getEntityCount());
		assertEquals(1, failures.getChunkCount());
		assertEquals(5, failures.getTotal());
		assertFalse(failures.isEmpty());
	}

	@Test
	void logsEachKindOfFailureOnceWithItsStackTraceAndCountsTheRest() {
		GeometryFailures failures = new GeometryFailures();
		RawChunk chunk = chunkAt(0, 0);
		IllegalStateException first = new IllegalStateException("first");
		failures.blockFailed("minecraft:chest", chunk, 1, 70, 2, first);
		for (int i = 0; i < 50; i++)
			failures.blockFailed("minecraft:chest", chunk, 1, 70, 2, new IllegalStateException("again"));
		// The same block failing in a different way is a different bug, so it is reported too.
		failures.blockFailed("minecraft:chest", chunk, 1, 70, 2, new NullPointerException("other"));
		failures.blockFailed("minecraft:barrel", chunk, 1, 70, 2, new IllegalStateException("barrel"));

		List<ILoggingEvent> warnings = messages.list.stream().filter(e -> e.getLevel() == Level.WARN).toList();
		assertEquals(3, warnings.size(), "one warning per block name and exception type");
		assertTrue(warnings.get(0).getFormattedMessage().contains("minecraft:chest"));
		assertNotNull(warnings.get(0).getThrowableProxy(), "the first failure keeps its stack trace");
		assertEquals("first", warnings.get(0).getThrowableProxy().getMessage());
		assertEquals(53, failures.getBlockCount());
	}

	@Test
	void logsEveryLostChunkButOnlyTheFirstStackTrace() {
		GeometryFailures failures = new GeometryFailures();
		failures.chunkFailed(new ChunkCoord(1, 1), new IllegalStateException("one"));
		failures.chunkFailed(new ChunkCoord(2, 2), new IllegalStateException("two"));
		failures.chunkFailed(new ChunkCoord(3, 3), new IllegalStateException("three"));

		assertEquals(3, messages.list.size());
		assertNotNull(messages.list.get(0).getThrowableProxy());
		assertNull(messages.list.get(1).getThrowableProxy());
		assertTrue(messages.list.get(2).getFormattedMessage().contains("chunk 3, 3"));
	}

	@Test
	void reportsWorldCoordinatesAndRegionFile() {
		RawChunk chunk = chunkAt(-1, 33);
		// Local y 0 is world y -64 in a chunk whose lowest section is at -4.
		assertEquals("-1, -64, 530 (region file r.-1.1.mca)", GeometryFailures.location(chunk, 15, 0, 2));
		assertEquals("-16, 100, 528 (region file r.-1.1.mca)", GeometryFailures.location(chunk, 0, 164, 0));
		assertEquals("chunk -1, 33 (region file r.-1.1.mca)", GeometryFailures.location(new ChunkCoord(-1, 33)));
	}

	@Test
	void summaryListsTheMostFrequentFailuresFirstWithTotals() {
		GeometryFailures failures = new GeometryFailures();
		RawChunk chunk = chunkAt(0, 0);
		failures.entityFailed("Armor Stand", chunk, 1, 1, 1, new IllegalStateException());
		for (int i = 0; i < 3; i++)
			failures.blockFailed("minecraft:chest", chunk, 2, 2, 2, new NullPointerException());
		failures.chunkFailed(new ChunkCoord(4, 5), new IllegalStateException());

		String[] lines = failures.summary().split("\\R");
		assertEquals("Could not draw 3 blocks, 1 entity, 1 whole chunk; they are missing from this render:", lines[0]);
		assertTrue(lines[1].startsWith("  block minecraft:chest: 3 (NullPointerException), first at 2, "), lines[1]);
		assertEquals(4, lines.length);

		failures.logSummary("Dimension OVERWORLD");
		ILoggingEvent last = messages.list.getLast();
		assertEquals(Level.WARN, last.getLevel());
		assertTrue(last.getFormattedMessage().startsWith("Dimension OVERWORLD: Could not draw 3 blocks"));
	}

	@Test
	void summaryIsCappedButStillCountsEverything() {
		GeometryFailures failures = new GeometryFailures();
		RawChunk chunk = chunkAt(0, 0);
		int kinds = GeometryFailures.SUMMARY_LIMIT + 5;
		for (int i = 0; i < kinds; i++)
			failures.blockFailed("minecraft:block_" + i, chunk, 0, 0, 0, new IllegalStateException());

		String[] lines = failures.summary().split("\\R");
		assertEquals(GeometryFailures.SUMMARY_LIMIT + 2, lines.length);
		assertEquals("  ...and 5 more kinds of failure", lines[lines.length - 1]);
		assertTrue(lines[0].startsWith("Could not draw " + kinds + " blocks"));
	}

	@Test
	void remembersWhichChunksAreDrawnWithSomethingMissing()
	{
		GeometryFailures failures = new GeometryFailures();
		RawChunk withBadBlock = chunkAt(1, 1);
		ChunkCoord withBadEntities = new ChunkCoord(5, 5);
		ChunkCoord leftOut = new ChunkCoord(-3, 7);
		ChunkCoord fine = new ChunkCoord(9, 9);

		assertFalse(failures.anyIncomplete(List.of(withBadBlock.getChunkCoord(), fine)));

		failures.blockFailed("minecraft:chest", withBadBlock, 1, 2, 3, new IllegalStateException());
		failures.entitiesFailed("painting", withBadEntities, new IllegalStateException());
		failures.chunkFailed(leftOut, new IllegalStateException());

		assertTrue(failures.anyIncomplete(List.of(fine, new ChunkCoord(1, 1))));
		assertTrue(failures.anyIncomplete(List.of(new ChunkCoord(5, 5))));
		assertTrue(failures.anyIncomplete(List.of(new ChunkCoord(-3, 7))));
		assertFalse(failures.anyIncomplete(List.of(fine, new ChunkCoord(1, 2))));
	}

	@Test
	void countsCorrectlyFromManyThreads() throws Exception {
		GeometryFailures failures = new GeometryFailures();
		RawChunk chunk = chunkAt(0, 0);
		logger.setLevel(Level.ERROR);
		ExecutorService executor = Executors.newFixedThreadPool(8);
		try {
			List<Future<?>> tasks = new ArrayList<>();
			for (int t = 0; t < 8; t++) {
				tasks.add(executor.submit(() -> {
					for (int i = 0; i < 1000; i++)
						failures.blockFailed("minecraft:chest", chunk, 0, 0, 0, new IllegalStateException());
				}));
			}
			for (Future<?> task : tasks)
				task.get(30, TimeUnit.SECONDS);
		} finally {
			executor.shutdownNow();
		}
		assertEquals(8000, failures.getBlockCount());
		assertTrue(failures.summary().contains("minecraft:chest: 8,000"));
	}

	private static RawChunk chunkAt(int x, int z) {
		return TestChunks.load(new ChunkCoord(x, z));
	}
}
