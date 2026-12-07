/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.raw;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.tectonicus.jnbt.ByteArrayTag;
import org.tectonicus.jnbt.ByteTag;
import org.tectonicus.jnbt.CompoundTag;
import org.tectonicus.jnbt.DoubleTag;
import org.tectonicus.jnbt.FloatTag;
import org.tectonicus.jnbt.IntArrayTag;
import org.tectonicus.jnbt.IntTag;
import org.tectonicus.jnbt.ListTag;
import org.tectonicus.jnbt.LongArrayTag;
import org.tectonicus.jnbt.NBTCompression;
import org.tectonicus.jnbt.NBTInputStream;
import org.tectonicus.jnbt.StringTag;
import org.tectonicus.jnbt.Tag;
import tectonicus.Block;
import tectonicus.BlockIds;
import tectonicus.Minecraft;
import tectonicus.WorldStats;
import tectonicus.blockregistry.BlockRegistry;
import tectonicus.blockregistry.BlockStateModelsWeight;
import tectonicus.blockregistry.BlockStateWrapper;
import tectonicus.chunk.ChunkCoord;
import tectonicus.chunk.ChunkData;
import tectonicus.util.FileUtils;
import tectonicus.world.Effect;
import tectonicus.world.WorldInfo;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Predicate;

import static tectonicus.raw.ItemNbtParser.parseItemComponents;

import static tectonicus.Version.VERSION_13;
import static tectonicus.Version.VERSION_17;
import static tectonicus.Version.VERSION_18;
import static tectonicus.Version.VERSION_26_3;
import static tectonicus.Version.VERSION_UNKNOWN;

@Slf4j
public class RawChunk {
	public static final int WIDTH = 16;
	public static final int DEPTH = 16;

	public static final int MC_REGION_HEIGHT = 128;

	public static final int SECTION_WIDTH = 16;
	public static final int SECTION_HEIGHT = 16;
	public static final int SECTION_DEPTH = 16;
        
	public static final int SECTION_SIZE = SECTION_WIDTH * SECTION_HEIGHT * SECTION_DEPTH;

	public static final int MAX_LIGHT = 16;
	// 26.4 Snapshot 1 stores final biomes per block, rather than per quart cell.
	private static final int BLOCK_BIOMES_DATA_VERSION = 5119;
	private static final byte[] BLOCK_STATES_HASH_MARKER = "blockStates-v1".getBytes(StandardCharsets.UTF_8);

	private final int maxSections;
	private final BlockName air = new BlockName(Block.AIR.getName());

	private static final ObjectReader OBJECT_READER = FileUtils.getOBJECT_MAPPER().reader();
	private static final int NBT_TEXT_COMPONENTS_DATA_VERSION = 4325; // 1.21.5

	private int[][] biomes;
	private int[][][] biomes3d;

	private Section[] sections;

	private int chunkX, chunkZ;
	private int minSectionY;

	private int dataVersion;
	@Getter
	private boolean fullChunk = true;

	private Map<String, SignEntity> signs;
	private Map<String, FlowerPotEntity> flowerPots;
	private Map<String, SkullEntity> skulls;
	private Map<String, BeaconEntity> beacons;
	private Map<String, BannerEntity> banners;
	private Map<String, BedEntity> beds;
	private Map<String, DecoratedPotEntity> decoratedPots;

	private List<PaintingEntity> paintings;
	private List<ItemFrameEntity> itemFrames;
	private List<ContainerEntity> containers;
	private List<ArmorStandEntity> armorStands;
	private List<CushionEntity> cushions;

	private final Map<String, Object> filterData = new HashMap<>();

	public RawChunk() {
		maxSections = Minecraft.getChunkHeight() / SECTION_HEIGHT;
		clear();
	}

	public RawChunk(File file) throws IOException {
		maxSections = Minecraft.getChunkHeight() / SECTION_HEIGHT;
		init(new ChunkData(Files.readAllBytes(file.toPath()), NBTCompression.GZIP), null, new WorldInfo(VERSION_UNKNOWN, false));
	}

	public RawChunk(ChunkData chunkData, WorldStats worldStats, WorldInfo worldInfo) throws IOException {
		maxSections = Minecraft.getChunkHeight() / SECTION_HEIGHT;
		init(chunkData, worldStats, worldInfo);
	}

	public RawChunk(ChunkData chunkData, ChunkData entityChunkData, WorldStats worldStats, WorldInfo worldInfo) throws IOException {
		this(chunkData, worldStats, worldInfo);

		try (InputStream in = entityChunkData.openStream();
			 NBTInputStream nbtIn = new NBTInputStream(in, entityChunkData.getCompressionType())) {
			Tag tag = nbtIn.readTag();
			if (tag instanceof CompoundTag chunkTag) {
				int entityDataVersion = NbtUtil.getInt(chunkTag, "DataVersion", VERSION_17.getDataVersion());
				parseEntities(NbtUtil.getChild(chunkTag, "Entities", ListTag.class),
						worldInfo.version().getNumVersion() >= VERSION_18.getNumVersion(), entityDataVersion);
			}
		}
	}

	public void setFilterMetadata(String id, Object data) {
		this.filterData.put(id, data);
	}

	public void removeFilterMetadata(String id) {
		this.filterData.remove(id);
	}

	public Object getFilterMetadata(String id) {
		return this.filterData.get(id);
	}

	private void clear() {
		signs = new HashMap<>();
		flowerPots = new HashMap<>();
		skulls = new HashMap<>();
		beacons = new HashMap<>();
		banners = new HashMap<>();
		beds = new HashMap<>();
		decoratedPots = new HashMap<>();

		paintings = new ArrayList<>();
		itemFrames = new ArrayList<>();
		containers = new ArrayList<>();
		armorStands = new ArrayList<>();
		cushions = new ArrayList<>();

		sections = new Section[maxSections];
	}

	private void init(ChunkData chunkData, WorldStats worldStats, WorldInfo worldInfo) throws IOException {
		clear();

		try (InputStream in = chunkData.openStream();
			 NBTInputStream nbtIn = new NBTInputStream(in, chunkData.getCompressionType())) {
			Tag tag = nbtIn.readTag();
			if (tag instanceof CompoundTag root) {
				dataVersion = NbtUtil.getInt(root,"DataVersion", 0);

				CompoundTag level = NbtUtil.getChild(root, "Level", CompoundTag.class);
				if (level != null) { //Chunk was generated by Minecraft 1.17 or lower
					loadStatus(level);
					if (!fullChunk){ //Don't do anything else because we are going to ignore this chunk
						return;
					}
					
					parseChunkPosition(level);

					ListTag sectionsTag = NbtUtil.getChild(level, "Sections", ListTag.class);
					if (sectionsTag != null) {
						if (worldInfo.sectionArrayOffset())
							minSectionY = worldInfo.minSectionY();
						// Parse as anvil format
						parseAnvilData(level, sectionsTag, worldStats, worldInfo);
					} else {
						// Parse as McRegion format
						parseMcRegionData(level);
					}

					ListTag entitiesTag = NbtUtil.getChild(level, "Entities", ListTag.class);
					if (entitiesTag != null && !entitiesTag.getValue().isEmpty()) {
						parseEntities(entitiesTag, worldInfo.version().getNumVersion() >= VERSION_18.getNumVersion(),
								dataVersion);
					}

					ListTag tileEntitiesTag = NbtUtil.getChild(level, "TileEntities", ListTag.class);
					if (tileEntitiesTag != null) {
						parseBlockEntities(tileEntitiesTag, worldInfo.version().getNumVersion() >= VERSION_18.getNumVersion());
					}
				}
				else { //Chunk was generated by Minecraft 1.18+
					loadStatus(root);
					if (!fullChunk){ //Don't do anything else because we are going to ignore this chunk
						return;
					}
					
					parseChunkPosition(root);

					//yPos is the minimum or lowest section position in the chunk (-4 in the 1.18+ Overworld)
					minSectionY = NbtUtil.getInt(root, "yPos", worldInfo.minSectionY());

					parseAnvilDataNew(root.getList("sections", CompoundTag.class), worldStats);

					ListTag blockEntitiesTag = NbtUtil.getChild(root, "block_entities", ListTag.class);
					parseBlockEntities(blockEntitiesTag, true);
				}
			}
		}
	}

	private void loadStatus(CompoundTag root) {
		StringTag status = NbtUtil.getChild(root, "Status", StringTag.class);
		// 1.13's terminal generation status is postprocessed, following fullchunk.
		// Older saves have no status; modern saves use full or minecraft:full.
		fullChunk = status == null || switch (status.getValue()) {
			case "fullchunk", "postprocessed", "full", "minecraft:full" -> true;
			default -> false;
		};
	}
	
	private void parseChunkPosition(CompoundTag tag) {
		chunkX = NbtUtil.getInt(tag, "xPos", 0);
		chunkZ = NbtUtil.getInt(tag, "zPos", 0);
	}

	private void parseEntities(ListTag entitiesTag, boolean is118, int entityDataVersion) {
		if (entitiesTag == null)
			return;
		boolean usesSixWayFrameFacing = entityDataVersion >= VERSION_13.getDataVersion();
		boolean legacyItemColors = LegacyItems.isLegacy(entityDataVersion);

		for (Tag t : entitiesTag.getValue()) {
			if (t instanceof CompoundTag entity) {
				StringTag idTag = NbtUtil.getChild(entity, "id", StringTag.class);
				if (idTag == null)
					continue;
				String id = idTag.getValue();
				
				boolean painting = id.endsWith("Painting") || id.equals("minecraft:painting");
				boolean itemFrame = id.equals("ItemFrame") || id.equals("minecraft:item_frame") || id.equals("minecraft:glow_item_frame");
				boolean armorStand = id.equals("ArmorStand") || id.equals("minecraft:armor_stand");
				boolean cushion = id.equals("Cushion") || id.equals("minecraft:cushion");

				if (cushion) {
					parseCushion(entity);
				}
                                
				if (itemFrame) {
					parseItemFrame(entity, id, is118, usesSixWayFrameFacing);
				} else if (painting) {
					ByteTag oldDir = NbtUtil.getChild(entity, "Dir", ByteTag.class);
					ByteTag dir = NbtUtil.getChild(entity, "Direction", ByteTag.class);

					if (oldDir != null && dir == null) {
						dir = oldDir;
					}

					boolean is18 = false;
					if (dir == null) {
						dir = NbtUtil.getChild(entity, "Facing", ByteTag.class); //It's been renamed to 'facing', nbtutil automatically checks for the lowercase version
						is18 = true;
					}

					int direction = dir.getValue();  // Have to reverse 0 and 2 for the old Dir tag
					if (oldDir != null && direction == 0) {
						direction = 2;
					} else if (oldDir != null && direction == 2) {
						direction = 0;
					}
					
					int x = 0;
					int y = 0;
					int z = 0;
					
					IntTag xTag = NbtUtil.getChild(entity, "TileX", IntTag.class);
					IntTag yTag = NbtUtil.getChild(entity, "TileY", IntTag.class);
					IntTag zTag = NbtUtil.getChild(entity, "TileZ", IntTag.class);
					
					if (xTag == null) { //probably 1.21.5+
						int[] blockPos = entity.getIntArray("block_pos");
						x = blockPos[0];
						y = blockPos[1];
						z = blockPos[2];
					} else { // 1.21.4 and older
						x = xTag.getValue();
						y = yTag.getValue();
						z = zTag.getValue();
					}
					
					if (is18 && direction == 0) {
						z = z - 1;
					} else if (is18 && direction == 1) {
						x = x + 1;
					} else if (is18 && direction == 2) {
						z = z + 1;
					} else if (is18 && direction == 3) {
						x = x - 1;
					}

					final int localX = x - (chunkX * WIDTH);
					int localY;
					if (is118) {
						localY = y - minSectionY * SECTION_HEIGHT;
					} else {
						localY = y;
					}
					final int localZ = z - (chunkZ * DEPTH);

					StringTag motiveTag = NbtUtil.getChild(entity, "variant", StringTag.class);
					if (motiveTag == null) {
						motiveTag = NbtUtil.getChild(entity, "Motive", StringTag.class);
					}
					paintings.add(new PaintingEntity(x, y, z, localX, localY, localZ, id, motiveTag.getValue(), direction));
				} else if (armorStand) {
					ListTag posTag = NbtUtil.getChild(entity, "Pos", ListTag.class);
					ListTag rotationTag = NbtUtil.getChild(entity, "Rotation", ListTag.class);
					ByteTag invisibleTag = NbtUtil.getChild(entity, "Invisible", ByteTag.class);
					ByteTag noBasePlateTag = NbtUtil.getChild(entity, "NoBasePlate", ByteTag.class);
					
					if (posTag != null && rotationTag != null) {
						List<DoubleTag> pos = entity.getList(posTag.getName(), DoubleTag.class);
						
						int x = (int) Math.round(Math.floor(pos.get(0).getValue()));
						int y = (int) Math.round(Math.floor(pos.get(1).getValue()));
						int z = (int) Math.round(Math.floor(pos.get(2).getValue()));
						
						final int localX = x - (chunkX * WIDTH);
						int localY;
						if (is118) {
							localY = y - minSectionY * SECTION_HEIGHT;
						} else {
							localY = y;
						}
						final int localZ = z - (chunkZ * DEPTH);
						
						float yaw = entity.getList(rotationTag.getName(), FloatTag.class).getFirst().getValue();
						
						boolean invisible = invisibleTag != null && invisibleTag.getValue() == 1;
						boolean noBasePlate = noBasePlateTag != null && noBasePlateTag.getValue() == 1;
						
						Item feetArmor = null;
						Item legsArmor = null;
						Item chestArmor = null;
						Item headArmor = null;
						
						
						Function<CompoundTag, Item> parseArmorItem = armorItemTag -> {
							if (armorItemTag != null) {
								StringTag armorIdTag = NbtUtil.getChild(armorItemTag, "id", StringTag.class);
								
								if (armorIdTag != null) {
									return new Item(armorIdTag.getValue(), parseItemComponents(armorItemTag, legacyItemColors));
								}
							}
							
							return null;
						};
						
						//1.21.5+
						CompoundTag equipment = NbtUtil.getChild(entity, "equipment", CompoundTag.class);
						//1.21.4 and older
						ListTag armorItemsTag = NbtUtil.getChild(entity, "ArmorItems", ListTag.class);
						
						if (equipment != null) {
							feetArmor = parseArmorItem.apply(NbtUtil.getChild(equipment, "feet", CompoundTag.class));
							legsArmor = parseArmorItem.apply(NbtUtil.getChild(equipment, "legs", CompoundTag.class));
							chestArmor = parseArmorItem.apply(NbtUtil.getChild(equipment, "chest", CompoundTag.class));
							headArmor = parseArmorItem.apply(NbtUtil.getChild(equipment, "head", CompoundTag.class));
						} else if (armorItemsTag != null) {
							feetArmor = parseArmorItem.apply(NbtUtil.getChild(armorItemsTag, 0, CompoundTag.class));
							legsArmor = parseArmorItem.apply(NbtUtil.getChild(armorItemsTag, 1, CompoundTag.class));
							chestArmor = parseArmorItem.apply(NbtUtil.getChild(armorItemsTag, 2, CompoundTag.class));
							headArmor = parseArmorItem.apply(NbtUtil.getChild(armorItemsTag, 3, CompoundTag.class));
						}
						
						ArmorStandEntity stand = new ArmorStandEntity(x, y, z, localX, localY, localZ,
								yaw, invisible, noBasePlate, feetArmor, legsArmor, chestArmor, headArmor);
						if (equipment != null) {
							stand.setMainHandItem(parseArmorItem.apply(NbtUtil.getChild(equipment, "mainhand", CompoundTag.class)));
							stand.setOffHandItem(parseArmorItem.apply(NbtUtil.getChild(equipment, "offhand", CompoundTag.class)));
						} else {
							ListTag hands = NbtUtil.getChild(entity, "HandItems", ListTag.class);
							if (hands != null) {
								stand.setMainHandItem(parseArmorItem.apply(NbtUtil.getChild(hands, 0, CompoundTag.class)));
								stand.setOffHandItem(parseArmorItem.apply(NbtUtil.getChild(hands, 1, CompoundTag.class)));
							}
						}
						stand.setLeftHanded(NbtUtil.getByte(entity, "LeftHanded", (byte) 0) != 0);
						stand.setShowArms(NbtUtil.getByte(entity, "ShowArms", (byte) 0) != 0);
						CompoundTag pose = NbtUtil.getChild(entity, "Pose", CompoundTag.class);
						if (pose != null) {
							stand.setLeftArmPose(parseArmorStandArmPose(pose, "LeftArm", stand.getLeftArmPose()));
							stand.setRightArmPose(parseArmorStandArmPose(pose, "RightArm", stand.getRightArmPose()));
						}
						armorStands.add(stand);
					}
				}
			}
		}
	}

	private org.joml.Vector3f parseArmorStandArmPose(CompoundTag pose, String arm, org.joml.Vector3f defaultPose) {
		ListTag angles = NbtUtil.getChild(pose, arm, ListTag.class);
		if (angles == null || angles.getValue().size() < 3)
			return defaultPose;
		return new org.joml.Vector3f(((Number) angles.getValue().get(0).getValue()).floatValue(),
				((Number) angles.getValue().get(1).getValue()).floatValue(),
				((Number) angles.getValue().get(2).getValue()).floatValue());
	}

	private void parseItemFrame(CompoundTag entity, String id, boolean is118, boolean usesSixWayFacing) {
		ByteTag facing = NbtUtil.getChild(entity, "Facing", ByteTag.class);
		int direction;
		if (facing == null) {
			direction = NbtUtil.getByte(entity, "Direction", (byte) -1);
			if (direction == -1) {
				int oldDirection = NbtUtil.getByte(entity, "Dir", (byte) -1);
				direction = switch (oldDirection) {
					case 0 -> 2;
					case 2 -> 0;
					default -> oldDirection;
				};
			}
		} else {
			direction = facing.getValue();
		}
		// Pre-1.13 Facing values index the four horizontal directions.
		if (facing == null || !usesSixWayFacing) {
			direction = switch (direction) {
				case 0 -> 3;
				case 1 -> 4;
				case 2 -> 2;
				case 3 -> 5;
				default -> -1;
			};
		}
		if (direction < 0 || direction > 5)
			return;

		int x, y, z;
		IntArrayTag blockPos = NbtUtil.getChild(entity, "block_pos", IntArrayTag.class);
		if (blockPos != null && blockPos.length() == 3) {
			x = blockPos.get(0);
			y = blockPos.get(1);
			z = blockPos.get(2);
		} else {
			IntTag tileX = NbtUtil.getChild(entity, "TileX", IntTag.class);
			IntTag tileY = NbtUtil.getChild(entity, "TileY", IntTag.class);
			IntTag tileZ = NbtUtil.getChild(entity, "TileZ", IntTag.class);
			if (tileX == null || tileY == null || tileZ == null)
				return;
			x = tileX.getValue();
			y = tileY.getValue();
			z = tileZ.getValue();
		}
		if (facing == null) {
			// Direction and Dir saves store the supporting block's position.
			switch (direction) {
				case 2 -> z--;
				case 3 -> z++;
				case 4 -> x--;
				case 5 -> x++;
			}
		}

		int localY = is118 ? y - minSectionY * SECTION_HEIGHT : y;
		itemFrames.add(new ItemFrameEntity(x, y, z, x - chunkX * WIDTH, localY, z - chunkZ * DEPTH, id, direction, entity,
				LegacyItems.isLegacy(dataVersion)));
	}

	private void parseCushion(CompoundTag entity) {
		ListTag posTag = NbtUtil.getChild(entity, "Pos", ListTag.class);
		IntArrayTag blockPos = NbtUtil.getChild(entity, "block_pos", IntArrayTag.class); //Do we actually need this for anything?
		if (posTag == null || posTag.getValue().size() < 3 || blockPos == null || blockPos.length() < 3)
			return;

		List<Tag> pos = posTag.getValue();
		Object xValue = pos.get(0).getValue();
		Object yValue = pos.get(1).getValue();
		Object zValue = pos.get(2).getValue();
		if (!(xValue instanceof Number x) || !(yValue instanceof Number y) || !(zValue instanceof Number z))
			return;
		
		int yOffset = -minSectionY * SECTION_HEIGHT;
		float localX = (float) (x.doubleValue() - chunkX * WIDTH);
		float localY = y.floatValue() + yOffset;
		float localZ = (float) (z.doubleValue() - chunkZ * DEPTH);
		
		String color = NbtUtil.getString(entity, "color", "white").toLowerCase(Locale.ROOT);

		cushions.add(new CushionEntity(localX, localY, localZ, color));
	}

	private void parseBlockEntities(ListTag blockEntitiesTag, boolean is118) throws JacksonException {
		for (Tag t : blockEntitiesTag.getValue()) {
			if (t instanceof CompoundTag entity) {
				StringTag idTag = NbtUtil.getChild(entity, "id", StringTag.class);
				IntTag xTag = NbtUtil.getChild(entity, "x", IntTag.class);
				IntTag yTag = NbtUtil.getChild(entity, "y", IntTag.class);
				IntTag zTag = NbtUtil.getChild(entity, "z", IntTag.class);

				if (idTag != null && xTag != null && yTag != null && zTag != null) {
					final String id = idTag.getValue();

					final int x = xTag.getValue();
					final int y = yTag.getValue();
					final int z = zTag.getValue();

					final int localX = x - (chunkX * WIDTH);
					int localY;
					if (is118) {
						localY = y - minSectionY * SECTION_HEIGHT;
					} else {
						localY = y;
					}
					final int localZ = z - (chunkZ * DEPTH);

					final String blockName = getBlockName(localX, localY, localZ);
					final int blockId = getBlockId(localX, localY, localZ);
					final ContainerKind containerKind = ContainerKind.fromBlock(id, blockName, blockId);
					if (id.equals("Sign") || id.equals("minecraft:sign") || id.equals("minecraft:hanging_sign")) {
						CompoundTag frontText = NbtUtil.getChild(entity, "front_text", CompoundTag.class);
						CompoundTag backText = NbtUtil.getChild(entity, "back_text", CompoundTag.class);
						var front = readSignFace(frontText == null ? entity : frontText, frontText == null);
						var back = backText == null ? null : readSignFace(backText, false);
						
						Integer data = null;
						BlockProperties properties = null;
						if (dataVersion >= VERSION_13.getDataVersion()) {
							properties = getBlockState(localX, localY, localZ);
						} else if (blockId == BlockIds.WALL_SIGN) {
							// Legacy wall signs store a cardinal facing. Views use standing-sign rotation steps.
							data = switch (getBlockData(localX, localY, localZ)) {
								case 2 -> 0;  // North
								case 3 -> 8;  // South
								case 4 -> 12; // West
								case 5 -> 4;  // East
								default -> null;
							};
						} else {
							data = getBlockData(localX, localY, localZ);
						}
                                                
						String signBlock = blockName != null ? blockName : id;
						signs.put(createKey(localX, localY, localZ), new SignEntity(x, y, z, localX, localY, localZ,
								front, back, data, properties, signBlock));
					} else if (id.equals("FlowerPot") || id.equals("minecraft:flower_pot")) {
						IntTag dataTag = NbtUtil.getChild(entity, "Data", IntTag.class);
						IntTag itemTag = NbtUtil.getChild(entity, "Item", IntTag.class);
						final int item;
						if (itemTag == null) {
							StringTag stringIdTag = NbtUtil.getChild(entity, "Item", StringTag.class);
							if (stringIdTag.getValue().equals("minecraft:sapling"))
								item = 6;
							else if (stringIdTag.getValue().equals("minecraft:red_flower"))
								item = 38;
							else
								item = 0;
						} else {
							item = itemTag.getValue();
						}

						flowerPots.put(createKey(localX, localY, localZ), new FlowerPotEntity(x, y, z, localX, localY, localZ, item, dataTag.getValue()));
					} else if (id.equals("Skull") || id.equals("minecraft:skull")) {
						ByteTag skullType = NbtUtil.getChild(entity, "SkullType", ByteTag.class);
						ByteTag rot = NbtUtil.getChild(entity, "Rot", ByteTag.class);

						StringTag nameTag;
						StringTag playerId;
						String name = "";
						String uuid = "";
						String textureURL = "";
						StringTag extraType = NbtUtil.getChild(entity, "ExtraType", StringTag.class);
						CompoundTag profile = NbtUtil.getChild(entity, "profile", CompoundTag.class); //SkullOwner changed to profile in 1.20.5
						if (profile == null) {  //1.16 - 1.20.5
							profile = NbtUtil.getChild(entity, "SkullOwner", CompoundTag.class);
						}
						if (profile == null) { //older than 1.16
							profile = NbtUtil.getChild(entity, "Owner", CompoundTag.class);
						}
						
						if (profile != null) {
							nameTag = NbtUtil.getChild(profile, "Name", StringTag.class);
							if (nameTag != null) {
								name = nameTag.getValue();
							}
							playerId = NbtUtil.getChild(profile, "Id", StringTag.class);
							if (playerId == null) { //1.16
								IntArrayTag idArrayTag = NbtUtil.getChild(profile, "Id", IntArrayTag.class);
								if (idArrayTag != null) {
									int[] integerIdArray = idArrayTag.getValue();
									StringBuilder sb = new StringBuilder();
									for (int integerId : integerIdArray) {
										sb.append(Integer.toHexString(integerId));
									}
									uuid = sb.toString();
								}
							} else {
								uuid = playerId.getValue().replace("-", "");
							}

							// Get skin URL
							CompoundTag properties = NbtUtil.getChild(profile, "Properties", CompoundTag.class);
							ListTag propertiesList = NbtUtil.getChild(profile, "properties", ListTag.class); //NBT structure changed in 1.20.5
							if (properties != null) {
								propertiesList = NbtUtil.getChild(properties, "textures", ListTag.class);
							}
							if(propertiesList != null) {
								CompoundTag textureInfo = NbtUtil.getChild(propertiesList, 0, CompoundTag.class);
								StringTag value = NbtUtil.getChild(textureInfo, "Value", StringTag.class);
								if (value != null)
									textureURL = decodeSkinUrl(value.getValue(), x, y, z);
							}
						} else if (extraType != null && !(extraType.getValue().isEmpty())) {
							name = uuid = extraType.getValue();
							textureURL = "http://www.minecraft.net/skin/" + extraType.getValue() + ".png";
						}

						if (skullType != null) {
							skulls.put(createKey(localX, localY, localZ), new SkullEntity(x, y, z, localX, localY, localZ, skullType.getValue(), rot.getValue(), name, uuid, textureURL));
						} else { // 1.13+ no longer has SkullType or Rot tags
							skulls.put(createKey(localX, localY, localZ), new SkullEntity(x, y, z, localX, localY, localZ, name, uuid, textureURL));
						}
					} else if (id.equals("Beacon") || id.equals("minecraft:beacon")) {
						IntTag levels = NbtUtil.getChild(entity, "Levels", IntTag.class);
						
						StringTag primaryEffectString = NbtUtil.getChild(entity, "primary_effect", StringTag.class);
						IntTag primaryEffectInt = NbtUtil.getChild(entity, "Primary", IntTag.class);
						Effect primaryEffect = Effect.NONE;
						if (primaryEffectString != null) {
							primaryEffect = Effect.byName(primaryEffectString.getValue().replace("minecraft:", ""));
						} else if(primaryEffectInt != null) {
							primaryEffect = Effect.byId(primaryEffectInt.getValue());
						}
						
						StringTag secondaryEffectString = NbtUtil.getChild(entity, "secondary_effect", StringTag.class);
						IntTag secondaryEffectInt = NbtUtil.getChild(entity, "Secondary", IntTag.class);
						Effect secondaryEffect = Effect.NONE;
						if (secondaryEffectString != null) {
							secondaryEffect = Effect.byName(secondaryEffectString.getValue().replace("minecraft:", ""));
						} else if(secondaryEffectInt != null) {
							secondaryEffect = Effect.byId(secondaryEffectInt.getValue());
						}
						
						beacons.put(createKey(localX, localY, localZ), new BeaconEntity(x, y, z, localX, localY, localZ, levels != null ? levels.getValue() : 0, primaryEffect, secondaryEffect));
					} else if (id.equals("Banner") || id.equals("minecraft:banner")) {
						IntTag base = NbtUtil.getChild(entity, "Base", IntTag.class);
						Integer baseVal = null;
						if (base != null)
							baseVal = 15 - base.getValue();

						var patterns = BannerEntity.parsePatterns(NbtUtil.getChild(entity, "Patterns", ListTag.class), base != null);
						setBanner(new BannerEntity(x, y, z, localX, localY, localZ, baseVal, patterns));
					} else if (containerKind != null) {
						BlockProperties blockState = getBlockState(localX, localY, localZ);
						String facing = null;
						String type = null;
						if (blockState != null) {
							facing = blockState.get("facing");
							type = blockState.get("type");
						}
						if (!containerKind.isChest()) type = null;
						if (containerKind.isChest() && facing == null) {
							facing = switch (getBlockData(localX, localY, localZ)) {
								case 2 -> "north"; case 3 -> "south"; case 4 -> "west"; case 5 -> "east"; default -> null;
							};
						}
						
						final StringTag customName = NbtUtil.getChild(entity, "CustomName", StringTag.class);
						String name;
						if (customName == null) {
							name = ("left".equals(type) || "right".equals(type) ? "Large " : "") + containerKind.getDisplayName();
						} else {
							name = customName.getValue();
							name = name.replace("\"", ""); // Remove " characters
						}
						
						final StringTag lock = NbtUtil.getChild(entity, "Lock", StringTag.class);
						String lockStr = "";
						if (lock != null)
							lockStr = lock.getValue();
						
						final StringTag lootTable = NbtUtil.getChild(entity, "LootTable", StringTag.class);
						boolean unopenedContainer = lootTable != null;
						
						final List<Item> items = new ArrayList<>();
						final ListTag itemsTag = NbtUtil.getChild(entity, "Items", ListTag.class);
						if (itemsTag != null) {
							boolean legacyItems = LegacyItems.isLegacy(dataVersion);
							for (var i : itemsTag.getValue()) {
								if (i instanceof CompoundTag itemTag) {
									final ByteTag itemSlotTag = NbtUtil.getChild(itemTag, "Slot", ByteTag.class);
									Item item = itemSlotTag == null ? null : ItemNbtParser.parse(itemTag, itemSlotTag.getValue(), legacyItems);
									if (item != null)
										items.add(item);
								}
							}
						}
						
						containers.add(new ContainerEntity(x, y, z, localX, localY, localZ, name, lockStr, unopenedContainer, facing, type, items,
								containerKind, containerKind == ContainerKind.SHULKER_BOX ? ContainerKind.shulkerColor(blockName, blockId) : null,
								customName == null));
					} else if (id.equals("minecraft:bed")) {
						final IntTag color = NbtUtil.getChild(entity, "color", IntTag.class);
						int colorVal = 0;
						if (color != null)
							colorVal = color.getValue();
						beds.put(createKey(localX, localY, localZ), new BedEntity(x, y, z, localX, localY, localZ, colorVal));
					} else if (id.equals("minecraft:decorated_pot")) {
						final Tag sherdsTag = NbtUtil.getChild(entity, "sherds", Tag.class);
						
						String sherd1 = "minecraft:brick";
						String sherd2 = "minecraft:brick";
						String sherd3 = "minecraft:brick";
						String sherd4 = "minecraft:brick";
						
						// Older chunk data stores the four sherd item IDs in a list. Newer
						// data stores optional item stacks in a compoundTag keyed by side.
						if (sherdsTag instanceof CompoundTag sherds) {
							sherd1 = getDecoratedPotSherd(sherds, "back", sherd1);
							sherd2 = getDecoratedPotSherd(sherds, "left", sherd2);
							sherd3 = getDecoratedPotSherd(sherds, "right", sherd3);
							sherd4 = getDecoratedPotSherd(sherds, "front", sherd4);
						} else if (sherdsTag instanceof ListTag sherds) {
							StringTag sherd1Tag = NbtUtil.getChild(sherds, 0, StringTag.class);
							sherd1 = sherd1Tag == null ? sherd1 : sherd1Tag.getValue();
							StringTag sherd2Tag = NbtUtil.getChild(sherds, 1, StringTag.class);
							sherd2 = sherd2Tag == null ? sherd2 : sherd2Tag.getValue();
							StringTag sherd3Tag = NbtUtil.getChild(sherds, 2, StringTag.class);
							sherd3 = sherd3Tag == null ? sherd3 : sherd3Tag.getValue();
							StringTag sherd4Tag = NbtUtil.getChild(sherds, 3, StringTag.class);
							sherd4 = sherd4Tag == null ? sherd4 : sherd4Tag.getValue();
						}
						
						decoratedPots.put(createKey(localX, localY, localZ), new DecoratedPotEntity(x, y, z, localX, localY, localZ, sherd1, sherd2, sherd3, sherd4));
					}
				}
			}
		}
	}
	
	private String getDecoratedPotSherd(CompoundTag sherds, String side, String defaultValue) {
		final Tag sherdTag = NbtUtil.getChild(sherds, side, Tag.class);
		if (sherdTag instanceof StringTag stringTag) {
			return stringTag.getValue();
		}
		if (sherdTag instanceof CompoundTag sherdCompoundTag) {
			final StringTag itemId = NbtUtil.getChild(sherdCompoundTag, "id", StringTag.class);
			if (itemId != null) {
				return itemId.getValue();
			}
		}
		return defaultValue;
	}
	
	private String createKey(int x, int y, int z) {
		return "x" + x + "y" + y + "z" + z;
	}

	private void parseAnvilDataNew(List<CompoundTag> sectionTags, WorldStats worldStats) {
		for (CompoundTag compound : sectionTags) {
			final int sectionY = NbtUtil.getByte(compound, "Y", (byte) 0) - minSectionY;

			if (sectionY < 0 || sectionY >= maxSections)
				continue;

			ByteArrayTag skylightTag = NbtUtil.getChild(compound, "SkyLight", ByteArrayTag.class);
			ByteArrayTag blocklightTag = NbtUtil.getChild(compound, "BlockLight", ByteArrayTag.class);

			Section newSection = new Section();
			sections[sectionY] = newSection;

			CompoundTag blockStatesContainer = NbtUtil.getChild(compound, "block_states", CompoundTag.class);
			if (blockStatesContainer != null) {
				ListTag blockPaletteTag = NbtUtil.getChild(blockStatesContainer, "palette", ListTag.class);
				LongArrayTag blockDataTag = NbtUtil.getChild(blockStatesContainer, "data", LongArrayTag.class);
				List<BlockState> blockStatesPalette = parseBlockStates(blockPaletteTag);

				int bitsPerBlock = 0;
				int blockBitMask = 0;
				int blocksPerLong = 0;
				boolean packedBits = false;
				BlockState singleBlockState = null;

				if (blockDataTag != null) {
					int sectionVolume = SECTION_WIDTH * SECTION_HEIGHT * SECTION_DEPTH;
					int dataTagLength = blockDataTag.length();
					bitsPerBlock = dataTagLength * 64 / sectionVolume;
					blockBitMask = (1 << bitsPerBlock) - 1;

					if (Math.ceil(sectionVolume / (64f / bitsPerBlock)) == dataTagLength) {
						packedBits = true;
					}
					blocksPerLong = 64 / bitsPerBlock;
				} else {
					//If the data tag doesn't exist that means there is only one block in the palette
					singleBlockState = blockStatesPalette.get(0);
				}

				for (int x = 0; x < SECTION_WIDTH; x++) {
					for (int y = 0; y < SECTION_HEIGHT; y++) {
						if (blockDataTag == null && singleBlockState != null) {
							//If no data tag the section should be filled with the only block in the palette
                            final int fromIndex = Section.getIndex(x, y, 0);
							Arrays.fill(newSection.blockNames, fromIndex, fromIndex + SECTION_DEPTH, singleBlockState.name);
							Arrays.fill(newSection.blockStates, fromIndex, fromIndex + SECTION_DEPTH, singleBlockState.properties);
						}
						for (int z = 0; z < SECTION_DEPTH; z++) {
							if (blockDataTag != null) {
								final int index = calcAnvilIndex(x, y, z);
								int longIndex;
								int bitOffset;
								if (packedBits) {  // 1.13-1.15 format or 1.16+ when bitsPerBlock is power of 2
									int bitIndex = index * bitsPerBlock;
									longIndex = bitIndex / 64;
									bitOffset = bitIndex % 64;
								} else { // 1.16+ format when bitsPerBlock is not a power of 2
									longIndex = index / blocksPerLong;
									bitOffset = (index % blocksPerLong) * bitsPerBlock;
								}

								long paletteIndex = (blockDataTag.get(longIndex) >>> bitOffset) & blockBitMask;

								BlockState blockState = blockStatesPalette.get((int) paletteIndex);
								newSection.blockNames[Section.getIndex(x, y, z)] = blockState.name;
								newSection.blockStates[Section.getIndex(x, y, z)] = blockState.properties;

								//TODO: add back the block counting code here
//							if (worldStats != null)
//								worldStats.incBlockId(id, data);
							}

							if (skylightTag != null) {
								newSection.skylight[Section.getIndex(x, y, z)] = getAnvil4Bit(skylightTag, x, y, z);
							}

							if (blocklightTag != null) {
								newSection.blocklight[Section.getIndex(x, y, z)] = getAnvil4Bit(blocklightTag, x, y, z);
							}
						}
					}
				}
			}



			CompoundTag biomesContainer = NbtUtil.getChild(compound, "biomes", CompoundTag.class);
			if (biomesContainer != null) {
				// Older sections contain 64 quart cells; 26.4+ contains 4096 final block biomes.
				newSection.biomeIds = parseBiomePalette(biomesContainer,
						dataVersion >= BLOCK_BIOMES_DATA_VERSION ? SECTION_SIZE : 64);
			} else {
				Arrays.fill(newSection.biomeIds, "minecraft:plains");
			}
			CompoundTag noiseBiomes = NbtUtil.getChild(compound, "noise_biomes", CompoundTag.class);
			if (noiseBiomes != null)
				newSection.noiseBiomeIds = parseBiomePalette(noiseBiomes, 64);
		}
	}

	private static String[] parseBiomePalette(CompoundTag container, int size) {
		List<StringTag> palette = container.getList("palette", StringTag.class);
		String[] ids = new String[size];
		if (palette.size() == 1) {
			Arrays.fill(ids, palette.getFirst().getValue());
			return ids;
		}
		long[] data = container.getLongArray("data");
		int bits = Integer.SIZE - Integer.numberOfLeadingZeros(palette.size() - 1);
		int entriesPerLong = Long.SIZE / bits;
		int mask = (1 << bits) - 1;
		int index = 0;
		for (long packed : data) {
			for (int i = 0; i < entriesPerLong && index < size; i++) {
				ids[index++] = palette.get((int)(packed & mask)).getValue();
				packed >>>= bits;
			}
		}
		return ids;
	}

	private void parseAnvilData(CompoundTag tag, ListTag sectionsTag, WorldStats worldStats, WorldInfo worldInfo) {
		for (Tag t : sectionsTag.getValue()) {
			if (!(t instanceof CompoundTag compound))
				continue;

			int sectionY = NbtUtil.getByte(compound, "Y", (byte) 0);

			/* In order to get block checking between 1.17 and 1.18 chunks to work and to
			   have chunks line up correctly when rendering we need to offset 1.17 or older chunks */
			if (worldInfo.sectionArrayOffset())
				sectionY -= minSectionY;

			if (sectionY < 0 || sectionY >= maxSections)
				continue;

			ByteArrayTag blocksTag = NbtUtil.getChild(compound, "Blocks", ByteArrayTag.class);
			ByteArrayTag addTag = NbtUtil.getChild(compound, "Add", ByteArrayTag.class);
			ByteArrayTag dataTag = NbtUtil.getChild(compound, "Data", ByteArrayTag.class);
			ByteArrayTag skylightTag = NbtUtil.getChild(compound, "SkyLight", ByteArrayTag.class);
			ByteArrayTag blocklightTag = NbtUtil.getChild(compound, "BlockLight", ByteArrayTag.class);

			// 1.13+ block data
			LongArrayTag blockStatesTag = NbtUtil.getChild(compound, "BlockStates", LongArrayTag.class);
			ListTag paletteTag = NbtUtil.getChild(compound, "Palette", ListTag.class);

			Section newSection = null;
			if (blocksTag != null || blockStatesTag != null) {
				newSection = new Section();
				sections[sectionY] = newSection;
			}

			int bitsPerBlock = 0;
			int blockBitMask = 0;
			int blocksPerLong = 0;
			List<BlockState> blockStatesPalette = null;
			boolean packedBits = false;

			if (blockStatesTag != null) {
				int sectionVolume = SECTION_WIDTH * SECTION_HEIGHT * SECTION_DEPTH;
				int blockStatesTagLength = blockStatesTag.length();
				bitsPerBlock = blockStatesTagLength * 64 / sectionVolume;
				blockBitMask = (1 << bitsPerBlock) - 1;

				if (Math.ceil(sectionVolume / (64f / bitsPerBlock)) == blockStatesTagLength) {
					packedBits = true;
				}
				blocksPerLong = 64 / bitsPerBlock;

				blockStatesPalette = parseBlockStates(paletteTag);
			}

			for (int x = 0; x < SECTION_WIDTH; x++) {
				for (int y = 0; y < SECTION_HEIGHT; y++) {
					for (int z = 0; z < SECTION_DEPTH; z++) {
						final int index = calcAnvilIndex(x, y, z);

						if (blocksTag != null) {
							int id = blocksTag.get(index) & 0xFF;
							newSection.blockIds[Section.getIndex(x, y, z)] = id;

							if (addTag != null) {
								id = id | (getAnvil4Bit(addTag, x, y, z) << 8);
								newSection.blockIds[Section.getIndex(x, y, z)] = id;
							}

							final byte data = getAnvil4Bit(dataTag, x, y, z);
							newSection.blockData[Section.getIndex(x, y, z)] = data;

							if (worldStats != null)
								worldStats.incBlockId(id, data);
						} else {
							if (blockStatesTag != null) {
								int longIndex;
								int bitOffset;
								if (packedBits) {  // 1.13-1.15 format or 1.16+ when bitsPerBlock is power of 2
									int bitIndex = index * bitsPerBlock;
									longIndex = bitIndex / 64;
									bitOffset = bitIndex % 64;
								} else { // 1.16+ format when bitsPerBlock is not a power of 2
									longIndex = index / blocksPerLong;
									bitOffset = (index % blocksPerLong) * bitsPerBlock;
								}

								long paletteIndex = (blockStatesTag.get(longIndex) >>> bitOffset) & blockBitMask;

								// overflow, only for 1.13-1.15
								if (packedBits && bitOffset + bitsPerBlock > 64) {
									int carryBits = bitOffset + bitsPerBlock - 64;
									int carryMask = (1 << carryBits) - 1;
									int carryShift = (bitsPerBlock - carryBits);

									paletteIndex |= (blockStatesTag.get(longIndex + 1) & carryMask) << carryShift;
								}

								BlockState blockState = blockStatesPalette.get((int) paletteIndex);
								newSection.blockNames[Section.getIndex(x, y, z)] = blockState.name;
								newSection.blockStates[Section.getIndex(x, y, z)] = blockState.properties;
							}
						}

						if (skylightTag != null && newSection != null) {
							newSection.skylight[Section.getIndex(x, y, z)] = getAnvil4Bit(skylightTag, x, y, z);
						}
						if (blocklightTag != null && newSection != null) {
							newSection.blocklight[Section.getIndex(x, y, z)] = getAnvil4Bit(blocklightTag, x, y, z);
						}
					}
				}
			}
		}

		// Parse "Biomes" data (16x16) or 1.15+ (one int is biome id for 4x4x4 volume)
		ByteArrayTag biomeDataTag = NbtUtil.getChild(tag, "Biomes", ByteArrayTag.class);
		IntArrayTag intBiomeDataTag = NbtUtil.getChild(tag, "Biomes", IntArrayTag.class);

		if (biomeDataTag != null || (intBiomeDataTag != null && intBiomeDataTag.length() == 256)) {
			biomes = new int[SECTION_WIDTH][SECTION_DEPTH];

			for (int x = 0; x < SECTION_WIDTH; x++) {
				for (int z = 0; z < SECTION_DEPTH; z++) {
					final int index = z * SECTION_WIDTH + x;
					if (biomeDataTag != null) {
						biomes[x][z] = Byte.toUnsignedInt(biomeDataTag.get(index));
					} else {
						biomes[x][z] = intBiomeDataTag.get(index);
					}
				}
			}
		} else if (intBiomeDataTag != null && intBiomeDataTag.length() == 1024) {
			int width = 4;
			int height = 64;
			int depth = 4;

			// 1.15+
			biomes3d = new int[width][height][depth];

			for (int x = 0; x < width; x++) {
				for (int y = 0; y < height; y++) {
					for (int z = 0; z < depth; z++) {
						final int index = (z * width + x) + y * SECTION_HEIGHT;
						biomes3d[x][y][z] = intBiomeDataTag.get(index);
					}
				}
			}
		}
	}

	private List<BlockState> parseBlockStates(ListTag paletteTag) {
		List<BlockState> blockStatesPalette = new ArrayList<>();
		for (Tag paletteEntry : paletteTag.getValue()) {
			// Since 26.3, a block in its default state is written without properties, usually as the bare block id,
			// so fill in the default properties. Older saves always write every property, so an entry without
			// properties there is a block that had none in that version.
			if (paletteEntry instanceof StringTag stringTag) {
				blockStatesPalette.add(new BlockState(stringTag.getValue(), DefaultBlockStates.of(stringTag.getValue())));
			} else if (paletteEntry instanceof CompoundTag compound) {
				StringTag nameTag = NbtUtil.getChild(compound, "id", StringTag.class);
				if (nameTag == null) {
					nameTag = NbtUtil.getChild(compound, "Name", StringTag.class);
				}
				boolean compactEntry = false;
				if (nameTag == null && compound.getValue().size() == 1
						&& compound.getValue().get("") instanceof StringTag stringTag) {
					nameTag = stringTag;
					compactEntry = true;
				}
				
				CompoundTag propertiesTag = NbtUtil.getChild(compound, "properties", CompoundTag.class);
				if (propertiesTag == null) {
					propertiesTag = NbtUtil.getChild(compound, "Properties", CompoundTag.class);
				}
				
				BlockProperties properties;
				if (propertiesTag != null)
					properties = NbtUtil.getProperties(propertiesTag);
				else if (compactEntry || dataVersion >= VERSION_26_3.getDataVersion())
					properties = DefaultBlockStates.of(nameTag.getValue());
				else
					properties = NbtUtil.getProperties(null);
				blockStatesPalette.add(new BlockState(nameTag.getValue(), properties));
			} else {
				throw new IllegalArgumentException("Unsupported block state palette entry: " + paletteEntry.getClass().getName());
			}
		}

		return blockStatesPalette;
	}

	private void parseMcRegionData(CompoundTag level) {
		// McRegion chunks are only 128 high, so just create the lower half of the sections
		for (int i = 0; i < 8; i++) {
			sections[i] = new Section();
		}

		ByteArrayTag blocks = NbtUtil.getChild(level, "Blocks", ByteArrayTag.class);
		if (blocks != null) {
			for (int x = 0; x < WIDTH; x++) {
				for (int y = 0; y < MC_REGION_HEIGHT; y++) {
					for (int z = 0; z < DEPTH; z++) {
						final int index = calcIndex(x, y, z);
						final byte blockId = blocks.get(index);
						setBlockId(x, y, z, blockId);
					}
				}
			}
		}

		ByteArrayTag dataTag = NbtUtil.getChild(level, "Data", ByteArrayTag.class);
		if (dataTag != null) {
			for (int x = 0; x < WIDTH; x++) {
				for (int y = 0; y < MC_REGION_HEIGHT; y++) {
					for (int z = 0; z < DEPTH; z++) {
						final byte half = get4Bit(dataTag, x, y, z);
						setBlockData(x, y, z, half);
					}
				}
			}
		}

		ByteArrayTag skylightTag = NbtUtil.getChild(level, "SkyLight", ByteArrayTag.class);
		if (skylightTag != null) {
			for (int x = 0; x < WIDTH; x++) {
				for (int y = 0; y < MC_REGION_HEIGHT; y++) {
					for (int z = 0; z < DEPTH; z++) {
						final byte half = get4Bit(skylightTag, x, y, z);
						setSkyLight(x, y, z, half);
					}
				}
			}
		}

		ByteArrayTag blockLightTag = NbtUtil.getChild(level, "BlockLight", ByteArrayTag.class);
		if (blockLightTag != null) {
			for (int x = 0; x < WIDTH; x++) {
				for (int y = 0; y < MC_REGION_HEIGHT; y++) {
					for (int z = 0; z < DEPTH; z++) {
						final byte half = get4Bit(blockLightTag, x, y, z);
						setBlockLight(x, y, z, half);
					}
				}
			}
		}
	}

	private static int calcIndex(final int x, final int y, final int z) {
		// y + ( z * ChunkSizeY(=128) + ( x * ChunkSizeY(=128) * ChunkSizeZ(=16) ) ) ];
		return y + (z * MC_REGION_HEIGHT) + (x * MC_REGION_HEIGHT * DEPTH);
	}

	private static int calcAnvilIndex(final int x, final int y, final int z) {
		// Note that the old format is XZY ((x * 16 + z) * 128 + y)
		// and the new format is       YZX ((y * 16 + z) * 16 + x)
		return x + (z * SECTION_HEIGHT) + (y * SECTION_HEIGHT * SECTION_DEPTH);
	}

	private static byte getAnvil4Bit(ByteArrayTag tag, final int x, final int y, final int z) {
		final int index = calcAnvilIndex(x, y, z) / 2; //4 bit index

		// Upper or lower half?
		final boolean isUpper = x % 2 == 1;

		return getHalf(tag, index, isUpper);
	}

	private static byte get4Bit(ByteArrayTag tag, final int x, final int y, final int z) {
		final int index = calcIndex(x, y, z) / 2; //4 bit index

		// Upper or lower half?
		final boolean isUpper = y % 2 == 1;

		return getHalf(tag, index, isUpper);
	}

	private static byte getHalf(ByteArrayTag tag, int index, boolean isUpper) {
		final int doublet = tag.get(index);

		byte half;
		if (isUpper) {
			half = (byte) ((doublet >> 4) & 0xF);
		} else {
			half = (byte) (doublet & 0xF);
		}

		return half;
	}

	public int getBlockId(final int x, final int y, final int z) {
		if (y < 0 || y >= Minecraft.getChunkHeight() || x < 0 || x > RawChunk.WIDTH || z < 0 || z > RawChunk.DEPTH)
			return 0;

		final int sectionY = y / SECTION_HEIGHT;
		final int localY = y % SECTION_HEIGHT;

		Section s = sections[sectionY];
		if (s != null)
			return s.blockIds[Section.getIndex(x, localY, z)];
		else
			return BlockIds.AIR;
	}

	public void setBlockId(final int x, final int y, final int z, final int blockId) {
		final int sectionY = y / SECTION_HEIGHT;
		final int localY = y % SECTION_HEIGHT;

		Section s = sections[sectionY];
		if (s == null) {
			s = new Section();
			sections[sectionY] = s;
		}

		s.blockIds[Section.getIndex(x, localY, z)] = blockId;
		s.blockNames[Section.getIndex(x, localY, z)] = null;
	}

	public void setBlockData(final int x, final int y, final int z, final byte val) {
		final int sectionY = y / SECTION_HEIGHT;
		final int localY = y % SECTION_HEIGHT;

		Section s = sections[sectionY];
		if (s == null) {
			s = new Section();
			sections[sectionY] = s;
		}

		s.blockData[Section.getIndex(x, localY, z)] = val;
	}

	public int getBlockData(final int x, final int y, final int z) {
		if (y < 0 || y >= Minecraft.getChunkHeight() || x < 0 || x > RawChunk.WIDTH || z < 0 || z > RawChunk.DEPTH)
			return 0;

		final int sectionY = y / SECTION_HEIGHT;
		final int localY = y % SECTION_HEIGHT;

		Section s = sections[sectionY];
		if (s != null && x >= 0 && x <= 15 && z >= 0 && z <= 15)  //TODO:  Fix this (workaround for painting and stair problems)
			return s.blockData[Section.getIndex(x, localY, z)];
		else
			return 0;
	}

	public String getBlockName(final int x, final int y, final int z) {
		BlockName block = getNamedBlock(x, y, z);
		return block == null ? null : block.name;
	}

	/** Receives the chunk-local position of a block. */
	@FunctionalInterface
	public interface BlockVisitor {
		void visit(int x, int y, int z);
	}

	/**
	 * Calls {@code visitor} with the chunk-local position of every block whose name matches, going up through y, then x,
	 * then z. Much faster than calling {@link #getBlockName} for every position, and empty sections are skipped.
	 */
	public void forEachBlock(Predicate<BlockName> matches, BlockVisitor visitor) {
		for (int sectionY = 0; sectionY < sections.length; sectionY++) {
			Section section = sections[sectionY];
			if (section == null)
				continue;
			for (int y = 0; y < SECTION_HEIGHT; y++) {
				for (int x = 0; x < SECTION_WIDTH; x++) {
					for (int z = 0; z < SECTION_DEPTH; z++) {
						BlockName block = section.blockNames[Section.getIndex(x, y, z)];
						if (block != null && matches.test(block))
							visitor.visit(x, sectionY * SECTION_HEIGHT + y, z);
					}
				}
			}
		}
	}

	/** Whether any block's name matches. Stops at the first match. */
	public boolean containsBlock(Predicate<BlockName> matches) {
		for (Section section : sections) {
			if (section == null)
				continue;
			BlockName previous = null;
			for (BlockName block : section.blockNames) {
				// Neighbouring blocks are usually the same palette entry, so test each run once.
				if (block != previous) {
					previous = block;
					if (block != null && matches.test(block))
						return true;
				}
			}
		}
		return false;
	}

	/** Whether any block has the given numeric id, as chunks from before 1.13 store their blocks. */
	public boolean containsBlockId(int blockId) {
		for (Section section : sections) {
			if (section == null)
				continue;
			for (int id : section.blockIds) {
				if (id == blockId)
					return true;
			}
		}
		return false;
	}

	public BlockName getNamedBlock(final int x, final int y, final int z) {
		final int sectionY = y / SECTION_HEIGHT;
		final int localY = y % SECTION_HEIGHT;

		Section s = sections[sectionY];
		if (s != null) {
			return s.blockNames[Section.getIndex(x, localY, z)];
		} else {
			return null;
		}
	}

	public int getWorldY(final int y) {
		return toWorldY(y, minSectionY);
	}

	@FunctionalInterface
	public interface BlockVisibility {
		boolean contains(int localX, int worldY, int localZ);
	}

	public void filterBlocks(BlockVisibility visibility) {
		for (int sectionY = 0; sectionY < sections.length; sectionY++) {
			Section section = sections[sectionY];
			if (section == null)
				continue;
			int baseY = getWorldY(sectionY * SECTION_HEIGHT);
			for (int i = 0; i < SECTION_SIZE; i++) {
				if (!visibility.contains(sectionX(i), baseY + sectionLocalY(i), i % SECTION_DEPTH)) {
					section.blockIds[i] = BlockIds.AIR;
					section.blockNames[i] = air;
					section.blockData[i] = 0;
					section.blockStates[i] = null;
					section.skylight[i] = MAX_LIGHT - 1;
					section.blocklight[i] = 0;
				}
			}
		}
		filterRenderedEntities(entity -> containsEntity(visibility, entity), entity -> containsCushion(visibility, entity));
		beacons.values().removeIf(entity -> !containsEntity(visibility, entity));
	}

	private static int sectionX(int index) {
		return index / (SECTION_HEIGHT * SECTION_DEPTH);
	}

	private static int sectionLocalY(int index) {
		return index / SECTION_DEPTH % SECTION_HEIGHT;
	}

	private boolean containsCushion(BlockVisibility visibility, CushionEntity entity) {
		return visibility.contains((int) Math.floor(entity.localX()), getWorldY((int) Math.floor(entity.localY())),
				(int) Math.floor(entity.localZ()));
	}

	/** Internal render coordinates, including padding for models and particle columns. */
	public int[] getRenderHeightBounds() {
		return getRenderHeightBounds(null);
	}

	public int[] getRenderHeightBounds(BiPredicate<Integer, Integer> containsColumn) {
		// These renderers can place geometry independently of the occupied block sections.
		if (hasRenderedEntities(containsColumn))
			return new int[] {0, Minecraft.getChunkHeight()};
		BlockVisibility visibility = containsColumn == null ? null : (x, y, z) -> containsColumn.test(x, z);
		return getOccupiedHeightBounds(visibility, false);
	}

	public int[] getVisibleRenderHeightBounds(BlockVisibility visibility) {
		int[] bounds = getOccupiedHeightBounds(visibility, true);
		for (BeaconEntity beacon : beacons.values()) {
			if (containsEntity(visibility, beacon))
				bounds = includeRenderHeight(bounds, beacon.getLocalY(), Minecraft.getChunkHeight());
		}
		bounds = includeEntityHeights(bounds, visibility, paintings);
		bounds = includeEntityHeights(bounds, visibility, itemFrames);
		bounds = includeEntityHeights(bounds, visibility, armorStands);
		for (CushionEntity cushion : cushions) {
			if (containsCushion(visibility, cushion)) {
				int y = (int) Math.floor(cushion.localY());
				bounds = includeRenderHeight(bounds, y, y + 1);
			}
		}
		return bounds;
	}

	private static int[] includeEntityHeights(int[] bounds, BlockVisibility visibility, List<? extends BlockEntity> entities) {
		for (BlockEntity entity : entities) {
			if (containsEntity(visibility, entity))
				bounds = includeRenderHeight(bounds, entity.getLocalY(), entity.getLocalY() + 1);
		}
		return bounds;
	}

	private static boolean containsEntity(BlockVisibility visibility, BlockEntity entity) {
		return visibility.contains(entity.getLocalX(), entity.getY(), entity.getLocalZ());
	}

	private static int[] includeRenderHeight(int[] bounds, int min, int max) {
		// Signal campfire smoke rises 24 blocks. Two sections also cover model overhangs.
		int paddedMin = Math.max(0, min - 32);
		int paddedMax = Math.min(Minecraft.getChunkHeight(), max + 32);
		if (bounds == null)
			return new int[] {paddedMin, paddedMax};
		bounds[0] = Math.min(bounds[0], paddedMin);
		bounds[1] = Math.max(bounds[1], paddedMax);
		return bounds;
	}

	private int[] getOccupiedHeightBounds(BlockVisibility visibility, boolean exact) {
		int min = Minecraft.getChunkHeight();
		int max = 0;
		for (int sectionY = 0; sectionY < sections.length; sectionY++) {
			Section section = sections[sectionY];
			if (section == null)
				continue;
			int sectionBase = sectionY * SECTION_HEIGHT;
			int baseWorldY = getWorldY(sectionBase);
			for (int i = 0; i < SECTION_SIZE; i++) {
				BlockName block = section.blockNames[i];
				String name = block == null ? null : block.name;
				boolean occupied = name == null ? section.blockIds[i] != BlockIds.AIR
						: !name.equals("minecraft:air") && !name.equals("minecraft:cave_air") && !name.equals("minecraft:void_air");
				if (!occupied)
					continue;
				int localY = sectionLocalY(i);
				if (visibility != null && !visibility.contains(sectionX(i), baseWorldY + localY, i % SECTION_DEPTH))
					continue;
				if (!exact) {
					min = Math.min(min, sectionBase);
					max = sectionBase + SECTION_HEIGHT;
					break;
				}
				min = Math.min(min, sectionBase + localY);
				max = Math.max(max, sectionBase + localY + 1);
			}
		}
		if (max == 0)
			return null;
		return includeRenderHeight(null, min, max);
	}

	private boolean hasRenderedEntities(BiPredicate<Integer, Integer> containsColumn) {
		if (containsColumn == null) {
			return !beacons.isEmpty() || !paintings.isEmpty() || !itemFrames.isEmpty()
					|| !armorStands.isEmpty() || !cushions.isEmpty();
		}
		Predicate<BlockEntity> visible = entity -> containsColumn.test(entity.getLocalX(), entity.getLocalZ());
		return hasRenderedEntities(visible, entity -> containsColumn.test(
				(int) Math.floor(entity.localX()), (int) Math.floor(entity.localZ())));
	}

	private boolean hasRenderedEntities(Predicate<BlockEntity> visible, Predicate<CushionEntity> cushionVisible) {
		return beacons.values().stream().anyMatch(visible) || paintings.stream().anyMatch(visible)
				|| itemFrames.stream().anyMatch(visible) || armorStands.stream().anyMatch(visible)
				|| cushions.stream().anyMatch(cushionVisible);
	}

	static int toWorldY(final int y, final int minSectionY) {
		return y + minSectionY * SECTION_HEIGHT;
	}

	public void setBlockName(final int x, final int y, final int z, final String blockName) {
		final int sectionY = y / SECTION_HEIGHT;
		final int localY = y % SECTION_HEIGHT;

		Section s = sections[sectionY];
		if (s == null) {
			s = new Section();
			sections[sectionY] = s;
		}

		BlockName namedBlock = null;
		if (blockName != null)
			namedBlock = blockName.equals(air.name) ? air : new BlockName(blockName);
		s.blockNames[Section.getIndex(x, localY, z)] = namedBlock;
	}

	public BlockProperties getBlockState(final int x, final int y, final int z) {
		if (y < 0 || y >= Minecraft.getChunkHeight() || x < 0 || x > RawChunk.WIDTH || z < 0 || z > RawChunk.DEPTH)
			return null;

		final int sectionY = y / SECTION_HEIGHT;
		final int localY = y % SECTION_HEIGHT;

		Section s = sections[sectionY];
		if (s != null)
			return s.blockStates[Section.getIndex(x, localY, z)];
		else
			return null;
	}

	public void setBlockState(final int x, final int y, final int z, final BlockProperties blockState) {
		final int sectionY = y / SECTION_HEIGHT;
		final int localY = y % SECTION_HEIGHT;

		Section s = sections[sectionY];
		if (s == null) {
			s = new Section();
			sections[sectionY] = s;
		}

		s.blockStates[Section.getIndex(x, localY, z)] = blockState;
	}

	public void setSkyLight(final int x, final int y, final int z, final byte val) {
		final int sectionY = y / SECTION_HEIGHT;
		final int localY = y % SECTION_HEIGHT;

		Section s = sections[sectionY];
		if (s == null) {
			s = new Section();
			sections[sectionY] = s;
		}

		s.skylight[Section.getIndex(x, localY, z)] = val;
	}

	public byte getSkyLight(final int x, final int y, final int z) {
		final int sectionY = y / SECTION_HEIGHT;
		final int localY = y % SECTION_HEIGHT;

		Section s = sections[sectionY];
		if (s != null && x >= 0 && localY >= 0 && z >= 0)  //TODO: Fix this (workaround for painting and stair problems)
			return s.skylight[Section.getIndex(x, localY, z)];
		else
			return MAX_LIGHT - 1;
	}

	public void setBlockLight(final int x, final int y, final int z, final byte val) {
		final int sectionY = y / SECTION_HEIGHT;
		final int localY = y % SECTION_HEIGHT;

		Section s = sections[sectionY];
		if (s == null) {
			s = new Section();
			sections[sectionY] = s;
		}

		s.blocklight[Section.getIndex(x, localY, z)] = val;
	}

	public byte getBlockLight(final int x, final int y, final int z) {
		final int sectionY = y / SECTION_HEIGHT;
		final int localY = y % SECTION_HEIGHT;

		Section s = sections[sectionY];
		if (s != null && x >= 0 && localY >= 0 && z >= 0)  //TODO: Fix this (workaround for painting and stair problems)
			return s.blocklight[Section.getIndex(x, localY, z)];
		else
			return 0;
	}

	public int getBlockIdClamped(final int x, final int y, final int z, final int defaultId) {
		if (x < 0 || x >= WIDTH)
			return defaultId;
		if (y < 0 || y >= Minecraft.getChunkHeight())
			return defaultId;
		if (z < 0 || z >= DEPTH)
			return defaultId;

		return getBlockId(x, y, z);
	}

	public ChunkCoord getChunkCoord() {
		return new ChunkCoord(chunkX, chunkZ);
	}

	public long getMemorySize() {
		int blockIdTotal = 0;
		int skyLightTotal = 0;
		int blockLightTotal = 0;
		int blockDataTotal = 0;
		for (Section s : sections) {
			if (s != null) {
				blockIdTotal += s.blockIds.length;
				skyLightTotal += s.skylight.length;
				blockLightTotal += s.blocklight.length;
				blockDataTotal += s.blockData.length;
			}
		}

		return (long) blockIdTotal + blockDataTotal + skyLightTotal + blockLightTotal;
	}

	public Map<String, SignEntity> getSigns() {
		return Collections.unmodifiableMap(signs);
	}

	public SignEntity getSign(int x, int y, int z) {
		return signs.get(createKey(x, y, z));
	}

	public void setSigns(Map<String, SignEntity> signs) {
		this.signs = signs;
	}

	public Map<String, FlowerPotEntity> getFlowerPots() {
		return Collections.unmodifiableMap(flowerPots);
	}

	public List<PaintingEntity> getPaintings() {
		return paintings;
	}
        
        public List<ArmorStandEntity> getArmorStands() {
                return armorStands;
        }

	public List<CushionEntity> getCushions() {
		return Collections.unmodifiableList(cushions);
	}

	public void filterEntities(BiPredicate<Integer, Integer> containsColumn) {
		filterRenderedEntities(entity -> containsColumn.test(entity.getLocalX(), entity.getLocalZ()),
				entity -> containsColumn.test((int) Math.floor(entity.localX()), (int) Math.floor(entity.localZ())));
	}

	private void filterRenderedEntities(Predicate<BlockEntity> visible, Predicate<CushionEntity> cushionVisible) {
		paintings.removeIf(visible.negate());
		itemFrames.removeIf(visible.negate());
		armorStands.removeIf(visible.negate());
		cushions.removeIf(cushionVisible.negate());
	}

	public Map<String, SkullEntity> getSkulls() {
		return Collections.unmodifiableMap(skulls);
	}
        
	public void setSkulls(Map<String, SkullEntity> skulls) {
		this.skulls = skulls;
	}

	public Map<String, BeaconEntity> getBeacons() {
		return Collections.unmodifiableMap(beacons);
	}

	public Map<String, BannerEntity> getBanners() {
		return Collections.unmodifiableMap(banners);
	}

	public void setBanner(BannerEntity banner) {
		banners.put(createKey(banner.getLocalX(), banner.getLocalY(), banner.getLocalZ()), banner);
	}

	public List<ItemFrameEntity> getItemFrames() {
		return itemFrames;
	}

	public List<ContainerEntity> getContainers() {
		return Collections.unmodifiableList(containers);
	}

	public Map<String, BedEntity> getBeds() {
		return Collections.unmodifiableMap(beds);
	}

	public void setBeds(Map<String, BedEntity> beds) {
		this.beds = beds;
	}
        
        public Map<String, DecoratedPotEntity> getDecoratedPots() {
		return Collections.unmodifiableMap(decoratedPots);
	}

	/**
	 * The skin URL from a player head's Base64 texture property, or "" if it is missing or unreadable.
	 * A malformed property only loses the custom skin: it must not stop the rest of the chunk from loading.
	 */
	static String decodeSkinUrl(String encoded, int x, int y, int z) {
		try {
			JsonNode node = OBJECT_READER.readTree(new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8));
			JsonNode textures = node == null ? null : node.get("textures");
			JsonNode skin = textures == null ? null : textures.get("SKIN");
			JsonNode url = skin == null ? null : skin.get("url");
			return url == null ? "" : url.asString();
		} catch (IllegalArgumentException | JacksonException e) {
			log.warn("Ignoring unreadable skin texture of player head at {},{},{}: {}", x, y, z, e.getMessage());
			return "";
		}
	}

	public byte[] calculateHash(MessageDigest hashAlgorithm) {
		return calculateHash(hashAlgorithm, id -> null);
	}

	public byte[] calculateHash(MessageDigest hashAlgorithm, IntFunction<byte[]> mapContentHash) {
		// Serialize the block names in their original order so saved chunk hashes stay valid.
		ChunkHashWriter hash = new ChunkHashWriter(hashAlgorithm);

		for (Section s : sections) {
			if (s != null) {
				hash.updateInts(s.blockIds);
				hash.update(s.blockData);
				hash.updateStrings(s.blockNames, block -> block.name);
				hash.updateBlockStates(s.blockStates, BLOCK_STATES_HASH_MARKER);
				hash.updateStrings(s.biomeIds);
				if (s.noiseBiomeIds != null)
					hash.updateStrings(s.noiseBiomeIds);

				hash.update(s.skylight);
				hash.update(s.blocklight);
			} else {
				byte[] dummy = new byte[3];
				hash.update(dummy);
			}
		}

		if (biomes != null)
			for (int[] column : biomes)
				hash.updateInts(column);
		if (biomes3d != null)
			for (int[][] plane : biomes3d)
				for (int[] column : plane)
					hash.updateInts(column);

		if (!signs.isEmpty()) {
			hash.update("signText-v2".getBytes(StandardCharsets.UTF_8));
			for (SignEntity sign : signs.values()) {
				hash.updateInts(new int[] {sign.getX(), sign.getY(), sign.getZ()});
				hashSignFace(hash, sign.getFront());
				hash.update((byte) (sign.getBack() == null ? 0 : 1));
				if (sign.getBack() != null) hashSignFace(hash, sign.getBack());
			}
		}

		if (!itemFrames.isEmpty()) {
			hash.update("itemFrames-v2".getBytes(StandardCharsets.UTF_8));
			hash.updateInts(new int[] {itemFrames.size()});
			for (ItemFrameEntity frame : itemFrames) {
				Integer mapId = frame.getMapId();
				byte[] contentHash = mapId == null ? null : mapContentHash.apply(mapId);
				hash.updateInts(new int[] {frame.getX(), frame.getY(), frame.getZ(), frame.getDirection(),
						frame.getRotation(), frame.isGlow() ? 1 : 0, frame.isFilledMap() ? 1 : 0,
						mapId == null ? -1 : mapId, contentHash == null ? 0 : contentHash.length,
						frame.isInvisible() ? 1 : 0, frame.getItemRotation()});
				if (contentHash != null)
					hash.update(contentHash);
				Item item = frame.getItem();
				hash.update((item == null ? "" : item.id).getBytes(StandardCharsets.UTF_8));
				if (item != null) {
					DyedColorTag dye = item.getComponent(DyedColorTag.class);
					BannerPatternsTag patterns = item.getComponent(BannerPatternsTag.class);
					PotionContentsTag potion = item.getComponent(PotionContentsTag.class);
					hash.updateInts(new int[] {dye == null ? -1 : dye.color});
					hash.update((potion == null || potion.potion == null ? "" : potion.potion).getBytes(StandardCharsets.UTF_8));
					hash.update((patterns == null ? "" : patterns.toString()).getBytes(StandardCharsets.UTF_8));
				}
			}
		}

		// Entities and block entities whose appearance is not captured by block states.
		List<String> renderedEntities = describeRenderedEntities();
		if (!renderedEntities.isEmpty()) {
			hash.update("renderedEntities-v1".getBytes(StandardCharsets.UTF_8));
			hash.updateInts(new int[] {renderedEntities.size()});
			for (String entity : renderedEntities)
				hash.update((entity + '\n').getBytes(StandardCharsets.UTF_8));
		}
		return hash.digest();
	}

	/** Canonical, order-independent descriptions of every rendered entity that affects tile output. */
	List<String> describeRenderedEntities() {
		List<String> result = new ArrayList<>();
		for (PaintingEntity p : paintings)
			result.add("painting|" + position(p) + "|" + p.getId() + "|" + p.getMotive() + "|" + p.getDirection());
		for (ArmorStandEntity a : armorStands)
			result.add("armorStand|" + position(a) + "|" + a.getYaw() + "|" + a.getInvisible() + "|" + a.getNoBasePlate()
					+ "|" + a.isLeftHanded() + "|" + a.isShowArms() + "|" + a.getLeftArmPose() + "|" + a.getRightArmPose()
					+ "|" + describeItem(a.getFeetArmor()) + "|" + describeItem(a.getLegsArmor())
					+ "|" + describeItem(a.getChestArmor()) + "|" + describeItem(a.getHeadArmor())
					+ "|" + describeItem(a.getMainHandItem()) + "|" + describeItem(a.getOffHandItem()));
		for (BannerEntity b : banners.values())
			result.add("banner|" + position(b) + "|" + b.getBaseColor() + "|" + b.getPatterns());
		for (SkullEntity s : skulls.values())
			result.add("skull|" + position(s) + "|" + s.getSkullType() + "|" + s.getRotation() + "|" + s.getYOffset()
					+ "|" + s.getName() + "|" + s.getUUID() + "|" + s.getSkinURL());
		for (DecoratedPotEntity d : decoratedPots.values())
			result.add("decoratedPot|" + position(d) + "|" + d.getSherd1() + "|" + d.getSherd2() + "|" + d.getSherd3() + "|" + d.getSherd4());
		for (FlowerPotEntity f : flowerPots.values())
			result.add("flowerPot|" + position(f) + "|" + f.getItem() + "|" + f.getData());
		for (BedEntity b : beds.values())
			result.add("bed|" + position(b) + "|" + b.getColor());
		for (BeaconEntity b : beacons.values())
			result.add("beacon|" + position(b) + "|" + b.getLevels() + "|" + b.getPrimaryEffect() + "|" + b.getSecondaryEffect());
		for (CushionEntity c : cushions)
			result.add("cushion|" + c.localX() + "," + c.localY() + "," + c.localZ() + "|" + c.color());
		// Save order of entity lists can change without any visible difference.
		Collections.sort(result);
		return result;
	}

	private static String position(BlockEntity entity) {
		return entity.getX() + "," + entity.getY() + "," + entity.getZ();
	}

	private static String describeItem(Item item) {
		if (item == null)
			return "";
		StringBuilder result = new StringBuilder(String.valueOf(item.id)).append('#').append(item.damage);
		for (Object component : item.components) {
			if (component == null)
				continue;
			result.append(';');
			switch (component) {
				case DyedColorTag dye -> result.append("dye=").append(dye.color);
				case PotionContentsTag potion -> result.append("potion=").append(potion.potion);
				case BannerPatternsTag patterns -> result.append("patterns=").append(patterns.patterns());
				case ArmorTrimTag trim -> result.append("trim=").append(trim.material).append('/').append(trim.pattern);
				default -> result.append(component.getClass().getSimpleName());
			}
		}
		return result.toString();
	}
	
	public boolean usesQuartBiomes(int y) {
		if (biomes3d != null)
			return true;
		if (biomes != null)
			return false;
		Section section = sections[Math.clamp(y / SECTION_HEIGHT, 0, sections.length - 1)];
		return section != null && section.biomeIds.length == 64 && section.biomeIds[0] != null;
	}

	public boolean hasBiomeData() {
		if (biomes != null || biomes3d != null)
			return true;
		for (Section section : sections) {
			if (section != null) {
				for (String biome : section.biomeIds) {
					if (biome != null)
						return true;
				}
			}
		}
		return false;
	}

	/** Quart lookup for resolving an old chunk beside a newer chunk with separate final biomes. */
	public Biome getNoiseBiome(int x, int y, int z) {
		int clampedY = Math.clamp(y, 0, sections.length * SECTION_HEIGHT - 1);
		Section section = sections[clampedY / SECTION_HEIGHT];
		if (section != null && section.noiseBiomeIds != null) {
			int index = (((clampedY & 15) >> 2) * 4 + (z >> 2)) * 4 + (x >> 2);
			return Biomes.byId(section.noiseBiomeIds[index].substring(10));
		}
		return getBiome(x, y, z);
	}

	public Biome getBiome(final int x, int y, final int z) {
		if (biomes3d != null) { //1.15-1.17
			int xIndex = Math.floorDiv(x, 4);
			int yIndex = Math.clamp(Math.floorDiv(y, 4), 0, biomes3d[0].length - 1);
			int zIndex = Math.floorDiv(z, 4);

			return BiomesOld.byId(biomes3d[xIndex][yIndex][zIndex]);
		} else if (biomes != null) { //1.14 and older
			return BiomesOld.byId(biomes[x][z]);
		} else { //1.18+ (or 1.2 and older)
			y = Math.clamp(y, 0, sections.length * SECTION_HEIGHT - 1);
			final int sectionY = y / SECTION_HEIGHT;
			final int localY = y % SECTION_HEIGHT;

			Section s = sections[sectionY];
			if (s != null) {
				if (s.biomeIds.length == SECTION_SIZE)
					return Biomes.byId(s.biomeIds[(localY * SECTION_DEPTH + z) * SECTION_WIDTH + x].substring(10));
				int xIndex = Math.floorDiv(x, 4);
				int yIndex = Math.floorDiv(localY, 4);
				int zIndex = Math.floorDiv(z, 4);

				String id = s.biomeIds[(yIndex * 4 + zIndex) * 4 + xIndex];
				if (id != null) {
					return Biomes.byId(id.substring(10));
				} else { //hack to allow 1.2 and older worlds to still render
					return Biomes.THE_VOID;
				}
			} else {
				return Biomes.THE_VOID;
			}
		}
	}

	private static class Section {
		public int[] blockIds;
		public byte[] blockData;
		public BlockName[] blockNames;
		public BlockProperties[] blockStates;

		private String[] biomeIds;
		private String[] noiseBiomeIds;

		public byte[] skylight;
		public byte[] blocklight;

		public Section() {                    
			blockIds = new int[SECTION_SIZE];
			blockData = new byte[SECTION_SIZE];
			blockNames = new BlockName[SECTION_SIZE];
			blockStates = new BlockProperties[SECTION_SIZE];
			biomeIds = new String[64];

			skylight = new byte[SECTION_SIZE];
			blocklight = new byte[SECTION_SIZE];
		}
                
                public static int getIndex(int x, int y, int z) {
                    return x * SECTION_WIDTH * SECTION_WIDTH + y * SECTION_HEIGHT + z;
                }
	}

	//TODO: for versions newer than 1.13 can we switch to using sections without the blockId and blockData arrays?
//	private static class SectionNew {
//		public String[][][] blockNames;
//		public BlockProperties[][][] blockStates;
//
//		@Getter
//		private final String[] biomeIds;
//
//		public byte[][][] skylight;
//		public byte[][][] blocklight;
//
//		public SectionNew() {
//			blockNames = new String[SECTION_WIDTH][SECTION_HEIGHT][SECTION_DEPTH];
//			blockStates = new BlockProperties[SECTION_WIDTH][SECTION_HEIGHT][SECTION_DEPTH];
//			biomeIds = new String[64];
//
//			skylight = new byte[SECTION_WIDTH][SECTION_HEIGHT][SECTION_DEPTH];
//			blocklight = new byte[SECTION_WIDTH][SECTION_HEIGHT][SECTION_DEPTH];
//		}
//	}

	private static class BlockState {
		private final BlockName name;
		private final BlockProperties properties;

		private BlockState(String name, BlockProperties properties) {
			this.name = new BlockName(name);
			// Palette entries share properties across all matching blocks in the section.
			this.properties = BlockStateWrapper.isSlabName(name) || BlockStateWrapper.isStairsName(name)
					? BlockProperties.immutableCopyOf(properties.getProperties()) : properties;
		}
	}

	/** Shared by every position decoded from one block-state palette entry. */
	public static final class BlockName {
		@Getter
		private final String name;
		@Getter
		private final boolean air;
		@Getter
		private final boolean bed;
		private volatile ResolvedModels resolved;

		private BlockName(String name) {
			this.name = name;
			this.air = name.contains("minecraft:air") || name.contains("_air");
			this.bed = name.contains("_bed") && !name.contains("straw_bed");
		}

		public ResolvedModels resolve(BlockRegistry registry) {
			ResolvedModels models = resolved;
			return models != null && models.registry() == registry ? models : resolveUncached(registry);
		}

		private synchronized ResolvedModels resolveUncached(BlockRegistry registry) {
			// Adjacent chunks can look up this palette entry from different geometry workers.
			if (resolved == null || resolved.registry() != registry) {
				resolved = new ResolvedModels(registry, registry.getBlock(name), registry.getSingleVariantBlocks().getIfPresent(name));
			}
			return resolved;
		}
	}

	public record ResolvedModels(BlockRegistry registry, BlockStateWrapper wrapper, BlockStateModelsWeight singleVariant) {}

	private SignEntity.Face readSignFace(CompoundTag tag, boolean legacy) {
		ListTag messages = legacy ? null : NbtUtil.getChild(tag, "messages", ListTag.class);
		String color = NbtUtil.getString(tag, legacy ? "Color" : "color", "black");
		boolean glowing = NbtUtil.getByte(tag, legacy ? "GlowingText" : "has_glowing_text", (byte) 0) != 0;
		List<String> lines = new ArrayList<>(4);
		List<List<SignTextColor>> textColors = new ArrayList<>(4);
		for (int i = 0; i < 4; i++) {
			var line = new SignLine();
			if (legacy) {
				readLegacySignText(NbtUtil.getString(tag, "Text" + (i + 1), ""), line);
			} else {
				Tag message = messages == null ? null : NbtUtil.getChild(messages, i, Tag.class);
				if (dataVersion < NBT_TEXT_COMPONENTS_DATA_VERSION && message instanceof StringTag string) {
					readLegacySignText(string.getValue(), line);
				} else {
					appendSignText(message, line, -1);
				}
			}
			lines.add(line.text.toString());
			textColors.add(List.copyOf(line.colors));
		}
		return new SignEntity.Face(List.copyOf(lines), color, glowing, List.copyOf(textColors));
	}

	private static void hashSignFace(ChunkHashWriter digest, SignEntity.Face face) {
		byte[] dye = face.color().getBytes(StandardCharsets.UTF_8);
		digest.updateInts(new int[] {dye.length});
		digest.update(dye);
		digest.update((byte) (face.glowing() ? 1 : 0));
		for (int i = 0; i < face.lines().size(); i++) {
			byte[] line = face.lines().get(i).getBytes(StandardCharsets.UTF_8);
			digest.updateInts(new int[] {line.length});
			digest.update(line);
			if (i < face.textColors().size()) {
				var colors = face.textColors().get(i);
				digest.updateInts(new int[] {colors.size()});
				for (SignTextColor color : colors) digest.updateInts(new int[] {color.start(), color.end(), color.rgb()});
			} else {
				digest.updateInts(new int[] {0});
			}
		}
	}

	private static void readLegacySignText(String message, SignLine line) {
		String trimmed = message.stripLeading();
		if (trimmed.startsWith("\"") || trimmed.startsWith("{") || trimmed.startsWith("[")) {
			try {
				JsonNode component = OBJECT_READER.readTree(message);
				appendSignText(component, line, -1);
				return;
			} catch (JacksonException e) {
				// Older worlds can store literal text that starts with a JSON delimiter.
			}
		}
		line.append(message, -1);
	}

	private static int appendSignText(JsonNode component, SignLine line, int color) {
		if (component.isString()) {
			line.append(component.asString(), color);
		} else if (component.isArray()) {
			if (!component.isEmpty()) {
				// Later elements are siblings of the first component and inherit its style.
				color = appendSignText(component.get(0), line, color);
				for (int i = 1; i < component.size(); i++) appendSignText(component.get(i), line, color);
			}
		} else if (component.isObject()) {
			color = SignTextColor.parse(component.path("color").asString(""), color);
			line.append(component.path("text").asString(component.path("fallback").asString("")), color);
			for (JsonNode child : component.path("extra")) appendSignText(child, line, color);
		}
		return color;
	}

	private static int appendSignText(Tag component, SignLine line, int color) {
		if (component instanceof StringTag string) {
			line.append(string.getValue(), color);
		} else if (component instanceof ListTag list && !list.getValue().isEmpty()) {
			color = appendSignText(list.getValue().getFirst(), line, color);
			for (int i = 1; i < list.getValue().size(); i++) appendSignText(list.getValue().get(i), line, color);
		} else if (component instanceof CompoundTag compound) {
			// NBT wraps non-compound elements of mixed lists under an empty key.
			if (compound.getValue().size() == 1 && compound.contains("")) {
				return appendSignText(compound.get("", Tag.class), line, color);
			}
			color = SignTextColor.parse(NbtUtil.getString(compound, "color", ""), color);
			line.append(NbtUtil.getString(compound, "text", NbtUtil.getString(compound, "fallback", "")), color);
			ListTag extra = NbtUtil.getChild(compound, "extra", ListTag.class);
			if (extra != null) {
				for (Tag child : extra.getValue()) appendSignText(child, line, color);
			}
		}
		return color;
	}

	private static class SignLine {
		private final StringBuilder text = new StringBuilder();
		private final List<SignTextColor> colors = new ArrayList<>();

		private void append(String value, int color) {
			if (color >= 0 && !value.isEmpty()) {
				colors.add(new SignTextColor(text.length(), text.length() + value.length(), color));
			}
			text.append(value);
		}
	}
}
