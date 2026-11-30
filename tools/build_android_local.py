"""独立 Android 调试构建；只读工程，不调用 Gradle，不清理旧产物。"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import secrets
import shutil
import ssl
import struct
import subprocess
import sys
import time
import urllib.request
import uuid
import xml.etree.ElementTree as ET
import zipfile

ANDROID = "{http://schemas.android.com/apk/res/android}"
ET.register_namespace("android", ANDROID[1:-1])
PROJECT = Path(__file__).resolve().parents[1] / "android"
ROOT = Path(__file__).resolve().parents[1] / "build-android-local"
TOOLCHAIN = Path(os.environ.get("PLAYHUB_ANDROID_TOOLCHAIN", str(ROOT / "toolchain")))
RUNTIME = ["commons-compress-1.27.1.jar", "xz-1.10.jar", "jsoup-1.18.3.jar",
           "commons-io-2.16.1.jar", "commons-codec-1.17.1.jar", "commons-lang3-3.16.0.jar"]
TEST = ["junit-4.13.2.jar", "hamcrest-core-1.3.jar", "json-20240303.jar"]
AAR = "jlibtorrent-android-2.1.3.0.aar"


def sha(path):
    digest = hashlib.sha256()
    with path.open("rb") as src:
        for data in iter(lambda: src.read(1024 * 1024), b""):
            digest.update(data)
    return digest.hexdigest()


def checked_zip(path):
    with zipfile.ZipFile(path) as z:
        bad = z.testzip()
        if bad:
            raise RuntimeError(f"ZIP CRC 校验失败：{path}: {bad}")


def safe_entries(z):
    for item in z.infolist():
        p = PurePosixPath(item.filename)
        if p.is_absolute() or ".." in p.parts or "\\" in item.filename:
            raise RuntimeError(f"压缩包路径不安全：{item.filename}")
        yield item


def run(label, command, env=None):
    global REPORT
    print(f"[{label}]", flush=True)
    proc = subprocess.run([str(v) for v in command], stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, env=env)
    try:
        text = proc.stdout.decode("utf-8")
    except UnicodeDecodeError:
        text = proc.stdout.decode("mbcs" if os.name == "nt" else "utf-8", errors="replace")
    (WORK / (label + ".log")).write_text(text, encoding="utf-8")
    REPORT["steps"][label] = {"exit": proc.returncode}
    print(text, end="" if text.endswith("\n") else "\n", flush=True)
    if proc.returncode:
        raise RuntimeError(f"{label} 失败，退出码 {proc.returncode}；见 {WORK / (label + '.log')}")
    return text


def official_download(url, destination, expected=None):
    if not url.startswith(("https://repo.maven.apache.org/maven2/", "https://dl.google.com/dl/android/maven2/",
                           "https://github.com/frostwire/frostwire-jlibtorrent/releases/")):
        raise RuntimeError("拒绝非声明官方仓库：" + url)
    destination.parent.mkdir(parents=True, exist_ok=True)
    temporary = destination.with_name(destination.name + "." + uuid.uuid4().hex + ".part")
    context = ssl.create_default_context()
    print("下载：" + url, flush=True)
    with urllib.request.urlopen(url, context=context, timeout=120) as src, temporary.open("xb") as dst:
        if not src.geturl().startswith("https://"):
            raise RuntimeError("拒绝 HTTPS 降级")
        shutil.copyfileobj(src, dst, length=1024 * 1024)
    checked_zip(temporary)
    if expected and sha(temporary) != expected:
        raise RuntimeError("下载 SHA-256 不一致：" + temporary.name)
    temporary.rename(destination)
    return destination


def resolve_artifact(item, folders, fetch):
    problems = []
    for folder in folders:
        path = folder / item["name"]
        if not path.is_file():
            continue
        try:
            if sha(path) != item["sha256"]:
                raise RuntimeError("SHA-256 不一致，可能仍在下载")
            checked_zip(path)
            out = WORK / "deps" / item["name"]
            shutil.copy2(path, out)
            if sha(out) != item["sha256"]:
                raise RuntimeError("依赖快照期间文件变化")
            return out
        except (RuntimeError, zipfile.BadZipFile) as exc:
            problems.append(f"{path}: {exc}")
    if fetch:
        if item["name"] == AAR:
            url = "https://github.com/frostwire/frostwire-jlibtorrent/releases/download/release/2.1.3.0/" + AAR
        else:
            coordinate = item["coordinate"].split("@")[0].split(":")
            group, artifact, version = coordinate
            url = "https://repo.maven.apache.org/maven2/" + group.replace(".", "/") + f"/{artifact}/{version}/{item['name']}"
        return official_download(url, WORK / "deps" / item["name"], item["sha256"])
    raise RuntimeError("缺少完整且通过锁文件校验的依赖：" + item["name"] + "\n" + "\n".join(problems))


def desugar_artifact(args):
    name = "desugar_jdk_libs-2.1.5.jar"
    candidates = [args.desugar] if args.desugar else []
    candidates += [args.deps / name, ROOT / name, ROOT / "downloads" / name]
    cache = TOOLCHAIN / "gradle-user-home/caches/modules-2/files-2.1/com.android.tools/desugar_jdk_libs/2.1.5"
    if cache.is_dir():
        candidates += list(cache.glob("*/*.jar"))
    for path in candidates:
        if path and path.is_file():
            checked_zip(path)
            if sha(path) != "d8044befae095781b9a80bf1faa92edc30382d75d437476784c1bf991598a976":
                raise RuntimeError("脱糖库与已从官方 HTTPS 获取的固定版本摘要不一致")
            target = WORK / "deps" / name
            shutil.copy2(path, target)
            REPORT["desugar"] = {"file": str(path), "sha256": sha(target), "origin": "本地官方工具链依赖缓存；仅记录摘要，不声称独立签名认证"}
            return target
    if not args.fetch:
        raise RuntimeError("缺少 desugar_jdk_libs:2.1.5；请提供 --desugar 或显式 --fetch")
    url = "https://dl.google.com/dl/android/maven2/com/android/tools/desugar_jdk_libs/2.1.5/" + name
    target = official_download(url, WORK / "deps" / name, "d8044befae095781b9a80bf1faa92edc30382d75d437476784c1bf991598a976")
    REPORT["desugar"] = {"url": url, "sha256": sha(target), "origin": "官方 Google Maven、系统默认 TLS 验证；摘要为下载后记录"}
    return target


def desugar_configuration(args):
    name = "desugar_jdk_libs_configuration-2.1.5.jar"
    candidates = [args.desugar_configuration] if args.desugar_configuration else []
    candidates += [args.deps / name, ROOT / name, ROOT / "downloads" / name]
    cache = TOOLCHAIN / "gradle-user-home/caches/modules-2/files-2.1/com.android.tools/desugar_jdk_libs_configuration/2.1.5"
    if cache.is_dir():
        candidates += list(cache.glob("*/*.jar"))
    target = WORK / "deps" / name
    for path in candidates:
        if path and path.is_file():
            checked_zip(path)
            shutil.copy2(path, target)
            break
    else:
        if not args.fetch:
            raise RuntimeError("缺少正式 desugar_jdk_libs_configuration:2.1.5，需 --desugar-configuration 或 --fetch")
        official_download("https://dl.google.com/dl/android/maven2/com/android/tools/desugar_jdk_libs_configuration/2.1.5/" + name, target)
    if sha(target) != "7bc9051b3a1ec19806311dcb6aa9b9ba7ef9c22caa6f4810da55bde285fb7770":
        raise RuntimeError("脱糖配置与已从官方 HTTPS 获取的固定版本摘要不一致")
    REPORT["desugar_configuration"] = {"sha256": sha(target), "file": str(target)}
    return target


def java_argfile(label, arguments):
    path = WORK / (label + ".args")
    path.write_text("\n".join('"' + str(v).replace("\\", "/").replace('"', '\\"') + '"' for v in arguments) + "\n", encoding="utf-8")
    return "@" + str(path)


def android_system_image(platform, jdk, work):
    core = platform.parent / 'core-for-system-modules.jar'
    if not core.is_file():
        raise RuntimeError('缺少 Android 官方 core-for-system-modules.jar')
    module = work / 'android-system-module'
    module.mkdir()
    descriptor = module / 'module-info.java'
    with zipfile.ZipFile(core) as archive:
        packages = sorted({name.rsplit('/', 1)[0].replace('/', '.') for name in archive.namelist()
                           if name.endswith('.class') and '/' in name and not name.startswith('META-INF/')})
    descriptor.write_text('module java.base {\n' + ''.join('exports ' + package + ';\n' for package in packages) + '}\n', encoding='utf-8')
    def command(name, *arguments):
        result = subprocess.run([str(jdk / ('bin/' + name + '.exe'))] + [str(arg) for arg in arguments],
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        if result.returncode:
            raise RuntimeError('Android 核心模块生成失败：' + result.stdout.decode('utf-8', errors='replace'))
    command('javac', '-source', '9', '-target', '9', '--system', 'none', '--patch-module',
            'java.base=' + str(core), '-d', module, descriptor)
    jmods = module / 'jmods'
    jmods.mkdir()
    command('jmod', 'create', '--module-version', '17', '--target-platform', 'android',
            '--class-path', str(module) + os.pathsep + str(core), jmods / 'java.base.jmod')
    image = module / 'image'
    command('jlink', '--module-path', jmods, '--add-modules', 'java.base', '--output', image,
            '--disable-plugin', 'system-modules')
    # javac 通过宿主文件系统提供者读取映像；它只读取模块，不提供任何宿主 API 类。
    shutil.copy2(jdk / 'lib/jrt-fs.jar', image / 'lib/jrt-fs.jar')
    # 负向哨兵：JDK 存在、Android 不公开的 API 必须在这个编译环境中报错。
    canary_directory = work / 'android-api-canary'
    canary_directory.mkdir()
    canary = canary_directory / 'AndroidApiCanary.java'
    canary.write_text('class AndroidApiCanary { Object probe() { return java.net.Authenticator.getDefault(); } }', encoding='utf-8')
    result = subprocess.run([str(jdk / 'bin/javac.exe'), '-J-Duser.language=en', '-source', '17', '-target', '17',
                             '--system', str(image), '-cp', str(platform), '-d', str(canary_directory), str(canary)],
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    (module / 'android-api-canary.log').write_bytes(result.stdout)
    if result.returncode == 0 or b'getDefault' not in result.stdout:
        raise RuntimeError('Android API 隔离哨兵未按预期拒绝 Authenticator.getDefault')
    return image


def main(args):
    project = args.project.resolve()
    if args.output.resolve() == project or project in args.output.resolve().parents:
        raise RuntimeError("输出必须位于 Android 工程以外")
    sdk = args.sdk.resolve()
    tools = sdk / "build-tools/35.0.0"
    platform = sdk / "platforms/android-35/android.jar"
    java = args.jdk / "bin/java.exe"
    javac = args.jdk / "bin/javac.exe"
    keytool = args.jdk / "bin/keytool.exe"
    for path in [java, javac, keytool, platform, tools / "aapt2.exe", tools / "zipalign.exe", tools / "lib/d8.jar", tools / "lib/apksigner.jar"]:
        if not path.is_file():
            raise RuntimeError("工具不存在：" + str(path))
    version = run("javac-version", [javac, "-version"])
    if not re.search(r"javac 17[.\s]", version):
        raise RuntimeError("必须使用 JDK17")
    run("d8-version", [java, "-cp", tools / "lib/d8.jar", "com.android.tools.r8.D8", "--version"])
    REPORT["tools"] = {"sdk": str(sdk), "jdk": str(args.jdk), "d8_sha256": sha(tools / "lib/d8.jar")}
    gradle = (project / "app/build.gradle").read_text(encoding="utf-8")
    def setting(name, numeric=False):
        pattern = r"\b" + name + (r"\s+(\d+)" if numeric else r"\s+['\"]([^'\"]+)['\"]")
        match = re.search(pattern, gradle)
        if not match:
            raise RuntimeError("无法读取 Gradle 配置：" + name)
        return int(match[1]) if numeric else match[1]
    package = setting("applicationId")
    namespace = setting("namespace")
    minimum = setting("minSdk", True)
    target = setting("targetSdk", True)
    code = setting("versionCode", True)
    version_name = setting("versionName")
    if minimum != 26 or target != 35:
        raise RuntimeError("此管线要求现有 API26/35 配置，拒绝静默改变")
    REPORT["config"] = dict(package=package, namespace=namespace, minSdk=minimum, targetSdk=target, versionCode=code, versionName=version_name)
    source = project / "app/src/main"
    snapshot = WORK / "source"
    shutil.copytree(source, snapshot)
    REPORT["sources"] = {p.relative_to(snapshot).as_posix(): sha(p) for p in snapshot.rglob("*") if p.is_file()}
    changed = [name for name, digest in REPORT["sources"].items() if not (source / name).is_file() or sha(source / name) != digest]
    if changed:
        raise RuntimeError("源码快照期间发生编辑，请在源码稳定后重试：" + ", ".join(changed))
    lock = json.loads((project / "dependencies.lock.json").read_text(encoding="utf-8"))
    by_name = {item["name"]: item for item in lock["artifacts"]}
    anonymous = re.findall(r"'([^']+:[^']+:[^']+)': '([0-9a-f]{64})'", gradle)
    if len(anonymous) != 7:
        raise RuntimeError("匿名网络依赖锁缺失或数量变化，需重新核对官方 POM")
    for coordinate, digest in anonymous:
        _, artifact, version = coordinate.split(":")
        name = artifact + "-" + version + ".jar"
        by_name[name] = dict(name=name, coordinate=coordinate, sha256=digest)
        RUNTIME.append(name)
    REPORT["anonymous_dependency_lock"] = {coordinate: digest for coordinate, digest in anonymous}
    folders = [project / "tools/deps", args.deps]
    required = RUNTIME + (TEST if args.test else [])
    # commons-compress 的 Pack200 类引用可选 ASM；保留完整 JAR 时一并打包，避免缺类。
    asm_item = {"name": "asm-9.7.jar", "coordinate": "org.ow2.asm:asm:9.7",
                "sha256": "adf46d5e34940bdf148ecdd26a9ee8eea94496a72034ff7141066b3eea5c4e9d"}
    by_name[asm_item["name"]] = asm_item
    required.append(asm_item["name"])
    asm_cache = TOOLCHAIN / "gradle-user-home/caches/modules-2/files-2.1/org.ow2.asm/asm/9.7"
    if asm_cache.is_dir():
        folders += [p for p in asm_cache.iterdir() if p.is_dir()]
    deps = {name: resolve_artifact(by_name[name], folders, args.fetch) for name in required}
    aar = WORK / "aar"
    aar.mkdir()
    try:
        deps[AAR] = resolve_artifact(by_name[AAR], folders, args.fetch)
    except RuntimeError as exc:
        if not args.compile_only:
            raise
        standalone = "jlibtorrent-2.1.3.0.jar"
        deps[standalone] = resolve_artifact(by_name[standalone], folders, False)
        classes_aar = deps[standalone]
        REPORT["compile_only_limitation"] = str(exc) + "；仅使用锁定同版正式 Java JAR 检查源码，不进行 APK/JNI 验证"
        print(REPORT["compile_only_limitation"], flush=True)
    else:
        with zipfile.ZipFile(deps[AAR]) as z:
            for item in safe_entries(z):
                z.extract(item, aar)
        classes_aar = aar / "classes.jar"
    REPORT["dependencies"] = {name: sha(path) for name, path in deps.items()}
    checked_zip(classes_aar)
    libraries = [deps[name] for name in RUNTIME] + [deps["asm-9.7.jar"], classes_aar] + sorted((aar / "libs").glob("*.jar"))
    REPORT["jni"] = {p.relative_to(aar).as_posix(): sha(p) for p in (aar / "jni").rglob("*.so")}
    if not REPORT["jni"] and not args.compile_only:
        raise RuntimeError("正式 jlibtorrent AAR 未包含 JNI 库")
    manifest_path = snapshot / "AndroidManifest.xml"
    manifest_text = manifest_path.read_text(encoding="utf-8").replace("${applicationId}", package)
    if "${" in manifest_text:
        raise RuntimeError("Manifest 仍有未解析占位符")
    manifest = ET.fromstring(manifest_text)
    manifest.set("package", package)
    manifest.set(ANDROID + "versionCode", str(code))
    manifest.set(ANDROID + "versionName", version_name)
    uses = manifest.find("uses-sdk")
    if uses is None:
        uses = ET.SubElement(manifest, "uses-sdk")
    uses.set(ANDROID + "minSdkVersion", str(minimum))
    uses.set(ANDROID + "targetSdkVersion", str(target))
    app = manifest.find("application")
    app.set(ANDROID + "debuggable", "true")
    app.set(ANDROID + "extractNativeLibs", "true")
    library_manifest = ET.parse(aar / "AndroidManifest.xml").getroot() if (aar / "AndroidManifest.xml").is_file() else ET.Element("manifest")
    for node in library_manifest:
        if node.tag == "uses-sdk":
            if int(node.get(ANDROID + "minSdkVersion", "1")) > minimum:
                raise RuntimeError("AAR 要求的最小 API 高于应用")
        elif node.tag == "application":
            if node.attrib or len(node):
                raise RuntimeError("AAR 含需显式处理的 application 合并项")
        elif node.tag in ("uses-permission", "uses-feature", "queries"):
            manifest.append(node)
        else:
            raise RuntimeError("AAR 含未处理的 Manifest 项：" + node.tag)
    ET.ElementTree(manifest).write(manifest_path, encoding="utf-8", xml_declaration=True)
    generated = WORK / "generated"
    generated.mkdir()
    resources = WORK / "compiled-res.zip"
    run("aapt2-compile", [tools / "aapt2.exe", "compile", "--dir", snapshot / "res", "-o", resources])
    link = [tools / "aapt2.exe", "link", "-I", platform, "--manifest", manifest_path,
            "--java", generated, "--custom-package", namespace, "--auto-add-overlay",
            "--min-sdk-version", minimum, "--target-sdk-version", target,
            "--version-code", code, "--version-name", version_name, "-o", WORK / "resources.apk", resources]
    if (snapshot / "assets").is_dir():
        link += ["-A", snapshot / "assets"]
    if (aar / "res").is_dir() and any(p.is_file() for p in (aar / "res").rglob("*")):
        library_res = WORK / "library-res.zip"
        run("aapt2-compile-library", [tools / "aapt2.exe", "compile", "--dir", aar / "res", "-o", library_res])
        link += ["-R", library_res]
    if (aar / "assets").is_dir():
        link += ["-A", aar / "assets"]
    run("aapt2-link", link)
    config = generated.joinpath(*namespace.split(".")) / "BuildConfig.java"
    config.parent.mkdir(parents=True, exist_ok=True)
    config.write_text(f"package {namespace};\npublic final class BuildConfig {{\n"
                      f" public static final boolean DEBUG=true;\n public static final String APPLICATION_ID={json.dumps(package)};\n"
                      f" public static final String BUILD_TYPE=\"debug\";\n public static final int VERSION_CODE={code};\n"
                      f" public static final String VERSION_NAME={json.dumps(version_name)};\n}}\n", encoding="utf-8")
    classes = WORK / "classes"
    classes.mkdir()
    sources = sorted((snapshot / "java").rglob("*.java")) + sorted(generated.rglob("*.java"))
    classpath = os.pathsep.join(str(p) for p in [platform] + libraries)
    # 只用官方 Android 核心库生成系统模块，不允许宿主 JDK 补全不存在的 Android API。
    system_image = android_system_image(platform, args.jdk, WORK)
    javac_args = ["-encoding", "UTF-8", "-source", "17", "-target", "17", "--system", system_image, "-XDstringConcat=inline", "-proc:none", "-g", "-cp", classpath, "-d", classes] + sources
    REPORT["android_api_compilation"] = {"system": str(system_image), "core_sha256": sha(platform.parent / "core-for-system-modules.jar"), "platform": str(platform), "classpath": classpath}
    run("javac-main", [javac, java_argfile("javac-main", javac_args)])
    if args.test:
        tests = WORK / "tests"
        shutil.copytree(project / "app/src/test/java", tests)
        core_classes = WORK / "test-classes"
        core_classes.mkdir()
        core_names = ["Policies", "Game", "Catalog", "Net", "SourceResolver", "SafeExtractor", "GithubMirrors", "AkamsNodes", "AnonymousConnection"]
        core_sources = [snapshot.joinpath("java", *namespace.split("."), name + ".java") for name in core_names]
        test_jars = [deps[name] for name in TEST] + libraries
        test_cp = os.pathsep.join(str(p) for p in test_jars)
        run("javac-test", [javac, java_argfile("javac-test", ["-encoding", "UTF-8", "--release", "17", "-proc:none", "-cp", test_cp, "-d", core_classes] + core_sources + sorted(tests.rglob("*.java")))])
        test_classes = [namespace + "." + p.stem for p in sorted(tests.rglob("*Test.java"))]
        run("junit", [java, "-Dfile.encoding=UTF-8", "-cp", str(core_classes) + os.pathsep + test_cp, "org.junit.runner.JUnitCore"] + test_classes)
    if args.compile_only:
        REPORT["result"] = "编译通过；未执行 DEX、打包、签名或设备安装"
        return
    desugar = desugar_artifact(args)
    configuration_jar = desugar_configuration(args)
    with zipfile.ZipFile(configuration_jar) as z:
        configs = [n for n in z.namelist() if n.endswith("desugar.json")]
        if len(configs) != 1:
            raise RuntimeError("desugar JAR 未提供唯一 desugar.json；需检查正式配置制品")
        desugar_config = WORK / "desugar.json"
        desugar_config.write_bytes(z.read(configs[0]))
    program_jar = WORK / "program.jar"
    with zipfile.ZipFile(program_jar, "w", compression=zipfile.ZIP_DEFLATED) as z:
        for path in classes.rglob("*.class"):
            z.write(path, path.relative_to(classes).as_posix())
    # Java 多版本 JAR 的宿主模块声明不可作为 Android 程序类输入。
    filtered = []
    for number, library in enumerate(libraries):
        out = WORK / "deps" / f"android-{number}-{library.name}"
        with zipfile.ZipFile(library) as source_z, zipfile.ZipFile(out, "w", compression=zipfile.ZIP_DEFLATED) as out_z:
            for item in source_z.infolist():
                if item.filename.endswith(".class") and not item.filename.startswith("META-INF/") and item.filename != "module-info.class":
                    out_z.writestr(item.filename, source_z.read(item))
        filtered.append(out)
    dex = WORK / "dex"
    dex.mkdir()
    keep = WORK / "desugar-keep.pro"
    run("d8", [java, "-Xmx2g", "-cp", tools / "lib/d8.jar", "com.android.tools.r8.D8", "--debug",
               "--min-api", minimum, "--lib", platform, "--desugared-lib", desugar_config,
               "--desugared-lib-pg-conf-output", keep, "--output", dex, program_jar] + filtered)
    library_dex = WORK / "desugar-dex"
    library_dex.mkdir()
    l8 = [java, "-Xmx2g", "-cp", tools / "lib/d8.jar", "com.android.tools.r8.L8", "--release",
          "--min-api", minimum, "--lib", platform, "--desugared-lib", desugar_config,
          "--output", library_dex, desugar, configuration_jar]
    if keep.is_file() and keep.stat().st_size:
        l8 += ["--pg-conf", keep]
    run("l8", l8)
    unsigned = WORK / "unsigned.apk"
    resources_seen = {}
    def add(z, name, data, stored=False):
        if name in resources_seen:
            if resources_seen[name] != hashlib.sha256(data).hexdigest():
                raise RuntimeError("打包资源重复且内容不同：" + name)
            return
        resources_seen[name] = hashlib.sha256(data).hexdigest()
        z.writestr(name, data, compress_type=zipfile.ZIP_STORED if stored else zipfile.ZIP_DEFLATED)
    with zipfile.ZipFile(unsigned, "w") as z:
        with zipfile.ZipFile(WORK / "resources.apk") as res:
            for item in res.infolist():
                add(z, item.filename, res.read(item), item.filename == "resources.arsc")
        dex_paths = sorted(dex.glob("classes*.dex")) + sorted(library_dex.glob("classes*.dex"))
        if not dex_paths:
            raise RuntimeError("DEX 输出为空")
        for n, path in enumerate(dex_paths, 1):
            add(z, "classes" + (str(n) if n > 1 else "") + ".dex", path.read_bytes())
        for path in (aar / "jni").rglob("*.so"):
            data = path.read_bytes()
            if data[:4] != b"\x7fELF":
                raise RuntimeError("JNI 不是有效 ELF：" + str(path))
            add(z, "lib/" + path.relative_to(aar / "jni").as_posix(), data)
        services = {}
        for library in libraries:
            with zipfile.ZipFile(library) as lib:
                for item in lib.infolist():
                    name = item.filename
                    if item.is_dir() or name.endswith(".class") or name == "module-info.class" or name.startswith("META-INF/versions/"):
                        continue
                    upper = name.upper()
                    if upper in ("META-INF/MANIFEST.MF", "META-INF/INDEX.LIST") or upper.endswith((".SF", ".RSA", ".DSA", ".EC")):
                        continue
                    if name.startswith("META-INF/services/"):
                        services.setdefault(name, set()).update(lib.read(item).decode("utf-8").splitlines())
                    elif upper.startswith(("META-INF/LICENSE", "META-INF/NOTICE", "META-INF/DEPENDENCIES")):
                        add(z, "META-INF/upstream/" + library.stem + "/" + name.split("/")[-1], lib.read(item))
                    else:
                        add(z, name, lib.read(item))
        for name, lines in services.items():
            add(z, name, ("\n".join(sorted(lines)) + "\n").encode("utf-8"))
    aligned = WORK / "aligned.apk"
    run("zipalign", [tools / "zipalign.exe", "-P", "16", "-f", "4", unsigned, aligned])
    keys = args.output.resolve() / "keys"
    keys.mkdir(exist_ok=True)
    keystore = keys / "playhub-manual-debug.p12"
    secret_file = keys / "playhub-manual-debug.password"
    if keystore.is_file() != secret_file.is_file():
        raise RuntimeError("独立调试密钥和密码文件状态不一致，不覆盖已有密钥")
    if not keystore.exists():
        with secret_file.open("x", encoding="ascii") as dst:
            dst.write(secrets.token_urlsafe(36))
        env = os.environ.copy()
        env["PLAYHUB_DEBUG_KEY_PASSWORD"] = secret_file.read_text(encoding="ascii")
        run("keytool-generate", [keytool, "-genkeypair", "-noprompt", "-keystore", keystore, "-storetype", "PKCS12", "-alias", "playhub-local-debug", "-keyalg", "RSA", "-keysize", "3072", "-validity", "3650", "-dname", "CN=PlayHub Local Debug,OU=Development,O=PlayHub,C=US", "-storepass:env", "PLAYHUB_DEBUG_KEY_PASSWORD", "-keypass:env", "PLAYHUB_DEBUG_KEY_PASSWORD"], env)
    final = WORK / f"PlayHub-{version_name}-manual-debug.apk"
    signer = [java, "-jar", tools / "lib/apksigner.jar"]
    signer_env = os.environ.copy()
    signer_env["PLAYHUB_DEBUG_KEY_PASSWORD"] = secret_file.read_text(encoding="ascii").strip()
    run("apksigner-sign", signer + ["sign", "--ks", keystore, "--ks-key-alias", "playhub-local-debug", "--ks-pass", "env:PLAYHUB_DEBUG_KEY_PASSWORD", "--key-pass", "env:PLAYHUB_DEBUG_KEY_PASSWORD", "--min-sdk-version", minimum, "--v1-signing-enabled", "true", "--v2-signing-enabled", "true", "--v3-signing-enabled", "true", "--v4-signing-enabled", "false", "--out", final, aligned], signer_env)
    verification = run("apksigner-verify", signer + ["verify", "--verbose", "--print-certs", "--min-sdk-version", minimum, final])
    if not re.search(r"Verified using v2 scheme.*true", verification):
        raise RuntimeError("APK v2 签名未验证通过")
    run("zipalign-verify", [tools / "zipalign.exe", "-c", "-P", "16", "-v", "4", final])
    badging = run("aapt2-badging", [tools / "aapt2.exe", "dump", "badging", final])
    if f"package: name='{package}'" not in badging or not re.search(rf"(?:minSdkVersion|sdkVersion):'{minimum}'", badging) or f"targetSdkVersion:'{target}'" not in badging:
        raise RuntimeError("最终 APK 包名或 SDK 不一致")
    with zipfile.ZipFile(final) as z:
        names = z.namelist()
        if len(names) != len(set(names)):
            raise RuntimeError("APK 含重复路径")
        if any(name.lower().endswith((".p12", ".jks", ".keystore", ".password", ".java", ".class")) for name in names):
            raise RuntimeError("APK 意外包含密钥或源码/字节码")
        expected_jni = {"lib/" + n.removeprefix("jni/") for n in REPORT["jni"]}
        if not expected_jni.issubset(names):
            raise RuntimeError("APK 未完整包含 AAR 的 JNI ABI")
        if z.testzip():
            raise RuntimeError("最终 APK CRC 校验失败")
    REPORT["apk"] = {"file": str(final), "size": final.stat().st_size, "sha256": sha(final), "jni": sorted(expected_jni)}
    REPORT["result"] = "APK 静态构建、对齐和签名验证通过；未实测设备安装及运行"
    print("APK：" + str(final), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", type=Path, default=PROJECT)
    parser.add_argument("--sdk", type=Path, default=Path(os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME") or str(TOOLCHAIN / "sdk")))
    parser.add_argument("--jdk", type=Path, default=Path(os.environ["JAVA_HOME"]) if os.environ.get("JAVA_HOME") else None)
    parser.add_argument("--deps", type=Path, default=TOOLCHAIN / "java-deps")
    parser.add_argument("--output", type=Path, default=ROOT)
    parser.add_argument("--desugar", type=Path)
    parser.add_argument("--desugar-configuration", type=Path)
    parser.add_argument("--fetch", action="store_true", help="显式允许从官方 HTTPS 仓库补齐缺失依赖")
    parser.add_argument("--execute", action="store_true", help="实际执行完整构建，默认仅校验脚本参数")
    parser.add_argument("--compile-only", action="store_true", help="实际资源处理与 javac 编译，不执行 D8 或签名")
    parser.add_argument("--test", action="store_true", help="编译并运行既有 CoreTest，测试依赖不进入 APK")
    args = parser.parse_args()
    if not args.execute and not args.compile_only:
        print("脚本已准备；未运行构建。使用 --compile-only --test 或 --execute --test；缺依赖时显式 --fetch。")
        sys.exit(0)
    if args.jdk is None:
        parser.error("Specify --jdk or set JAVA_HOME to a JDK 17 installation.")
    args.output.mkdir(parents=True, exist_ok=True)
    WORK = args.output / (time.strftime("run-%Y%m%d-%H%M%S-") + uuid.uuid4().hex[:8])
    WORK.mkdir()
    (WORK / "deps").mkdir()
    REPORT = {"time": time.strftime("%Y-%m-%dT%H:%M:%S%z"), "steps": {},
              "limits": "不调用 Gradle，不修改工程，不复制用户密钥，不关闭 TLS 验证，不清理旧产物；未执行设备安装、启动、JNI 或功能验证。"}
    print("隔离构建目录：" + str(WORK), flush=True)
    try:
        main(args)
        status = 0
    except Exception as exc:
        REPORT["result"] = "失败"
        REPORT["error"] = str(exc)
        print(str(exc), file=sys.stderr, flush=True)
        status = 1
    finally:
        (WORK / "result.json").write_text(json.dumps(REPORT, ensure_ascii=False, indent=2), encoding="utf-8")
    sys.exit(status)
