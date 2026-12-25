# 听川 1.4.72 · 源码声明

本仓库基于 btm_m / ColdP 的 Aura Player，保留以下历史署名和许可。当前 Android 客户端使用应用 ID `app.tingchuan.player`。本次公开整理将部分服务参数移至本地配置，加入独立测试数据，保留 JNI 声明并排除缺少对应源码的第三方酷狗预编译库。历史记录中的版本名称、二进制分发说明和功能列表仅适用于各自对应版本。当前构建范围见 [构建说明](BUILD-TINGCHUAN.md)。

本版修改涉及播放器、歌词与锁屏、动态横幅、局域网投放、平台接入、音源调度、缓存、构建配置及法律文档。网易云音乐、QQ 音乐、酷狗、汽水、波点、酷我等名称与标识归相应权利人。兼容性说明不代表授权或合作。

[知识产权与侵权反馈](COPYRIGHT.md) · [隐私政策](PRIVACY.md) · [免责声明](DISCLAIMER.md)

字体及其许可文件见 [faces](app/src/main/assets/faces)。音乐源适配、React 和其他组件的署名见[应用内声明](app/src/main/assets/NOTICE)，CryptoJS 的许可见 [LICENSE-crypto-js.txt](app/src/main/assets/LICENSE-crypto-js.txt)。赞赏码由本版维护者提供，用于项目支持说明。

---

# Choravia 1.4.2 · 2026-12-16

本轮在原工程内进行推荐、公开歌单分页、封面、独立本机推荐和音源适配。业务字段对照 MakcRe/KuGouMusicApi、June6699/PyBodian、MoeclubM/PyBodian、Mintcolour/bodian-music-api、taotaomusic/core、feeluown/feeluown-kuwo 与 guohuiyuan/music-lib。第三方原生组件来源与限制见下文，历史署名保留。三份对照客户端、其 UI 资源及账号数据均不作为新增分发内容。

Sovelynthra 1.2.7 · 2026-12-15 · 独立修改版 / Modified build
原作者：btm_m / ColdP · Aura Player 1.0.2 · https://github.com/ColdP/AuraPlayer
修改维护：酷安 UID 26802284。主工程沿用 AGPL-3.0-or-later，源码随该版本分发。改动包括多平台目录、登录导航、聚合搜索、脚本隔离、组合首页与云端、文件校验、播放进度、媒体会话收藏、音源健康检查与播放反馈、队列拖动保护、下载列表筛选。酷狗接入参考 AliveSmusic，汽水交互参考气泡水 PRO，脚本协议参考洛雪和澄音。外部扩展、音源、服务和媒体的权利属于各自权利人；不因本软件开源而获得使用或传播许可。下列原始署名和第三方许可保留。

# Source acknowledgements

- HyperChanger — btm_m and contributors; AGPL-3.0-or-later. Navigation renderers, glass dropdowns/dialogs/search, title bars, motion, theme picker, About/Donate layouts and associated original assets are ported from the user-provided source checkout. Host injection and Xposed settings transport are excluded.
- Retro Music (GPL-3.0-or-later), copyright Hemanth Savarala and contributors. `MediaLibrary.kt` follows its merged MediaStore collection and in-memory locale sorting. `AuraAdaptiveLayout.kt` follows its resource qualifiers for adaptive layout. [Upstream source](https://github.com/RetroMusicPlayer/RetroMusicPlayer)
- MIUIX — Yukonga and contributors; Apache-2.0. UI, preference components, extended icons and progressive blur. The files in `ui/cascade/` adapt WindowIconCascadingDropdownMenu, CascadingListPopupLayout, CascadingMorphContent, MorphHeaderRow and the popup reveal mask from MIUIX; changes replace popup hosting and surfaces with the HyperChanger Backdrop recipe.
- Backdrop / Shapes — Kyant and contributors; Apache-2.0 (`io.github.kyant0:backdrop:2.0.0`, `io.github.kyant0:shapes:1.2.0`). Glass rendering and squircle shapes.
- Mochi Compose 0.3.0 — feice11 and contributors (Apache-2.0). `io.github.feice11:mochi-compose:0.3.0` renders Liquid Glass 27 through Aura Player’s `MochiGlassMaterial.kt` adapter. Upstream credits the Liquid Glass port from liquid.refract.im, the inverse layer transform from Kyant’s Backdrop, and overscroll code adapted from Cresto / Glasense. The full Apache-2.0 text is included in `app/src/main/assets/licenses/Apache-2.0.txt`. [Upstream source](https://github.com/feice11/mochi-compose/tree/v0.3.0) · [Upstream third-party notices](https://github.com/feice11/mochi-compose/blob/v0.3.0/THIRD_PARTY_NOTICES.md)
- Mochi Icons 0.3.0 — feice11 and contributors (Apache-2.0). It packages Ionicons 8.1.0 (MIT), whose license is included in `mochi-icons/LICENSE-ionicons.txt` inside the app's assets. [Ionicons license](https://github.com/feice11/mochi-compose/blob/v0.3.0/mochi-icons/src/main/assets/mochi-icons/LICENSE-ionicons.txt)
- SoftGlass 0.1.7 — Haooz and contributors (Apache-2.0). The library renders the Soft Glass material and navigation capsule through `SoftGlassMaterial.kt`. The full license is included in `app/src/main/assets/licenses/Apache-2.0.txt`. [Upstream source](https://github.com/HaoZai000/SoftGlass/tree/0.1.7)
- NeteaseCloudMusicApiEnhanced — MIT. `OfficialNeteaseClient.kt` ports request field mapping and WEAPI/EAPI encryption from module files and util/crypto.js to Kotlin/JCA. This includes the Heartbeat, daily and discovery song recommendations, and user following request mappings. The Node service remains an optional separate deployment. The original MIT license is included in `app/src/main/assets/licenses/NeteaseCloudMusicApiEnhanced-MIT.txt`.
- QQMusicApi (`jsososo/QQMusicApi`) — https://github.com/jsososo/QQMusicApi; GPL-3.0. `OfficialQqClient.kt` and `QqMusicApi.kt` reference its endpoint conventions and official `u.y.qq.com` / `c.y.qq.com` request/parameter mappings (compatible under GPLv3/AGPLv3). A self-hosted `QQMusicApi` server remains an optional separate deployment. Complete GPL-3.0 text is included in `app/src/main/assets/licenses/HyperMusicCover-GPL-3.0.txt`.
- AndroidX (Core, Activity Compose, Lifecycle, WorkManager), AndroidX Media3, JetBrains Compose Multiplatform, Coil, and OkHttp retain their respective upstream notices and licenses (Apache-2.0).
- Jellyfin Media3 FFmpeg decoder 1.9.0+1 — Jellyfin contributors (GPL-3.0). `org.jellyfin.media3:media3-ffmpeg-decoder:1.9.0+1` provides the FFmpeg software audio decoding extension for Media3. The tagged upstream source contains the build scripts and pins the AndroidX Media and FFmpeg source revisions. The full GPL-3.0 text is included in `app/src/main/assets/licenses/HyperMusicCover-GPL-3.0.txt`. [Upstream source and build files](https://github.com/jellyfin/jellyfin-androidx-media/tree/v1.9.0%2B1)
- jaudiotagger — LGPL-2.1, https://github.com/Adonai/jaudiotagger-android. Used for local audio tag editing; the complete license is included in `app/src/main/assets/licenses/jaudiotagger-LGPL-2.1.txt`.

The HyperChanger About/Donate assets and author references are retained at the user's explicit request.


HyperMusicCover — https://github.com/zyl6932/HyperMusicCover
Copyright (C) 2026 zyl6932, AGPL-3.0.
Imported via HyperChanger's 2026-10-30 snapshot: NcmLyrics, QqLyrics, KuwoLyrics,
WebLyrics, TtmlHub, QrcCrypt, TimedText, TrackName, LyricMatch, LyricParse,
LyricLine, LyricMotion, LyricFocus, LyricTransition, LyricWordRenderer,
LyricGlow and LyricGlowMask. Source hashes: docs/player-source-manifest.json.
Changes: Aura namespace; hook/thread/logging dependencies replaced by app
lifecycle adapters; current track IDs, coroutine cancellation and playback
position supplied by Media3. PlayerLyricView adapts the original row layout,
staggered springs, emphasis, cached depth blur and word rendering for a player
viewport, adding touch seeking and a continuous edge blur/fade shader.
Original notices and license texts are included:
licenses/HyperMusicCover-NOTICE.txt
licenses/HyperMusicCover-AGPL-3.0.txt
licenses/HyperMusicCover-GPL-3.0.txt

HyperLyrics Enhanced — https://github.com/juren233/HyperLyrics-Enhanced
Copyright 2026 juren233 and contributors.
GPL-3.0: lyric matching and QQ QRC decryption (combined under GPLv3/AGPLv3 s13).
Apache-2.0: Kuwo provider and LunaBeat TTML Hub client; headers retained.

Accompanist Lyrics Core 0.4.7 — https://github.com/6xingyv/Accompanist-Lyrics
Copyright its respective contributors, Apache-2.0; used unmodified as a dependency.

Lyricon Provider 0.1.85 — tomakino and contributors (Apache-2.0).
`io.github.proify.lyricon:provider:0.1.85` lets Aura Player publish synced lyrics and playback state through Lyricon Central for HyperLyrics Enhanced. The full Apache-2.0 text is included in `app/src/main/assets/licenses/Apache-2.0.txt`. [Upstream source](https://github.com/tomakino/lyricon-api)

MaterialKolor Color Utilities 6.1.0 (`com.materialkolor:material-color-utilities:6.1.0`) — Jordon de Hoog and contributors (MIT).
Upstream Material Color Utilities is attributed to Google / Material Foundation (Apache-2.0).
Both license texts are included in `app/src/main/assets/licenses/` as `MaterialKolor-MIT.txt` and `Apache-2.0.txt`. [MaterialKolor source](https://github.com/jordond/MaterialKolor)
Monet seed quantization and ambient orbit adapted from HyperChanger's
ContributorsGallery.kt. No Material UI widgets are exposed.

Player icon artwork — extracted from user-provided Apple Music 7.0.0-beta.
Now-playing vectors are preserved under renamed ic_player_* resources.
Copyright Apple Inc. and original rights holders; these proprietary resources
are not relicensed under the application's AGPL license.
Extraction hashes are recorded locally in the Git-ignored docs/ directory.
The former NetEase player controls have been replaced.

- ZXing Core 3.5.3 — ZXing authors; Apache-2.0. Used unmodified for DSP preset QR images. License and upstream third-party notices: `app/src/main/assets/licenses/ZXing-Apache-2.0.txt`. DSP is independently implemented from documented formulas; research and parameter audit: `AUDIO_EFFECTS.md`.
- COUI-Kit 0.0.1-alpha9 — https://github.com/ItosEO/COUI-Kit; MPL-2.0. Used unmodified as a dependency (`io.github.itoseo:coui:0.0.1-alpha9`) for playlist title-bar search (`SearchBar`) and `CouiBackdrop` sampling. Full license: `app/src/main/assets/licenses/COUI-Kit-MPL-2.0.txt`; upstream third-party notices (`NOTICE`, `coui-skia-LICENSE`, `coui-androidx-LICENSE`) and trademark policy (`TRADEMARKS.md`) remain applicable in `META-INF/coui/` and the upstream repository.
- OneUI_Kit — https://github.com/TGP258/OneUI_Kit; MIT (`Copyright (c) 2026 The One UI Kit Authors`), originating from `OneUIProject/oneui-design` (https://github.com/OneUIProject/oneui-design) & `OneUIProject/oneui-core` (https://github.com/OneUIProject/oneui-core) (MIT, `Copyright (c) 2022 Yanndroid & BlackMesa123`). `MonetTones`, `OneUiPalette`, `BoSwitchView`, `DragOnlySeekBar`, and `OneUiWidgets` are imported under `dev.pascal.oneuikit` to power the `One` interface style, One UI navigation bar, and `One` Now Playing theme; `DragOnlySeekBar` extends standard `android.widget.SeekBar` (per `docs/components.md`) to avoid SESL/AndroidX classpath conflicts, with custom seed support and Compose state-sync helpers. Full MIT license & retained upstream notices: `app/src/main/assets/licenses/OneUI-Kit-MIT.txt`. One UI is a trademark of Samsung Electronics Co., Ltd.; this usage is unofficial and implies no affiliation or endorsement.

Player appearance additions (2026-11-12): PlayerLyricView adds visual-center focus while browsing and smooth sharp/depth-mask blending to the HyperChanger/HyperMusicCover-derived renderer (AGPL-3.0). Lyrics render inline in SDR with the original held-note animation; the separate HDR panel and extended-range output have been removed. Existing upstream notices and license texts remain applicable.

- HyperChanger Depth Wallpaper — https://github.com/ColdP/HyperChanger-Depth-Wallpaper; Copyright 2026 btm_m, AGPL-3.0-or-later. `app/src/main/java/btm/m/auraplayer/spatialcover/` (`SpatialCoverModels.kt`, `SpatialCoverPipeline.kt`, `SpatialCoverGeometry.kt`, `SpatialCoverCanvas.kt`, `SpatialRuntimeLoader.kt`) and `ui/SpatialCoverPages.kt` adapt the on-device depth estimation, matting mask refinement, background inpainting, foreground relief displacement, gyroscope parallax renderer, and on-demand resource downloader. Modifications: integrated into Aura Player's Now Playing chrome and album-scoped spatial cache (`album` + `albumArtist` key sharing with full-screen cache preview/management).
- HyperExtreme — https://github.com/22Frederic/HyperExtreme; AGPL-3.0. Referenced alongside HyperChanger Depth Wallpaper for dual-layer spatial parallax and relief rendering concepts.
- Apple Music Motion Cover — Adapted from HyperChanger's HyperMusicCover snapshot (`MotionArt.java`, `MotionCover.java`, Copyright (C) 2026 zyl6932 & btm_m, AGPL-3.0) in `data/AppleMusicMotionCover.kt` and `ui/player/AnimatedMotionCoverVideo.kt`. Changes: Kotlin coroutine fetcher using OkHttp and Media3 `ExoPlayer` + `TextureView` playback, album-scoped `.mp4` cache (`am_motion_cache`), and forced Immersive Cover activation when motion artwork is available.
- ONNX Runtime Android 1.31.0 — https://github.com/microsoft/onnxruntime; MIT (`Copyright (c) Microsoft Corporation`). Java bindings (`com.microsoft.onnxruntime:onnxruntime-android:1.31.0`) are used for on-device Spatial Cover and Aura Sing inference; native `arm64-v8a` shared libraries (`libonnxruntime.so`, `libonnxruntime4j_jni.so`) are excluded from the APK and downloaded on demand with SHA-256 verification. Complete MIT license: `app/src/main/assets/licenses/ONNXRuntime-MIT.txt`.
- Optional Qualcomm QNN Runtime Pack (`qnn-runtime-2.51.0-sd8elite-arm64-v8a.zip`, not bundled in the APK; downloaded on demand from https://coldp.github.io/hyperchanger-updateinfo/): bundles `libonnxruntime_providers_qnn.so` (Microsoft ONNX Runtime, MIT) together with Qualcomm AI Engine Direct (QNN SDK 2.51.0) Hexagon HTP (v79/v81) and Adreno GPU shared libraries for Snapdragon 8 Elite and newer devices. Qualcomm QNN redistributable binaries remain subject to Qualcomm's proprietary SDK license and are not relicensed under AGPL-3.0.
- Optional Spatial Cover & Aura Sing ONNX Models (not bundled in the APK; downloaded separately from https://coldp.github.io/hyperchanger-updateinfo/ on user request):
  - Depth Anything V2 Small (INT8) — https://github.com/DepthAnything/Depth-Anything-V2 (Apache-2.0)
  - Depth Anything 3 Base (INT8) — https://github.com/ByteDance-Seed/depth-anything-3 (Apache-2.0)
  - MiDaS v2.1 Small — https://github.com/isl-org/MiDaS (MIT)
  - U2Netp & ISNet / rembg — https://github.com/danielgatis/rembg (MIT; originating U^2-Net and DIS models under Apache-2.0)
  - BiRefNet Lite (INT8) — https://github.com/ZhengPeng7/BiRefNet (MIT)
  - HTDemucs v4 (INT8 / FP16) — https://github.com/facebookresearch/demucs (MIT)
  - MDX-Net Vocal / Instrumental Models (`kuielab_b_vocals`, `UVR-MDX-NET-Inst_HQ_4`, `Kim_Vocal_2`) — https://github.com/Anjok07/ultimatevocalremovergui & https://github.com/kuielab/sdx23 (MIT)
- Shizuku 13.1.5 — https://github.com/RikkaApps/Shizuku; Apache-2.0. Used unmodified (`dev.rikka.shizuku:api:13.1.5`, `dev.rikka.shizuku:provider:13.1.5`) for optional secondary rear-display playback/lyrics launching. Full license: `app/src/main/assets/licenses/Apache-2.0.txt`.
- decent-player — https://github.com/Ma145/decent-player; MIT (`Copyright (c) 2026 Marcelo Silva`). The native `usbdevfs` isochronous USB Audio driver (`app/src/main/cpp/usb-audio-output.{h,cpp}`) and Kotlin/Media3 exclusive USB audio output pipeline (`app/src/main/java/btm/m/auraplayer/audio/usb/`) adapt `decent-usb-audio-driver` and `decent-usb-audio-wrapper-media3`. Modifications: UAC 1.0 & UAC 2.0 descriptor/rate support, full 16/24/32-bit PCM conversion matrix, live exclusive-mode toggling, USB detach invalidation, mono-to-stereo expansion, and `SonicAudioProcessor` playback-speed support. Full MIT license: `app/src/main/assets/licenses/decent-player-MIT.txt`.
- Aura Player 1.0.0 original components (`AGPL-3.0-or-later`, Copyright 2026 btm_m): Cover themes (`PlayerCoverflow.kt`, `PlayerTiledWall.kt`, Square/Coverflow/Tiled gyroscope tilt parallax and MIUIX highlight outlines), Aura Sing on-device vocal/instrumental separation & live stem mixing (`btm/m/auraplayer/sing/`, `ui/AuraSingPages.kt`, `ui/player/AuraSingControl.kt`, Qualcomm QNN NPU/GPU backend auto-benchmark, and multi-select WAV/ZIP stem cache export), OpenAI-compatible LLM lyric translation with cache & raw history inspector (`btm/m/auraplayer/lyrics/Llm*`), in-app GitHub release updater (`AppUpdateManager.kt`, `SoftwareUpdatePage.kt`), multi-account NetEase & QQ Music session management and WebView login (`OfficialLoginActivity.kt`, `CloudAccountSession.kt`, `SwitchUserPage.kt`, `QqMusicApi.kt`, `OfficialQqClient.kt`, `CloudHubPage.kt` source filter, and pure-local cloud toggle), AGSL lyric-theme shader backgrounds (`PlayerLyricThemeShaders.kt`), 3D Cel-Shaded Tokyo cityscape and City Walk mode (`PlayerTokyoCityPrimitives.kt`, `PlayerTokyoCityScene.kt`), frameless Lyric Share Studio themes & Tokyo scene controls (`LyricShareTemplates.kt`, `LyricSharePages.kt`), global solid-color fallback (`disableAdvancedMaterial`), and audio metadata inspection.

- Aura Player 1.0.1 original components (`AGPL-3.0-or-later`, Copyright 2026 btm_m): Multi-size desktop widgets (`btm/m/auraplayer/widget/`), Cutout Ring Indicator & overlay controller (`CutoutRingSettings.kt`, `CutoutRingGeometry.kt`, `CutoutRingOverlayController.kt`, `CutoutRingSettingsPage.kt`), OOBE onboarding flow (`Oobe.kt`, `OobeFeatureArt.kt`), Oklab & Monet curve theming (`OklabThemeEngine.kt`), custom effect visualizers (`CustomEffectsVisuals.kt`), home banner media & Motion Photo playback/export (`HomeBannerMedia.kt`, `BannerThemeColor.kt`, `BannerOverviewOverlay.kt`, `MotionPhotoSupport.kt`, `MotionPhotoExporter.kt`), home section ordering & irregular cover aspect-ratio adaptation (`HomeOrderPage.kt`, `CoverAspectRatio.kt`), NetEase listen report, scrobble tracker, discover albums & categorized charts (`NeteaseListenReport.kt`, `NeteaseListenStore.kt`, `NeteaseScrobbleTracker.kt`, `NeteaseCharts.kt`, `CloudChartsPage.kt`, `NeteaseHomeRecommendations.kt`, `NeteaseListenReportPage.kt`), cloud network policy (`CloudNetworkPolicy.kt`), and blocked songs / filename block rules (`BlockedSongsStore.kt`, `BlockedSongsPage.kt`, `FilenameBlockRules.kt`, `FilenameBlockRulesDialog.kt`).

- Aura Player 1.0.2 original components (`AGPL-3.0-or-later`, Copyright 2026 btm_m): Global glass material & navigation adapters (`AppGlassMaterial.kt`, `MochiGlassMaterial.kt`, `SoftGlassMaterial.kt`, `HyperOsGlassNavigation.kt`), floating lyrics overlay and HyperIsland / Lyricon lyrics integration (`FloatingLyricsSettings.kt`, `FloatingLyricsOverlayController.kt`, `FloatingLyricsOverlayView.kt`, `FloatingLyricsLiquidShader.kt`, `FloatingLyricsSettingsPage.kt`, `HyperIslandLyricsSettings.kt`, `HyperIslandLyricsController.kt`, `HyperIslandLyricsPayload.kt`, `LyriconProviderController.kt`), listening profile archive and poster export (`ListeningProfileStore.kt`, `ListeningProfileTracker.kt`, `HomeListeningSidebar.kt`, `HomeSidebarPosterSheet.kt`), lyric library, bookmarks, and snippet playback (`LyricLibraryStore.kt`, `LyricBookmarkStore.kt`, `LyricSnippetPlayer.kt`, `LyricLibraryPage.kt`, `LyricBookmarksPage.kt`), playback-end and scheduled sleep timers (`PlaybackSleepTimer.kt`), NetEase Cloud Drive upload and cloud purchased views (`NeteaseCloudUpload.kt`, `CloudPurchasedPage.kt`), desktop widget customization and `2x1` widget (`DesktopWidgetSettings.kt`, `DesktopWidgetSettingsPage.kt`), online tag metadata search, multi-select actions, and fast-scroll index (`OnlineTagMetadata.kt`, `TagOnlineSearchSheet.kt`, `SongMultiSelect.kt`, `SongScrollIndex.kt`, `AuraFastScroller.kt`), follow-cover theming and Monet core palettes (`MonetCorePalettes.kt`), local artwork thumbnail persistence (`LocalArtworkThumbnail.kt`), configurable interface scaling (`DeviceProfile.kt`), settings search and performance monitor (`SearchSettingsPage.kt`, `SettingsSearch.kt`, `PerformanceMonitor.kt`, `PerformanceMonitorPage.kt`), and expanded audio-format extraction (`AiffExtractor.kt`, `CafExtractor.kt`, `DsfExtractor.kt`, `AuraExtractorsFactory.kt`).


## Independent integration 1.0.4 (2026-12-14)

This modified build uses the display name AuraPlayer and is not an official upstream or platform release. Changes include native catalog settings, search and playback routing, restricted script compatibility, and cache and device settings. See LICENSE-Chengyin-Apache-2.0.txt. No third-party APK or user source script is embedded.


AuraPlayer 1.0.5 · 2026-12-14
KugouApiService, QR authorization and playlist logic adapted from AliveSmusic 2.4.3 (AGPL-3.0-or-later), with account isolation and server record checks. libkugou_server.so (arm64) from the supplied AliveSmusic package, originally by zzyoxml/md3Music (AGPL-3.0, https://github.com/zzyoxml/md3Music). The native Rust source is not included in this local build. No Bubble Water executable code included.

AuraPlayer 1.0.6 · 2026-12-14
Native platform-specific discovery and library views. Public new releases, playlist, chart and daily recommendation mapping adapted from AliveSmusic 2.4.3. The original workshop Soda source is integrated by stable ID. No official client UI assets are bundled.
