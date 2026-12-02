# Map viewer theme and font

Two options on the global `<config>` element change how the exported map viewer looks. Neither changes the
rendered tiles, so regenerating the viewer resources is enough to apply them to an existing output.

```xml
<tectonicus version="2">
    <config outputDir="RenderedMaps" theme="minecraft" font="glyphs"/>
    <world worldDir="Worlds/Survival">
        <dimension id="minecraft:overworld">
            <layer name="Day"/>
        </dimension>
    </world>
</tectonicus>
```

## theme

- `leaflet` (default): the standard Leaflet controls with white panels and light tooltips.
- `minecraft`: controls, popups and tooltips drawn like Minecraft's GUI, labelled with the bundled
  [Mac's Minecraft](https://github.com/macimas-fonts/macsMinecraft) font (SIL Open Font License 1.1).

The theme is a separate stylesheet, `Scripts/minecraftTheme.css`, loaded after `Scripts/tectonicusStyles.css`.
A `customStyle` stylesheet still loads last and can override either theme.

## font

`font` chooses how Minecraft text is drawn: item names and tooltips, item counts, inventory and container
labels, and sign text. It does not change the menus and controls, which use the theme's font.

- `glyphs` (default): Tectonicus exports the glyphs of the Minecraft JAR's fonts and the world's resource packs,
  including Unicode and private-use characters and the CJK glyphs Minecraft downloads for the map language.
  Characters missing from those fonts, and scripts the browser has to shape (such as Arabic), fall back to the
  system font.
- `macsMinecraft`: the bundled Mac's Minecraft web font draws the text. Tectonicus skips exporting the glyphs,
  so resource pack font changes and private-use glyphs are not shown, and characters the font lacks (CJK and
  others) fall back to the system font.

Both options work in any combination. On the command line, `--theme minecraft` and `--font macsMinecraft`
override the XML settings.
