/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.blockregistry;

import tools.jackson.databind.JsonNode;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import tectonicus.BlockContext;
import tectonicus.RegionCoord;
import tectonicus.chunk.ChunkCoord;
import tectonicus.rasteriser.MeshUtil;
import tectonicus.raw.RawChunk;
import tectonicus.renderer.Geometry;
import tectonicus.texture.PackTexture;
import tectonicus.texture.SubTexture;
import tectonicus.texture.TexturePack;
import tectonicus.util.Vector3f;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

@Slf4j
@Getter
public class BlockModel
{
	private final String name;
	private final boolean ambientlyOccluded;
	private final List<BlockElement> elements;
	@Setter
	private boolean isSolid = true;
	@Setter
	private boolean isTranslucent = false;
	@Setter
	private boolean isFullBlock = true;

	private final Set<String> missingTextures = new HashSet<>();

	private static final String ELEMENTS_FIELD = "elements";
	private static final String TEXTURES_FIELD = "textures";
	private static final String ROTATION_FIELD = "rotation";
	
	public BlockModel(String name, boolean ambientlyOccluded, Map<String, ModelTexture> combineMap, JsonNode elementsNode, TexturePack texturePack)
	{
		this.name = name;
		this.ambientlyOccluded = ambientlyOccluded;
		if (elementsNode != null) {
			this.elements = deserializeBlockElements(combineMap, elementsNode, texturePack, this);
			missingTextures.forEach(s -> {
				if (s.startsWith("#"))
					log.warn("Unresolved texture reference '{}' for model: {}", s, name);
				else
					log.warn("Missing texture: {} for model: {}", s, name);
			});
		} else {
			this.isFullBlock = false;  //This assumes that any block with no elements is not a full block, this isn't correct (shulker box) but works fine
			this.elements = Collections.emptyList();
		}
	}

	BlockModel(String name, boolean ambientlyOccluded, List<BlockElement> elements)
	{
		this.name = name;
		this.ambientlyOccluded = ambientlyOccluded;
		this.elements = List.copyOf(elements);
	}
	
	public void createGeometry(int x, int y, int z, BlockContext world, RawChunk rawChunk, Geometry geometry, int xRotation, int yRotation, int zRotation)
	{
		try {
			MeshUtil.addBakedBlock(world, rawChunk, x, y, z,
					new BakedBlockStateModel(this, xRotation, yRotation, zRotation, false), geometry);
		} catch (RuntimeException e) {
			// A world being rendered counts the failure and leaves out the block, so let it through.
			if (world.recordsGeometryFailures())
				throw e;
			ChunkCoord cc = rawChunk.getChunkCoord();
			log.error("Error adding block: {} in {} in {}", this.name, cc, RegionCoord.getFilenameFromChunkCoord(cc), e);
		}
	}

	public void createGeometry(int x, int y, int z, BlockContext world, RawChunk rawChunk, Geometry geometry, int xRotation, int yRotation)
	{
		createGeometry(x, y, z, world, rawChunk, geometry, xRotation, yRotation, 0);
	}

	public void addMissingTexture(String missingTexture) {
		missingTextures.add(missingTexture);
	}

	static ModelTexture resolveTexture(String reference, Map<String, ModelTexture> textures) {
		// Some bundled legacy models use texture keys without the # prefix.
		ModelTexture texture = reference.startsWith("#") ? textures.get(reference.substring(1))
				: textures.getOrDefault(reference, new ModelTexture(reference));
		if (texture == null || texture.sprite().isBlank() || texture.sprite().startsWith("#"))
			return null;
		return texture;
	}

	private List<BlockElement> deserializeBlockElements(Map<String, ModelTexture> combineMap, JsonNode elements, TexturePack texturePack, BlockModel blockModel)
	{
		List<BlockElement> elementsList = new ArrayList<>();

		for(JsonNode element : elements)
		{
			JsonNode from = element.get("from");
			Vector3f fromVector = new Vector3f(from.get(0).floatValue(), from.get(1).floatValue(), from.get(2).floatValue());
			JsonNode to = element.get("to");
			Vector3f toVector = new Vector3f(to.get(0).floatValue(), to.get(1).floatValue(), to.get(2).floatValue());

			//Test if not full-block
			//TODO: valid values are between -16 and 32, does this need to change?
			if (fromVector.x() > 0 && fromVector.x() < 16 || fromVector.y() > 0 && fromVector.y() < 16 || fromVector.z() > 0 && fromVector.z() < 16
					|| toVector.x() > 0 && toVector.x() < 16 || toVector.y() > 0 && toVector.y() < 16 || toVector.z() > 0 && toVector.z() < 16) {
				blockModel.setFullBlock(false);
			}

			org.joml.Vector3f rotationOrigin = new org.joml.Vector3f(8.0f, 8.0f, 8.0f);
			org.joml.Vector3f rotAxis = new org.joml.Vector3f(0.0f, 1.0f, 0.0f);
			float rotationAngle = 0;
			float rotationX = 0;
			float rotationY = 0;
			float rotationZ = 0;
			boolean rotationScale = false;

			if(element.has(ROTATION_FIELD))
			{
				JsonNode rot = element.get(ROTATION_FIELD);
				JsonNode rotOrigin = rot.get("origin");
				rotationOrigin = new org.joml.Vector3f(rotOrigin.get(0).floatValue(), rotOrigin.get(1).floatValue(), rotOrigin.get(2).floatValue());


				// The legacy axis/angle form takes precedence over x/y/z when both are present.
				JsonNode rotAxisNode = rot.get("axis");
				JsonNode rotAngleNode = rot.get("angle");
				if (rotAxisNode != null && rotAngleNode != null) {
					String rotationAxis = rotAxisNode.asString();
					rotationAngle = rotAngleNode.floatValue();
					if (rotationAxis.equals("x")) {
						rotAxis = new org.joml.Vector3f(1.0f, 0.0f, 0.0f);
						rotationX = rotationAngle;
					}
					else if (rotationAxis.equals("y")) {
						rotAxis = new org.joml.Vector3f(0.0f, 1.0f, 0.0f);
						rotationY = rotationAngle;
					}
					else if (rotationAxis.equals("z")) {
						rotAxis = new org.joml.Vector3f(0.0f, 0.0f, 1.0f);
						rotationZ = rotationAngle;
					}
					else {
						log.warn("Invalid rotation axis '{}' for block model: {}", rotationAxis, blockModel.getName());
					}
				} else {
					rotationX = rot.has("x") ? rot.get("x").floatValue() : 0;
					rotationY = rot.has("y") ? rot.get("y").floatValue() : 0;
					rotationZ = rot.has("z") ? rot.get("z").floatValue() : 0;
				}

				if(rot.has("rescale")) {
					rotationScale = rot.get("rescale").asBoolean();
				}
			}

			boolean shaded = !element.has("shade") || element.get("shade").asBoolean();
			String shadeDirectionOverride = null;
			if (element.has("shade_direction_override")) {
				String direction = element.get("shade_direction_override").asString();
				if (Set.of("down", "up", "north", "south", "west", "east").contains(direction)) {
					shadeDirectionOverride = direction;
				} else {
					log.warn("Invalid shade_direction_override '{}' for block model: {}", direction, blockModel.getName());
				}
			}

			JsonNode facesNode = element.get("faces");
			SubTexture subTexture = new SubTexture(null, fromVector.x(), 16-toVector.y(), toVector.x(), 16-fromVector.y());
			BlockElement be = new BlockElement(fromVector, toVector, rotationOrigin, rotAxis, rotationAngle,
				rotationX, rotationY, rotationZ,
				rotationScale, shaded, shadeDirectionOverride, combineMap, subTexture, facesNode, texturePack, blockModel);
			elementsList.add(be);
		}
		return elementsList;
	}
	
	@Getter
	public static class BlockElement
	{
		private final Vector3f from, to;
		private final org.joml.Vector3f rotationOrigin;
		private final org.joml.Vector3f rotationAxis;
		private final float rotationAngle;
		private final float rotationX, rotationY, rotationZ;
		private final boolean scaled, shaded;
		private final String shadeDirectionOverride;
		private final Map<String, ElementFace> faces;
		
		public BlockElement(Vector3f from, Vector3f to, org.joml.Vector3f rotationOrigin, org.joml.Vector3f rotationAxis,
							float rotationAngle, float rotationX, float rotationY, float rotationZ,
							boolean scaled, boolean shaded, String shadeDirectionOverride, Map<String, ModelTexture> combineMap,
							SubTexture subTexture, JsonNode facesNode, TexturePack texturePack, BlockModel blockModel)
		{
			this.from = from;
			this.to = to;
			this.rotationOrigin = rotationOrigin;
			this.rotationAxis = rotationAxis;
			this.rotationAngle = rotationAngle;
			this.rotationX = rotationX;
			this.rotationY = rotationY;
			this.rotationZ = rotationZ;
			this.scaled = scaled;
			this.shaded = shaded;
			this.shadeDirectionOverride = shadeDirectionOverride;
			this.faces = deserializeElementFaces(combineMap, subTexture, facesNode, from, to, texturePack, blockModel);
		}

		BlockElement(Vector3f from, Vector3f to, org.joml.Vector3f rotationOrigin, float rotationX, float rotationY,
				float rotationZ, boolean scaled, boolean shaded, Map<String, ElementFace> faces)
		{
			this(from, to, rotationOrigin, rotationX, rotationY, rotationZ, scaled, shaded, null, faces);
		}

		BlockElement(Vector3f from, Vector3f to, org.joml.Vector3f rotationOrigin, float rotationX, float rotationY,
				float rotationZ, boolean scaled, boolean shaded, String shadeDirectionOverride, Map<String, ElementFace> faces)
		{
			this.from = from;
			this.to = to;
			this.rotationOrigin = rotationOrigin;
			this.rotationAxis = new org.joml.Vector3f(0, 1, 0);
			this.rotationAngle = 0;
			this.rotationX = rotationX;
			this.rotationY = rotationY;
			this.rotationZ = rotationZ;
			this.scaled = scaled;
			this.shaded = shaded;
			this.shadeDirectionOverride = shadeDirectionOverride;
			this.faces = Map.copyOf(faces);
		}

		private Map<String, ElementFace> deserializeElementFaces(Map<String, ModelTexture> combineMap, SubTexture texCoords,
																 JsonNode faces, Vector3f fromVector, Vector3f toVector, TexturePack texturePack, BlockModel blockModel)
		{
			Map<String, ElementFace> elementFaces = new HashMap<>();
			
			for (Map.Entry<String, JsonNode> entry : faces.properties()) {
				String key = entry.getKey();
				JsonNode face = entry.getValue();
				
				float u0 = texCoords.u0;
				float v0 = texCoords.v0;
				float u1 = texCoords.u1;
				float v1 = texCoords.v1;
				
				if (key.equals("up") || key.equals("down")) {
					v0 = fromVector.z();
					v1 = toVector.z();
				} else if (key.equals("north")) {
					u0 = 16 - texCoords.u1;
					u1 = 16 - texCoords.u0;
				} else if (key.equals("east")) {
					u0 = 16 - toVector.z();
					u1 = 16 - fromVector.z();
				} else if (key.equals("west")) {
					u0 = fromVector.z();
					u1 = toVector.z();
				}
				
				
				int rotation = 0;
				if (face.has(ROTATION_FIELD))
					rotation = face.get(ROTATION_FIELD).asInt();
				
				String modelName = blockModel.getName();
				String reference = face.get("texture").asString();
				ModelTexture modelTexture = resolveTexture(reference, combineMap);
				String texturePath = modelTexture == null ? null : modelTexture.sprite().replace("minecraft:", "") + ".png";
				String assetPath = texturePath == null ? null : "assets/minecraft/textures/" + texturePath;
				
				SubTexture te = assetPath == null ? null : texturePack.findTexture(assetPath);
				PackTexture pt = null;
				if (te == null) {
					te = texturePack.getPackTexture("missing_texture").getFullTexture();
					blockModel.addMissingTexture(texturePath == null ? reference : texturePath);
				} else {
					pt = texturePack.getPackTexture(assetPath);
				}
				
				boolean translucent = modelTexture != null && modelTexture.forceTranslucent() || pt != null && pt.isTranslucent();
				boolean transparent = pt != null && pt.isTransparent();
				if (translucent) {
					blockModel.setSolid(false);
					blockModel.setTranslucent(true);
				} else if (transparent) {
					blockModel.setSolid(false);
				}
				
				final float texHeight = te.texture.getHeight();
				final float texWidth = te.texture.getWidth();
				final int numTiles = te.texture.getHeight() / te.texture.getWidth();
				
				//Get first frame of animated texture
				u0 /= 16;
				v0 = (v0 / 16) / numTiles;
				u1 /= 16;
				v1 = (v1 / 16) / numTiles;
				
				if (face.has("uv")) {
					JsonNode uv = face.get("uv");
					u0 = uv.get(0).floatValue() / 16.0f;
					v0 = (uv.get(1).floatValue() / 16.0f) / numTiles;
					u1 = uv.get(2).floatValue() / 16.0f;
					v1 = (uv.get(3).floatValue() / 16.0f) / numTiles;
				}
				
				int frame = 0;
				if (numTiles > 1) {
					frame = ThreadLocalRandom.current().nextInt(numTiles);
				}
				
				float frameOffset = frame * (texWidth / texHeight);
				SubTexture subTexture = new SubTexture(te.texture, u0, v0 + frameOffset, u1, v1 + frameOffset);
				
				String cullFace = face.has("cullface") ? face.get("cullface").asString() : null;
				
				boolean tintIndex = face.has("tintindex") && !modelName.contains("powder_snow_cauldron") && !modelName.contains("lava_cauldron"); //Hack to not tint lava or snow cauldrons
				
				ElementFace ef = new ElementFace(subTexture, cullFace, rotation, face.has("uv"), frameOffset, tintIndex,
						translucent, transparent);
				elementFaces.put(key, ef);
			}

			return elementFaces;
		}

		@Getter
		public static class ElementFace
		{
			private final SubTexture texture;
			private final String cullFace;
			private final boolean tinted;
			private final boolean translucent, transparent;
			private final int textureRotation;
			private final boolean explicitUv;
			private final float uvFrameOffset;
			
			public ElementFace(SubTexture texture, String cullFace, int textureRotation, boolean tinted,
							   boolean translucent, boolean transparent)
			{
				this(texture, cullFace, textureRotation, false, tinted, translucent, transparent);
			}

			public ElementFace(SubTexture texture, String cullFace, int textureRotation, boolean explicitUv,
							   boolean tinted, boolean translucent, boolean transparent)
			{
				this(texture, cullFace, textureRotation, explicitUv, 0, tinted, translucent, transparent);
			}

			public ElementFace(SubTexture texture, String cullFace, int textureRotation, boolean explicitUv,
							   float uvFrameOffset, boolean tinted, boolean translucent, boolean transparent)
			{
				this.texture = texture;
				this.cullFace = cullFace;
				this.textureRotation = textureRotation;
				this.explicitUv = explicitUv;
				this.uvFrameOffset = uvFrameOffset;
				this.tinted = tinted;
				this.translucent = translucent;
				this.transparent = transparent;
			}

			public boolean isFaceCulled() { return cullFace != null; }
		}
	}
}
