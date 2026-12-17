/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.blockTypes;

import org.joml.Vector3f;
import org.joml.Vector4f;

import tectonicus.BlockContext;
import tectonicus.BlockType;
import tectonicus.BlockTypeRegistry;
import tectonicus.configuration.LightFace;
import tectonicus.rasteriser.Mesh;
import tectonicus.rasteriser.MeshUtil;
import tectonicus.raw.RawChunk;
import tectonicus.raw.ItemFrameEntity;
import tectonicus.renderer.Geometry;
import tectonicus.texture.SubTexture;

import static tectonicus.Version.VERSION_4;

public class ItemFrameNew implements BlockType
{
	private final String name;
	private final SubTexture background, glowBackground, border, map;
	private final ItemFrameItems items = new ItemFrameItems();

	public ItemFrameNew(String name, SubTexture background, SubTexture glowBackground, SubTexture border, SubTexture map)
	{
		this.name = name;

		final float texel;
		if (background.texturePackVersion == VERSION_4)
			texel = 1.0f / 16.0f / 16.0f;
		else
			texel = 1.0f / 16.0f;

		this.background = new SubTexture(background.texture, background.u0+texel*2, background.v0+texel*2, background.u1-texel*2, background.v1-texel*2);
		this.glowBackground = new SubTexture(glowBackground.texture, glowBackground.u0+texel*2, glowBackground.v0+texel*2, glowBackground.u1-texel*2, glowBackground.v1-texel*2);
		this.border = border;
		this.map = map;
	}

	@Override
	public String getName()
	{
		return name;
	}

	@Override
	public boolean isSolid()
	{
		return false;
	}

	@Override
	public boolean isWater()
	{
		return false;
	}

	@Override
	public void addInteriorGeometry(int x, int y, int z, BlockContext world, BlockTypeRegistry registry, RawChunk rawChunk, Geometry geometry)
	{
		addEdgeGeometry(x, y, z, world, registry, rawChunk, geometry);
	}

	@Override
	public void addEdgeGeometry(int x, int y, int z, BlockContext world, BlockTypeRegistry registry, RawChunk rawChunk, Geometry geometry)
	{
		Mesh frameMesh = geometry.getMesh(border.texture, Geometry.MeshType.Solid);
		Mesh backgroundMesh;

		final float texel = 1.0f/16.0f;

		for (ItemFrameEntity entity : rawChunk.getItemFrames())
		{
			try {
				items.add(entity, world, registry, rawChunk, geometry);
				// Invisible frames only show their item or map.
				Mesh mesh = entity.isInvisible() ? DiscardingMesh.INSTANCE : frameMesh;
				if (entity.isInvisible()) {
					backgroundMesh = DiscardingMesh.INSTANCE;
				} else if (entity.isGlow()) {
					backgroundMesh = geometry.getMesh(glowBackground.texture, Geometry.MeshType.Solid);
				} else {
					backgroundMesh = geometry.getMesh(background.texture, Geometry.MeshType.Solid);
				}

				x = entity.getLocalX();
				y = entity.getLocalY();
				z = entity.getLocalZ();
				final int direction = entity.getDirection();

				if (direction == 0) { // Facing down
					final float topLight = world.getLight(rawChunk.getChunkCoord(), x, y, z, LightFace.Top);
					final float northSouthLight = world.getLight(rawChunk.getChunkCoord(), x, y, z, LightFace.NorthSouth);
					final float eastWestLight = world.getLight(rawChunk.getChunkCoord(), x, y, z, LightFace.EastWest);
					Vector4f color = new Vector4f(topLight, topLight, topLight, 1);
					if (entity.isFilledMap())
					{
						BlockUtil.addBlock(mesh, x, y, z, 0, 15, 0, 16, 1, 16, color, border, topLight, northSouthLight, eastWestLight);
						ItemFrameMap.addQuad(geometry, world, entity, map, new Vector3f(x, y+texel*14.99f, z+1f), new Vector3f(x+1f, y+texel*14.99f, z+1f),
								new Vector3f(x+1f, y+texel*14.99f, z), new Vector3f(x, y+texel*14.99f, z), color);
					}
					else
					{
						BlockUtil.addBlock(mesh, x, y, z, 3, 15, 2, 10, 1, 1, color, border, topLight, northSouthLight, eastWestLight); // North
						BlockUtil.addBlock(mesh, x, y, z, 3, 15, 13, 10, 1, 1, color, border, topLight, northSouthLight, eastWestLight);  // South
						BlockUtil.addBlock(mesh, x, y, z, 2, 15, 2, 1, 1, 12, color, border, topLight, northSouthLight, eastWestLight);  // West
						BlockUtil.addBlock(mesh, x, y, z, 13, 15, 2, 1, 1, 12, color, border, topLight, northSouthLight, eastWestLight);  // East

						MeshUtil.addQuad(backgroundMesh, new Vector3f(x+texel*2.1f, y+texel*15.5f, z+texel*13.9f), new Vector3f(x+texel*13.9f, y+texel*15.5f, z+texel*13.9f),
								new Vector3f(x+texel*13.9f, y+texel*15.5f, z+texel*2.1f), new Vector3f(x+texel*2.1f, y+texel*15.5f, z+texel*2.1f), color, background);
					}
				} else if (direction == 1) { // Facing up
					final float topLight = world.getLight(rawChunk.getChunkCoord(), x, y, z, LightFace.Top);
					final float northSouthLight = world.getLight(rawChunk.getChunkCoord(), x, y, z, LightFace.NorthSouth);
					final float eastWestLight = world.getLight(rawChunk.getChunkCoord(), x, y, z, LightFace.EastWest);
					Vector4f color = new Vector4f(topLight, topLight, topLight, 1);
					if (entity.isFilledMap())
					{
						BlockUtil.addBlock(mesh, x, y, z, 0, 0, 0, 16, 1, 16, color, border, topLight, northSouthLight, eastWestLight);
						ItemFrameMap.addQuad(geometry, world, entity, map, new Vector3f(x, y+texel*1.01f, z), new Vector3f(x+1f, y+texel*1.01f, z),
								new Vector3f(x+1f, y+texel*1.01f, z+1f), new Vector3f(x, y+texel*1.01f, z+1f), color);
					}
					else
					{
						BlockUtil.addBlock(mesh, x, y, z, 3, 0, 2, 10, 1, 1, color, border, topLight, northSouthLight, eastWestLight); // North
						BlockUtil.addBlock(mesh, x, y, z, 3, 0, 13, 10, 1, 1, color, border, topLight, northSouthLight, eastWestLight);  // South
						BlockUtil.addBlock(mesh, x, y, z, 2, 0, 2, 1, 1, 12, color, border, topLight, northSouthLight, eastWestLight);  // West
						BlockUtil.addBlock(mesh, x, y, z, 13, 0, 2, 1, 1, 12, color, border, topLight, northSouthLight, eastWestLight);  // East

						MeshUtil.addQuad(backgroundMesh, new Vector3f(x+texel*2.1f, y+texel*0.5f, z+texel*2.1f), new Vector3f(x+texel*13.9f, y+texel*0.5f, z+texel*2.1f),
								new Vector3f(x+texel*13.9f, y+texel*0.5f, z+texel*13.9f), new Vector3f(x+texel*2.1f, y+texel*0.5f, z+texel*13.9f),  color, background);
					}
				} else if (direction == 2) // Facing North
				{
					final float topLight = world.getLight(rawChunk.getChunkCoord(), x, y, z, LightFace.Top);
					final float northSouthLight = world.getLight(rawChunk.getChunkCoord(), x, y, z, LightFace.NorthSouth);
					final float eastWestLight = world.getLight(rawChunk.getChunkCoord(), x, y, z, LightFace.EastWest);
					Vector4f color = new Vector4f(northSouthLight, northSouthLight, northSouthLight, 1);
					if (entity.isFilledMap())
					{
						BlockUtil.addBlock(mesh, x, y, z, 0, 0, 15, 16, 16, 1, color, border, topLight, northSouthLight, eastWestLight);
						ItemFrameMap.addQuad(geometry, world, entity, map, new Vector3f(x+1, y+1, z+texel*14.99f), new Vector3f(x, y+1, z+texel*14.99f),
								new Vector3f(x, y, z+texel*14.99f), new Vector3f(x+1, y, z+texel*14.99f), color);
					}
					else
					{
						BlockUtil.addBlock(mesh, x, y, z, 3, 13, 15, 10, 1, 1, color, border, topLight, northSouthLight, eastWestLight); // Top
						BlockUtil.addBlock(mesh, x, y, z, 3, 2, 15, 10, 1, 1, color, border, topLight, northSouthLight, eastWestLight);  // Bottom
						BlockUtil.addBlock(mesh, x, y, z, 13, 2, 15, 1, 12, 1, color, border, topLight, northSouthLight, eastWestLight);  // Left
						BlockUtil.addBlock(mesh, x, y, z, 2, 2, 15, 1, 12, 1, color, border, topLight, northSouthLight, eastWestLight);  // Right

						MeshUtil.addQuad(backgroundMesh, new Vector3f(x+texel*13.9f, y+texel*13.9f, z+texel*15.5f), new Vector3f(x+texel*2.1f, y+texel*13.9f, z+texel*15.5f),
								new Vector3f(x+texel*2.1f, y+texel*2.1f, z+texel*15.5f), new Vector3f(x+texel*13.9f, y+texel*2.1f, z+texel*15.5f),  color, background);
					}
				}
				else if (direction == 3) // Facing South
				{
					final float topLight = world.getLight(rawChunk.getChunkCoord(), x, y, z, LightFace.Top);
					final float northSouthLight = world.getLight(rawChunk.getChunkCoord(), x, y, z, LightFace.NorthSouth);
					final float eastWestLight = world.getLight(rawChunk.getChunkCoord(), x, y, z, LightFace.EastWest);
					Vector4f color = new Vector4f(northSouthLight, northSouthLight, northSouthLight, 1);
					if (entity.isFilledMap())
					{
						BlockUtil.addBlock(mesh, x, y, z, 0, 0, 0, 16, 16, 1, color, border, topLight, northSouthLight, eastWestLight);
						ItemFrameMap.addQuad(geometry, world, entity, map, new Vector3f(x, y+1, z+texel*1.01f), new Vector3f(x+1, y+1, z+texel*1.01f),
								new Vector3f(x+1, y, z+texel*1.01f), new Vector3f(x, y, z+texel*1.01f), color);
					}
					else
					{
						BlockUtil.addBlock(mesh, x, y, z, 3, 13, 0, 10, 1, 1, color, border, topLight, northSouthLight, eastWestLight);  // Top
						BlockUtil.addBlock(mesh, x, y, z, 3, 2, 0, 10, 1, 1, color, border, topLight, northSouthLight, eastWestLight);  // Bottom
						BlockUtil.addBlock(mesh, x, y, z, 2, 2, 0, 1, 12, 1, color, border, topLight, northSouthLight, eastWestLight);  // Left
						BlockUtil.addBlock(mesh, x, y, z, 13, 2, 0, 1, 12, 1, color, border, topLight, northSouthLight, eastWestLight);  // Right

						MeshUtil.addQuad(backgroundMesh, new Vector3f(x+texel*2.1f, y+texel*13.9f, z+texel/2), new Vector3f(x+texel*13.9f, y+texel*13.9f, z+texel/2),
								new Vector3f(x+texel*13.9f, y+texel*2.1f, z+texel/2), new Vector3f(x+texel*2.1f, y+texel*2.1f, z+texel/2), color, background);
					}
				}
				else if (direction == 4) // Facing West
				{
					final float topLight = world.getLight(rawChunk.getChunkCoord(), x, y, z, LightFace.Top);
					final float northSouthLight = world.getLight(rawChunk.getChunkCoord(), x, y, z, LightFace.NorthSouth);
					final float eastWestLight = world.getLight(rawChunk.getChunkCoord(), x, y, z, LightFace.EastWest);
					Vector4f color = new Vector4f(eastWestLight, eastWestLight, eastWestLight, 1);
					if (entity.isFilledMap())
					{
						BlockUtil.addBlock(mesh, x, y, z, 15, 0, 0, 1, 16, 16, color, border, topLight, northSouthLight, eastWestLight);
						ItemFrameMap.addQuad(geometry, world, entity, map, new Vector3f(x+texel*14.99f, y+1, z), new Vector3f(x+texel*14.99f, y+1, z+1),
								new Vector3f(x+texel*14.99f, y, z+1), new Vector3f(x+texel*14.99f, y, z), color);
					}
					else
					{
						BlockUtil.addBlock(mesh, x, y, z, 15, 13, 3, 1, 1, 10, color, border, topLight, northSouthLight, eastWestLight);  // Top
						BlockUtil.addBlock(mesh, x, y, z, 15, 2, 3, 1, 1, 10, color, border, topLight, northSouthLight, eastWestLight);  // Bottom
						BlockUtil.addBlock(mesh, x, y, z, 15, 2, 2, 1, 12, 1, color, border, topLight, northSouthLight, eastWestLight);  // Left
						BlockUtil.addBlock(mesh, x, y, z, 15, 2, 13, 1, 12, 1, color, border, topLight, northSouthLight, eastWestLight);  // Right

						MeshUtil.addQuad(backgroundMesh, new Vector3f(x+texel*15.5f, y+texel*13.9f, z+texel*2.1f), new Vector3f(x+texel*15.5f, y+texel*13.9f, z+texel*13.9f),
								new Vector3f(x+texel*15.5f, y+texel*2.1f, z+texel*13.9f), new Vector3f(x+texel*15.5f, y+texel*2.1f, z+texel*2.1f), color, background);
					}
				}
				else if (direction == 5) // Facing East
				{
					final float topLight = world.getLight(rawChunk.getChunkCoord(), x, y, z, LightFace.Top);
					final float northSouthLight = world.getLight(rawChunk.getChunkCoord(), x, y, z, LightFace.NorthSouth);
					final float eastWestLight = world.getLight(rawChunk.getChunkCoord(), x, y, z, LightFace.EastWest);
					Vector4f color = new Vector4f(eastWestLight, eastWestLight, eastWestLight, 1);
					if (entity.isFilledMap())
					{
						BlockUtil.addBlock(mesh, x, y, z, 0, 0, 0, 1, 16, 16, color, border, topLight, northSouthLight, eastWestLight);
						ItemFrameMap.addQuad(geometry, world, entity, map, new Vector3f(x+texel*1.01f, y+1, z+1), new Vector3f(x+texel*1.01f, y+1, z),
								new Vector3f(x+texel*1.01f, y, z), new Vector3f(x+texel*1.01f, y, z+1), color);

					}
					else
					{
						BlockUtil.addBlock(mesh, x, y, z, 0, 13, 3, 1, 1, 10, color, border, topLight, northSouthLight, eastWestLight);  // Top
						BlockUtil.addBlock(mesh, x, y, z, 0, 2, 3, 1, 1, 10, color, border, topLight, northSouthLight, eastWestLight);  // Bottom
						BlockUtil.addBlock(mesh, x, y, z, 0, 2, 13, 1, 12, 1, color, border, topLight, northSouthLight, eastWestLight);  // Left
						BlockUtil.addBlock(mesh, x, y, z, 0, 2, 2, 1, 12, 1, color, border, topLight, northSouthLight, eastWestLight);  // Right

						MeshUtil.addQuad(backgroundMesh, new Vector3f(x+texel/2, y+texel*13.9f, z+texel*13.9f), new Vector3f(x+texel/2, y+texel*13.9f, z+texel*2.1f),
								new Vector3f(x+texel/2, y+texel*2.1f, z+texel*2.1f), new Vector3f(x+texel/2, y+texel*2.1f, z+texel*13.9f),  color, background);
					}
				}
			} catch (RuntimeException e) {
				// Leave out just this entity rather than the whole chunk.
				geometry.discardIncompleteFaces();
				world.entityGeometryFailed(getName(), rawChunk, entity.getLocalX(), entity.getLocalY(), entity.getLocalZ(), e);
			}
		}
	}
}
