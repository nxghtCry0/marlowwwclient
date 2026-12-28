import glob
import json
import os
import re
import shutil
import subprocess
import sys
import zipfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "injector"
BUILD = ROOT / "build" / "inject"
DIST = ROOT / "dist"
ASSETS = ROOT / "src/main/resources/assets"
OWN = ASSETS / "imnotcheatingyouare"
CACHE = Path.home() / ".gradle" / "caches"
LOOM = CACHE / "fabric-loom"
JDK = Path(os.environ.get("JAVA_HOME", r"C:\Program Files\Java\jdk-25"))
INJECT = "com/eclipseware/imnotcheatingyouare/client/inject/"
CALLBACKS = "org/spongepowered/asm/mixin/injection/callback/"
FABRIC_ONLY = ("FabricEntry", "FabricGlyphLockMixin", "DataGenerator", "NanoVG", "utils/remnant/")
CALLBACK_NAMES = ("CallbackInfo", "CallbackInfoReturnable", "Cancellable", "CancellationException")


def newest(pattern):
    found = [f for f in glob.glob(str(pattern)) if not f.endswith("-sources.jar")]
    if not found:
        sys.exit(f"Not found: {pattern}")
    return max(found, key=os.path.getmtime)


def maven(path):
    return newest(CACHE / "modules-2/files-2.1" / path)


def run(arguments):
    command = [str(a) for a in arguments]
    result = subprocess.run(command, capture_output=True, text=True, encoding="utf-8", errors="replace", cwd=ROOT)
    if result.returncode:
        sys.exit(f"{result.stdout}\n{result.stderr}\nFailed: {command[0]}")
    return result.stdout


def java(*arguments):
    return run([JDK / "bin/java", *arguments])


def joined(paths):
    return os.pathsep.join(str(p) for p in paths)


def game_libraries():
    text = (LOOM / "1.21.11/mojang_minecraft_info.json").read_text("utf-8")
    jars = [maven("org.jspecify/jspecify/*/*/jspecify-*[0-9].jar")]
    for library in json.loads(text)["libraries"]:
        group, name, version, *classifier = library["name"].split(":")
        if not classifier:
            jar = f"{group}/{name}/{version}/*/{name}-{version}.jar"
            jars += glob.glob(str(CACHE / "modules-2/files-2.1" / jar))
    return jars


ASM = [maven(f"org.ow2.asm/{n}/9.10.1/*/{n}-9.10.1.jar") for n in ("asm", "asm-tree", "asm-commons")]
MIXIN = maven("net.fabricmc/sponge-mixin/*/*/sponge-mixin-0.17.4+mixin.0.8.7.jar")
IMGUI = [maven(f"io.github.spair/imgui-java-{n}/1.86.12/*/imgui-java-{n}-1.86.12.jar") for n in ("binding", "lwjgl3")]
IMGUI_WINDOWS = maven("io.github.spair/imgui-java-natives-windows/1.86.12/*/imgui-java-natives-windows-1.86.12.jar")


def compile_client(libraries):
    widened = glob.glob(str(ROOT / ".gradle/loom-cache/minecraftMaven/net/minecraft/*/*/*[0-9].jar"))
    if not widened:
        sys.exit("Run gradlew compileClientJava once so Loom prepares the game jars.")
    widened += glob.glob(str(ROOT / ".gradle/loom-cache/remapped_mods/remapped/**/*.jar"), recursive=True)
    widened = [jar for jar in widened if not jar.endswith("-sources.jar")]
    widened.append(maven("net.fabricmc/fabric-loader/*/*/fabric-loader-*[0-9].jar"))
    widened.append(maven("org.lwjgl/lwjgl-nanovg/3.3.3/*/lwjgl-nanovg-3.3.3.jar"))
    extras = maven("io.github.llamalad7/mixinextras-fabric/*/*/mixinextras-fabric-*[0-9].jar")
    classes = BUILD / "classes"
    names = [f'"{f.as_posix()}"' for f in (ROOT / "src/client/java").rglob("*.java")]
    path = joined([*widened, *libraries, *ASM, *IMGUI, MIXIN, extras]).replace("\\", "/")
    listing = BUILD / "sources.txt"
    listing.write_text("\n".join([f'-cp "{path}"', *names]), "utf-8")
    run([JDK / "bin/javac", "--release", "21", "-proc:none", "-nowarn", "-encoding", "UTF-8", "-d", classes,
         f"@{listing}"])
    with zipfile.ZipFile(BUILD / "named.jar", "w") as jar:
        for file in classes.rglob("*.class"):
            name = file.relative_to(classes).as_posix()
            if not any(part in name for part in FABRIC_ONLY):
                jar.write(file, name)


def compile_flatten():
    run([JDK / "bin/javac", "-nowarn", "-cp", joined(ASM), "-d", BUILD / "tool", ROOT / "tools/Flatten.java"])


def flatten(*arguments):
    return java("-cp", joined([BUILD / "tool", *ASM]), "Flatten", *arguments)


def pack_common():
    seen = set()
    with zipfile.ZipFile(BUILD / "common.jar", "w", zipfile.ZIP_DEFLATED) as out:

        def take(path, wanted):
            with zipfile.ZipFile(path) as jar:
                for name in jar.namelist():
                    if name not in seen and wanted(name):
                        seen.add(name)
                        out.writestr(name, jar.read(name))

        def is_class(name):
            return name.endswith(".class") and not name.startswith(("META-INF", "module-info"))

        callbacks = {f"{CALLBACKS}{name}.class" for name in CALLBACK_NAMES}
        for path in (*ASM[:2], *IMGUI):
            take(path, is_class)
        take(MIXIN, callbacks.__contains__)
        take(IMGUI_WINDOWS, lambda name: name.endswith("imgui-java64.dll"))
        for file in ASSETS.rglob("*"):
            if file.is_file():
                out.write(file, file.relative_to(ASSETS.parent).as_posix())


def write_font():
    data = json.loads((OWN / "gui_data/satoshi_metrics.json").read_text("utf-8"))
    lines = ["#pragma once", "struct Glyph {", "    float advance, x, y, w, h, u0, v0, u1, v1;", "};"]
    for weight in ("medium", "semibold"):
        glyphs = data["weights"][weight]["glyphs"]
        lines.append(f"constexpr Glyph k{weight.capitalize()}Glyphs[] = {{")
        for code in range(32, 127):
            values = [glyphs[str(code)].get(key, 0) for key in ("adv", "x", "y", "w", "h", "u0", "v0", "u1", "v1")]
            lines.append("    {" + ", ".join(f"{float(v)}f" for v in values) + "},")
        lines.append("};")
    (BUILD / "font_metrics.h").write_text("\n".join(lines) + "\n", "utf-8")


def copy_images():
    gui = OWN / "textures/gui"
    icons = [gui / f"icons/{name}.png" for name in ("log_in", "compass", "box", "power")]
    for file in (gui / "font/satoshi_atlas.png", *icons):
        shutil.copy2(file, BUILD)


def msvc_env():
    vcvars = newest(r"C:\Program Files*\Microsoft Visual Studio\*\*\VC\Auxiliary\Build\vcvars64.bat")
    output = subprocess.run(f'cmd /c ""{vcvars}" >nul && set"', capture_output=True, text=True, encoding="utf-8", errors="replace").stdout
    return dict(line.split("=", 1) for line in output.splitlines() if "=" in line)


def shell(command, env):
    result = subprocess.run(f'cmd /c "{command}"', cwd=BUILD, env=env, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if result.returncode:
        sys.exit(f"{result.stdout}\n{result.stderr}\nFailed: {command}")


def link(name, sources, output, extra, env):
    shell(f'rc /nologo /i "{SOURCE}" /fo {name}.res "{SOURCE / name}.rc"', env)
    folders = (SOURCE, BUILD, JDK / "include", JDK / "include/win32")
    includes = " ".join(f'/I "{f}"' for f in folders)
    files = " ".join(f'"{SOURCE / s}"' for s in sources)
    flags = "/nologo /std:c++20 /O2 /W4 /WX /EHsc /MT /MP /DNOMINMAX /DUNICODE /D_UNICODE"
    shell(f"cl {flags} {includes} {files} {name}.res /Fe:{output} {extra}", env)


def build():
    shutil.rmtree(BUILD, ignore_errors=True)
    BUILD.mkdir(parents=True)
    DIST.mkdir(exist_ok=True)
    libraries = game_libraries()
    game = newest(LOOM / "minecraftMaven/net/minecraft/minecraft-merged/1.21.11-loom.mappings.1_21_11.layered*/*.jar")
    mappings = newest(LOOM / "1.21.11/loom.mappings.1_21_11.layered*/mappings.tiny")
    remapper = maven("net.fabricmc/tiny-remapper/*/*/tiny-remapper-*-fat.jar")
    with ThreadPoolExecutor() as pool:
        env = pool.submit(msvc_env)
        steps = [pool.submit(compile_client, libraries), pool.submit(compile_flatten), pool.submit(pack_common),
                 pool.submit(write_font), pool.submit(copy_images)]
        for step in steps:
            step.result()
        config = ROOT / "src/client/resources/imnotcheatingyouare.client.mixins.json"
        print(flatten("flatten", BUILD / "named.jar", BUILD / "flat.jar", game, config).strip())

        def remap(names):
            raw = BUILD / f"{names}-raw.jar"
            java("-jar", remapper, BUILD / "flat.jar", raw, mappings, "named", names, game, *libraries, *IMGUI)
            flatten("finish", raw, BUILD / f"{names}.jar")

        list(pool.map(remap, ("official", "intermediary")))
        with zipfile.ZipFile(BUILD / "official.jar") as jar:
            for name in ("MemoryLoader", "MemoryLoader$1", "MemoryLoader$1$1"):
                (BUILD / f"{name}.class").write_bytes(jar.read(f"{INJECT}{name}.class"))
        link("payload", ["payload.cpp"], "payload.dll", "/LD", env.result())
        windows = "user32.lib gdi32.lib shell32.lib gdiplus.lib shlwapi.lib"
        sources = ["window.cpp", "glass.cpp", "inject.cpp"]
        link("injector", sources, "MarlowClient.exe", f"/link /SUBSYSTEM:WINDOWS {windows}", env.result())
    exe = DIST / "MarlowClient.exe"
    shutil.copy2(BUILD / exe.name, exe)
    print(f"Built {exe} ({exe.stat().st_size:,} bytes)")


def check(names):
    package = INJECT.replace("/", ".")
    minecraft = LOOM / "minecraftMaven/net/minecraft"
    tiny = Path(newest(LOOM / "1.21.11/loom.mappings.1_21_11.layered*/mappings.tiny")).read_text("utf-8")
    if names == "official":
        jars = [LOOM / "1.21.11/minecraft-client.jar"]
    else:
        jars = [newest(minecraft / f"minecraft-{side}-intermediary/1.21.11*/*.jar") for side in ("clientonly", "common")]
    column = 1 if names == "official" else 2

    def static_method(owner, method):
        block = re.search(rf"^c\t(\S+)\t(\S+)\t{owner}\n(?:\t.*\n)*?\tm\t\(\)V\t(\S+)\t(\S+)\t{method}$", tiny, re.M)
        return f"{block[column]}/{block[column + 2]}".replace("/", ".", block[column].count("/"))

    start = ",".join((static_method("net/minecraft/SharedConstants", "tryDetectVersion"),
                      static_method("net/minecraft/server/Bootstrap", "bootStrap")))
    libraries = game_libraries()
    jna = [f for f in libraries if "java.dev.jna" in f]
    command = [JDK / "bin/java", "-XX:+EnableDynamicAgentLoading", "-Xverify:all", f"-javaagent:{BUILD / 'check.jar'}",
               f"-Dcheck.bootstrap={start}", f"-Dcheck.dll={BUILD / 'payload.dll'}", "-Dcheck.wait=1",
               "-cp", joined([BUILD / "check.jar", *ASM, *jna]), f"{package}OfflineCheck",
               BUILD / f"{names}.jar", BUILD / "common.jar", *jars, *libraries]
    log = []
    with subprocess.Popen([str(c) for c in command], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, text=True, cwd=BUILD) as process:
        for line in process.stdout:
            log.append(line.rstrip())
            if line.startswith("READY"):
                code = subprocess.run([str(DIST / "MarlowClient.exe"), "--pid", line.split()[1]]).returncode
                log.append(f"{'ok ' if code == 7 else 'BAD'} exe injects into the process (code {code})")
                process.stdin.write("\n")
                process.stdin.flush()
    good = process.returncode == 0 and not any(line.startswith("BAD") for line in log)
    return "\n".join([f"== {names}: {'passed' if good else 'FAILED'}", *log[:40]]), good


def check_all():
    libraries = game_libraries()
    classes = BUILD / "check"
    test = ROOT / "src/test/java" / INJECT / "OfflineCheck.java"
    run([JDK / "bin/javac", "-nowarn", "-cp", joined([*ASM, *libraries]), "-d", classes, test])
    manifest = BUILD / "check.txt"
    package = INJECT.replace("/", ".")
    manifest.write_text(f"Premain-Class: {package}OfflineCheck\nCan-Retransform-Classes: true\n", "utf-8")
    run([JDK / "bin/jar", "--create", "--file", BUILD / "check.jar", "--manifest", manifest, "-C", classes, "."])
    with ThreadPoolExecutor() as pool:
        results = list(pool.map(check, ("official", "intermediary")))
    for text, _ in results:
        print(text)
    if not all(good for _, good in results):
        sys.exit(1)


if __name__ == "__main__":
    if "--check-only" not in sys.argv:
        build()
    if "--check" in sys.argv or "--check-only" in sys.argv:
        check_all()
