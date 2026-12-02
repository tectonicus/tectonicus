/*
 * Copyright (c) 2026 Tectonicus contributors. All rights reserved.
 * This file is subject to the license terms in the LICENSE file.
 */

package tectonicus.util;

import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import tectonicus.Block;
import tectonicus.BlockIds;
import tectonicus.BlockTypeRegistry;
import tectonicus.BuildInfo;
import tectonicus.ItemRenderer;
import tectonicus.MemoryMonitor;
import tectonicus.Minecraft;
import tectonicus.PlayerIconAssembler;
import tectonicus.Portal;
import tectonicus.PortalColumn;
import tectonicus.TileRenderer;
import tectonicus.Version;
import tectonicus.blockTypes.Air;
import tectonicus.blockTypes.Banner;
import tectonicus.blockregistry.BlockRegistry;
import tectonicus.cache.ItemIconCache;
import tectonicus.cache.swap.HddObjectListReader;
import tectonicus.configuration.Configuration;
import tectonicus.configuration.Dimension;
import tectonicus.configuration.DimensionConfig;
import tectonicus.configuration.ImageFormat;
import tectonicus.configuration.LayerConfig;
import tectonicus.configuration.ViewerFont;
import tectonicus.configuration.ViewerTheme;
import tectonicus.configuration.WorldConfig;
import tectonicus.configuration.filter.PlayerFilter;
import tectonicus.configuration.filter.SignFilterType;
import tectonicus.itemmodeldefinitionregistry.ItemModelDefinition;
import tectonicus.itemmodeldefinitionregistry.ItemModelDefinitionRegistry;
import tectonicus.itemregistry.ItemLayers;
import tectonicus.itemregistry.ItemModel;
import tectonicus.itemregistry.ItemRegistry;
import tectonicus.rasteriser.Rasteriser;
import tectonicus.raw.ArmorTrimTag;
import tectonicus.raw.BannerPatternsTag;
import tectonicus.raw.BaseColorTag;
import tectonicus.raw.BeaconEntity;
import tectonicus.raw.BedEntity;
import tectonicus.raw.BlockProperties;
import tectonicus.raw.ContainerEntity;
import tectonicus.raw.ContainerKind;
import tectonicus.raw.CustomNameTag;
import tectonicus.raw.DyedColorTag;
import tectonicus.raw.EnchantmentTag;
import tectonicus.raw.EnchantmentsTag;
import tectonicus.raw.Item;
import tectonicus.raw.Player;
import tectonicus.raw.PotionContentsTag;
import tectonicus.raw.SpawnEggColors;
import tectonicus.raw.StoredEnchantmentsTag;
import tectonicus.texture.TexturePack;
import tectonicus.texture.ZipStack;
import tectonicus.world.Colors;
import tectonicus.world.PortalLinker;
import tectonicus.world.Sign;
import tectonicus.world.World;
import tectonicus.world.overlay.OverlayExporter;
import tectonicus.world.subset.WorldSubset;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.URL;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Scanner;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Supplier;

import static tectonicus.Version.VERSION_12;
import static tectonicus.Version.VERSION_13;
import static tectonicus.Version.VERSION_16;
import static tectonicus.Version.VERSION_26_2;
import static org.apache.commons.text.StringEscapeUtils.escapeHtml4;

@Slf4j
@UtilityClass
public class OutputResourcesUtil {
	/** Minecraft lists at most six pattern layers in a banner or shield tooltip. */
	static final int MAX_TOOLTIP_PATTERNS = 6;
	static final String MINECRAFT_THEME_STYLE = "minecraftTheme.css";
	static final String LEAFLET_TOOLTIP_STYLE = "tippy-light-theme.css";

	/** The Minecraft theme draws its controls with the Mac's Minecraft font, which can also draw the Minecraft text. */
	static boolean usesMacsMinecraftFont(Configuration config) {
		return config.getTheme() == ViewerTheme.MINECRAFT || config.getFont() == ViewerFont.MACSMINECRAFT;
	}

	/** A pattern layer line in an item tooltip, with the pattern and color for when the translation is missing */
	public record TooltipPattern(String key, String pattern, String color) {
	}

	public static void outputSigns(File outputFile, File signListFile, tectonicus.configuration.DimensionConfig map) {
		outputSigns(outputFile, signListFile, map, null);
	}

	public static void outputSigns(File outputFile, File signListFile, tectonicus.configuration.DimensionConfig map, WorldViewerAssets viewerAssets) {
		HddObjectListReader<Sign> signs = null;
		try {
			signs = new HddObjectListReader<>(signListFile);
			outputSigns(outputFile, signs, map, viewerAssets);
		} catch (Exception e) {
			log.error("Exception: ", e);
		} finally {
			if (signs != null) signs.close();
		}
	}

	private static void outputSigns(File signFile, HddObjectListReader<Sign> signs, tectonicus.configuration.DimensionConfig map, WorldViewerAssets viewerAssets) throws Exception {
		log.info("Exporting signs to {}", signFile.getAbsolutePath());

		try (JsArrayWriter jsWriter = new JsArrayWriter(signFile, map.getJavascriptId() + "_signData")) {
			WorldSubset worldSubset = map.getWorldSubset();
			var json = FileUtils.getOBJECT_MAPPER();
			Sign sign = new Sign();
			while (signs.hasNext()) {
				signs.read(sign);
				if (!worldSubset.containsBlock(sign.getX(), sign.getY(), sign.getZ())) continue;
				boolean obey = map.getSignFilter().getType() == SignFilterType.OBEY;
				List<String> lines = obey
						? List.of("", "OBEY", "", "") : List.of(sign.getText(0), sign.getText(1), sign.getText(2), sign.getText(3));

				Map<String, String> signArgs = new HashMap<>();

				final float worldX = sign.getX() + 0.5f;
				final float worldY = sign.getY();
				final float worldZ = sign.getZ() + 0.5f;

				String posStr = "new WorldCoord(" + worldX + ", " + worldY + ", " + worldZ + ")";
				signArgs.put("worldPos", posStr);
				signArgs.put("message", json.writeValueAsString(String.join("/n", lines)));
				if (viewerAssets != null) {
					signArgs.put("background", json.writeValueAsString(viewerAssets.addSignBackground(sign.getBlockName())));
				}
				if (!obey) {
					Colors dye = sign.getDye();
					int darkColor = dye.getDarkTextColor();
					signArgs.put("color", Integer.toString(sign.isGlowing() ? dye.getTextColor() : darkColor));
					if (sign.isGlowing()) {
						signArgs.put("outlineColor", Integer.toString(dye.getGlowingTextOutline()));
					}
					if (sign.getTextColors().stream().anyMatch(line -> !line.isEmpty())) {
						signArgs.put("textColors", json.writeValueAsString(sign.getTextColors()));
					}
				}
				for (int i = 0; i < lines.size(); i++) {
					String line = lines.get(i);
					signArgs.put("text" + (i + 1), json.writeValueAsString(line));
					if (viewerAssets != null) viewerAssets.addText(line);
				}
				jsWriter.write(signArgs);
			}
		}
	}

	public static void outputPlayers(File playersFile, File imagesDir, tectonicus.configuration.DimensionConfig map, List<Player> players, PlayerIconAssembler playerIconAssembler) {
		outputPlayers(playersFile, imagesDir, map, players, playerIconAssembler, null);
	}

	public static void outputPlayers(File playersFile, File imagesDir, tectonicus.configuration.DimensionConfig map, List<Player> players,
			PlayerIconAssembler playerIconAssembler, WorldViewerAssets viewerAssets) {
		try {
			Files.deleteIfExists(playersFile.toPath());
		} catch (IOException e) {
			log.error("Exception: ", e);
		}

		FileUtils.ensureExists(imagesDir);

		log.info("Exporting players to {}", playersFile.getAbsolutePath());

		int numOutput = 0;
		try (JsArrayWriter jsWriter = new JsArrayWriter(playersFile, map.getJavascriptId() + "_playerData")) {

			PlayerFilter playerFilter = map.getPlayerFilter();
			WorldSubset worldSubset = map.getWorldSubset();
			for (Player player : players) {
				if (player.isInDimension(map.getDimensionInfo()) && playerFilter.passesFilter(player)) {
					Vector3d position = player.getPosition();
					if (worldSubset.containsBlock(position.x, position.y, position.z)) {
						log.debug("\texporting {}", player.getName());

						Map<String, String> args = new HashMap<>();

						Vector3d pos = player.getPosition();
						args.put("name", FileUtils.getOBJECT_MAPPER().writeValueAsString(player.getDisplayName()));
						if (player.isDefaultPlayerName()) args.put("defaultPlayerName", "true");

						String posStr = "new WorldCoord(" + pos.x + ", " + pos.y + ", " + pos.z + ")";
						args.put("worldPos", posStr);

						args.put("health", "" + player.getHealth());
						args.put("food", "" + player.getFood());
						args.put("air", "" + player.getAir());

						args.put("xpLevel", "" + player.getXpLevel());
						args.put("xpTotal", "" + player.getXpTotal());
						if (map.isShowPlayerInventories()) {
							args.put("inventory", outputItems(player.getInventory(), viewerAssets));
							args.put("enderChestInventory", outputItems(player.getEnderChestInventory(), viewerAssets));
						}

						jsWriter.write(args);

						if (!player.isDefaultPlayerName()) {
							File iconFile = new File(imagesDir, player.getName() + ".png");
							playerIconAssembler.writeIconAsync(player, iconFile);
						}

						numOutput++;
					}
				}
			}
		} catch (Exception e) {
			log.error("Exception: ", e);
		}
		log.debug("Exported {} players", numOutput);
	}

	public static void outputBeds(File exportDir, tectonicus.configuration.DimensionConfig map, List<Player> players, Queue<BedEntity> beds) {
		File bedsFile = new File(exportDir, "beds.js");
		try {
			Files.deleteIfExists(bedsFile.toPath());
		} catch (IOException e) {
			log.error("Exception: ", e);
		}

		log.info("Exporting beds to {}", bedsFile.getAbsolutePath());

		int numOutput = 0;

		try (JsArrayWriter jsWriter = new JsArrayWriter(bedsFile, map.getJavascriptId() + "_bedData")) {

			if (map.getDimension() == Dimension.OVERWORLD) // Beds only exist in the overworld dimension
			{
				WorldSubset worldSubset = map.getWorldSubset();
				PlayerFilter filter = map.getPlayerFilter();
				for (Player player : players) {
					if (filter.isShowBeds() && filter.passesFilter(player) && player.getSpawnDimension() == Dimension.OVERWORLD && player.getSpawnPosition() != null) {
						Map<String, String> bedArgs = new HashMap<>();

						Vector3l spawn = player.getSpawnPosition();

						if (worldSubset.containsBlock(spawn.x, spawn.y, spawn.z)) {
							log.debug("\texporting {}'s bed", player.getName());

							bedArgs.put("playerName", FileUtils.getOBJECT_MAPPER().writeValueAsString(player.getDisplayName()));
							if (player.isDefaultPlayerName()) bedArgs.put("defaultPlayerName", "true");

							String posStr = "new WorldCoord(" + spawn.x + ", " + spawn.y + ", " + spawn.z + ")";
							bedArgs.put("worldPos", posStr);
							
							if (!beds.isEmpty()) {
								for (BedEntity bed : beds) {
									if (bed.getX() == spawn.x && bed.getY() == spawn.y && bed.getZ() == spawn.z) {
										bedArgs.put("color", "\"" + Colors.byId(bed.getColor()).getName() + "\"");
									}
								}
							} else {
								bedArgs.put("color", "\"red\"");
							}

							jsWriter.write(bedArgs);
							numOutput++;
						}
					}
				}
			}
		} catch (Exception e) {
			log.error("Exception: ", e);
		}

		log.debug("Exported {} beds", numOutput);
	}

	public static void outputRespawnAnchors(File exportDir, tectonicus.configuration.DimensionConfig map, List<Player> players) {
		File anchorsFile = new File(exportDir, "respawnAnchors.js");
		try {
			Files.deleteIfExists(anchorsFile.toPath());
		} catch (IOException e) {
			log.error("Exception: ", e);
		}

		log.info("Exporting respawn anchors to {}", anchorsFile.getAbsolutePath());

		int numOutput = 0;

		try (JsArrayWriter jsWriter = new JsArrayWriter(anchorsFile, map.getJavascriptId() + "_respawnAnchorData")) {

			if (map.getDimension() == Dimension.NETHER) // Respawn anchors only work in the nether dimension
			{
				WorldSubset worldSubset = map.getWorldSubset();
				PlayerFilter filter = map.getPlayerFilter();
				for (Player player : players) {
					if (filter.isShowRespawnAnchors() && filter.passesFilter(player) && player.getSpawnDimension() == Dimension.NETHER && player.getSpawnPosition() != null) {
						Map<String, String> anchorArgs = new HashMap<>();

						Vector3l spawn = player.getSpawnPosition();

						if (worldSubset.containsBlock(spawn.x, spawn.y, spawn.z)) {
							log.debug("\texporting {}'s respawn anchor", player.getName());

							anchorArgs.put("playerName", FileUtils.getOBJECT_MAPPER().writeValueAsString(player.getDisplayName()));
							if (player.isDefaultPlayerName()) anchorArgs.put("defaultPlayerName", "true");

							String posStr = "new WorldCoord(" + spawn.x + ", " + spawn.y + ", " + spawn.z + ")";
							anchorArgs.put("worldPos", posStr);


							jsWriter.write(anchorArgs);
							numOutput++;
						}
					}
				}
			}
		} catch (Exception e) {
			log.error("Exception: ", e);
		}

		log.debug("Exported {} respawn anchors", numOutput);
	}

	public static List<Portal> outputPortals(File outFile, File portalListFile, DimensionConfig map) {
		return outputPortals(outFile, portalListFile, map, (Supplier<PortalLinker>) null);
	}

	public static List<Portal> outputPortals(File outFile, File portalListFile, DimensionConfig map, World world) {
		return outputPortals(outFile, portalListFile, map, world == null ? null : () -> PortalLinker.forWorld(world));
	}

	public static List<Portal> outputPortals(File outFile, File portalListFile, DimensionConfig map, Supplier<PortalLinker> linkerFactory) {
		log.info("Exporting portals...");
		HddObjectListReader<PortalColumn> portalsIn = null;
		try (JsArrayWriter jsWriter = new JsArrayWriter(outFile, map.getJavascriptId() + "_portalData")) {
			portalsIn = new HddObjectListReader<>(portalListFile);
			List<PortalColumn> columns = new ArrayList<>();
			while (portalsIn.hasNext()) {
				var column = new PortalColumn();
				portalsIn.read(column);
				columns.add(column);
			}

			List<Portal> visiblePortals = Portal.groupColumns(columns);
			PortalLinker linker = null;
			if (linkerFactory != null && !visiblePortals.isEmpty()) {
				try {
					linker = linkerFactory.get();
				} catch (RuntimeException e) {
					log.warn("Could not open portal search terrain. Exporting markers without jump links.", e);
				}
			}
			List<Portal> portals = new ArrayList<>();
			Set<String> exportedIds = new HashSet<>();
			var mapper = FileUtils.getOBJECT_MAPPER();
			for (Portal visible : visiblePortals) {
				var link = linker == null ? new PortalLinker.Link(visible, null, null) : linker.resolve(visible);
				if (link.id() != null && !exportedIds.add(link.id()))
					continue;
				Portal portal = link.portal();
				portals.add(portal);
				Vector3d position = portal.position();
				String worldPos = "new WorldCoord(" + position.x + ", " + position.y + ", " + position.z + ")";
				Map<String, String> args = new LinkedHashMap<>();
				args.put("worldPos", worldPos);
				args.put("entryPos", mapper.writeValueAsString(portal.entryPos()));
				args.put("columns", mapper.writeValueAsString(portal.columns()));
				args.put("id", mapper.writeValueAsString(link.id()));
				args.put("destinationId", mapper.writeValueAsString(link.destinationId()));
				jsWriter.write(args);
			}
			log.debug("Exported {} portals", portals.size());
			return portals;
		} catch (Exception e) {
			log.error("Could not export portals", e);
			return List.of();
		} finally {
			if (portalsIn != null)
				portalsIn.close();
		}
	}

	public static void outputViews(File outputFile, File viewsListFile, tectonicus.configuration.DimensionConfig map) {
		HddObjectListReader<Sign> viewsIn = null;
		try {
			viewsIn = new HddObjectListReader<>(viewsListFile);
			outputViews(outputFile, viewsIn, map);
		} catch (Exception e) {
			log.error("Exception: ", e);
		} finally {
			if (viewsIn != null)
				viewsIn.close();
		}
	}

	private static void outputViews(File viewsFile, HddObjectListReader<Sign> views, tectonicus.configuration.DimensionConfig map) throws IOException {
		log.info("Exporting views...");

		Files.deleteIfExists(viewsFile.toPath());

		try (JsArrayWriter jsWriter = new JsArrayWriter(viewsFile, map.getJavascriptId() + "_viewData")) {
			Sign sign = new Sign();
			while (views.hasNext()) {
				views.read(sign);

				Map<String, String> viewArgs = new HashMap<>();

				final float worldX = sign.getX() + 0.5f;
				final float worldY = sign.getY();
				final float worldZ = sign.getZ() + 0.5f;

				String posStr = "new WorldCoord(" + worldX + ", " + worldY + ", " + worldZ + ")";
				viewArgs.put("worldPos", posStr);

				StringBuilder text = new StringBuilder();
				for (int i = 0; i < 4; i++) {
					if (!sign.getText(i).startsWith("#")) {
						text.append(sign.getText(i)).append(" ");
					}
				}

				viewArgs.put("text", FileUtils.getOBJECT_MAPPER().writeValueAsString(text.toString().trim()));

				ImageFormat imageFormat = map.getViewConfig().getImageFormat();
				String filename = "Scripts/" + map.getId() + "/Views/View_" + sign.getX() + "_" + sign.getY() + "_" + sign.getZ() + "." + imageFormat.getExtension();
				viewArgs.put("imageFile", "\"" + filename + "\"");

				if (map.getWorldSubset().containsBlock(sign.getX(), sign.getY(), sign.getZ())) {
					jsWriter.write(viewArgs);
				}
			}
		} catch (Exception e) {
			log.error("Exception: ", e);
		}
	}

	public static void outputContainers(File containerFile, tectonicus.configuration.DimensionConfig map, ConcurrentLinkedQueue<ContainerEntity> containerList) {
		outputContainers(containerFile, map, containerList, null);
	}

	public static void outputContainers(File containerFile, tectonicus.configuration.DimensionConfig map,
			ConcurrentLinkedQueue<ContainerEntity> containerList, WorldViewerAssets viewerAssets) {
		log.info("Exporting containers to {}", containerFile.getAbsolutePath());

		try {
			Files.deleteIfExists(containerFile.toPath());
		} catch (IOException e) {
			log.error("Exception: ", e);
		}

		try (JsArrayWriter jsWriter = new JsArrayWriter(containerFile, map.getJavascriptId() + "_containerData")) {
			WorldSubset worldSubset = map.getWorldSubset();
			Set<ContainerEntity> exported = new HashSet<>();
			for (ContainerEntity entity : containerList) {
				if (exported.contains(entity) || !worldSubset.containsBlock(entity.getX(), entity.getY(), entity.getZ())) continue;
				ContainerEntity partner = findContainerPartner(entity, containerList, exported, worldSubset);
				if (partner != null && "left".equals(entity.getType())) continue;
				exported.add(entity);
				if (partner != null) exported.add(partner);

				float worldX = entity.getX() + 0.5f;
				float worldY = entity.getY();
				float worldZ = entity.getZ() + 0.5f;
				Map<String, String> containerArgs = new HashMap<>();

				StringBuilder items = new StringBuilder("[\r\n");
				WorldViewerAssets inventoryAssets = entity.isEnderChest() ? null : viewerAssets;
				for (var item : entity.getItems()) items.append(outputItem(item, false, inventoryAssets));
				if (partner != null) {
					for (var item : partner.getItems()) items.append(outputItem(item, true, inventoryAssets));
				}
				items.append("\t\t]");
                                
				containerArgs.put("worldPos", "new WorldCoord(" + worldX + ", " + worldY + ", " + worldZ + ")");
				containerArgs.put("containerType", "\"" + entity.getContainerKind().getId() + "\"");
				if (entity.getShulkerColor() != null) containerArgs.put("shulkerColor", "\"" + entity.getShulkerColor() + "\"");
				if (entity.isEnderChest()) {
					containerArgs.put("enderChest", "true");
				}
				String name = entity.getCustomName();
				if (entity.isDefaultName()) {
					ContainerKind kind = entity.getContainerKind();
					boolean large = kind.isChest() && (partner != null || "left".equals(entity.getType()) || "right".equals(entity.getType()));
					name = (large ? "Large " : "") + kind.getDisplayName();
					String nameKey = switch (kind) {
						case CHEST -> large ? "container.chestDouble" : "container.chest";
						case TRAPPED_CHEST -> large ? "tectonicus.container.largeTrappedChest" : "block.minecraft.trapped_chest";
						case ENDER_CHEST -> "container.enderchest";
						case BARREL -> "container.barrel";
						case SHULKER_BOX -> "container.shulkerBox";
					};
					containerArgs.put("nameKey", FileUtils.getOBJECT_MAPPER().writeValueAsString(nameKey));
				} else if (entity.isEnderChest()) {
					containerArgs.put("nameKey", "null");
				}
				containerArgs.put("name", FileUtils.getOBJECT_MAPPER().writeValueAsString(name));
				if (inventoryAssets != null) inventoryAssets.addText(name);
				containerArgs.put("items", items.toString());
				if (partner != null) {
					containerArgs.put("large", "true");
				}
				jsWriter.write(containerArgs);
			}
		} catch (Exception e) {
			log.error("Exception: ", e);
		}
	}
	
	private static ContainerEntity findContainerPartner(ContainerEntity entity, Queue<ContainerEntity> entities,
			Set<ContainerEntity> exported, WorldSubset subset) {
		if (!entity.getContainerKind().isChest() || "single".equals(entity.getType()) || entity.getFacing() == null) return null;
		int dx = switch (entity.getFacing()) { case "north" -> -1; case "south" -> 1; default -> 0; };
		int dz = switch (entity.getFacing()) { case "east" -> -1; case "west" -> 1; default -> 0; };
		if (dx == 0 && dz == 0) return null;
		boolean legacy = entity.getType() == null;
		if ("left".equals(entity.getType())) { dx = -dx; dz = -dz; }
		for (ContainerEntity candidate : entities) {
			if (candidate == entity || exported.contains(candidate) || candidate.getContainerKind() != entity.getContainerKind()
					|| candidate.getY() != entity.getY() || !java.util.Objects.equals(candidate.getFacing(), entity.getFacing())
				|| !subset.containsBlock(candidate.getX(), candidate.getY(), candidate.getZ())) continue;
			boolean adjacent = candidate.getX() == entity.getX() + dx && candidate.getZ() == entity.getZ() + dz;
			if (legacy) {
				adjacent |= candidate.getX() == entity.getX() - dx && candidate.getZ() == entity.getZ() - dz;
				if (adjacent && candidate.getType() == null) return candidate;
			} else if (adjacent && ("left".equals(entity.getType()) ? "right" : "left").equals(candidate.getType())) return candidate;
		}
		return null;
	}

	public static void outputBeacons(File beaconFile, tectonicus.configuration.DimensionConfig map, Queue<BeaconEntity> beacons) {
		outputBeacons(beaconFile, map, beacons, null);
	}

	public static void outputBeacons(File beaconFile, tectonicus.configuration.DimensionConfig map, Queue<BeaconEntity> beacons,
			WorldViewerAssets viewerAssets) {
		log.info("Exporting beacons to {}", beaconFile.getAbsolutePath());
		
		try {
			Files.deleteIfExists(beaconFile.toPath());
		} catch (IOException e) {
			log.error("Exception: ", e);
		}
		
		try (JsArrayWriter jsWriter = new JsArrayWriter(beaconFile, map.getJavascriptId() + "_beaconData")) {
			WorldSubset worldSubset = map.getWorldSubset();
			for (BeaconEntity beacon : beacons) {
				float worldX = beacon.getX() + 0.5f;
				float worldY = beacon.getY();
				float worldZ = beacon.getZ() + 0.5f;
				
				Map<String, String> beaconArgs = new HashMap<>();
				beaconArgs.put("worldPos", "new WorldCoord(" + worldX + ", " + worldY + ", " + worldZ + ")");
				beaconArgs.put("levels", Integer.toString(beacon.getLevels()));
				String primaryEffect = beacon.getPrimaryEffect().name().toLowerCase(Locale.ROOT);
				String secondaryEffect = beacon.getSecondaryEffect().name().toLowerCase(Locale.ROOT);
				beaconArgs.put("primaryEffect", "\"" + primaryEffect + "\"");
				beaconArgs.put("secondaryEffect", "\"" + secondaryEffect + "\"");
				
				if (worldSubset.containsBlock(beacon.getX(), beacon.getY(), beacon.getZ())) {
					jsWriter.write(beaconArgs);
					if (viewerAssets != null && beacon.getLevels() > 0) {
						viewerAssets.addBeaconEffect(primaryEffect);
						viewerAssets.addBeaconEffect(secondaryEffect);
					}
				}
			}
		} catch (Exception e) {
			log.error("Exception: ", e);
		}
	}
        
	private static String outputItems(List<Item> items, WorldViewerAssets viewerAssets) {
		StringBuilder result = new StringBuilder("[");
		for (Item item : items)
			result.append(outputItem(item, false, viewerAssets));
		return result.append("]").toString();
	}

        /** @return the translation key of a shield's name with a base color, such as "Orange Shield" */
        static String shieldNameKey(String itemId, String baseColor) {
                String[] id = itemId.split(":", 2);
                return id.length < 2 ? "item.minecraft." + itemId + "." + baseColor
                                : "item." + id[0] + "." + id[1] + "." + baseColor;
        }

        private static String outputItem(Item item, boolean isLeft, WorldViewerAssets viewerAssets) {
                String result = "\t\t\t{ id: " + FileUtils.getOBJECT_MAPPER().writeValueAsString(item.id) + ", ";

                CustomNameTag customNameTag = item.getComponent(CustomNameTag.class);
                if (customNameTag != null) {
                        if (customNameTag.name != null) {
                                result += "customName: " + FileUtils.getOBJECT_MAPPER().writeValueAsString(customNameTag.name) + ", ";
                        }
                }

                DyedColorTag dyedColorTag = item.getComponent(DyedColorTag.class);
                if (dyedColorTag != null) {
                        result += "color: " + dyedColorTag.color + ", ";
                }
                
                int slot = item.slot;
                slot += isLeft ? 3 * 9 : 0;
                result += "count: " + item.count + ", slot: " + slot + ", ";
                
                PotionContentsTag potionContents = item.getComponent(PotionContentsTag.class);
                if (potionContents != null && potionContents.potion != null) {
                        result += "components: { potionContents: { potion: \"" + potionContents.potion + "\" } }, ";
                }
                
                // Banners and shields list their pattern layers, and a shield made with a banner is named after its color.
                BaseColorTag baseColorTag = item.getComponent(BaseColorTag.class);
                if (baseColorTag != null) {
                        String baseColor = Banner.dyeName(baseColorTag.color());
                        result += "baseColor: " + FileUtils.getOBJECT_MAPPER().writeValueAsString(baseColor) + ", ";
                        if (viewerAssets != null)
                                viewerAssets.addTranslationKey(shieldNameKey(item.id, baseColor));
                }
                BannerPatternsTag patternsTag = item.getComponent(BannerPatternsTag.class);
                if (patternsTag != null && !patternsTag.patterns().isEmpty()) {
                        List<TooltipPattern> layers = new ArrayList<>();
                        for (Banner.Pattern pattern : patternsTag.patterns().subList(0, Math.min(patternsTag.patterns().size(), MAX_TOOLTIP_PATTERNS))) {
                                String key = Banner.patternTranslationKey(pattern);
                                layers.add(new TooltipPattern(key, Banner.patternName(pattern.getPattern()),
                                                Banner.dyeName(pattern.getColor())));
                                if (viewerAssets != null)
                                        viewerAssets.addTranslationKey(key);
                        }
                        result += "patterns: " + FileUtils.getOBJECT_MAPPER().writeValueAsString(layers) + ", ";
                }

                ArmorTrimTag trimTag = item.getComponent(ArmorTrimTag.class);
                if (trimTag != null) {
                        result += "trim: { pattern: \"" + trimTag.pattern + "\", material: \"" + trimTag.material + "\" }, ";
                }
                
                List<EnchantmentTag> enchantments = null;
                
                EnchantmentsTag enchantmentsTag = item.getComponent(EnchantmentsTag.class);
                if (enchantmentsTag != null) {
                        enchantments = enchantmentsTag.enchantments;
                }
                StoredEnchantmentsTag storedEnchantmentsTag = item.getComponent(StoredEnchantmentsTag.class);
                if (storedEnchantmentsTag != null) {
                        enchantments = storedEnchantmentsTag.enchantments;
                }
                
                if (enchantments != null) {
                        result += "enchantments: [";
                        for (var enchantment : enchantments) {
                                result += "{ id: \"" + enchantment.id + "\", level: " + enchantment.level.toString() + " }, ";
                        }
                        result += "], ";
                }

                if (viewerAssets != null && item.count > 0 && !"minecraft:air".equals(item.id)) {
                        viewerAssets.addItem(item.id, customNameTag == null ? null : customNameTag.name,
                                dyedColorTag != null && dyedColorTag.color != 0,
                                potionContents == null ? null : potionContents.potion, trimTag, enchantments);
                        String bannerIcon = viewerAssets.addBannerIcon(item);
                        if (bannerIcon != null)
                                result += "bannerIcon: " + FileUtils.getOBJECT_MAPPER().writeValueAsString(bannerIcon) + ", ";
                }

                result += "},\r\n";
                
                return result;
        }

	public static void outputInventoryItemIcons(File imagesDir, Rasteriser rasteriser, TexturePack texturePack, BlockTypeRegistry blockTypeRegistry, BlockRegistry blockRegistry, ItemRegistry itemRegistry, ItemModelDefinitionRegistry itemModelDefinitionRegistry) {
		outputInventoryItemIcons(imagesDir, rasteriser, texturePack, blockTypeRegistry, blockRegistry, itemRegistry, itemModelDefinitionRegistry, "");
	}

	public static void outputInventoryItemIcons(File imagesDir, Rasteriser rasteriser, TexturePack texturePack, BlockTypeRegistry blockTypeRegistry, BlockRegistry blockRegistry, ItemRegistry itemRegistry, ItemModelDefinitionRegistry itemModelDefinitionRegistry, String renderOptions) {
		outputInventoryItemIcons(imagesDir, rasteriser, texturePack, blockTypeRegistry, blockRegistry, itemRegistry,
				itemModelDefinitionRegistry, renderOptions, new WorldViewerAssets());
	}

	public static void outputInventoryItemIcons(File imagesDir, Rasteriser rasteriser, TexturePack texturePack,
			BlockTypeRegistry blockTypeRegistry, BlockRegistry blockRegistry, ItemRegistry itemRegistry,
			ItemModelDefinitionRegistry itemModelDefinitionRegistry, String renderOptions, WorldViewerAssets viewerAssets) {
		if (texturePack.getVersion().getNumVersion() <= VERSION_12.getNumVersion()) {
			// Old jars use different item names and model formats. Render only the items found in this world.
			log.info("Rendering icons for inventory items with a pre-1.13 jar");
			try {
				File itemIconDir = new File(imagesDir, "Items");
				Files.createDirectories(itemIconDir.toPath());
				new LegacyItemIcons(texturePack, blockTypeRegistry, new ItemRenderer(rasteriser), itemIconDir).render(viewerAssets.itemIds());
			} catch (Exception e) {
				log.error("Unable to render legacy inventory item icons", e);
			}
			return;
		}
		
		log.info("Rendering icons for inventory items");
		long startTime = System.nanoTime();
		try {
			ItemRenderer itemRenderer = new ItemRenderer(rasteriser);
			File itemIconDir = new File(imagesDir, "Items");
			Files.createDirectories(itemIconDir.toPath());
			ItemIconCache cache = new ItemIconCache(itemIconDir.toPath(), texturePack.getZipStack(),
					renderOptions == null ? null : rasteriser.getClass().getName() + "\n" + renderOptions
							+ "\noldColorPalette=" + Minecraft.useOldColorPalette());
			Set<String> itemNames = new HashSet<>(itemRegistry.getModels().keySet());
			itemNames.addAll(itemModelDefinitionRegistry.getModelDefinitions().keySet());
			itemNames.addAll(viewerAssets.bannerIcons().values());
			Set<String> reusedIcons = cache.prepare(itemNames);
			Set<String> failedIcons = new HashSet<>();
			log.info("Reusing {} cached inventory item icons", reusedIcons.size());
			Set<String> renderedEntityItems = new HashSet<>();
			Map<String, String> itemIconAliases = new HashMap<>();
			
                        for (Map.Entry<String, ItemModelDefinition> entry : itemModelDefinitionRegistry.getModelDefinitions().entrySet()) {
                            try {
                                final String entryKey = entry.getKey();
				if (reusedIcons.contains(entryKey)) {
					renderedEntityItems.add(entryKey);
					continue;
				}
				final ItemModelDefinition itemModelDefinition = entry.getValue().getInventoryModel();
                                File outFile = new File(itemIconDir, entryKey + ".png");

                                System.out.print("\tRendering icon for: " + entryKey + "                    \r"); //prints a carriage return after line
                                log.trace("\tRendering icon for: " + entryKey);

								if (entryKey.endsWith("_bed")) {
									if (texturePack.getVersion().getNumVersion() >= VERSION_26_2.getNumVersion()) {
										itemRenderer.renderBed(outFile, blockRegistry, texturePack, "minecraft:" + entryKey);
									}
									continue;
								}

				if ("minecraft:special".equals(itemModelDefinition.getType()) || "special".equals(itemModelDefinition.getType())) {
					String blockName = "minecraft:" + entryKey;
					if (blockTypeRegistry != null && !(blockTypeRegistry.find(blockName) instanceof tectonicus.blockTypes.Air)) {
						itemRenderer.renderItem(outFile, blockTypeRegistry, blockRegistry, texturePack, blockName, itemModelDefinition.getBase());
					} else if (blockRegistry.getBlock(blockName) != null) {
						itemRenderer.renderInventoryBlockState(outFile, blockRegistry, texturePack, blockName, itemModelDefinition.getBase());
					} else if ("minecraft:shield".equals(itemModelDefinition.getInnerModel().getType())) {
						itemRenderer.renderShield(outFile, blockRegistry, texturePack, itemModelDefinition.getBase());
					} else {
						continue;
					}
					renderedEntityItems.add(entryKey);
					continue;
				}

                                String modelName = itemModelDefinition.getModelName();
                                
                                if (modelName == null) {
                                    continue;
                                }
                                
                                if (modelName.startsWith("minecraft:block")) {
                                        itemRenderer.renderInventoryBlockModel(outFile, blockRegistry, texturePack, modelName);
                                        renderedEntityItems.add(entryKey);
                                }
                                else if (modelName.startsWith("minecraft:item")) {
					// Definitions can reuse another item's model without having their own model file.
					String sourceName = modelName.substring("minecraft:item/".length());
					if (!entryKey.equals(sourceName))
						itemIconAliases.put(entryKey, sourceName);
                                }
                            } catch (Exception e) {
                                log.error("Unable to render item icon for {}", entry.getKey(), e);
				failedIcons.add(entry.getKey());
                            }
                        }
                        
			for (Map.Entry<String, ItemModel> entry : itemRegistry.getModels().entrySet()) {
				try {
				final String entryKey = entry.getKey();
				if (renderedEntityItems.contains(entryKey) || reusedIcons.contains(entryKey))
					continue;
				final ItemModel itemModel = entry.getValue();
				final ItemModel ultimatePredecessorModel = itemRegistry.findUltimatePredecessor(itemModel);
				File outFile = new File(itemIconDir, entryKey + ".png");
				
				System.out.print("\tRendering icon for: " + entryKey + "                    \r"); //prints a carriage return after line
				log.trace("\tRendering icon for: " + entryKey);
				String modelName = ultimatePredecessorModel.getParent();
				
				if (entryKey.endsWith("_bed")) {
					modelName = "minecraft:" + entryKey;
					itemRenderer.renderBed(outFile, blockTypeRegistry, texturePack, modelName);
					continue;
				}
				
				// Entity items can have no renderable parent model in 1.21.4+.
				if (modelName == null && blockTypeRegistry != null
						&& !(blockTypeRegistry.find("minecraft:" + entryKey) instanceof tectonicus.blockTypes.Air)) {
					itemRenderer.renderItem(outFile, blockTypeRegistry, blockRegistry, texturePack,
							"minecraft:" + entryKey, "minecraft:item/" + entryKey);
					continue;
				}

				if (modelName == null) {
					//TODO: multiple models now no longer have parent models because of the new item model definitions
					//System.out.println("Models with no parent: " + entryKey);
					// Do not crash for blocks without parent (Air)
					continue;
				}
				
				// Some items need special handling (shulker boxes, mob heads, banners, etc.)
				if (modelName.endsWith("builtin/entity")) {  //TODO: this doesn't appear to exist anymore with 1.21.4
					modelName = "minecraft:" + entryKey;
					String baseModel = "minecraft:item/" + entryKey;
					itemRenderer.renderItem(outFile, blockTypeRegistry, blockRegistry, texturePack, modelName, baseModel);
					continue;
				}
                                
                                // Items that are just 2d textures
                                if (modelName.endsWith("builtin/generated")) {
                                        final Map<String, String> textures = itemRegistry.findTextures(itemModel);
                                        if (textures == null) {
                                                // Textureless generated models are parent templates, not renderable items.
                                                continue;
                                        }
					if (entryKey.endsWith("_spawn_egg")) {
						// Before 1.21.5 the egg is two grey layers that Minecraft colours in code
						List<BufferedImage> eggLayers = new ArrayList<>();
						for (String layerKey : List.of("layer0", "layer1")) {
							if (textures.containsKey(layerKey))
								eggLayers.add(ItemLayers.load(texturePack, blockRegistry, layerKey, textures.get(layerKey)));
						}
						if (eggLayers.size() == 2) {
							BufferedImage egg = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
							var graphics = egg.createGraphics();
							try {
								for (BufferedImage layer : SpawnEggColors.tint("minecraft:" + entryKey, eggLayers))
									graphics.drawImage(layer, 0, 0, egg.getWidth(), egg.getHeight(), null);
							} finally {
								graphics.dispose();
							}
							writeImage(egg, 16, 16, outFile);
							continue;
						}
					}
                                                BufferedImage composited = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
                                                for (var layer : textures.entrySet()) {
                                                        if (!layer.getKey().startsWith("layer")) {
                                                                // Ignore particles
                                                                continue;
                                                        }
                                                        final String textureId = layer.getValue().substring(layer.getValue().indexOf(':') + 1);
                                                        BufferedImage texture = ItemLayers.load(texturePack, blockRegistry, layer.getKey(), layer.getValue());
                                                              
                                                        if (layer.getKey().equals("layer0") &&
                                                                (
                                                                    textureId.contains("leather_") ||
                                                                    textureId.contains("potion") ||
                                                                    textureId.contains("tipped_arrow")
                                                                )) {
                                                                // Split the leather armor, potion and tipped arrow icons into base layer and overlay
                                                                // so that the base layer can be coloured in CSS due to the colour not being known at this time.
                                                                writeImage(texture, 16, 16, outFile);
								outFile = new File(itemIconDir, entryKey + "_overlay.png");
                                                        } else {
                                                                var graphics = composited.createGraphics();
                                                                try {
                                                                        graphics.drawImage(texture, 0, 0, composited.getWidth(), composited.getHeight(), null);
                                                                } finally {
                                                                        graphics.dispose();
                                                                }
                                                        }
                                                }
                                                writeImage(composited, 16, 16, outFile);
                                                continue;
                                }
                                
                                // Rest of the items
                                itemRenderer.renderInventoryBlockModel(outFile, blockRegistry, texturePack, "minecraft:item/" + entryKey);
				} catch (Exception e) {
					log.error("Unable to render item icon for {}", entry.getKey(), e);
					failedIcons.add(entry.getKey());
				}
			}
			for (var alias : itemIconAliases.entrySet()) {
				for (String suffix : List.of(".png", "_overlay.png")) {
					Path source = itemIconDir.toPath().resolve(alias.getValue() + suffix);
					if (itemNames.contains(alias.getValue()) && !failedIcons.contains(alias.getValue()) && Files.exists(source))
						Files.copy(source, itemIconDir.toPath().resolve(alias.getKey() + suffix), StandardCopyOption.REPLACE_EXISTING);
				}
			}
			for (var entry : viewerAssets.bannerIcons().entrySet()) {
				String icon = entry.getValue();
				if (reusedIcons.contains(icon))
					continue;
				var banner = entry.getKey();
				if (!banner.isShield() && (blockTypeRegistry == null || !(blockTypeRegistry.find(banner.itemId()) instanceof Banner)))
					continue;
				try {
					String itemName = banner.itemId().substring("minecraft:".length());
					ItemModelDefinition definition = itemModelDefinitionRegistry.getModelDefinitions().get(itemName);
					String baseModel = definition == null ? null : definition.getInventoryModel().getBase();
					if (baseModel == null)
						baseModel = "minecraft:item/" + itemName;
					File outFile = new File(itemIconDir, icon + ".png");
					if (banner.isShield())
						itemRenderer.renderShield(outFile, blockRegistry, texturePack, baseModel, banner.shieldDesign());
					else
						itemRenderer.renderItem(outFile, blockTypeRegistry, blockRegistry,
								texturePack, banner.itemId(), baseModel, banner.patterns());
				} catch (Exception e) {
					log.error("Unable to render patterned icon for {}", banner.itemId(), e);
					failedIcons.add(icon);
				}
			}
			cache.save(itemNames, failedIcons);
                        System.out.println();
		} catch (Exception e) {
			log.error("Exception: ", e);
		}
		long elapsedTime = System.nanoTime() - startTime;
		log.info("Icon Rendering took: {} seconds", elapsedTime / 1_000_000_000);
	}

	public static void outputCompass(File exportDir, tectonicus.configuration.DimensionConfig map, Rasteriser rasteriser) {
		try {
			new ItemRenderer(rasteriser).renderCompass(map, new File(exportDir, "Scripts/" + map.getId() + "/Compass.png"));
		} catch (Exception e) {
			log.error("Unable to render compass", e);
		}
	}

	public static void outputIcons(File imagesDir, World world, Rasteriser rasteriser)
	{
		FileUtils.ensureExists(imagesDir);
		BlockTypeRegistry registryOld = world.getBlockTypeRegistry();
		BlockRegistry registry = world.getModelRegistry();
		TexturePack texturePack = world.getTexturePack();
		Version version = texturePack.getVersion();

		try {
			ItemRenderer itemRenderer = new ItemRenderer(rasteriser);
			if (texturePack.getVersion().getNumVersion() < VERSION_13.getNumVersion()) {
				itemRenderer.renderBlockOld(new File(imagesDir, "Chest.png"), registryOld, texturePack, BlockIds.CHEST, 5);
				if (!(registryOld.find(BlockIds.ENDER_CHEST, 0) instanceof Air)) {
					itemRenderer.renderBlockOld(new File(imagesDir, "EnderChest.png"), registryOld, texturePack, BlockIds.ENDER_CHEST, 5);
				}
			} else {
				Map<String, String> properties = new HashMap<>();
				properties.put("facing", "south");
				itemRenderer.renderBlock(new File(imagesDir, "Chest.png"), registryOld, registry, texturePack, Block.CHEST, new BlockProperties(properties));
				itemRenderer.renderBlock(new File(imagesDir, "EnderChest.png"), registryOld, registry, texturePack, Block.ENDER_CHEST, new BlockProperties(properties));
			}

			File bedIcon = new File(imagesDir, "Bed.png");
			if (texturePack.getVersion().getNumVersion() >= VERSION_26_2.getNumVersion()) {
				itemRenderer.renderBed(bedIcon, registry, texturePack, "minecraft:red_bed");
			} else {
				itemRenderer.renderBed(bedIcon, registryOld, texturePack);
			}
			itemRenderer.renderPortal(new File(imagesDir, "Portal.png"), registryOld, texturePack);
			if (version.getNumVersion() >= VERSION_16.getNumVersion()) {
				itemRenderer.renderBlockModel(new File(imagesDir, "RespawnAnchor.png"), registry, texturePack, Block.RESPAWN_ANCHOR, "_4");
			}
			if (version.getNumVersion() < VERSION_13.getNumVersion()) {
				// Earlier jars share the legacy config but have no beacon textures.
				if (version.getNumVersion() > Version.VERSION_4.getNumVersion() || texturePack.fileExists("misc/beam.png"))
					itemRenderer.renderBlockOld(new File(imagesDir, "beacon.png"), registryOld, texturePack, BlockIds.BEACON, 0);
			} else {
				itemRenderer.renderBlock(new File(imagesDir, "beacon.png"), registryOld, registry, texturePack, Block.BEACON, new BlockProperties());
			}
		} catch (Exception e) {
			log.error("Exception: ", e);
		}
		outputContainerIcons(imagesDir, registryOld, registry, texturePack, rasteriser);
	}

	private static void outputContainerIcons(File imagesDir, BlockTypeRegistry registryOld, BlockRegistry registry, TexturePack texturePack, Rasteriser rasteriser) {
		int version = texturePack.getVersion().getNumVersion();
		Map<String, String> icons = new HashMap<>();
		if (version >= Version.VERSION_5.getNumVersion()) icons.put("TrappedChest", "minecraft:trapped_chest");
		if (version >= Version.VERSION_14.getNumVersion()) icons.put("Barrel", "minecraft:barrel");
		if (version >= VERSION_13.getNumVersion() && texturePack.getPackTexture("shulker") != null) icons.put("ShulkerBox", "minecraft:shulker_box");
		for (Colors color : Colors.values()) {
			String textureColor = version < VERSION_13.getNumVersion() ? color.getName() : ContainerKind.colorName(color);
			if (texturePack.getPackTexture(textureColor + "_shulker") != null) {
				icons.put("ShulkerBox_" + ContainerKind.colorName(color), "minecraft:" + textureColor + "_shulker_box");
			}
		}
		for (var icon : icons.entrySet()) {
			try {
				ItemRenderer renderer = new ItemRenderer(rasteriser);
				File file = new File(imagesDir, icon.getKey() + ".png");
				if (version < VERSION_13.getNumVersion()) {
					int blockId = icon.getKey().equals("TrappedChest") ? BlockIds.TRAPPED_CHEST
							: 219 + Colors.byName(icon.getValue().replace("minecraft:", "").replace("_shulker_box", "")).getId();
					renderer.renderBlockOld(file, registryOld, texturePack, blockId, icon.getKey().equals("TrappedChest") ? 5 : 1);
				} else {
					var properties = new BlockProperties(Map.of("facing", icon.getKey().startsWith("ShulkerBox") ? "up" : "south", "open", "false", "type", "single"));
					renderer.renderBlock(file, registryOld, registry, texturePack, icon.getValue(), properties);
				}
			} catch (Exception e) {
				log.error("Unable to render container icon {}", icon.getKey(), e);
			}
		}
	}

	public static void outputWorldResources(TexturePack texturePack, PlayerIconAssembler playerIconAssembler, Configuration config, File exportDir, WorldConfig world) {
		try {
			outputWorldResources(texturePack, playerIconAssembler, config, exportDir, world, new WorldViewerAssets(), MapLocalization.load(config));
		} catch (IOException e) {
			throw new java.io.UncheckedIOException(e);
		}
	}

	public static void outputWorldResources(TexturePack texturePack, PlayerIconAssembler playerIconAssembler, Configuration config,
			File exportDir, WorldConfig world, WorldViewerAssets viewerAssets, MapLocalization localization) {
		log.info("Writing image resources for {}...", world.getName());
		String defaultSkin = config.getDefaultSkin();

		File imagesDir = DirUtils.getWorldImagesDir(exportDir, world);
		File itemsDir = new File(imagesDir, "Items");
		itemsDir.mkdirs();
		FileUtils.ensureExists(new File(imagesDir, "PlayerIcons"));
		File effectsDir = new File(imagesDir, "effects");
		effectsDir.mkdir();

		String defaultSkinPath = defaultSkin;
		Version texturePackVersion = texturePack.getVersion();
		switch (texturePackVersion) {
			case VERSION_ALPHA_BETA, VERSION_4:
				writeImage(texturePack.getItem(10, 2), 32, 32, new File(imagesDir, "Sign.png"));
				writeImage(texturePack.getItem(10, 1), 32, 32, new File(imagesDir, "Picture.png"));
				writeImage(texturePack.getItem(7, 1), 32, 32, new File(imagesDir, "IronIcon.png"));
				writeImage(texturePack.getItem(7, 2), 32, 32, new File(imagesDir, "GoldIcon.png"));
				writeImage(texturePack.getItem(7, 3), 32, 32, new File(imagesDir, "DiamondIcon.png"));
				writeImage(texturePack.getItem(13, 2), 32, 32, new File(imagesDir, "Bed.png"));
				if (defaultSkin.equals("steve"))
					defaultSkinPath = "mob/char.png";
				break;

			case VERSION_5:
				writeImage(texturePack.getItem("textures/items/sign.png"), 32, 32, new File(imagesDir, "Sign.png"));
				writeImage(texturePack.getItem("textures/items/painting.png"), 32, 32, new File(imagesDir, "Picture.png"));
				writeImage(texturePack.getItem("textures/items/ingotIron.png"), 32, 32, new File(imagesDir, "IronIcon.png"));
				writeImage(texturePack.getItem("textures/items/ingotGold.png"), 32, 32, new File(imagesDir, "GoldIcon.png"));
				writeImage(texturePack.getItem("textures/items/diamond.png"), 32, 32, new File(imagesDir, "DiamondIcon.png"));
				writeImage(texturePack.getItem("textures/items/bed.png"), 32, 32, new File(imagesDir, "Bed.png"));
				if (defaultSkin.equals("steve"))
					defaultSkinPath = "mob/char.png";
				break;

			default: //assume version is 1.6 or higher
				if (texturePack.fileExists("assets/minecraft/textures/items/bed.png")) { //Use the old bed image for 1.6 - 1.11 if found
					writeImage(texturePack.getItem("assets/minecraft/textures/items/bed.png"), 32, 32, new File(itemsDir, "red_bed.png"));
				}

				String path = "assets/minecraft/textures/items/"; //path for 1.6 - 1.12
				if (texturePackVersion.getNumVersion() >= VERSION_13.getNumVersion()) {
					path = "assets/minecraft/textures/item/"; //path for 1.13+
				}
				
				String beaconPath = "assets/minecraft/textures/gui/container/beacon.png";

				if (texturePack.fileExists(path + "oak_sign.png")) { //1.14 and higher use the new sign image
					writeImage(texturePack.getItem(path + "oak_sign.png"), 32, 32, new File(imagesDir, "Sign.png"));
				} else {
					writeImage(texturePack.getItem(path + "sign.png"), 32, 32, new File(imagesDir, "Sign.png"));
				}
				writeImage(texturePack.getItem(path + "painting.png"), 32, 32, new File(imagesDir, "Picture.png"));
				writeImage(texturePack.getItem(path + "iron_ingot.png"), 32, 32, new File(imagesDir, "IronIcon.png"));
				writeImage(texturePack.getItem(path + "gold_ingot.png"), 32, 32, new File(imagesDir, "GoldIcon.png"));
				writeImage(texturePack.getItem(path + "diamond.png"), 32, 32, new File(imagesDir, "DiamondIcon.png"));
				BufferedImage beaconImage = texturePack.getGuiImage(beaconPath, 256, 256);
				if (beaconImage != null) {
					int scale = beaconImage.getWidth() / 256;
					writeImage(beaconImage.getSubimage(17 * scale, 21 * scale, 21 * scale, 22 * scale), 32, 32, new File(imagesDir, "beacon_level_1.png"));
					writeImage(beaconImage.getSubimage(17 * scale, 46 * scale, 21 * scale, 22 * scale), 32, 32, new File(imagesDir, "beacon_level_2.png"));
					writeImage(beaconImage.getSubimage(17 * scale, 71 * scale, 21 * scale, 22 * scale), 32, 32, new File(imagesDir, "beacon_level_3.png"));
					writeImage(beaconImage.getSubimage(157 * scale, 21 * scale, 21 * scale, 22 * scale), 32, 32, new File(imagesDir, "beacon_level_4.png"));
					writeImage(beaconImage.getSubimage(232 * scale, 0, 18 * scale, 18 * scale), 18, 18, new File(effectsDir, "none.png"));
				}
				//TODO: for older resource packs we need to get the effect icons from assets/minecraft/textures/gui/container/inventory.png (1.13 and older use this texture)
				try (FileSystem fs = FileSystems.newFileSystem(Paths.get(texturePack.getZipStack().getBaseFileName()));
					 DirectoryStream<Path> entries = Files.newDirectoryStream(fs.getPath("assets/minecraft/textures/mob_effect"))) {
					for (Path entry : entries) {
						String filename = entry.getFileName().toString();
						writeImage(texturePack.getItem(entry.toString()), 18, 18, new File(effectsDir, entry.getFileName().toString()));
					}
				} catch (IOException e) {
					log.warn("No effect images found.");
					log.trace("Error: ", e);
				}

				if (defaultSkin.equals("steve") || defaultSkin.equals("alex") || defaultSkin.equals("ari") || defaultSkin.equals("efe") || defaultSkin.equals("kai") || defaultSkin.equals("makena")
						|| defaultSkin.equals("noor") || defaultSkin.equals("sunny") || defaultSkin.equals("zuri")) {

					defaultSkinPath = "assets/minecraft/textures/entity/player/wide/" + defaultSkin + ".png";
					if (!texturePack.fileExists(defaultSkinPath)) {
						defaultSkinPath = "assets/minecraft/textures/entity/steve.png";
						//Check for Alex skin which was added in 1.8
						if (defaultSkin.equals("alex") && texturePack.fileExists("assets/minecraft/textures/entity/alex.png")) {
							defaultSkinPath = "assets/minecraft/textures/entity/alex.png";
						}
					}
				}
		}

		outputSpawnCompass(texturePack.getZipStack(), new File(imagesDir, "SpawnCompass.png"));

                writeImage(texturePack.getEmptyHeartImage(), 18, 18, new File(imagesDir, "EmptyHeart.png"));
                writeImage(texturePack.getHalfHeartImage(), 18, 18, new File(imagesDir, "HalfHeart.png"));
                writeImage(texturePack.getFullHeartImage(), 18, 18, new File(imagesDir, "FullHeart.png"));

                writeImage(texturePack.getEmptyFoodImage(), 18, 18, new File(imagesDir, "EmptyFood.png"));
                writeImage(texturePack.getHalfFoodImage(), 18, 18, new File(imagesDir, "HalfFood.png"));
                writeImage(texturePack.getFullFoodImage(), 18, 18, new File(imagesDir, "FullFood.png"));

		writeImage(texturePack.getEmptyAirImage(), 18, 18, new File(imagesDir, "EmptyAir.png"));
		writeImage(texturePack.getFullAirImage(), 18, 18, new File(imagesDir, "FullAir.png"));

		writeImage(texturePack.getChestImage(), 176, 78, new File(imagesDir, "SmallChest.png"));
		writeImage(texturePack.getLargeChestImage(), 176, 132, new File(imagesDir, "LargeChest.png"));
		BufferedImage playerInventory = texturePack.getPlayerInventoryImage(false);
		writeImage(playerInventory, playerInventory.getWidth(), playerInventory.getHeight(), new File(imagesDir, "PlayerInventory.png"));
		BufferedImage playerInventoryWithEnderChest = texturePack.getPlayerInventoryImage(true);
		writeImage(playerInventoryWithEnderChest, playerInventoryWithEnderChest.getWidth(), playerInventoryWithEnderChest.getHeight(),
				new File(imagesDir, "PlayerInventoryWithEnderChest.png"));
                
		// The Mac's Minecraft web font replaces the exported glyphs.
		boolean exportGlyphs = config.getFont() == ViewerFont.GLYPHS;
		boolean hasFont = exportGlyphs && texturePack.getFont() != null;
		if (hasFont) writeImage(texturePack.getFont().getFontSheet(), 128, 128, new File(imagesDir, "Font.png"));

		// Write default player icon
		if (defaultSkinPath.equals("mob/char.png") && !texturePack.fileExists(defaultSkinPath))
			defaultSkinPath = "char.png"; // Alpha skin location
		BufferedImage defaultSkinIcon = texturePack.getItem(defaultSkinPath);
		if (defaultSkinIcon == null) {
			log.warn("Unable to find default skin!");
		} else {
			// Steve-style skins have classic arms; Alex and the skins in the slim folder have slim arms.
			boolean slim = defaultSkinPath.contains("/slim/") || defaultSkinPath.endsWith("entity/alex.png");
			playerIconAssembler.writeDefaultIcon(defaultSkinIcon, slim, new File(imagesDir, "PlayerIcons/Tectonicus_Default_Player_Icon.png"));
			playerIconAssembler.writeDefaultHeadIcon(defaultSkinIcon, new File(imagesDir, "PlayerIcons/Tectonicus_Default_Player_Head.png"));
		}
                
                // Extract enchanted glint texture
                extractFile(texturePack, "assets/minecraft/textures/misc/enchanted_glint_item.png", new File(imagesDir, "EnchantedGlint.png"), true);

		File scriptsDir = new File(exportDir, "Scripts/" + world.getId());
		FileUtils.ensureExists(scriptsDir);
		MarkerShadows.write(imagesDir.toPath());
		viewerAssets.write(texturePack.getZipStack(), localization, world.getId(), scriptsDir.toPath(),
				imagesDir.toPath(), hasFont, exportGlyphs, texturePackVersion.getNumVersion() >= VERSION_26_2.getNumVersion());
	}

	public static void outputHtmlResources(Configuration config, File exportDir, int numZoomLevels, int tileWidth, int tileHeight) {
		log.info("Writing shared viewer resources...");
		File imagesDir = new File(exportDir, "Images");
		FileUtils.ensureExists(imagesDir);
		for (String image : List.of("Spawn.png", "Logo.png", "Spacer.png"))
			FileUtils.extractResource("Images/" + image, new File(imagesDir, image));
		FileUtils.extractResource(MarkerShadows.PLAYER_SHADOW, new File(exportDir, MarkerShadows.PLAYER_SHADOW));
		extractMapResources(new File(exportDir, "Scripts"), config);

		List<String> scriptResources = new ArrayList<>();
		scriptResources.add("marker.js");
		scriptResources.add("controls.js");
		scriptResources.add("minecraftProjection.js");
		scriptResources.add("vectorOverlays.js");
		scriptResources.add("containers.js");
		scriptResources.add("main.js");
		outputMergedJs(new File(exportDir, "Scripts/tectonicus.js"), scriptResources, numZoomLevels, config, tileWidth, tileHeight);
	}

	static void outputSpawnCompass(ZipStack zipStack, File file) {
		// Use vanilla textures: resource packs may split the compass into custom model layers.
		String[] paths = {
				"assets/minecraft/textures/item/compass_16.png",
				"assets/minecraft/textures/items/compass_16.png",
				"assets/minecraft/textures/items/compass.png",
				"textures/items/compass.png",
				"gui/items.png"
		};
		for (String path : paths) {
			try (InputStream stream = zipStack.getStream(path, false)) {
				if (stream == null)
					continue;
				BufferedImage image = ImageIO.read(stream);
				if (path.equals("gui/items.png")) {
					int width = image.getWidth() / 16;
					int height = image.getHeight() / 16;
					image = ImageUtils.copy(image.getSubimage(6 * width, 3 * height, width, height));
					// Before 1.5 Minecraft drew the needle at runtime; the atlas has only
					// the dial. Recreate its upward-pointing frame in 16x16 pixel units.
					var graphics = image.createGraphics();
					try {
						graphics.scale(width / 16.0, height / 16.0);
						graphics.setColor(new Color(100, 100, 100));
						graphics.fillRect(7, 7, 3, 1);
						graphics.fillRect(8, 8, 1, 1);
						graphics.setColor(new Color(255, 20, 20));
						graphics.fillRect(8, 5, 1, 3);
					} finally {
						graphics.dispose();
					}
				} else {
					// Before 1.9 the frames are stored in a vertical animation strip.
					int size = Math.min(image.getWidth(), image.getHeight());
					image = image.getSubimage(0, 0, size, size);
				}
				// Preserve the palette and transparency when scaling indexed vanilla textures.
				writeImage(ImageUtils.copy(image), 32, 32, file);
				return;
			} catch (IOException e) {
				log.error("Unable to export spawn compass", e);
			}
		}
	}

	public static void writeImage(BufferedImage img, final int width, final int height, File file) {
		try {
			BufferedImage toWrite;
			if (img.getWidth() != width || img.getHeight() != height) {
				// Custom color models (such as grayscale with alpha) have no predefined image type.
				int imageType = img.getType() == BufferedImage.TYPE_CUSTOM ? BufferedImage.TYPE_INT_ARGB : img.getType();
				toWrite = new BufferedImage(width, height, imageType);
				var graphics = toWrite.createGraphics();
				try {
					graphics.drawImage(img, 0, 0, width, height, null);
				} finally {
					graphics.dispose();
				}
			} else {
				toWrite = img;
			}
			ImageIO.write(toWrite, "png", file);
		} catch (Exception e) {
			log.error("Exception: ", e);
		}
	}

        private void extractFile(TexturePack texturePack, String filepath, File outputFile, boolean minecraftJarLoaded) {
                if (texturePack.fileExists(filepath)) {
                        try {
                                try (var stream = texturePack.getZipStack().getStream(filepath, minecraftJarLoaded)) {
                                        Files.copy(stream, outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                                }
                        } catch (IOException e) {
                                log.error("Exception: ", e);
                        }
                }
        }

	private static void extractMapResources(File scriptsDir, Configuration config) {
		scriptsDir.mkdirs();
		File scriptImagesDir = new File(scriptsDir, "images");
		scriptImagesDir.mkdirs();

		FileUtils.extractResource("math.js", new File(scriptsDir, "math.js"));
		FileUtils.extractResource("leaflet.js", new File(scriptsDir, "leaflet.js"));
		FileUtils.extractResource("leaflet.css", new File(scriptsDir, "leaflet.css"));
		FileUtils.extractResource("tectonicusStyles.css", new File(scriptsDir, "tectonicusStyles.css"));
		if (config.getTheme() == ViewerTheme.MINECRAFT) {
			FileUtils.extractResource(MINECRAFT_THEME_STYLE, new File(scriptsDir, MINECRAFT_THEME_STYLE));
		} else {
			FileUtils.extractResource(LEAFLET_TOOLTIP_STYLE, new File(scriptsDir, LEAFLET_TOOLTIP_STYLE));
		}
		if (usesMacsMinecraftFont(config)) {
			File scriptFontsDir = new File(scriptsDir, "fonts");
			scriptFontsDir.mkdirs();
			for (String font : List.of("macsMinecraft-Regular.woff2", "macsMinecraft-Italic.woff2", "macsMinecraft-Bold.woff2",
					"macsMinecraft-BoldItalic.woff2", "macsMinecraft-OFL.txt")) {
				FileUtils.extractResource("fonts/" + font, new File(scriptFontsDir, font));
			}
		}
		FileUtils.extractResource("Images/layers.png", new File(scriptImagesDir, "layers.png"));
		FileUtils.extractResource("Images/layers-2x.png", new File(scriptImagesDir, "layers-2x.png"));
		FileUtils.extractResource("Images/toggles.svg", new File(scriptImagesDir, "toggles.svg"));
		FileUtils.extractResource("Images/marker-icon.png", new File(scriptImagesDir, "marker-icon.png"));
		FileUtils.extractResource("Images/marker-icon-2x.png", new File(scriptImagesDir, "marker-icon-2x.png"));
		FileUtils.extractResource("Images/marker-shadow.png", new File(scriptImagesDir, "marker-shadow.png"));
		FileUtils.extractResource("popper.min.js", new File(scriptsDir, "popper.min.js"));
		FileUtils.extractResource("tippy-bundle.umd.min.js", new File(scriptsDir, "tippy-bundle.umd.min.js"));
	}
        
	private void outputMergedJs(File outFile, List<String> inputResources, int numZoomLevels, Configuration config, int tileWidth, int tileHeight)
	{
		InputStream in = null;
		final int scale = (int)Math.pow(2, numZoomLevels);
		try (PrintWriter writer = new PrintWriter(outFile, StandardCharsets.UTF_8))
		{
			writer.println("const mapEnglish = " + FileUtils.getOBJECT_MAPPER().writeValueAsString(MapLocalization.english()) + ";");
			for (String res : inputResources)
			{
				in = TileRenderer.class.getClassLoader().getResourceAsStream(res);

				assert in != null;
				BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));

				String line;
				while ((line = reader.readLine()) != null)
				{
					StringBuilder outLine = new StringBuilder();

					List<Util.Token> tokens = Util.split(line);

					while (!tokens.isEmpty())
					{
						Util.Token first = tokens.remove(0);
						if (first.isReplaceable)
						{
							if (first.value.equals("tileWidth")) {
								outLine.append(tileWidth);
							} else if (first.value.equals("tileHeight")) {
								outLine.append(tileHeight);
							} else if (first.value.equals("maxZoom")) {
								outLine.append(numZoomLevels);
							} else if (first.value.equals("mapCoordScaleFactor")) {
								outLine.append(scale);
								outLine.append(".0"); // Append .0 so that it's treated as float in the javascript
							} else if (first.value.equals("showSpawn")) {
								outLine.append(config.showSpawn());
							} else if (first.value.equals("useToggleMenu")) {
								outLine.append(config.isUseToggleMenu());
							} else if (first.value.equals("theme")) {
								outLine.append('"').append(config.getTheme().getId()).append('"');
							} else if (first.value.equals("font")) {
								outLine.append('"').append(config.getFont().getId()).append('"');
							} else if (first.value.equals("signsInitiallyVisible")) {
								outLine.append(config.areSignsInitiallyVisible());
							} else if (first.value.equals("playersInitiallyVisible")) {
								outLine.append(config.arePlayersInitiallyVisible());
							} else if (first.value.equals("portalsInitiallyVisible")) {
								outLine.append(config.arePortalsInitiallyVisible());
							} else if (first.value.equals("bedsInitiallyVisible")) {
								outLine.append(config.areBedsInitiallyVisible());
							} else if (first.value.equals("respawnAnchorsInitiallyVisible")) {
								outLine.append(config.areRespawnAnchorsInitiallyVisible());
							} else if (first.value.equals("spawnInitiallyVisible")) {
								outLine.append(config.isSpawnInitiallyVisible());
							} else if (first.value.equals("viewsInitiallyVisible")) {
								outLine.append(config.areViewsInitiallyVisible());
							} else if (first.value.equals("containersInitiallyVisible") || first.value.equals("chestsInitiallyVisible")) {
								outLine.append(config.isContainersInitiallyVisible());
							} else if (first.value.equals("beaconsInitiallyVisible")) {
								outLine.append(config.isBeaconsInitiallyVisible());
							}
						}
						else
						{
							outLine.append(first.value);
						}
					}
					writer.write(outLine.append("\n").toString());
				}

				writer.flush();
			}
		}
		catch (Exception e)
		{
			log.error("Exception: ", e);
		}
		finally
		{
			try
			{
				if (in != null) {
					in.close();
				}
			}
			catch (Exception e) {}
		}
	}

	public static void outputContents(File outputFile, Configuration config)
	{
		outputContents(outputFile, config, config.getDimensions());
	}

	public static void outputContents(File outputFile, Configuration config, List<tectonicus.configuration.DimensionConfig> maps)
	{
		try {
			Files.deleteIfExists(outputFile.toPath());
		} catch (IOException e) {
			log.error("Exception: ", e);
		}

		log.info("Writing master contents to {}", outputFile.getAbsolutePath());
		var markerShadowsByWorld = new HashMap<String, Map<String, String>>();

		try (PrintWriter writer = new PrintWriter(outputFile))
		{
			writer.println("tileSize = "+config.getTileSize()+";");
			writer.println("maxZoom = " + maps.stream().mapToInt(tectonicus.configuration.DimensionConfig::getNumZoomLevels).max().orElse(config.getNumZoomLevels()) + ";");
			writer.println();

			writer.println("var contents = ");
			writer.println("[");

			for (int i=0; i<maps.size(); i++)
			{
				tectonicus.configuration.DimensionConfig m = maps.get(i);

				writer.println("\t{");

				writer.println("\t\tid: \"" + m.getId() + "\",");
				writer.println("\t\toutputId: \"" + m.getWorld().getId() + "\",");
				writer.println("\t\tcompass: \"Scripts/" + m.getId() + "/Compass.png\",");
				writer.println("\t\tname: " + FileUtils.getOBJECT_MAPPER().writeValueAsString(m.getName()) + ",");
				if (m.getNameTranslationKey() != null)
					writer.println("\t\tnameKey: " + FileUtils.getOBJECT_MAPPER().writeValueAsString(m.getNameTranslationKey()) + ",");
				writer.println("\t\tworldId: " + FileUtils.getOBJECT_MAPPER().writeValueAsString(m.getWorld().getId()) + ",");
				writer.println("\t\timages: \"" + m.getWorld().getId() + "/Images/\",");
				writer.println("\t\tmarkerShadows: " + FileUtils.getOBJECT_MAPPER().writeValueAsString(
						markerShadowsByWorld.computeIfAbsent(m.getWorld().getId(),
								id -> MarkerShadows.urls(config.getOutputDir().toPath(), id))) + ",");
				writer.println("\t\tlocalizationsScript: \"Scripts/" + m.getWorld().getId() + "/localizations.js\",");
				writer.println("\t\tmasksScript: \"Scripts/" + m.getWorld().getId() + "/masks.js\",");
				writer.println("\t\tworldName: " + FileUtils.getOBJECT_MAPPER().writeValueAsString(m.getWorld().getName()) + ",");
				writer.println("\t\tdimensionId: " + FileUtils.getOBJECT_MAPPER().writeValueAsString(m.getDimensionInfo().name()) + ",");
				writer.println("\t\tmaxZoom: " + m.getNumZoomLevels() + ",");
				var visibility = m.getMarkerVisibility();
				writer.println("\t\tcontrolState: {spawnControlChecked: " + visibility.isSpawn()
						+ ", playerControlChecked: " + visibility.isPlayers() + ", portalControlChecked: " + visibility.isPortals()
						+ ", signControlChecked: " + visibility.isSigns() + ", bedControlChecked: " + visibility.isBeds()
						+ ", respawnAnchorControlChecked: " + visibility.isRespawnAnchors() + ", viewControlChecked: " + visibility.isViews()
						+ ", containerControlChecked: " + visibility.isContainers() + ", beaconControlChecked: " + visibility.isBeacons() + "},");
				writer.println("\t\tplayers: "+m.getJavascriptId()+"_playerData,");
				writer.println("\t\tbeds: "+m.getJavascriptId()+"_bedData,");
				writer.println("\t\trespawnAnchors: "+m.getJavascriptId()+"_respawnAnchorData,");
				writer.println("\t\tbeacons: "+m.getJavascriptId()+"_beaconData,");
				writer.println("\t\tsigns: "+m.getJavascriptId()+"_signData,");
				writer.println("\t\tportals: "+m.getJavascriptId()+"_portalData,");
				writer.println("\t\tviews: "+m.getJavascriptId()+"_viewData,");
				writer.println("\t\tcontainers: "+m.getJavascriptId()+"_containerData,");
				writer.println("\t\tblockStats: "+m.getJavascriptId()+"_blockStats,");
				writer.println("\t\tworldStats: "+m.getJavascriptId()+"_worldStats,");
				writer.println("\t\tworldVectors: "+m.getJavascriptId()+"_worldVectors,");
				if (m.getOverlays().isEnabled()) {
					String overlays = m.getJavascriptId() + "_overlays";
					writer.println("\t\toverlays: typeof " + overlays + " === 'undefined' ? null : " + overlays + ",");
				}

				writer.println("\t\tlayers:");
				writer.println("\t\t[");
				for (int j=0; j<m.numLayers(); j++)
				{
					LayerConfig l = m.getLayer(j);

					writer.println("\t\t\t{");

					writer.println("\t\t\t\tid: \""+l.getId()+"\",");
					writer.println("\t\t\t\tdirectory: \"" + l.getDirectoryName() + "\",");
					writer.println("\t\t\t\tname: " + FileUtils.getOBJECT_MAPPER().writeValueAsString(l.getName()) + ",");
					if (l.getNameTranslationKey() != null)
						writer.println("\t\t\t\tnameKey: " + FileUtils.getOBJECT_MAPPER().writeValueAsString(l.getNameTranslationKey()) + ",");
					writer.println("\t\t\t\tdimension: \"" + m.getDimension() + "\",");
					writer.println("\t\t\t\tbackgroundColor: \""+l.getBackgroundColor()+"\",");
					writer.println("\t\t\t\timageFormat: \""+l.getImageFormat().getExtension()+"\",");
					writer.print("\t\t\t\ttileIndex: ");
					TileIndexWriter.write(writer, DirUtils.getLayerDir(config.getOutputDir(), l).toPath(), m.getNumZoomLevels(), l.getImageFormat());
					writer.println(",");
					writer.println("\t\t\t\tisPng: \""+l.getImageFormat().isPng()+"\"");

					if (j < m.numLayers()-1)
						writer.println("\t\t\t},");
					else
						writer.println("\t\t\t}");
				}
				writer.println("\t\t]");

				if (i < maps.size()-1)
					writer.println("\t},");
				else
					writer.println("\t}");
			}

			writer.println("]");
		}
		catch (Exception e)
		{
			log.error("Exception: ", e);
		}
	}

	public static File outputHtml(File exportDir, Configuration config) throws IOException {
		return outputHtml(exportDir, config, config.getDimensions());
	}

	public static File outputHtml(File exportDir, Configuration config, List<tectonicus.configuration.DimensionConfig> maps) throws IOException {
		File outputHtmlFile = new File(exportDir, config.getOutputHtmlName());
		log.info("Writing html to {}", outputHtmlFile.getAbsolutePath());

		URL url = OutputResourcesUtil.class.getClassLoader().getResource("mapWithSigns.html");
		if (url == null)
			throw new IOException("resource not found");
		try (Scanner scanner = new Scanner(url.openStream(), StandardCharsets.UTF_8);
			 PrintWriter writer = new PrintWriter(outputHtmlFile, StandardCharsets.UTF_8))
		{
			while (scanner.hasNext())
			{
				String line = scanner.nextLine();
				StringBuilder outLine = new StringBuilder();

				List<Util.Token> tokens = Util.split(line);

				while (!tokens.isEmpty())
				{
					Util.Token first = tokens.remove(0);
					if (first.isReplaceable) {
						if (first.value.equals("title")) {
							outLine.append(escapeHtml4(config.getHtmlTitle() == null
									? MapLocalization.english().get("tectonicus.title") : config.getHtmlTitle()));
						} else if (first.value.equals("defaultTitle")) {
							if (config.getHtmlTitle() == null) outLine.append(" data-map-default");
						} else if (first.value.equals("mapLanguage")) {
							outLine.append(MapLocalization.parseLocale(config.getMapLocale()).toLanguageTag());
						} else if (first.value.equals("styleIncludes")) {
							// The Leaflet theme styles tippy tooltips with tippy's light theme.
							boolean lightTooltips = config.getTheme() == ViewerTheme.LEAFLET;
							switch(config.getUseCdn()) {
								case "unpkg":
									if (lightTooltips)
										outLine.append("<link rel=\"stylesheet\" href=\"https://unpkg.com/tippy.js@6/themes/light.css\" />\n\t\t");
									outLine.append("<link rel=\"stylesheet\" href=\"https://unpkg.com/leaflet@1.9/dist/leaflet.css\" integrity=\"sha256-p4NxAoJBhIIN+hmNHrzRCf9tD/miZyoHS5obTRR9BMY=\" crossorigin=\"\" />");
									break;
								case "cdnjs":
									if (lightTooltips)
										outLine.append("<link rel=\"stylesheet\" href=\"https://cdnjs.cloudflare.com/ajax/libs/tippy.js/6.3.7/themes/light.min.css\" integrity=\"sha512-zpbTFOStBclqD3+SaV5Uz1WAKh9d2/vOtaFYpSLkosymyJKnO+M4vu2CK2U4ZjkRCJ7+RvLnISpNrCfJki5JXA==\" crossorigin=\"anonymous\" referrerpolicy=\"no-referrer\" />\n\t\t");
									outLine.append("<link rel=\"stylesheet\" href=\"https://cdnjs.cloudflare.com/ajax/libs/leaflet/1.9.4/leaflet.css\" integrity=\"sha512-Zcn6bjR/8RZbLEpLIeOwNtzREBAJnUKESxces60Mpoj+2okopSAcSUIUOseddDm0cxnGQzxIR7vJgsLZbdLE3w==\" crossorigin=\"anonymous\" referrerpolicy=\"no-referrer\" />");
									break;
								case "jsdelivr":
									if (lightTooltips)
										outLine.append("<link rel=\"stylesheet\" href=\"https://cdn.jsdelivr.net/npm/tippy.js@6/themes/light.css\" />\n\t\t");
									outLine.append("<link rel=\"stylesheet\" href=\"https://cdn.jsdelivr.net/npm/leaflet@1.9/dist/leaflet.min.css\">");
									break;
								default:
									if (lightTooltips)
										outLine.append("<link rel=\"stylesheet\" href=\"Scripts/" + LEAFLET_TOOLTIP_STYLE + "\" />\n\t\t");
									outLine.append("<link rel=\"stylesheet\" href=\"Scripts/leaflet.css\" />");
							}
						} else if (first.value.equals("themeStyleIncludes")) {
							if (config.getTheme() == ViewerTheme.MINECRAFT)
								outLine.append("<link rel=\"stylesheet\" href=\"Scripts/" + MINECRAFT_THEME_STYLE + "\" />");
						} else if (first.value.equals("customStyleIncludes")) {
							if (config.getCustomStyle() != null) {
								outLine.append("<link rel=\"stylesheet\" href=\"Scripts/");
								outLine.append(config.getCustomStyle());
								outLine.append("\" />");
							}
						} else if (first.value.equals("customScriptIncludes")) {
							if (config.getCustomScript() != null) {
								outLine.append("<script src=\"Scripts/");
								outLine.append(config.getCustomScript());
								outLine.append("\"></script>");
							}
						} else if (first.value.equals("scriptIncludes")) {
							switch(config.getUseCdn()) {
								case "unpkg":
									outLine.append("<script src=\"https://unpkg.com/@popperjs/core@2\"></script>\n");
									outLine.append("\t\t<script src=\"https://unpkg.com/tippy.js@6\"></script>\n");
									outLine.append("\t\t<script src=\"https://unpkg.com/leaflet@1.9/dist/leaflet.js\" integrity=\"sha256-20nQCchB9co0qIjJZRGuk2/Z9VM+kNiyxNV1lvTlZBo=\" crossorigin=\"\"></script>\n");
									break;
								case "cdnjs":
									outLine.append("<script src=\"https://cdnjs.cloudflare.com/ajax/libs/popper.js/2.11.8/umd/popper.min.js\" integrity=\"sha512-TPh2Oxlg1zp+kz3nFA0C5vVC6leG/6mm1z9+mA81MI5eaUVqasPLO8Cuk4gMF4gUfP5etR73rgU/8PNMsSesoQ==\" crossorigin=\"anonymous\" referrerpolicy=\"no-referrer\"></script>\n");
									outLine.append("\t\t<script src=\"https://cdnjs.cloudflare.com/ajax/libs/tippy.js/6.3.7/tippy-bundle.umd.min.js\" integrity=\"sha512-gbruucq/Opx9jlHfqqZeAg2LNK3Y4BbpXHKDhRC88/tARL/izPOE4Zt2w6X9Sn1UeWaGbL38zW7nkL2jdn5JIw==\" crossorigin=\"anonymous\" referrerpolicy=\"no-referrer\"></script>\n");
									outLine.append("\t\t<script src=\"https://cdnjs.cloudflare.com/ajax/libs/leaflet/1.9.4/leaflet.js\" integrity=\"sha512-BwHfrr4c9kmRkLw6iXFdzcdWV/PGkVgiIyIWLLlTSXzWQzxuSg4DiQUCpauz/EWjgk5TYQqX/kvn9pG1NpYfqg==\" crossorigin=\"anonymous\" referrerpolicy=\"no-referrer\"></script>\n");
									break;
								case "jsdelivr":
									outLine.append("<script src=\"https://cdn.jsdelivr.net/npm/@popperjs/core@2/dist/umd/popper.min.js\"></script>\n");
									outLine.append("\t\t<script src=\"https://cdn.jsdelivr.net/npm/tippy.js@6/dist/tippy-bundle.umd.min.js\"></script>\n");
									outLine.append("\t\t<script src=\"https://cdn.jsdelivr.net/npm/leaflet@1.9/dist/leaflet.min.js\"></script>\n");
									break;
								default:
									outLine.append("<script src=\"Scripts/popper.min.js\"></script>\n");
									outLine.append("\t\t<script src=\"Scripts/tippy-bundle.umd.min.js\"></script>\n");
									outLine.append("\t\t<script src=\"Scripts/leaflet.js\"></script>\n");
							}
							
							String templateStart = "		<script src=\"";
							String templateEnd = "\"></script>\n";
                                                        
							for (tectonicus.configuration.DimensionConfig map : maps)
							{
								outLine.append(templateStart);
								outLine.append("Scripts/").append(map.getId()).append("/players.js");
								outLine.append(templateEnd);

								outLine.append(templateStart);
								outLine.append("Scripts/").append(map.getId()).append("/beds.js");
								outLine.append(templateEnd);

								outLine.append(templateStart);
								outLine.append("Scripts/").append(map.getId()).append("/respawnAnchors.js");
								outLine.append(templateEnd);
								
								outLine.append(templateStart);
								outLine.append("Scripts/").append(map.getId()).append("/beacons.js");
								outLine.append(templateEnd);

								outLine.append(templateStart);
								outLine.append("Scripts/").append(map.getId()).append("/portals.js");
								outLine.append(templateEnd);

								outLine.append(templateStart);
								outLine.append("Scripts/").append(map.getId()).append("/signs.js");
								outLine.append(templateEnd);

								outLine.append(templateStart);
								outLine.append("Scripts/").append(map.getId()).append("/views.js");
								outLine.append(templateEnd);

								outLine.append(templateStart);
								outLine.append("Scripts/").append(map.getId()).append("/containers.js");
								outLine.append(templateEnd);

								outLine.append(templateStart);
								outLine.append("Scripts/").append(map.getId()).append("/worldVectors.js");
								outLine.append(templateEnd);

								if (map.getOverlays().isEnabled()) {
									outLine.append(templateStart);
									outLine.append("Scripts/").append(map.getId()).append("/").append(OverlayExporter.FILE_NAME);
									outLine.append(templateEnd);
								}

								outLine.append(templateStart);
								outLine.append("Scripts/").append(map.getId()).append("/blockStats.js");
								outLine.append(templateEnd);

								outLine.append(templateStart);
								outLine.append("Scripts/").append(map.getId()).append("/worldStats.js");
								outLine.append(templateEnd);

								// Any per layer includes?
							}
						}
					} else {
						outLine.append(first.value);
					}
				}

				writer.write(outLine.append("\n").toString());
			}

			writer.flush();
		}
		catch (Exception e)
		{
			log.error("Exception: ", e);
		}

		return outputHtmlFile;
	}

	public static void outputRenderStats(File exportDir, MemoryMonitor memoryMonitor, String timeTaken, long renderedAt, long renderDurationMs)
	{
		File statsFile = new File(new File(exportDir, "Scripts"), "stats.js");
		try {
			Files.deleteIfExists(statsFile.toPath());
		} catch (IOException e) {
			log.error("Exception: ", e);
		}

		log.info("Exporting stats to {}", statsFile.getAbsolutePath());

		SimpleDateFormat dateFormat = new SimpleDateFormat("EEE, d MMM yyyy");
		SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm z");
		Date renderDate = new Date(renderedAt);
		final String renderedDateStr = dateFormat.format(renderDate);
		final String renderedTimeStr = timeFormat.format(renderDate);

		try (JsObjectWriter jsWriter = new JsObjectWriter(statsFile)) {

			Map<String, Object> stats = new HashMap<>();

			stats.put("tectonicusVersion", BuildInfo.getVersion());

			stats.put("renderTime", timeTaken);
			stats.put("renderedOnDate", renderedDateStr);
			stats.put("renderedOnTime", renderedTimeStr);
			stats.put("renderedAt", renderedAt);
			stats.put("renderDurationMs", renderDurationMs);
			stats.put("peakMemoryBytes", memoryMonitor.getPeakMemory());

			jsWriter.write("stats", stats);
		} catch (Exception e) {
			log.error("Exception: ", e);
		}
	}
}
