# Veltryx resource pack: Void Totem + Christmas Hat + Candy Cane

This combined pack retains the existing `ShardTools/resourcepack.zip` Void
Totem model, texture, item definition and `pack.mcmeta` unchanged. The Void
Totem still uses `shardtools:void_totem`; ordinary vanilla totems are not
overridden. Its metadata declares resource formats 46 through 97.1, including
Minecraft 26.3. The combined pack targets 26.3; older-client rendering has not
been verified.

## Christmas Hat

The hat is imported from the supplied `assets/christmas_hat.json` and
`assets/christmas_hat.bbmodel`. Its original geometry, UVs and display
transforms are retained. The five embedded Blockbench PNGs are included under
`assets/veltryx/textures/item/christmas_hat/`, with texture paths namespaced so
they do not conflict with other packs. The `veltryx:christmas_hat` item-model
definition resolves to `assets/veltryx/models/item/christmas_hat.json`.

The collectible is a model-less equippable head-slot item, not a carved
pumpkin, so it does not intentionally apply the pumpkin camera overlay. Its
size and position have **not yet been visually verified in a 26.3 client**;
test the inventory icon and worn view with the packs your server uses. The
Blockbench export uses nonstandard rotation angles, so do not assume it works
on older client versions merely because they are within the metadata range.

## Candy Cane

The candy is built directly from `assets/candy_cane.bbmodel`, including its
geometry, UVs, display transforms, referenced embedded PNGs and the explicitly
marked particle texture. Editing the `.bbmodel` no longer silently reuses an
older `candy_cane.json` export. The importer supports Java cubes with per-face
UVs and rejects unsupported project features rather than silently dropping
them. The `veltryx:candy_cane` item model is selected by the plugin.
Its appearance has **not yet been visually verified** in a 26.3 client.

After changing either source model, regenerate and validate the pack:

```sh
python3 Veltryx/tools/import_christmas_hat.py
python3 Veltryx/tools/import_candy_cane.py
python3 Veltryx/tools/test_resourcepack.py
python3 Veltryx/tools/build_resourcepack.py
python3 Veltryx/tools/build_resourcepack.py --check
```

The hat importer uses the JSON export and embedded textures; the candy importer
builds from the Blockbench project itself. The build checks that the totem is
unchanged and both models match their sources, then creates a deterministic
ZIP with `pack.mcmeta` at its root.

## Hosting

Host `Veltryx/resourcepack.zip` at an HTTPS URL reachable by players. Set
`resource-pack` and `resource-pack-sha1` in `server.properties` using the
SHA-1 printed by the build script. Update the hash whenever the ZIP changes.
Players without the pack will not see the custom models. A server can offer
one resource pack URL, so merge any other required server pack into this one
rather than replacing the Void Totem pack with a seasonal-only pack.
