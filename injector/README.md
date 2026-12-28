# Marlow injector for Minecraft 1.21.11

`dist/MarlowClient.exe` loads Marlow v6 into a running vanilla or Fabric 1.21.11 game. No mod needs to be installed.

1. Start the game and wait for the title screen, or join a world.
2. Open `MarlowClient.exe`, pick the game, press **Inject**. The game reloads its textures once.
3. Press **Right Shift** to open Marlow.
4. **Misc > SelfDestruct** takes it out again. Injecting again brings it back.

If something fails, details are in `%TEMP%\MarlowClient-<pid>.log`. Hooks that could not be placed are listed in the game log as `[Marlow] Hook not placed`.

## Building

    python injector/build.py --check

This needs JDK 21 or later, the MSVC Build Tools, and one earlier `gradlew compileClientJava` so Loom has prepared the game. `--check-only` repeats the checks without building. The checks run the real DLL and exe against the real game classes in a plain Java process; they never start the game.

## How it works

- `tools/Flatten.java` turns every mixin into a class of static methods and writes the list of places in the game that call them (`hooks.txt`). A running JVM cannot add methods or fields to loaded classes, so mixins cannot be used as they are.
- tiny-remapper makes one copy with vanilla's names and one with Fabric's names.
- `payload.cpp` is the DLL. It finds the game's class loader, hands both jars to `MemoryLoader`, and lets `Hooks` edit the game's methods while the JVM re-reads those classes.
- Private game members are reached through `Access`.
- `Boot` starts the client on the game thread. Self Destruct turns the modules off, restores the original game code, then frees and deletes the DLL.
- `glass.cpp` draws the window with Marlow's own colours, font and icons.

The same source still builds the normal Fabric mod with `gradlew build`. `FabricEntry` starts it there, and SelfDestruct only shows up when the client was injected.
