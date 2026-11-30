"""本地源码编译与JUnit验证；不下载依赖，不替代Gradle打包或真机测试。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
import zipfile

parser = argparse.ArgumentParser()
parser.add_argument('--sdk', type=Path, required=True)
parser.add_argument('--deps', type=Path, required=True)
parser.add_argument('--output', type=Path, required=True)
parser.add_argument('--jdk', type=Path)
args = parser.parse_args()
project = Path(__file__).resolve().parents[1]
source = project / 'app/src/main/java/cn/playhub/launcher'
args.output.mkdir(parents=True, exist_ok=True)
java = str(args.jdk / 'bin/java.exe') if args.jdk else 'java'
javac = str(args.jdk / 'bin/javac.exe') if args.jdk else 'javac'
report = {'time': time.strftime('%Y-%m-%dT%H:%M:%S%z'), 'checks': {}}


def run(name, command):
    result = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    text = result.stdout.decode('utf-8', errors='replace')
    (args.output / (name + '.log')).write_text(text, encoding='utf-8')
    print(name, 'exit', result.returncode)
    print(text)
    report['checks'][name] = {'exit': result.returncode}
    if result.returncode:
        raise RuntimeError(name + ' 失败')


try:
    manifest = ET.parse(project / 'app/src/main/AndroidManifest.xml').getroot()
    namespace = '{http://schemas.android.com/apk/res/android}'
    components = []
    for node in manifest.iter():
        if node.tag not in ('application', 'activity', 'service', 'provider', 'receiver'):
            continue
        name = node.get(namespace + 'name')
        if name:
            cls = name.removeprefix('.').split('.')[-1]
            if not (source / (cls + '.java')).is_file():
                raise RuntimeError('manifest 类不存在：' + name)
            components.append(name)
    report['checks']['manifest'] = {'components': components, 'exit': 0}
    unsupported = re.compile(r'\b(?:List|Map|Set)\.of\s*\(|\.isBlank\s*\(|\bPath\.of\s*\(|\bFiles\.(?:readString|writeString)\s*\(')
    for path in source.glob('*.java'):
        if unsupported.search(path.read_text(encoding='utf-8')):
            raise RuntimeError('生产源码重新引入未兼容的 Java9+ API：' + path.name)
    report['checks']['min-sdk-api-source'] = {'exit': 0}
    lock = json.loads((project / 'dependencies.lock.json').read_text(encoding='utf-8'))
    aar_name = 'jlibtorrent-android-2.1.3.0.aar'
    aar = args.deps / aar_name
    if not aar.is_file():
        aar = project / 'tools/deps' / aar_name
    expected = next(item for item in lock['artifacts'] if item['name'] == aar_name)
    if not aar.is_file() or aar.stat().st_size != expected['size'] or hashlib.sha256(aar.read_bytes()).hexdigest() != expected['sha256']:
        raise RuntimeError('BT AAR 缺失、截断或 SHA-256 不一致')
    native = []
    with zipfile.ZipFile(aar) as archive:
        if archive.testzip():
            raise RuntimeError('BT AAR CRC 错误')
        java_expected = next(item['sha256'] for item in lock['artifacts'] if item['name'] == 'jlibtorrent-2.1.3.0.jar')
        if hashlib.sha256(archive.read('classes.jar')).hexdigest() != java_expected:
            raise RuntimeError('BT AAR 与本地 javac 所用 Java 封装版本不一致')
        for abi, machine in {'armeabi-v7a': 40, 'arm64-v8a': 183, 'x86': 3, 'x86_64': 62}.items():
            data = archive.read('jni/' + abi + '/libjlibtorrent.so')
            if data[:4] != bytes([127]) + b'ELF' or data[5] != 1:
                raise RuntimeError('BT 原生库不是小端 ELF：' + abi)
            wide = data[4] == 2
            header = struct.unpack_from('<' + ('HHIQQQIHHHHHH' if wide else 'HHIIIIIHHHHHH'), data, 16)
            if header[1] != machine or wide != (abi in ('arm64-v8a', 'x86_64')):
                raise RuntimeError('BT 原生库 ABI 不匹配：' + abi)
            sections = [struct.unpack_from('<' + ('IIQQQQIIQQ' if wide else 'IIIIIIIIII'), data, header[5] + i * header[10]) for i in range(header[11])]
            needed = []
            for section in sections:
                if section[1] != 6:
                    continue
                strings = sections[section[6]]
                table = data[strings[4]:strings[4] + strings[5]]
                for offset in range(section[4], section[4] + section[5], section[9]):
                    tag, value = struct.unpack_from('<' + ('qQ' if wide else 'iI'), data, offset)
                    if tag == 1:
                        needed.append(table[value:table.index(bytes([0]), value)].decode('ascii'))
            if set(needed) - {'libdl.so', 'libm.so', 'libc.so', 'liblog.so', 'libandroid.so', 'libz.so'}:
                raise RuntimeError('BT 原生库还需要未验证的共享库：' + abi + str(needed))
            segments = [struct.unpack_from('<' + ('IIQQQQQQ' if wide else 'IIIIIIII'), data, header[4] + i * header[8]) for i in range(header[9])]
            alignments = [segment[-1] for segment in segments if segment[0] == 1]
            if wide and (not alignments or any(value < 16384 for value in alignments)):
                raise RuntimeError('64位 BT 原生库不满足16KiB加载段对齐：' + abi)
            native.append({'abi': abi, 'needed': needed, 'load_alignments': alignments})
    report['checks']['jni-artifact'] = {'exit': 0, 'aar': str(aar), 'libraries': native}
    jars = {}
    for folder in (project / 'tools/deps', args.deps):
        for path in folder.glob('*.jar'):
            with zipfile.ZipFile(path) as archive:
                if archive.testzip():
                    raise RuntimeError('依赖CRC错误：' + path.name)
            jars[path.name] = path.resolve()
    for item in lock['artifacts']:
        if item['name'] in jars:
            actual = hashlib.sha256(jars[item['name']].read_bytes()).hexdigest()
            if actual != item['sha256']:
                raise RuntimeError('依赖SHA-256不一致：' + item['name'])
    gradle = (project / 'app/build.gradle').read_text(encoding='utf-8')
    anonymous = re.findall(r"'([^']+:[^']+:[^']+)': '([0-9a-f]{64})'", gradle)
    if len(anonymous) != 7:
        raise RuntimeError('匿名网络依赖锁缺失或数量变化')
    anonymous_names = []
    for coordinate, digest in anonymous:
        _, artifact, version = coordinate.split(':')
        name = artifact + '-' + version + '.jar'
        if name not in jars or hashlib.sha256(jars[name].read_bytes()).hexdigest() != digest:
            raise RuntimeError('匿名网络依赖缺失或 SHA-256 不一致：' + name)
        anonymous_names.append(name)
    report['checks']['anonymous-dependency-lock'] = {'exit': 0, 'artifacts': dict(anonymous)}
    required = ['commons-compress-1.27.1.jar', 'xz-1.10.jar', 'jsoup-1.18.3.jar',
                'jlibtorrent-2.1.3.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar',
                'json-20240303.jar', 'commons-io-2.16.1.jar', 'commons-lang3-3.16.0.jar',
                'commons-codec-1.17.1.jar'] + anonymous_names
    for name in required:
        if name not in jars:
            raise RuntimeError('缺少依赖：' + name)
    report['checks']['dependencies'] = {'exit': 0, 'jars': list(jars)}
    classpath = os.pathsep.join(str(jars[name]) for name in required)
    core = args.output / 'core-classes'
    core.mkdir(exist_ok=True)
    core_names = ['Policies', 'Game', 'Catalog', 'Net', 'SourceResolver', 'SafeExtractor', 'GithubMirrors', 'AkamsNodes', 'AnonymousConnection']
    tests = sorted((project / 'app/src/test/java/cn/playhub/launcher').glob('*Test.java'))
    run('javac-core', [javac, '-encoding', 'UTF-8', '-cp', classpath, '-d', str(core)] +
        [str(source / (name + '.java')) for name in core_names] + [str(test) for test in tests])
    run('junit', [java, '-Dfile.encoding=UTF-8', '-cp', str(core) + os.pathsep + classpath,
                  'org.junit.runner.JUnitCore'] + ['cn.playhub.launcher.'+test.stem for test in tests])
    android = args.sdk / 'platforms/android-35/android.jar'
    if not android.is_file():
        raise RuntimeError('缺少官方android-35/android.jar')
    app = args.output / 'app-classes'
    generated = args.output / 'generated/cn/playhub/launcher'
    app.mkdir(exist_ok=True)
    generated.mkdir(parents=True, exist_ok=True)
    # 仅替代AGP生成的常量以检查Java类型，不能证明资源合并或DEX打包成功。
    (generated / 'R.java').write_text('package cn.playhub.launcher; public final class R { public static final class drawable { public static final int ic_playhub=1; }}', encoding='utf-8')
    version_name = re.search(r"versionName\s+'([^']+)'", gradle).group(1)
    (generated / 'BuildConfig.java').write_text('package cn.playhub.launcher; public final class BuildConfig { public static final String VERSION_NAME=' + json.dumps(version_name) + '; }', encoding='utf-8')
    import importlib.util
    spec = importlib.util.spec_from_file_location('build_android_local', project.parent / 'tools/build_android_local.py')
    builder = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(builder)
    if not args.jdk:
        raise RuntimeError('严格 Android API 编译需要显式 --jdk')
    system_image = builder.android_system_image(android, args.jdk, args.output)
    report['checks']['android-platform-classpath'] = {'exit': 0, 'system': str(system_image), 'platform': str(android)}
    run('javac-android', [javac, '-encoding', 'UTF-8', '-source', '17', '-target', '17', '--system', str(system_image),
                           '-XDstringConcat=inline', '-cp', str(android) + os.pathsep + classpath, '-d', str(app)] + [str(path) for path in source.glob('*.java')] +
        [str(path) for path in generated.glob('*.java')])
    report['result'] = 'passed'
    report['limits'] = '未执行Android运行时、UI、JNI、实际网络下载、安装与Gradle打包验证；R/BuildConfig仅为javac输出目录内常量。'
except Exception as exc:
    report['result'] = 'failed'
    report['error'] = str(exc)
    print(str(exc), file=sys.stderr)
finally:
    (args.output / 'result.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
sys.exit(0 if report['result'] == 'passed' else 1)
