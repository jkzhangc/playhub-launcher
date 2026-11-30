"""Static Android project checks; does not pretend to replace an APK build or device test."""
from pathlib import Path
import json
import re
import xml.etree.ElementTree as ET

ROOT=Path(__file__).resolve().parent.parent/'android'
NS='{http://schemas.android.com/apk/res/android}'

def inspect():
    manifest=ET.parse(ROOT/'app/src/main/AndroidManifest.xml').getroot()
    package='cn.playhub.launcher'
    permissions={node.get(NS+'name') for node in manifest.findall('uses-permission')}
    blocked={'android.permission.QUERY_ALL_PACKAGES','android.permission.MANAGE_EXTERNAL_STORAGE','android.permission.REQUEST_DELETE_PACKAGES'}
    assert not permissions&blocked,permissions&blocked
    app=manifest.find('application')
    assert app is not None
    assert app.get(NS+'usesCleartextTraffic')=='false','HTTPS-only manifest required'
    sources=ROOT/'app/src/main/java'/Path(package.replace('.','/'))
    missing=[]
    for tag in ('activity','service','provider','receiver'):
        for item in app.findall(tag):
            name=item.get(NS+'name','')
            if name.startswith('.'):name=package+name
            if name.startswith(package+'.') and not (sources/(name.rsplit('.',1)[-1]+'.java')).is_file():missing.append(name)
    assert not missing,missing
    all_java='\n'.join(p.read_text('utf-8') for p in sources.glob('*.java'))
    assert 'catalog/android.json' in all_java
    assert 'main/catalog/catalog.json' not in all_java,'Android must not fall back to PC catalog'
    assert 'ACTION_DELETE' not in all_java and 'DELETE_PACKAGE' not in all_java,'Never uninstall game before update'
    assert all_java.count('class MainActivity')==1
    activity=(sources/'MainActivity.java').read_text('utf-8')
    service=(sources/'DownloadService.java').read_text('utf-8')
    assert 'ACTION_CREATE_DOCUMENT' in activity and 'exportBackup(' in activity
    assert 'newDownload()' in activity and 'removeJob(' in activity and 'libraryFilter(' in activity
    assert 'checkLauncherUpdate()' in activity
    catalog=(sources/'Catalog.java').read_text('utf-8')
    net=(sources/'Net.java').read_text('utf-8')
    runtime=(sources/'PlayHubApp.java').read_text('utf-8')
    theme=ET.parse(ROOT/'app/src/main/res/values/styles.xml').getroot()
    for style in theme.findall('style'):
        names=[node.get('name') for node in style.findall('item')]
        assert len(names)==len(set(names)),'Duplicate Android theme attribute'
    assert 'contents/catalog/android.json?ref=main' in catalog and 'application/vnd.github.raw+json' in catalog
    assert 'checkedUrl(uri.resolve(location)' in net and 'allowedHosts' in net
    assert 'Catalog.load(preference)' in runtime and 'catalogState=' in runtime
    assert 'connectionCard()' in activity and 'new LineIcon' in activity
    assert 'setDecorFitsSystemWindows(false)' in activity and 'WindowInsets.CONSUMED' in activity
    assert 'pendingUiRefresh' in activity and 'TextWatcher' in activity
    assert 'input.setMinHeight(dp(48))' in activity and 'search.addView(input,new LinearLayout.LayoutParams(0,-2,1))' in activity
    assert 'private void postUi(Runnable action)' in activity and 'app.main.post(()->' not in activity
    assert 'if(visible==0)emptyState' in activity
    assert '.remove(job.optLong("system_id"))' not in activity,'Do not delete system download to pretend to cancel'
    assert 'deletePartial' not in service,'Cancelling must preserve downloaded data'
    mirrors=(sources/'GithubMirrors.java').read_text('utf-8')
    nodes=(sources/'AkamsNodes.java').read_text('utf-8')
    assert 'mirrorSettings();' in activity and 'importAkamsNodes' in activity
    assert 'github_akams_nodes' in service and 'route_resume' in mirrors
    assert 'github.akams.cn' in nodes and 'scope.release(c)' in nodes
    assert 'Authenticator.getDefault(' not in all_java,'Unsupported Android platform authentication API'
    assert 'Net.Scope' in service and 'AnonymousConnection' in net
    result={'static_only':True,'manifest_components_exist':True,'no_broad_storage_or_package_permission':True,
            'android_catalog_isolated':True,'java_files':len(list(sources.glob('*.java'))),'does_not_replace_build_or_device_test':True}
    print(json.dumps(result,ensure_ascii=False))
    return result

if __name__=='__main__':inspect()
