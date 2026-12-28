"""Local Android Java builds with the Termux toolchain."""

import os
import shutil
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

REQUIRED = ("javac", "aapt2", "d8", "apksigner")


def sdk_paths():
    return (
        Path(os.getenv("ASTRA_ANDROID_JAR", "~/android-sdk/android.jar")).expanduser().absolute(),
        Path(os.getenv("ASTRA_ANDROID_KEYSTORE", "~/astra-debug.jks")).expanduser().absolute(),
    )


def android_sdk_status():
    jar, key = sdk_paths()
    tools = {name: bool(shutil.which(name)) for name in (*REQUIRED, "zipalign")}
    library, keystore = jar.is_file(), key.is_file()
    return {
        "installed": library and keystore and all(tools[name] for name in REQUIRED),
        "android_jar": library,
        "keystore": keystore,
        "tools": tools,
    }


def input_files(workspace, folder):
    files = []
    for path in folder.rglob("*"):
        workspace.resolve(workspace.rel(path))
        if path.is_file():
            files.append(path)
    return files


def package_dex(apk, dex):
    files = sorted(dex.glob("*.dex"))
    if not files:
        raise ValueError("No DEX files produced")
    with zipfile.ZipFile(apk, "a") as archive:
        for path in files:
            if path.name in archive.namelist():
                raise ValueError(f"Duplicate APK entry: {path.name}")
            archive.write(path, path.name)


def build_android_apk(workspace, project_dir=None, output_name=None):
    stage = "preflight"
    try:
        if not isinstance(project_dir, str) or not project_dir.strip():
            raise ValueError("Expected a relative project directory")
        project = workspace.resolve(project_dir)
        if output_name is None:
            output_name = f"{project.name}-debug.apk"
        if (
            not isinstance(output_name, str)
            or not output_name.isprintable()
            or any(c in output_name for c in ("/", "\\", ".."))
        ):
            raise ValueError("Expected an APK filename without path components")
        output_name = output_name.strip()
        if output_name.lower().endswith(".apk"):
            output_name = output_name[:-4]
        if not output_name:
            raise ValueError("Expected a non-empty APK filename")
        output_name += ".apk"
        output = workspace.resolve(workspace.rel(project / "dist" / output_name))
        status = android_sdk_status()
        if not status["installed"]:
            missing = [name for name in REQUIRED if not status["tools"][name]]
            if not status["android_jar"]:
                missing.append("android.jar")
            if not status["keystore"]:
                missing.append("astra-debug.jks")
            raise ValueError(
                f"Android SDK toolchain not installed (missing: {', '.join(missing)}). "
                "Tap 'Install Android SDK' in Setup first."
            )
        jar, key = sdk_paths()
        manifest = workspace.resolve(workspace.rel(project / "AndroidManifest.xml"))
        if not manifest.is_file():
            raise ValueError("Missing AndroidManifest.xml")
        package = ET.parse(manifest).getroot().get("package", "").strip()
        if not package:
            raise ValueError("Missing package in AndroidManifest.xml")
        res = workspace.resolve(workspace.rel(project / "res"))
        src = workspace.resolve(workspace.rel(project / "src"))
        resources = input_files(workspace, res)
        sources = [p for p in input_files(workspace, src) if p.suffix == ".java"]
        build = workspace.resolve(workspace.rel(project / "build"))
        build.mkdir(exist_ok=True)
        output.parent.mkdir(exist_ok=True)

        def run(*args):
            result = subprocess.run(
                [str(arg) for arg in args], cwd=project, timeout=120,
                capture_output=True, text=True, errors="replace",
            )
            if result.returncode:
                raise RuntimeError(result.stderr or result.stdout or f"Exit code {result.returncode}")

        # Isolate concurrent builds and never reuse stale classes or partial APKs.
        with tempfile.TemporaryDirectory(dir=build) as temp:
            work = Path(temp)
            gen, classes, dex = (work / name for name in ("gen", "classes", "dex"))
            for folder in (gen, classes, dex):
                folder.mkdir()
            apk, aligned = work / "unaligned.apk", work / "aligned.apk"
            archives = []
            if resources:
                stage = "aapt2_compile"
                archives.append(work / "res.zip")
                run("aapt2", "compile", "--dir", res, "-o", archives[0])
            stage = "aapt2_link"
            run("aapt2", "link", "-I", jar, "--manifest", manifest, "--java", gen, "-o", apk, *archives)
            stage = "javac"
            run("javac", "-classpath", jar, "-d", classes, *sources, *gen.rglob("*.java"))
            stage = "d8"
            run("d8", "--lib", jar, "--output", dex, *classes.rglob("*.class"))
            stage = "package_dex"
            package_dex(apk, dex)
            stage = "zipalign"
            if status["tools"]["zipalign"]:
                run("zipalign", "-f", "4", apk, aligned)
            else:
                shutil.copyfile(apk, aligned)
            stage = "apksigner"
            signed = work / "signed.apk"
            run(
                "apksigner", "sign", "--ks", key, "--ks-key-alias", "astradebug",
                "--ks-pass", "pass:astradebug", "--key-pass", "pass:astradebug",
                "--out", signed, aligned,
            )
            signed.replace(workspace.resolve(workspace.rel(output)))
        return {
            "ok": True,
            "apk_path": workspace.rel(output),
            "size_bytes": output.stat().st_size,
            "package_name": package,
        }
    except (OSError, ValueError, RuntimeError, ET.ParseError, subprocess.SubprocessError, zipfile.BadZipFile) as exc:
        return {"ok": False, "stage": stage, "error": str(exc).strip()[:2000]}
