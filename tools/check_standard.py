"""Standard build guard. Run with Python 3: check_standard.py original.apk candidate.apk [upstream.zip]."""
from pathlib import Path
import hashlib, json, re, struct, sys, zipfile

BASE_SHA = '84f58ff36a9b9b4b12de4644a65345da80b2b651ba5383c2d0997d50a5a4a82d'
def require(ok, description):
    print('PASS' if ok else 'FAIL', description)
    if not ok:
        raise SystemExit(1)

def dex_strings(apk):
    vals = set()
    for path in apk.namelist():
        if not re.fullmatch(r'classes\d*\.dex',path):
            continue
        data = apk.read(path)
        size, start = struct.unpack_from('<II',data,56)
        for loc, in struct.iter_unpack('<I',memoryview(data)[start:start+size*4]):
            while data[loc] & 128:
                loc += 1
            loc += 1
            end = data.index(b'\x00',loc)
            vals.add(data[loc:end].decode('utf-8','replace'))
    require(len(vals)>1000,'DEX strings: '+str(len(vals)))
    return vals

def digest(p):
    return hashlib.sha256(Path(p).read_bytes()).hexdigest()

if __name__ == '__main__':
    base, candidate, *source = sys.argv[1:]
    require(digest(base)==BASE_SHA, 'original AuraPlayer 1.0.2 (1020039): '+BASE_SHA)
    print('candidate', Path(candidate).name, digest(candidate))
    with zipfile.ZipFile(base) as original, zipfile.ZipFile(candidate) as target:
        for locale in ('en','ja'):
            path = 'assets/languages/'+locale+'.json'
            require(original.read(path)==target.read(path), path+' identical to original APK')
        legacy = dex_strings(original)
        require(not any("工坊" in k or "workshop" in k.lower() for k in legacy),
                'no workshop markers in original DEX')
        current = dex_strings(target)
        missing = {'home_sidebar','liquid_glass_version','performance_monitor'} - (legacy & current)
        require(not missing,'original controls missing: '+str(sorted(missing)))
        absent = {'首页动态背景','切换首页平台','音源与插件','标准版只支持音源插件','MusicFree','酷狗概念版','波点音乐'} - current
        require(not absent,'mod features missing: '+str(sorted(absent)))
        blocked = {'Aura 工坊','切换仓库','刷新云端库','app_logs_tab_live','interface_preview_overlays','settings_icon_family','local_home_rediscover','local_banner_follow','global_material_title','haptic_strength','bluetooth_lyrics_summary','icon_catalog','lyric_reader_background_style','playlist_picker_search_hint','workshop_go_cloud','official_web_switch_desktop','official_web_switch_mobile','official_web_back','official_web_forward','workshop_tab_cloud','workshop_updatable','search_history_remove_title','workshop_cap_theme_np','workshop_cap_audio_count','workshop_cap_lang_count','workshop_cap_lyrics_prompt','official-aura-workshop','installFromCloud','fetchPluginManifest','addCustomRepository','selectThemePlugin','selectLyricsPlugin','selectLanguagePlugin'}
        blocked.update({
            'localBannerFollowTarget', 'resolveBannerTarget', 'canFollowBanner', 'effectiveBannerTarget',
            'useOriginalCloudArtwork', 'originalForExport', 'OriginalCloudArtwork',
            'settingsIconFamily', 'regenerateLlmTranslation', 'setWorkshopOverlay', 'prepareLyricShareFromReader',
            'search_refresh_spacer', 'refreshSearch', 'installCrashHandler', 'writeCrashReport',
            'clearLogcatBuffer', 'collectLogcat', 'writeExportZip', 'listCrashReports',
            'Lbtm/m/auraplayer/ui/MusicSearchPageKt;', 'Lbtm/m/auraplayer/data/SettingsIconFamily;',
            'Lbtm/m/auraplayer/data/LogExportOptions;', 'Lbtm/m/auraplayer/LlmRegenerationStatus;',
        })
        found = (current & blocked) | {s for s in current if any(x in s for x in ('ColdP/Aura-Workshop','WorkshopCloudRepository;','WorkshopRepoSource;','/AppLogPageKt;','/InterfaceElementsPageKt;'))}
        require(not found,'forbidden markers: '+str(sorted(found)))
        for name in target.namelist():
            if name.startswith('assets/legal/') and name.endswith('.txt'):
                data = target.read(name).decode('utf8')
                if any(v in data for v in ['Workshop','工坊','手表同步']):
                    raise SystemExit('unexpected text in '+name)
        print('PASS standard legal assets')
        if source:
            with zipfile.ZipFile(source[0]) as newer:
                path = 'assets/languages/en.json'
                upstream = json.loads(newer.read(next(k for k in newer.namelist() if k.endswith('/app/src/main/'+path))))['strings']
                added = upstream.keys()-json.loads(original.read(path))['strings'].keys()
                keys = sorted((current-legacy)&added)
                print('newer upstream key count:',len(added),'overlap:',keys)
                # Japanese is a built-in language of the original APK. Other non-plugin
                # strings are labels for an existing back action and an empty search result.
                reviewed = {
                    'aura_workshop',
                    'back_to_previous',
                    'japanese',
                    'workshop_advanced_custom_api',
                    'workshop_aliyun_root_id',
                    'workshop_aliyun_token_hint',
                    'workshop_author',
                    'workshop_browse_source',
                    'workshop_builtin_api_ready',
                    'workshop_cap_source_proto',
                    'workshop_cat_source',
                    'workshop_changelog',
                    'workshop_configure_and_browse_source',
                    'workshop_custom_api_on_sub',
                    'workshop_edit_config',
                    'workshop_enable_plugin',
                    'workshop_enqueue_all',
                    'workshop_import_failed',
                    'workshop_import_success',
                    'workshop_info_section',
                    'workshop_local_clear_btn',
                    'workshop_local_cleared',
                    'workshop_local_mount_count',
                    'workshop_local_mount_empty',
                    'workshop_local_mount_section',
                    'workshop_local_mount_title',
                    'workshop_local_sync_btn',
                    'workshop_local_sync_done',
                    'workshop_local_sync_failed',
                    'workshop_local_syncing',
                    'workshop_local_syncing_btn',
                    'workshop_mode_builtin',
                    'workshop_mode_custom',
                    'workshop_nas_root_path',
                    'workshop_nas_url_hint',
                    'workshop_plugin_id',
                    'workshop_qishui_direct_sub',
                    'workshop_qishui_logged_in_sub',
                    'workshop_qishui_search_hint',
                    'workshop_radar_sub',
                    'workshop_restore_builtin',
                    'workshop_root_path_hint',
                    'workshop_set_as_cloud_off',
                    'workshop_set_as_cloud_on',
                    'workshop_set_as_home_off',
                    'workshop_set_as_home_on',
                    'workshop_settings_summary',
                    'workshop_source_config_section',
                    'workshop_source_global_hint',
                    'workshop_source_not_configured',
                    'workshop_source_password',
                    'workshop_source_playing',
                    'workshop_source_query',
                    'workshop_source_results_count',
                    'workshop_source_saved',
                    'workshop_source_search_hint',
                    'workshop_source_token',
                    'workshop_source_url',
                    'workshop_source_username',
                    'workshop_sync_error_short',
                    'workshop_tab_local',
                    'workshop_uninstall',
                    'workshop_uninstall_confirm',
                    'workshop_use_custom_api',
                }
                other = sorted(set(keys) - reviewed)
                require(not other, 'unreviewed upstream keys: '+str(other))

