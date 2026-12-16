/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.blockTypes;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tectonicus.BlockContext;
import tectonicus.Minecraft;
import tectonicus.chunk.ChunkCoord;
import tectonicus.chunk.TestChunks;
import tectonicus.rasteriser.Mesh;
import tectonicus.rasteriser.Rasteriser;
import tectonicus.rasteriser.Texture;
import tectonicus.raw.PaintingEntity;
import tectonicus.raw.RawChunk;
import tectonicus.renderer.Geometry;
import tectonicus.texture.SubTexture;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One entity that fails to draw is left out, and the others in its chunk are still drawn. */
class EntityGeometryFailureTest {
	private record Failure(String name, int x, int y, int z, RuntimeException exception) {}

	private int previousHeight;
	private final AtomicInteger vertices = new AtomicInteger();
	private Geometry geometry;
	private Painting painting;

	@BeforeEach
	void setUp() {
		previousHeight = Minecraft.getChunkHeight();
		Minecraft.setChunkHeight(384);
		Mesh mesh = (Mesh) Proxy.newProxyInstance(Mesh.class.getClassLoader(), new Class<?>[]{Mesh.class},
				(proxy, method, args) -> {
					if (method.getName().equals("addVertex"))
						vertices.incrementAndGet();
					return null;
				});
		Rasteriser rasteriser = (Rasteriser) Proxy.newProxyInstance(Rasteriser.class.getClassLoader(),
				new Class<?>[]{Rasteriser.class}, (proxy, method, args) -> {
					if (!method.getName().equals("createMesh"))
						throw new AssertionError("Unexpected rasteriser call: " + method.getName());
					return mesh;
				});
		geometry = new Geometry(rasteriser);
		Texture texture = new Texture() {
			public int getWidth() { return 256; }
			public int getHeight() { return 256; }
		};
		painting = new Painting("Painting", new SubTexture(texture, 0, 0, 1, 1));
	}

	@AfterEach
	void restoreHeight() {
		Minecraft.setChunkHeight(previousHeight);
	}

	@Test
	void badPaintingIsReportedAndTheRestOfTheChunkIsDrawn() {
		RawChunk chunk = TestChunks.load(new ChunkCoord(0, 0),
				TestChunks.painting(2, 64, 5, "minecraft:kebab"), TestChunks.painting(6, 64, 5, "minecraft:kebab"));
		PaintingEntity bad = chunk.getPaintings().get(0);
		IllegalStateException cause = new IllegalStateException("odd light data");
		List<Failure> failures = new ArrayList<>();
		BlockContext world = context(bad.getLocalX(), cause, failures, true);

		painting.addEdgeGeometry(0, 0, 0, world, null, chunk, geometry);

		assertEquals(1, failures.size());
		Failure failure = failures.get(0);
		assertEquals("Painting", failure.name());
		assertEquals(bad.getLocalX(), failure.x());
		assertEquals(bad.getLocalY(), failure.y());
		assertEquals(bad.getLocalZ(), failure.z());
		assertSame(cause, failure.exception());
		assertTrue(vertices.get() > 0, "the good painting must still be drawn");

		// The good painting is drawn exactly as it would be on its own.
		int withBad = vertices.getAndSet(0);
		RawChunk goodOnly = TestChunks.load(new ChunkCoord(0, 0), TestChunks.painting(6, 64, 5, "minecraft:kebab"));
		painting.addEdgeGeometry(0, 0, 0, context(-1, cause, failures, true), null, goodOnly, geometry);
		assertEquals(vertices.get(), withBad);
		assertEquals(1, failures.size());
	}

	@Test
	void contextsThatDoNotRecordFailuresStillThrow() {
		// Item icons and other drawing outside a world keep failing loudly.
		RawChunk chunk = TestChunks.load(new ChunkCoord(0, 0), TestChunks.painting(2, 64, 5, "minecraft:kebab"));
		IllegalStateException cause = new IllegalStateException("odd light data");
		BlockContext context = context(chunk.getPaintings().get(0).getLocalX(), cause, new ArrayList<>(), false);

		assertSame(cause, assertThrows(IllegalStateException.class,
				() -> painting.addEdgeGeometry(0, 0, 0, context, null, chunk, geometry)));
	}

	@Test
	void errorsAreNotCaught() {
		RawChunk chunk = TestChunks.load(new ChunkCoord(0, 0), TestChunks.painting(2, 64, 5, "minecraft:kebab"));
		List<Failure> failures = new ArrayList<>();
		BlockContext world = (BlockContext) Proxy.newProxyInstance(BlockContext.class.getClassLoader(),
				new Class<?>[]{BlockContext.class}, (proxy, method, args) -> switch (method.getName()) {
					case "getLight" -> throw new OutOfMemoryError("simulated");
					case "getNightLightAdjustment" -> 0f;
					case "entityGeometryFailed" -> failures.add(null);
					default -> InvocationHandler.invokeDefault(proxy, method, args);
				});

		assertThrows(OutOfMemoryError.class, () -> painting.addEdgeGeometry(0, 0, 0, world, null, chunk, geometry));
		assertTrue(failures.isEmpty());
	}

	/** A world whose light lookups fail at the given local x, and which records failures if {@code records}. */
	private static BlockContext context(int badX, RuntimeException cause, List<Failure> failures, boolean records) {
		return (BlockContext) Proxy.newProxyInstance(BlockContext.class.getClassLoader(),
				new Class<?>[]{BlockContext.class}, (proxy, method, args) -> switch (method.getName()) {
					case "getLight" -> {
						if ((int) args[1] == badX)
							throw cause;
						yield 0.5f;
					}
					case "getNightLightAdjustment" -> 0f;
					case "entityGeometryFailed" -> {
						if (!records)
							yield InvocationHandler.invokeDefault(proxy, method, args);
						failures.add(new Failure((String) args[0], (int) args[2], (int) args[3], (int) args[4], (RuntimeException) args[5]));
						yield null;
					}
					default -> InvocationHandler.invokeDefault(proxy, method, args);
				});
	}
}
