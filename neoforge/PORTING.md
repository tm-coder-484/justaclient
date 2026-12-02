# NeoForge 1.21.1 port

Target verified on 2026-11-08 (Australia/Brisbane) against the official Modrinth release metadata:
[Create Aeronautics](https://modrinth.com/mod/create-aeronautics) 1.3.2+mc1.21.1
supports Minecraft 1.21.1 / NeoForge. This is a separate native build; the Fabric
1.21.11 and 26.3 source trees remain intact.

## Build and run

Use Java 21 or newer. This build has its own Gradle 9.2.1 wrapper, matching the
NeoForge 1.21.1 ModDevGradle template. From this directory:

```sh
./gradlew build
./gradlew runClient
```

From the repository root, use `./start.sh 1.21.1 build` or Windows `start.bat`
version 3. Output: `build/libs/justaclient-0.12.7+1.21.1-neoforge.jar` relative
to this directory. Install into a NeoForge 1.21.1 instance, not a Fabric instance.

## Implementation

- Native NeoForge entrypoint, lifecycle, GUI, input, chat, command, tooltip, HUD,
  world-rendering and configuration-screen integrations.
- Backported OpenGL shader programs for rounded shapes, MSDF text, glass, blur,
  colour grading, motion blur, hand effects and spatial menus. The curved-panel
  intersection avoids a ternary expression that Veil 4.3.2 rewrites incorrectly.
- Native 1.21.1 recipe, skin/cape, hitbox, sky, fog, lightmap and item hooks.
- Modrinth searches/installations select NeoForge. The Mods panel reads NeoForge
  and Forge TOML metadata, including bundled mods and required dependencies.
- Plain Java comes from `../common/`; four loader-specific classes have native
  copies. Feature/UI code has its own versioned tree, like the existing 26.3 port.
- Firefly and dry-grass ambience use original procedural equivalents, because
  those vanilla sound events do not exist in 1.21.1. The six bundled Vorbis
  files are MIT-licensed and regenerated with `python tools/generate_ambience.py`
  (requires ffmpeg). No later-version Minecraft audio is redistributed.

## Hum player

This build can control Hum, a background music player for Windows with no window, over Hum's own control channel (a
named pipe on the same computer) instead of through Windows' media controls.

- **The Hum screen**: the Command Centre's **Hum** tile, `/jhum`, or the key under Spotify > "Open the Hum player".
  Playlists (the folders in Hum's music folder, and .m3u files), the songs of the one clicked, search, and a bar
  with seek, previous / play / next, shuffle, repeat and volume. Space pauses; the arrow keys skip.
- **The Spotify card** reads Hum directly whenever Hum is running (Spotify > "Hum: control it directly", on by
  default), whatever "Spotify only" says. Media keys reach Hum the moment they are pressed, and while Hum plays the
  PowerShell helper is shut down.
- **Every player**: the media poll thread is woken by a key press and by a source with news instead of sleeping out
  its half second, and the PowerShell helper looks for a key every 40 ms and reads the player more often for a
  moment after one.
- The link and its parsing are plain Java in `../common/` (`dev.justaclient.common.hum`) with unit tests; the screen,
  the card setting and the command are in this tree only for now.
- `./gradlew runClient -PjacHumDemo=1` connects to a pretend Hum with a made-up music folder, on any system.

![The Hum screen](../docs/screenshots/neoforge-hum.png)

## Validation

- Gradle 9.2.1 build succeeds; all 270 JUnit tests pass.
- Live client loads Create 6.0.10, Sable 2.0.6 and Create Aeronautics 1.3.2,
  including their bundled Flywheel, Ponder, Veil and companion modules.
- The packaged jar loads and saves a real singleplayer world with rendering effects enabled: sky,
  lightmap, hitboxes, hand effects, ambient particles, minimap and post-processing.
- The complete in-world UI tour produces 49 screen captures, including every
  settings category, panels, helpers, vanilla menus and containers. Title screens
  were checked separately. Classic settings, Mods, ring and curved spatial menus
  also render at GUI scales 2 and 4. Real mouse clicks and slider drags were verified
  on a curved panel with Veil active. Both startup and in-world runtime self-tests pass.
- Version 0.12.6 adds 57 live GPU/menu regression checks, including a deliberately
  missing background as a negative control, per-frame repaint checks, close/return
  paths, both Mods menus, native config screens, and framebuffer clip/mask handling.
- Validation uses Java 21 and Mesa software OpenGL on Linux. Multiplayer, shader
  packs, other mod combinations, and building/flying Aeronautics vehicles have
  not been exhaustively tested. Windows launch scripts were reviewed but cannot
  be executed in this Linux environment.

![NeoForge Mods screen with Create Aeronautics loaded](../docs/screenshots/neoforge-mods.png)

![Repainted title after closing Mods](../docs/screenshots/neoforge-title-return.png)

![Spatial menu after the Veil compatibility fix](../docs/screenshots/neoforge-spatial.png)

## 0.12.6 fixes

Menus outside a world now repaint their backgrounds every frame. Blur capture
flushes buffered drawing first, and full-screen passes isolate GUI clipping and
restore render state. Reused hand/menu textures are cleared outside GUI clips.
The Mods panel uses NeoForge's loaded jar-in-jar graph instead of repeatedly
inflating installed archives. Metadata, config-factory and icon-provider failures
are isolated to their individual entries.

The reported immediate Mods crash did not reproduce with Create, Sable and
Aeronautics alone. The affected instance's exception trace is still needed to
identify which path failed in that modpack.

Developer checks (all opt-in; normal users do not run these):

```sh
./gradlew runClient -PjacPackagedJar -PjacMenuRegression=/tmp/jac-menu-regression
./gradlew runClient -PjacSelfTest -PjacUiTour=/tmp/jac-tour -PjacUiScales=2,4
./gradlew runClient -PjacSmokeWorld -PjacSelfTest -PjacUiTour=/tmp/jac-world-tour
./gradlew runClient -PjacSmokeWorld -PjacSmokeSpatial -PjacUiTour=/tmp/jac-spatial-tour
```

`jacSmokeWorld` creates/opens only `Justaclient-Port-Smoke` under this build's
`run/saves/` and enables a set of visual effects in that test instance. UI tours
save screenshots and quit when finished. Additional filters: `-PjacUiOnly=mods,hud`
and `-PjacUiWait=3500` (milliseconds).

`jacPackagedJar` builds and copies the jar into `run/mods/` and launches an empty
source set with only Minecraft/NeoForge dependencies. Development classes and
image libraries cannot hide missing dependencies in the bundled jar. Remove
`run/mods/justaclient-packaged-smoke.jar` before returning to an ordinary source run.
