/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.configuration;

import ch.qos.logback.classic.Level;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import tectonicus.Minecraft;
import tectonicus.configuration.Configuration.Mode;
import tectonicus.configuration.Configuration.RasteriserType;
import tectonicus.configuration.filter.BeaconFilter;
import tectonicus.configuration.filter.BeaconFilterType;
import tectonicus.configuration.filter.ContainerFilter;
import tectonicus.configuration.filter.ContainerFilterType;
import tectonicus.configuration.filter.PlayerFilter;
import tectonicus.configuration.filter.PlayerFilterType;
import tectonicus.configuration.filter.PortalFilter;
import tectonicus.configuration.filter.PortalFilterType;
import tectonicus.configuration.filter.ViewFilter;
import tectonicus.configuration.filter.ViewFilterType;
import tectonicus.util.Vector3l;
import tectonicus.world.subset.BoundedWorldSubset;
import tectonicus.world.subset.CircularWorldSubset;
import tectonicus.world.subset.FullWorldSubset;
import tectonicus.world.subset.HeightRange;
import tectonicus.world.subset.PolygonalWorldSubset;
import tectonicus.world.subset.RectangularWorldSubset;
import tectonicus.world.subset.UnionWorldSubset;
import tectonicus.world.subset.WorldSubset;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;
import java.io.FileNotFoundException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static tectonicus.configuration.ParseUtil.parseAlphaBits;
import static tectonicus.configuration.ParseUtil.parseBackgroundColor;
import static tectonicus.configuration.ParseUtil.parseBeaconFilter;
import static tectonicus.configuration.ParseUtil.parseBiomeBlendRadius;
import static tectonicus.configuration.ParseUtil.parseCacheDir;
import static tectonicus.configuration.ParseUtil.parseCameraAngle;
import static tectonicus.configuration.ParseUtil.parseContainerFilter;
import static tectonicus.configuration.ParseUtil.parseClosestZoomSize;
import static tectonicus.configuration.ParseUtil.parseColourDepth;
import static tectonicus.configuration.ParseUtil.parseCustomBlockConfig;
import static tectonicus.configuration.ParseUtil.parseDefaultSkin;
import static tectonicus.configuration.ParseUtil.parseDimension;
import static tectonicus.configuration.ParseUtil.parseDrawDistance;
import static tectonicus.configuration.ParseUtil.parseElevationAngle;
import static tectonicus.configuration.ParseUtil.parseFOV;
import static tectonicus.configuration.ParseUtil.parseHeight;
import static tectonicus.configuration.ParseUtil.parseImageCompression;
import static tectonicus.configuration.ParseUtil.parseImageFormat;
import static tectonicus.configuration.ParseUtil.parseLightStyle;
import static tectonicus.configuration.ParseUtil.parseMaxTiles;
import static tectonicus.configuration.ParseUtil.parseMode;
import static tectonicus.configuration.ParseUtil.parseNorthDirection;
import static tectonicus.configuration.ParseUtil.parseNumDownsampleThreads;
import static tectonicus.configuration.ParseUtil.parseNumSamples;
import static tectonicus.configuration.ParseUtil.parseNumZoomLevels;
import static tectonicus.configuration.ParseUtil.parseOrigin;
import static tectonicus.configuration.ParseUtil.parseOutputDir;
import static tectonicus.configuration.ParseUtil.parsePlayerFilterFile;
import static tectonicus.configuration.ParseUtil.parsePlayerFilterType;
import static tectonicus.configuration.ParseUtil.parsePortalFilter;
import static tectonicus.configuration.ParseUtil.parseRenderStyle;
import static tectonicus.configuration.ParseUtil.parseSignFilter;
import static tectonicus.configuration.ParseUtil.parseSinglePlayerName;
import static tectonicus.configuration.ParseUtil.parseTileSize;
import static tectonicus.configuration.ParseUtil.parseUseDefaultBlockConfig;
import static tectonicus.configuration.ParseUtil.parseViewFilter;
import static tectonicus.configuration.ParseUtil.parseWidth;

@Slf4j
@UtilityClass
public class XmlConfigurationParser
{
	private static final int VERSION = 2;
	
	public static Configuration parseConfiguration(File file) throws Exception
	{
		Configuration config = new Configuration();
		
		log.info("Parsing config from {}", file.getAbsolutePath());
		
		Element root = loadXml(file, "tectonicus");
		if (root == null)
			throw new RuntimeException("Couldn't get root config node from "+file.getAbsolutePath());
		
		final int version = ParseUtil.parseVersion( getString(root, "version"));
		if (version != VERSION)
			throw new RuntimeException("Old or incompatible config file. Please update to the latest format");
		normalizeContainerAliases(root);
		normalizeLightingAliases(root);
		normalizeBiomeColorAliases(root);
		RenderProfiles.expand(root, RENDER_ATTRIBUTES);
		
		// Parse base config
		Element configNode = getChild(root, "config");
		if (configNode != null)
		{
			Mode mode = parseMode( getString(configNode, "mode") );
			config.setMode(mode);
			
			File minecraftJar = null;
			if (configNode.hasAttribute("minecraftJar"))
			{
				minecraftJar = new File( configNode.getAttribute("minecraftJar") );
			}
			config.setMinecraftJar(minecraftJar);
			
			config.setTexturePacks(parseResourcePacks(configNode));

			config.setUsingProgrammerArt(getBoolean(configNode, "useProgrammerArt", false));

			boolean useOldColorPalette = getBoolean(configNode, "useOldColorPalette", false);
			config.setUseOldColorPalette(useOldColorPalette);
			Minecraft.setUseOldColorPalette(useOldColorPalette);
			
			String outputDirAttribute = getString(configNode, "outputDir");
			File outputDir = parseOutputDir(outputDirAttribute);
			config.setOutputDir(outputDir);
			config.setOutputDirConfigured(outputDirAttribute != null && !outputDirAttribute.isBlank());

			config.setOutputHtmlName(getString(configNode, "outputHtmlName", "map.html"));
			config.setHtmlTitle(getString(configNode, "htmlTitle", null));
			config.setMapLocale(getString(configNode, "mapLocale", "en_us"));
			String mapLocaleFile = getString(configNode, "mapLocaleFile");
			if (!mapLocaleFile.isBlank())
				config.setMapLocaleFile(file.toPath().toAbsolutePath().getParent().resolve(mapLocaleFile).toFile());
			
			String defaultSkin = parseDefaultSkin( getString(configNode, "defaultSkin") );
			config.setDefaultSkin(defaultSkin);
			
			config.setNumZoomLevels( parseNumZoomLevels( getString(configNode, "numZoomLevels") ) );
			
			config.setSinglePlayerName( parseSinglePlayerName( getString(configNode, "singlePlayerName") ) );
			
			final int numDownsampleThreads = parseNumDownsampleThreads( getString(configNode, "numDownsampleThreads") );
			config.setNumDownsampleThreads(numDownsampleThreads);
			
			config.setEraseOutputDir(getBoolean(configNode, "eraseOutputDir", false));
			
			config.setUseCache(getBoolean(configNode, "useCache", true));
			
			config.setCacheDir( parseCacheDir( getString(configNode, "cacheDir"), config.getOutputDir() ) );
			
			String logLevel = getString(configNode, "loggingLevel");
			if (StringUtils.isEmpty(logLevel)) {
				logLevel = getString(configNode, "logLevel");
			}
			config.setLoggingLevel(Level.toLevel(logLevel));

			config.setSpawnInitiallyVisible(getBoolean(configNode, "spawnInitiallyVisible", true));
			config.setPlayersInitiallyVisible(getBoolean(configNode, "playersInitiallyVisible", true));
			config.setShowPlayerInventories(getBoolean(configNode, "showPlayerInventories", false));
			config.setBedsInitiallyVisible(getBoolean(configNode, "bedsInitiallyVisible", true));
			config.setRespawnAnchorsInitiallyVisible(getBoolean(configNode, "respawnAnchorsInitiallyVisible", true));
			config.setSignsInitiallyVisible(getBoolean(configNode, "signsInitiallyVisible", true));
			config.setPortalsInitiallyVisible(getBoolean(configNode, "portalsInitiallyVisible", true));
			config.setViewsInitiallyVisible(getBoolean(configNode, "viewsInitiallyVisible", true));
			config.setContainersInitiallyVisible(getBoolean(configNode, "containersInitiallyVisible", false));
			config.setBeaconsInitiallyVisible(getBoolean(configNode, "beaconsInitiallyVisible", true));
			config.setUseToggleMenu(getBoolean(configNode, "useToggleMenu", true));
			
			config.setCustomStyle(getString(configNode, "customStyle", null));
			config.setCustomScript(getString(configNode, "customScript", null));
			config.setUseCdn(getString(configNode, "useCdn", ""));
			config.setTheme(ViewerTheme.fromId(getString(configNode, "theme", ViewerTheme.LEAFLET.getId())));
			config.setFont(ViewerFont.fromId(getString(configNode, "font", ViewerFont.GLYPHS.getId())));
		}
		
		// Parse rasteriser config
		Element rasteriserNode = getChild(root, "rasteriser");
		if (rasteriserNode != null) {
			config.setRasteriserType(RasteriserType.LWJGL);
			
			config.setColourDepth(parseColourDepth(getString(rasteriserNode, "colourDepth")));
			config.setAlphaBits(parseAlphaBits(getString(rasteriserNode, "alphaBits")));
			config.setNumSamples(parseNumSamples(getString(rasteriserNode, "numSamples")));
			config.setTileSize(parseTileSize(getString(rasteriserNode, "tileSize")));
			config.setUseEGL(getBoolean(rasteriserNode, "useEGL", false));
			config.setUseOSMesa(getBoolean(rasteriserNode, "useOSMesa", false));
			config.setEglDevice(parseEglDevice(getString(rasteriserNode, "eglDevice")));
		}
		
		int legacyLayerNumber = 0;
		List<DimensionEntry> dimensions = normalizeDimensions(root, configNode, config);
		for (DimensionEntry entry : dimensions) {
			Element mapElement = entry.element();
			DimensionConfig map = new DimensionConfig(entry.id());
			map.setNumZoomLevels(parseNumZoomLevels(getString(mapElement, "numZoomLevels")));
			map.setMarkerVisibility(parseMarkerVisibility(mapElement));
			map.setOverlays(parseOverlays(getChild(mapElement, "overlays"), file.toPath().toAbsolutePath().getParent()));
			map.setShowPlayerInventories(getBoolean(mapElement, "showPlayerInventories", false));
			
			map.setWorldDir( new File(getString(mapElement, "worldDir")) );
			
			map.setClosestZoomSize( parseClosestZoomSize(getString(mapElement, "closestZoomSize")));
			
			DimensionInfo dimensionInfo = parseDimension(getString(mapElement, "id", getString(mapElement, "dimension")));
			map.setDimension(dimensionInfo.dimension());
			map.setDimensionInfo(dimensionInfo);
			String name = getString(mapElement, "name");
			map.setName(name.isBlank() ? dimensionInfo.dimension().getName() : name);
			if (name.isBlank()) map.setNameTranslationKey(dimensionInfo.dimension().getNameTranslationKey());
			
			final int cameraAngle = parseCameraAngle( getString(mapElement, "cameraAngle") );
			map.setCameraAngleDeg(cameraAngle);
			
			final int elevationAngle = parseElevationAngle( getString(mapElement, "cameraElevation") );
			map.setCameraElevationDeg(elevationAngle);

			map.setOrigin(parseOrigin(getString(mapElement, "origin")));
			
			Element subsetNode = getChild(mapElement, "subset");
			map.setWorldSubset(parseWorldSubset(subsetNode));
			


			parseRenderOptions(mapElement, map);
			
			map.setNorthDirection( parseNorthDirection( getString(mapElement, "north")));
			map.setCustomCompassRose( getString(mapElement, "compassRose"));
			
			// Sign filter
			Element signsNode = getChild(mapElement, "signs");
			if (signsNode != null) {
				map.setSignFilter(parseSignFilter(getString(signsNode, "filter")));
			}
			
			Element viewsNode = getChild(mapElement, "views");
			if (viewsNode != null)
			{
				ViewFilterType viewFilterType = parseViewFilter( getString(viewsNode, "filter"));
				map.setViewFilter( new ViewFilter(viewFilterType) );
				
				ViewConfig viewConfig = map.getViewConfig();
				
				ImageFormat imageFormat = parseImageFormat( getString(viewsNode, "imageFormat") );
				viewConfig.setImageFormat(imageFormat);
				
				final float compression = parseImageCompression( getString(viewsNode, "imageCompressionLevel") );
				viewConfig.setImageCompressionLevel(compression);
				
				final int drawDistance = parseDrawDistance( getString(viewsNode, "drawDistance") );
				viewConfig.setViewDistance(drawDistance);
				
				final int fov = parseFOV( getString(viewsNode, "fov") );
				viewConfig.setFOV(fov);

				final int width = parseWidth( getString(viewsNode, "width") );
				viewConfig.setWidth(width);

				final int height = parseHeight( getString(viewsNode, "height") );
				viewConfig.setHeight(height);
			}
			
			// Player filter
			Element playersNode = getChild(mapElement, "players");
			if (playersNode != null)
			{
				PlayerFilterType playerFilterType = parsePlayerFilterType( getString(playersNode, "filter") );
				Path playerFilterFile = parsePlayerFilterFile( getString(playersNode, "playerFilterFile") );
				boolean showBeds = getBoolean(playersNode, "showBeds", true);
				boolean showRespawnAnchors = getBoolean(playersNode, "showRespawnAnchors", true);
				
				PlayerFilter playerFilter = new PlayerFilter(playerFilterType, playerFilterFile, map.getWorldDir().toPath(), showBeds, showRespawnAnchors);
				map.setPlayerFilter(playerFilter);
			}
			
			// Portal filter
			Element portalsNode = getChild(mapElement, "portals");
			if (portalsNode != null)
			{
				PortalFilterType portalFilterType = parsePortalFilter( getString(portalsNode, "filter") );
				map.setPortalFilter( new PortalFilter(portalFilterType) );
			}
			
			// Container filter (legacy aliases have already been normalized).
			Element containersNode = getChild(mapElement, "containers");
			if (containersNode != null) {
				ContainerFilterType containerFilterType = parseContainerFilter(getString(containersNode, "filter"));
				map.setContainerFilter(new ContainerFilter(containerFilterType, containersNode.hasAttribute("types") ? containersNode.getAttribute("types") : null));
			}
			
			// Beacon filter
			Element beaconsNode = getChild(mapElement, "beacons");
			if (beaconsNode != null) {
				BeaconFilterType beaconFilterType = parseBeaconFilter(getString(beaconsNode, "filter"));
				map.setBeaconFilter(new BeaconFilter(beaconFilterType));
			}
			
			Element modsElement = getChild(mapElement, "mods");
			if (modsElement != null)
			{
				List<File> modJars = new ArrayList<>();
				Element[] mods = getChildren(modsElement, "mod");
				for (Element mod : mods)
				{
					modJars.add(new File(getString(mod, "path")));
				}
				
				map.setModJars(modJars);
			}
			
			Element[] layers = getChildren(mapElement, "layer");
			for (Element ownLayer : layers)
			{
				Element layerElement = inherit(mapElement, ownLayer);
				String layerId = entry.legacy() ? "Layer" + layerSuffix(legacyLayerNumber++)
						: entry.world().getId() + ".Layer" + (entry.world().getDimensions().stream().mapToInt(DimensionConfig::numLayers).sum() + map.numLayers());
				LayerConfig layer = new LayerConfig(layerId, map.getId());
				parseRenderOptions(layerElement, layer);
				
				
				LightStyle style = parseLightStyle(getString(layerElement, "lighting") );
				if (style != null)
					layer.setLightStyle(style);
				String layerName = getString(layerElement, "name");
				layer.setName(layerName.isBlank()
						? layerId.substring(layerId.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.ROOT) : layerName);
				
				String renderStyle = getString(layerElement, "renderStyle");
				if (!renderStyle.isBlank())
					layer.setRenderStyle(parseRenderStyle(renderStyle));
				
				layer.setImageFormat( parseImageFormat(getString(layerElement, "imageFormat")));
				layer.setImageCompressionLevel( parseImageCompression(getString(layerElement, "imageCompressionLevel")));
				layer.setBackgroundColor( parseBackgroundColor( getString(layerElement, "backgroundColor"), dimensionInfo.dimension() ) );
				
				layer.setUseDefaultBlockConfig( parseUseDefaultBlockConfig( getString(layerElement, "useDefaultBlocks")));
				
				layer.setCustomBlockConfig( parseCustomBlockConfig(getString(layerElement, "customBlocks")) );
				map.addLayer(layer);
			}
			
			if (entry.world() == null)
				config.addDimension(map);
			else
				entry.world().addDimension(map);
		}
		Element tweaksNode = getChild(root, "tweeks"); //Backwards compatibility with misspelled tag
		if (tweaksNode == null) {
			tweaksNode = getChild(root, "tweaks");
		}
		if (tweaksNode != null)
		{
			config.setForceLoadAwt(getBoolean(tweaksNode, "forceLoadAwt", false));
		}
		
		Element debugNode = getChild(root, "debug");
		if (debugNode != null) {
			config.setMaxTiles(parseMaxTiles(getString(debugNode, "maxTiles")));
			config.setVerbose(getBoolean(debugNode, "verbose", false));
		}
		
		return config;
	}
	

	private static void normalizeBiomeColorAliases(Element element) {
		if (!element.hasAttribute("useBiomeColours") && element.hasAttribute("useBiomeColors"))
			element.setAttribute("useBiomeColours", element.getAttribute("useBiomeColors"));
		element.removeAttribute("useBiomeColors");
		for (Element child : getChildren(element, null)) normalizeBiomeColorAliases(child);
	}

	private static void normalizeLightingAliases(Element element) {
		if (element.hasAttribute("lightStyle"))
			element.setAttribute("lighting", element.getAttribute("lightStyle"));
		element.removeAttribute("lightStyle");
		for (Element child : getChildren(element, null)) normalizeLightingAliases(child);
	}

	private static void normalizeContainerAliases(Element element) {
		if (!element.hasAttribute("containersInitiallyVisible") && element.hasAttribute("chestsInitiallyVisible")) {
			element.setAttribute("containersInitiallyVisible", element.getAttribute("chestsInitiallyVisible"));
		}
		element.removeAttribute("chestsInitiallyVisible");
		Element legacy = getChild(element, "chests");
		if (legacy != null) {
			if (getChild(element, "containers") != null) {
				log.warn("Both <containers> and <chests> are configured; using <containers>.");
				element.removeChild(legacy);
			} else {
				element.getOwnerDocument().renameNode(legacy, null, "containers");
			}
		}
		for (Element child : getChildren(element, null)) normalizeContainerAliases(child);
	}

	private record DimensionEntry(Element element, WorldConfig world, String id, boolean legacy) {}

	private static final List<String> RENDER_ATTRIBUTES = List.of("useBiomeColours", "useSmoothLighting", "useOldGrayscaleLighting", "lightmapBrightness",
			"sortTranslucentFaces", "legacyWater", "minecraft10SwampColors", "swampWaterTint", "useProceduralFluidTextures", "biomeBlendRadius");

	private static List<DimensionEntry> normalizeDimensions(Element root, Element defaults, Configuration config) {
		List<DimensionEntry> result = new ArrayList<>();
		int legacyNumber = 0;
		for (Element element : getChildren(root, null)) {
			if (element.getTagName().equals("world")) {
				String id = "World" + config.getWorlds().size();
				Element effective = inherit(defaults, element);
				String worldDir = getString(effective, "worldDir");
				if (worldDir.isBlank())
					throw new IllegalArgumentException("World " + id + " requires worldDir");
				WorldConfig world = new WorldConfig(id, new File(worldDir));
				String worldName = getString(element, "name");
				world.setName(worldName.isBlank() ? WorldConfig.defaultName(world.getWorldDir()) : worldName);
				String jar = getString(effective, "minecraftJar");
				world.setMinecraftJar(jar.isBlank() ? null : new File(jar));
				// A world's own texturePack or <resourcePacks> replaces the inherited packs as a whole.
				world.setTexturePacks(parseResourcePacks(declaresResourcePacks(element) ? element : effective));
				world.setUsingProgrammerArt(getBoolean(effective, "useProgrammerArt", false));
				world.setMarkerVisibility(parseMarkerVisibility(effective));
				world.setShowPlayerInventories(getBoolean(effective, "showPlayerInventories", false));
				parseRenderOptions(effective, world);
				Element mods = getChild(effective, "mods");
				if (mods != null)
					world.setModJars(java.util.Arrays.stream(getChildren(mods, "mod"))
							.map(mod -> new File(getString(mod, "path"))).toList());
				config.addWorld(world);
				int dimensionNumber = 0;
				for (Element dimension : getChildren(element, null)) {
					if (!isDimension(dimension))
						continue;
					Element resolved = inherit(effective, dimension);
					// The save directory belongs to the world, never to a nested dimension.
					resolved.setAttribute("worldDir", worldDir);
					result.add(new DimensionEntry(resolved, world, id + ".Dimension" + dimensionNumber++, false));
				}
			} else if (isDimension(element)) {
				result.add(new DimensionEntry(inherit(defaults, element), null, "Map" + legacyNumber++, true));
			}
		}
		return result;
	}

	private static boolean isDimension(Element element) {
		return element.getTagName().equals("dimension") || element.getTagName().equals("map");
	}

	private static String layerSuffix(int index) {
		StringBuilder result = new StringBuilder();
		do {
			result.insert(0, (char) ('A' + index % 26));
			index = index / 26 - 1;
		} while (index >= 0);
		return result.toString();
	}

	/** Merge only settings; hierarchy children always belong to their original scope. */
	private static boolean declaresResourcePacks(Element element) {
		return element.hasAttribute("texturePack") || getChild(element, "resourcePacks") != null;
	}

	/**
	 * Resource packs, highest priority first, from {@code <resourcePacks><resourcePack path="..."/></resourcePacks>},
	 * or from the single-pack {@code texturePack} attribute when there is no {@code <resourcePacks>} element.
	 */
	static List<File> parseResourcePacks(Element element) {
		Element packs = getChild(element, "resourcePacks");
		if (packs != null) {
			if (element.hasAttribute("texturePack") && !getString(element, "texturePack").isBlank())
				log.warn("Both texturePack and <resourcePacks> are configured; using <resourcePacks>.");
			List<File> result = new ArrayList<>();
			for (Element pack : getChildren(packs, "resourcePack")) {
				String path = getString(pack, "path");
				if (path.isBlank())
					log.warn("Ignoring <resourcePack> without a path");
				else
					result.add(new File(path));
			}
			return result;
		}
		String pack = getString(element, "texturePack");
		return pack.isBlank() ? new ArrayList<>() : new ArrayList<>(List.of(new File(pack)));
	}

	private static Element inherit(Element defaults, Element overrides) {
		Element result = (Element) overrides.cloneNode(false);
		if (defaults != null) {
			for (int i = 0; i < defaults.getAttributes().getLength(); i++) {
				Node attribute = defaults.getAttributes().item(i);
				if (attribute.getNodeName().equals("name"))
					continue;
				result.setAttribute(attribute.getNodeName(), attribute.getNodeValue());
			}
			for (Element child : getChildren(defaults, null)) {
				if (!List.of("world", "dimension", "map", "layer").contains(child.getTagName()))
					result.appendChild(child.cloneNode(true));
			}
		}
		for (int i = 0; i < overrides.getAttributes().getLength(); i++) {
			Node attribute = overrides.getAttributes().item(i);
			result.setAttribute(attribute.getNodeName(), attribute.getNodeValue());
		}
		for (Element child : getChildren(overrides, null)) {
			Element previous = getChild(result, child.getTagName());
			if (previous != null && !List.of("layer", "map", "dimension", "world").contains(child.getTagName())) {
				Element merged = List.of("mods", "subset", "resourcePacks").contains(child.getTagName())
						? (Element) child.cloneNode(true) : inherit(previous, child);
				result.replaceChild(merged, previous);
			} else {
				result.appendChild(child.cloneNode(true));
			}
		}
		if (!List.of("config", "world", "dimension", "map", "layer").contains(overrides.getTagName()))
			return result;
		Element render = getChild(result, "render");
		if (render == null) {
			render = result.getOwnerDocument().createElement("render");
			result.appendChild(render);
		}
		Element ownRender = getChild(overrides, "render");
		for (String attribute : RENDER_ATTRIBUTES) {
			if (defaults != null && defaults.hasAttribute(attribute) && !render.hasAttribute(attribute))
				render.setAttribute(attribute, defaults.getAttribute(attribute));
			if (overrides.hasAttribute(attribute))
				render.setAttribute(attribute, overrides.getAttribute(attribute));
			if (ownRender != null && ownRender.hasAttribute(attribute))
				render.setAttribute(attribute, ownRender.getAttribute(attribute));
		}
		return result;
	}

	private static void parseRenderOptions(Element element, RenderOptions options) {
		Element render = getChild(element, "render");
		options.setUseBiomeColours(getBoolean(render, "useBiomeColours", getBoolean(element, "useBiomeColours", true)));
		options.setSmoothLit(getBoolean(render, "useSmoothLighting", getBoolean(element, "useSmoothLighting", true)));
		options.setOldGrayscaleLighting(getBoolean(render, "useOldGrayscaleLighting", false));
		String brightness = getString(render, "lightmapBrightness");
		if (StringUtils.isNotBlank(brightness)) {
			try {
				options.setLightmapBrightness(Float.parseFloat(brightness.trim()));
			} catch (IllegalArgumentException e) {
				throw new IllegalArgumentException("Invalid lightmapBrightness '" + brightness + "'; expected a number between 0 and 1", e);
			}
		}
		options.setSortTranslucentFaces(getBoolean(render, "sortTranslucentFaces", true));
		options.setLegacyWater(getBoolean(render, "legacyWater", false));
		options.setMinecraft10SwampColors(getBoolean(render, "minecraft10SwampColors", false));
		String swampTint = getString(render, "swampWaterTint");
		if (StringUtils.isNotBlank(swampTint)) {
			try {
				options.setSwampWaterTint(SwampWaterTint.valueOf(swampTint.trim().toUpperCase(java.util.Locale.ROOT)));
			} catch (IllegalArgumentException e) {
				log.warn("Invalid swampWaterTint '{}'; using auto", swampTint);
			}
		}
		options.setProceduralFluidTextures(getBoolean(render, "useProceduralFluidTextures", false));
		String radius = getString(render, "biomeBlendRadius");
		if (StringUtils.isNotBlank(radius))
			options.setBiomeBlendRadius(parseBiomeBlendRadius(radius));
	}

	static OverlayConfig parseOverlays(Element element, java.nio.file.Path configDir) {
		OverlayConfig overlays = new OverlayConfig();
		if (element == null)
			return overlays;
		overlays.setChunkGrid(parseOverlayVisibility(element, "chunkGrid", OverlayConfig.Visibility.OFF));
		overlays.setRegionGrid(parseOverlayVisibility(element, "regionGrid", OverlayConfig.Visibility.OFF));
		overlays.setSlimeChunks(parseOverlayVisibility(element, "slimeChunks", OverlayConfig.Visibility.OFF));
		overlays.setWorldBorder(parseOverlayVisibility(element, "worldBorder", OverlayConfig.Visibility.OFF));
		String file = getString(element, "file");
		if (!file.isBlank()) {
			overlays.setFeaturesFile(configDir == null ? new File(file) : configDir.resolve(file).toFile());
			overlays.setFeatures(parseOverlayVisibility(element, "fileVisible", OverlayConfig.Visibility.SHOWN));
		}
		String elevation = getString(element, "y");
		if (!elevation.isBlank()) {
			try {
				overlays.setElevation(Integer.parseInt(elevation.trim()));
			} catch (NumberFormatException e) {
				log.warn("Invalid overlay y '{}'; using {}", elevation, OverlayConfig.DEFAULT_ELEVATION);
			}
		}
		return overlays;
	}

	private static OverlayConfig.Visibility parseOverlayVisibility(Element element, String attribute, OverlayConfig.Visibility defaultValue) {
		String value = getString(element, attribute);
		try {
			return OverlayConfig.Visibility.parse(value, defaultValue);
		} catch (IllegalArgumentException e) {
			log.warn("Invalid overlay setting {}=\"{}\"; use off, on or hidden", attribute, value);
			return defaultValue;
		}
	}

	private static MarkerVisibility parseMarkerVisibility(Element element) {
		MarkerVisibility visibility = new MarkerVisibility();
		visibility.setSpawn(getBoolean(element, "spawnInitiallyVisible", true));
		visibility.setPlayers(getBoolean(element, "playersInitiallyVisible", true));
		visibility.setPortals(getBoolean(element, "portalsInitiallyVisible", true));
		visibility.setSigns(getBoolean(element, "signsInitiallyVisible", true));
		visibility.setBeds(getBoolean(element, "bedsInitiallyVisible", true));
		visibility.setRespawnAnchors(getBoolean(element, "respawnAnchorsInitiallyVisible", true));
		visibility.setViews(getBoolean(element, "viewsInitiallyVisible", true));
		visibility.setContainers(getBoolean(element, "containersInitiallyVisible", false));
		visibility.setBeacons(getBoolean(element, "beaconsInitiallyVisible", true));
		return visibility;
	}

	private static Element loadXml(File file, String rootName) {
		try {
			DocumentBuilder docBuilder = DocumentBuilderFactory.newInstance().newDocumentBuilder();
			
			Document doc = docBuilder.parse(file);
			NodeList nodeList = doc.getElementsByTagName(rootName);
			return (Element)nodeList.item(0);
		} catch (FileNotFoundException e) {
			log.error("Could not find file: {}", file.getAbsolutePath());
		} catch (Exception e) {
			log.error("Exception: ", e);
		}
		
		return null;
	}
	
	public static Element getChild(Element parent, String name)
	{
		if (parent == null)
			return null;
		NodeList list = parent.getChildNodes();
		for (int i=0; i<list.getLength(); i++)
		{
			Node n = list.item(i);
			if (n.getNodeType() == Node.ELEMENT_NODE && n.getNodeName().equals(name))
			{
				return (Element)n;
			}
		}
		
		return null;	
	}
	
	public static Element[] getChildren(Element parent, String name)
	{
		List<Element> result = new ArrayList<>();
		
		NodeList list = parent.getChildNodes();
		for (int i=0; i<list.getLength(); i++)
		{
			Node n = list.item(i);
			if (n.getNodeType() == Node.ELEMENT_NODE && (name == null || n.getNodeName().equals(name)))
			{
				result.add( (Element)n );
			}
		}
		
		return result.toArray(new Element[0]);
	}
	
	public static String getString(Element element, String attributeName)
	{
		if (element == null || attributeName == null)
			return "";
		
		return element.getAttribute(attributeName);
	}

	public static String getString(Element element, String attributeName, String defaultValue) {
		if (element == null || attributeName == null) {
			return defaultValue;
		}

		String value = element.getAttribute(attributeName);
		if (value.equals("")) {
			value = defaultValue;
		}

		return value;
	}

	static int parseEglDevice(String value) {
		if (value == null || value.isBlank()) {
			return -1;
		}
		try {
			int device = Integer.parseInt(value.trim());
			if (device >= 0) {
				return device;
			}
		} catch (NumberFormatException ignored) {
			// fall through to the error below
		}
		throw new IllegalArgumentException("eglDevice must be a device index of 0 or more, but was '" + value + "'");
	}

	public static boolean getBoolean(Element element, String attributeName, boolean defaultValue) {
		if (element == null || attributeName == null)
			return defaultValue;

		String elementString = element.getAttribute(attributeName);

		if (elementString.isEmpty())
			return defaultValue;

		return elementString.equalsIgnoreCase("true");
	}

	private static WorldSubset parseWorldSubset(Element subsetNode) {
		if (subsetNode != null) {
			HeightRange parentRange = parseHeightRange(subsetNode);
			Element[] shapes = getChildren(subsetNode, null);
			if (shapes.length == 0)
				return new FullWorldSubset(parentRange);
			if (shapes.length > 1 || shapes[0].getTagName().equals("PolygonalSubset")
					|| shapes[0].hasAttribute("exclude") || parentRange.isBounded()
					|| shapes[0].hasAttribute("minY") || shapes[0].hasAttribute("maxY")) {
				return parseSubsetUnion(shapes, parentRange);
			}

			Element circularNode = getChild(subsetNode, "CircularSubset");
			if (circularNode != null) {
				long radius = 0;
				try {
					radius = Long.parseLong(circularNode.getAttribute("radius"));
				} catch (NumberFormatException e) {
					log.error("Failed to parse subset radius", e);
				}

				Vector3l origin = null;
				if (circularNode.hasAttribute("origin")) {
					origin = parseOrigin(circularNode.getAttribute("origin"));
				}

				if (radius > 0) {
					return new CircularWorldSubset(origin, radius);
				}
			}
			
			Element rectangularNode = getChild(subsetNode, "RectangularSubset");
			if (rectangularNode != null) {
				long width = 0;
				long depth = 0;
				
				try {
					width = Long.parseLong(rectangularNode.getAttribute("width"));
					depth = Long.parseLong(rectangularNode.getAttribute("depth"));
				} catch (NumberFormatException e) {
					log.error("Failed to parse rectangular subset attributes", e);
				}

				Vector3l origin = null;
				if (rectangularNode.hasAttribute("origin")) {
					origin = parseOrigin(rectangularNode.getAttribute("origin"));
				}
				
				if (width > 0 && depth > 0) {
					return new RectangularWorldSubset(origin, width, depth);
				}
			}
		}

		return new FullWorldSubset();
	}

	private static WorldSubset parseSubsetUnion(Element[] shapes, HeightRange parentRange) {
		List<UnionWorldSubset.Member> members = new ArrayList<>();
		List<BoundedWorldSubset> exclusions = new ArrayList<>();
		for (int i = 0; i < shapes.length; i++) {
			Element child = shapes[i];
			String name = child.getAttribute("name").strip();
			try {
				HeightRange range = parseHeightRange(child);
				BoundedWorldSubset shape = switch (child.getTagName()) {
					case "CircularSubset" -> new CircularWorldSubset(parseSubsetOrigin(child), parseSubsetSize(child, "radius"), range);
					case "RectangularSubset" -> new RectangularWorldSubset(parseSubsetOrigin(child), parseSubsetSize(child, "width"),
							parseSubsetSize(child, "depth"), range);
					case "PolygonalSubset" -> parsePolygonalSubset(child, range);
					default -> throw new IllegalArgumentException("expected CircularSubset, RectangularSubset, or PolygonalSubset");
				};
				switch (child.getAttribute("exclude").strip()) {
					case "true" -> exclusions.add(shape);
					case "", "false" -> members.add(new UnionWorldSubset.Member(name, shape));
					default -> throw new IllegalArgumentException("exclude must be true or false");
				}
			} catch (IllegalArgumentException e) {
				String label = name.isEmpty() ? "" : " (" + name + ")";
				throw new IllegalArgumentException("Subset union entry " + (i + 1) + label
						+ ", <" + child.getTagName() + ">: " + e.getMessage(), e);
			}
		}
		if (members.size() == 1 && exclusions.isEmpty() && !parentRange.isBounded()) {
			return members.getFirst().shape();
		}
		return new UnionWorldSubset(members, exclusions, parentRange);
	}

	private static Vector3l parseSubsetOrigin(Element shape) {
		if (!shape.hasAttribute("origin")) {
			return null;
		}
		Vector3l origin = parseOrigin(shape.getAttribute("origin"));
		if (origin == null) {
			throw new IllegalArgumentException("origin must be a pair of block coordinates (x, z)");
		}
		return origin;
	}

	private static PolygonalWorldSubset parsePolygonalSubset(Element shape, HeightRange range) {
		if (shape.hasAttribute("origin")) {
			throw new IllegalArgumentException("omit origin for a polygon with absolute point coordinates");
		}
		Element[] children = getChildren(shape, null);
		List<PolygonalWorldSubset.Point> points = new ArrayList<>(children.length);
		for (int i = 0; i < children.length; i++) {
			Element point = children[i];
			try {
				if (!point.getTagName().equals("Point") || getChildren(point, null).length > 0 || !point.getTextContent().isBlank()) {
					throw new IllegalArgumentException("expected an empty <Point x=\"…\" z=\"…\"/> element");
				}
				points.add(new PolygonalWorldSubset.Point(parsePointCoordinate(point, "x"), parsePointCoordinate(point, "z")));
			} catch (IllegalArgumentException e) {
				throw new IllegalArgumentException("point " + (i + 1) + ": " + e.getMessage(), e);
			}
		}
		return new PolygonalWorldSubset(points, range);
	}

	private static long parsePointCoordinate(Element point, String attribute) {
		try {
			return Long.parseLong(point.getAttribute(attribute).strip());
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException(attribute + " must be a signed 64-bit block coordinate", e);
		}
	}

	private static HeightRange parseHeightRange(Element element) {
		try {
			return new HeightRange(parseHeightBound(element, "minY"), parseHeightBound(element, "maxY"));
		} catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("<" + element.getTagName() + "> " + e.getMessage(), e);
		}
	}

	private static Integer parseHeightBound(Element element, String attribute) {
		if (!element.hasAttribute(attribute))
			return null;
		try {
			return Integer.valueOf(element.getAttribute(attribute).strip());
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException(attribute + " must be an integer", e);
		}
	}

	private static long parseSubsetSize(Element shape, String attribute) {
		long size;
		try {
			size = Long.parseLong(shape.getAttribute(attribute).strip());
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException(attribute + " must be a positive integer", e);
		}
		if (size <= 0) {
			throw new IllegalArgumentException(attribute + " must be a positive integer");
		}
		return size;
	}
}
