/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.view;

import lombok.extern.slf4j.Slf4j;
import tectonicus.ChangeFile;
import tectonicus.ImageWriteQueue;
import tectonicus.TileRenderer;
import tectonicus.cache.FileViewCache;
import tectonicus.cache.swap.HddObjectListReader;
import tectonicus.configuration.ImageFormat;
import tectonicus.configuration.LightStyle;
import tectonicus.configuration.ViewConfig;
import tectonicus.rasteriser.Rasteriser;
import tectonicus.renderer.PerspectiveCamera;
import tectonicus.view.ViewUtil.Viewpoint;
import tectonicus.world.Sign;
import tectonicus.world.World;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;

//	get image format out of map config node
//	extract view height offset and elevation angle from sign text

@Slf4j
public class ViewRenderer
{
        public static final byte SAMPLES = 4;
    
	private final Rasteriser rasteriser;
	private final FileViewCache viewCache;	
	private final int numDownsampleThreads;
	private final ViewConfig viewConfig;
	
	public ViewRenderer(Rasteriser rasteriser, FileViewCache viewCache, final int numDownsampleThreads, ViewConfig viewConfig)
	{
		this.rasteriser = rasteriser;
		this.viewCache = viewCache;
		this.numDownsampleThreads = numDownsampleThreads;
		this.viewConfig = viewConfig;
	}

	public void output(World world, File mapDir, File viewsFile, ChangeFile changedFiles)
	{
		world.setUseSubsetHeightBounds(false);
		try {
			outputViews(world, mapDir, viewsFile, changedFiles);
		} finally {
			world.setUseSubsetHeightBounds(true);
		}
	}

	private void outputViews(World world, File mapDir, File viewsFile, ChangeFile changedFiles)
	{
		File viewsDir = new File(mapDir, "Views");
		viewsDir.mkdirs();
		
		// Find changed views
		ChangedViews changedViews = viewCache.findChangedViews(rasteriser, world, viewsFile, viewsDir, viewConfig);
		
		// Output changed views
		if (changedViews.getCount() > 0) {
			// TODO: Load custom blocks here
			log.info("Creating fallback block registry for views");
			world.loadBlockRegistry(null, true);

			world.flushChunkCache();
			world.flushGeometryCache();
			world.setLightStyle(LightStyle.Day);
			draw(viewCache, world, changedViews.getViewsFile(), viewsDir, viewConfig, LightStyle.Day, changedFiles);

			world.flushChunkCache();
			world.flushGeometryCache();
			world.setLightStyle(LightStyle.Night);
			draw(viewCache, world, changedViews.getViewsFile(), viewsDir, viewConfig, LightStyle.Night, changedFiles);

			log.info("View rendering done!");
		}
	}
	
	private void draw(FileViewCache viewCache, World world, File viewsFile, File viewsDir, ViewConfig viewConfig, LightStyle lightStyle, ChangeFile changedFiles)
	{
		log.info("Drawing {} views...", lightStyle);
		
		final ImageFormat imageFormat = viewConfig.getImageFormat();
		final float imageCompression = viewConfig.getImageCompressionLevel();
		
		HddObjectListReader<Sign> viewsIn = null;
		ImageWriteQueue imageWriteQueue = new ImageWriteQueue(numDownsampleThreads);
		try
		{
			
			viewsIn = new HddObjectListReader<>(viewsFile);
			Sign sign = new Sign();
			while (viewsIn.hasNext())
			{
				viewsIn.read(sign);
				
				if (ViewUtil.parseLightStyle(sign) != lightStyle)
					continue;
				
				Viewpoint view = ViewUtil.findView(sign);
				
				// TODO: Store size of object list in file so we can see how far through the list we are?
				// May need to have separate day/night lists for this so it's accurate
				
				log.info("Drawing view at ({}, {}, {})", view.getLookAt().x, view.getLookAt().y, view.getLookAt().z);
				
				PerspectiveCamera perspectiveCamera = ViewUtil.createCamera(rasteriser, view, viewConfig);
				perspectiveCamera.apply();
				
                                final int supersampledWidth = viewConfig.getWidth()*SAMPLES;
                                final int supersampledHeight = viewConfig.getHeight()*SAMPLES;
                                final int displayWidth = rasteriser.getDisplayWidth();
                                final int displayHeight = rasteriser.getDisplayHeight();
                                
                                // Determine the number of sections to capture based on the window size and desired capture dimensions
                                int numHorizontalSections = (int) Math.ceil((double) supersampledWidth / displayWidth);
                                int numVerticalSections = (int) Math.ceil((double) supersampledHeight / displayHeight);

                                // Create an image to hold the entire screenshot
                                final int pixelFormat = viewConfig.getImageFormat().hasAlpha() ? BufferedImage.TYPE_4BYTE_ABGR : BufferedImage.TYPE_3BYTE_BGR;

                                BufferedImage viewImage = new BufferedImage(viewConfig.getWidth(), viewConfig.getHeight(), pixelFormat);
                                Graphics2D viewGraphics = (Graphics2D)viewImage.getGraphics();
                                viewGraphics.setColor(TileRenderer.clearColour);
                                viewGraphics.fillRect(0, 0, viewImage.getWidth(), viewImage.getHeight());

                                viewGraphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                                viewGraphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                                viewGraphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

                                // Iterate over each section and capture it
                                world.takeIncompleteDraw();
                                boolean captured = true;
                                sections:
                                for (int y = 0; y < numVerticalSections; y++) {
                                        for (int x = 0; x < numHorizontalSections; x++) {
                                                // Calculate the dimensions and starting coordinates of the section to capture
                                                int sectionWidth = Math.min(displayWidth, supersampledWidth - x * displayWidth);
                                                int sectionHeight = Math.min(displayHeight, supersampledHeight - y * displayHeight);
                                                int sectionStartX = x * displayWidth;
                                                int sectionStartY = y * displayHeight;

                                                // Capture the section
                                                rasteriser.resetState();
                                                rasteriser.clear(new Color(0, 0, 0));
                                                rasteriser.setViewport(-sectionStartX, -sectionStartY, supersampledWidth, supersampledHeight);

                                                world.draw(perspectiveCamera, true, false);

                                                BufferedImage viewSection = rasteriser.takeScreenshot(0, 0, sectionWidth, sectionHeight, imageFormat);
                                                if (viewSection == null) {
                                                        log.error("Error: Rasteriser.takeScreenshot gave us a null image (format: {})", imageFormat);
                                                        captured = false;
                                                        break sections;
                                                }

                                                // Draw the section onto the final image
                                                viewGraphics.drawImage(
                                                        viewSection,
                                                        sectionStartX/SAMPLES,
                                                        (supersampledHeight-sectionStartY-sectionHeight)/SAMPLES,
                                                        sectionWidth/SAMPLES,
                                                        sectionHeight/SAMPLES,
                                                        null);
                                        }
                                }
                                viewGraphics.dispose();
                                // A view showing a chunk with blocks missing is written but not cached, so the next run draws it again.
                                boolean complete = !world.takeIncompleteDraw();

                                if (!captured) {
                                        // Leave the hash unrecorded so the view is retried next run instead of caching a partial image.
                                        log.warn("Skipping view at ({}, {}, {}) because it could not be captured", sign.getX(), sign.getY(), sign.getZ());
                                        continue;
                                }

                                File outputFile = ViewUtil.createViewFile(viewsDir, sign, imageFormat);
                                // The sign object is reused for the next view, so hash it now and record it once the image is written.
                                Runnable recordHash = complete ? viewCache.prepareHashWrite(sign, rasteriser, world, viewConfig) : null;
                                if (!complete) {
                                        log.warn("The view at ({}, {}, {}) shows blocks or entities that could not be drawn; it will be drawn again on the next run",
                                                        sign.getX(), sign.getY(), sign.getZ());
                                        viewCache.forgetHash(sign);
                                }
                                imageWriteQueue.write(outputFile, viewImage, imageFormat, imageCompression, () -> {
                                        changedFiles.writeLine(outputFile.getAbsolutePath());
                                        if (recordHash != null)
                                                recordHash.run();
                                });
			}
		} catch (Exception e) {
			log.error("Exception: ", e);
		} finally {
			imageWriteQueue.waitUntilFinished();
			if (viewsIn != null)
				viewsIn.close();
		}
	}
}
