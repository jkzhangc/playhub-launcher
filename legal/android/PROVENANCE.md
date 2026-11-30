# Android 依赖许可来源记录

本目录只存放第三方许可与声明原文，不改变任何依赖版本。各文件的来源、取得方式和内容摘要如下；哈希为本仓库中该文件的 SHA-256。

## 从依赖制品内直接提取（与制品条目逐字节一致）

| 制品 | 文件 | 来源 | SHA-256 |
| --- | --- | --- | --- |
| commons-compress 1.27.1 | META-INF/LICENSE.txt, META-INF/NOTICE.txt | JAR 内条目 | 见 `public-source-manifest.json` |
| commons-io 2.16.1 | META-INF/LICENSE.txt, META-INF/NOTICE.txt | JAR 内条目 | 同上 |
| commons-codec 1.17.1 | META-INF/LICENSE.txt, META-INF/NOTICE.txt | JAR 内条目 | 同上 |
| commons-lang3 3.16.0 | META-INF/LICENSE.txt, META-INF/NOTICE.txt | JAR 内条目 | 同上 |
| jsoup 1.18.3 | META-INF/LICENSE | JAR 内条目 | 同上 |
| junit 4.13.2 | LICENSE-junit.txt | JAR 内条目 | 同上 |
| hamcrest-core 1.3 | LICENSE.txt | JAR 内条目 | 同上 |
| okhttp 4.12.0 | okhttp3/internal/publicsuffix/NOTICE | JAR 内条目（仅 publicsuffix 数据声明，非完整许可） | 同上 |

## 从官方来源按版本获取

| 制品 | 声明许可 | 文件 | 来源 URL |
| --- | --- | --- | --- |
| okhttp 4.12.0 | Apache-2.0 | `okhttp-4.12.0/LICENSE.txt` | `https://raw.githubusercontent.com/square/okhttp/parent-4.12.0/LICENSE.txt` |
| okio-jvm 3.6.0 | Apache-2.0 | `okio-3.6.0/LICENSE.txt` | `https://raw.githubusercontent.com/square/okio/parent-3.6.0/LICENSE.txt` |
| kotlin-stdlib 1.9.10 等 | Apache-2.0 | `kotlin-1.9.10/LICENSE.txt` | `https://raw.githubusercontent.com/JetBrains/kotlin/v1.9.10/license/LICENSE.txt` |
| annotations 13.0 | Apache-2.0 | `annotations-13.0/LICENSE.txt` | `https://raw.githubusercontent.com/JetBrains/java-annotations/master/LICENSE.txt` |
| xz 1.10 | 0BSD | `xz-1.10/LICENSE` | `https://raw.githubusercontent.com/tukaani-project/xz-java/v1.10/COPYING` |
| asm 9.7 | BSD-3-Clause | `asm-9.7/LICENSE.txt` | `https://asm.ow2.io/license.html`（官方许可页，转为纯文本） |
| jlibtorrent 2.1.3.0 | MIT（Java 封装） | `jlibtorrent-2.1.3.0/LICENSE.md` | `https://raw.githubusercontent.com/frostwire/frostwire-jlibtorrent/release/2.1.3.0/LICENSE.md` |
| desugar_jdk_libs 2.1.5 | GPL-2.0 WITH Classpath Exception | `desugar_jdk_libs-2.1.5/LICENSE` | `https://raw.githubusercontent.com/google/desugar_jdk_libs/master/LICENSE` |
| desugar_jdk_libs_configuration 2.1.5 | BSD-3-Clause（R8 项目） | `desugar_jdk_libs_configuration-2.1.5/LICENSE` | 制品内条目 |
| json 20240303 | Public Domain | `json-20240303/LICENSE` | `https://raw.githubusercontent.com/douglascrockford/JSON-java/20240303/LICENSE` |

### 需要说明的取法

- `annotations 13.0`：该仓库未为 13.0 版本提供独立许可文件，取仓库 LICENSE（Apache-2.0 标准全文），与 POM 声明一致。
- `desugar_jdk_libs 2.1.5`：2.1.5 标签下没有 LICENSE 路径；取 POM 中声明许可所指向的仓库 LICENSE，内容为 GPL-2.0 + Classpath Exception，与 POM 一致。
- `asm 9.7`：JAR 与源码包未附带许可文件，取官方许可页正文。

## 仍未覆盖的部分

- jlibtorrent Android AAR 内含的 **原生 libtorrent 及其依赖**（BSD-3-Clause 等）未随 AAR 提供单独声明文本，本目录只有 FrostWire Java 封装的 MIT 许可。若对外分发包含该 AAR 的 APK，需另行补齐原生组件的版权与许可声明。
- 上述清单覆盖 `android/app/build.gradle` 中显式声明的依赖；Gradle 插件（AGP）、Gradle Wrapper 与传递依赖的许可未逐一收录。
- 本记录只说明来源与内容，不构成法律意见。
