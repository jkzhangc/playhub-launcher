"""Public GitHub Releases only: short probes, bounded fallback, full integrity.

Mirrors are untrusted transports. Never send cookies or access tokens to them.
This module downloads assets; it does not install or execute updates.
"""
from __future__ import annotations
from concurrent.futures import ThreadPoolExecutor, as_completed
from dataclasses import replace
import re
import threading
import time
from urllib import parse, request
from .core import DownloadError, FileEntry
from .http_engine import Paused, download_file
from .sources import WebClient
from .mirror_nodes import SafeMirrorClient, approved_registry

# 第三方入口只声明适用范围，不代表服务可用；新线路必须由用户选择。
MIRROR_REGISTRY = {
    'ghproxy': {'name': 'GH-Proxy', 'url': 'https://gh-proxy.com/', 'kind': 'prefix'},
    'ghproxy_net': {'name': 'GHProxy.net', 'url': 'https://ghproxy.net/', 'kind': 'prefix'},
    'ghfast': {'name': 'GHFast', 'url': 'https://ghfast.top/', 'kind': 'prefix'},
    'bgithub': {'name': 'bgithub', 'url': 'https://bgithub.xyz', 'kind': 'host',
                'unavailable': True, 'note': '当前不可用：本机隧道 502，未完成核验'},
    'ur1': {'name': 'ur1', 'url': 'https://github.ur1.fun/', 'kind': 'prefix',
            'unavailable': True, 'note': '当前不可用：402 DEPLOYMENT_DISABLED；实验线路，默认不启用'},
    'tuna': {'name': 'TUNA', 'url': 'https://mirrors.tuna.tsinghua.edu.cn/github-release/', 'kind': 'archive',
             'note': '仅同步已收录项目，非通用代理；两种候选路径均可能 404'},
    'gitclone': {'name': 'gitclone.com', 'url': 'https://gitclone.com/', 'kind': 'manual',
                 'note': '仅供 git clone，不参与 Release 二进制下载'},
    'gitee': {'name': 'Gitee', 'url': 'https://gitee.com/', 'kind': 'manual',
              'note': '需要项目显式映射，不参与自动下载'},
    'akams': {'name': 'Akams 节点聚合站', 'url': 'https://github.akams.cn/', 'kind': 'manual',
              'note': '从同站静态脚本导入预览，逐项确认后才能访问节点'},
}
MIRRORS = {key: (route['name'], route['url']) for key, route in MIRROR_REGISTRY.items()
           if route['kind'] != 'manual'}
ASSET_PATH = re.compile(r'^/([^/]+)/([^/]+)/releases/download/([^/]+)/([^/]+)$')
MAX_PROBE = 256 * 1024

def _https_url(url):
    try:
        if not isinstance(url, str) or any(c.isspace() or ord(c) < 32 or ord(c) == 127 for c in url):
            raise ValueError('地址含空白或控制字符')
        u = parse.urlsplit(url)
        if (u.scheme != 'https' or not u.hostname or u.username is not None
                or u.password is not None or '\\' in u.netloc or u.port not in (None, 443)):
            raise ValueError('仅允许无用户凭据的 HTTPS 地址')
        return u
    except (ValueError, TypeError) as exc:
        raise DownloadError('拒绝非安全 HTTPS 地址或重定向。') from exc

def _release_parts(url):
    try:
        u = _https_url(url)
        if u.netloc != 'github.com' or '?' in url or '#' in url:
            return None
        match = ASSET_PATH.fullmatch(u.path)
        if not match:
            return None
        parts = []
        for segment in match.groups():
            if re.search(r'%(?![0-9a-fA-F]{2})', segment):
                return None
            decoded = parse.unquote(segment, errors='strict')
            if (decoded in ('.', '..') or any(c in decoded for c in '/\\%?#')
                    or any(ord(c) < 32 or ord(c) == 127 for c in decoded)):
                return None
            parts.append(decoded)
        if any(not re.fullmatch(r'[A-Za-z0-9_.-]+', item) for item in parts[:2]):
            return None
        return parts
    except (DownloadError, ValueError, TypeError, UnicodeError):
        return None

def public_release_url(url):
    return _release_parts(url) is not None

def selected_mirrors(mirror_ids):
    if not isinstance(mirror_ids, (list, tuple)):
        return []
    return list(dict.fromkeys(key for key in mirror_ids if isinstance(key, str) and key in MIRRORS))

def mirror_hosts(mirror_ids, *, extra_mirrors=()):
    registry = {**MIRRORS, **approved_registry(extra_mirrors)}
    if not isinstance(mirror_ids, (list, tuple)):
        return set()
    return {parse.urlsplit(registry[key][1]).hostname for key in mirror_ids if isinstance(key, str) and key in registry}

def _route_urls(key, url, parts=None):
    route = MIRROR_REGISTRY[key]
    if route['kind'] == 'prefix':
        return [route['url'] + url]
    if route['kind'] == 'host':
        return [route['url'] + parse.urlsplit(url).path]
    if route['kind'] == 'archive' and parts:
        owner, repo, tag, filename = (parse.quote(part, safe='') for part in parts)
        return [route['url'] + '/'.join((owner, repo, tag, filename)),
                route['url'] + '/'.join((owner, repo, filename))]
    return []

class _HTTPSRedirect(request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        target = _https_url(newurl)  # 必须在 urllib 发出下一跳请求之前拒绝降级和用户凭据。
        if parse.urlsplit(req.full_url).hostname == 'api.github.com' and target.netloc != 'api.github.com':
            raise DownloadError('官方 API 不允许跳转到第三方，不能从镜像读取可信摘要。')
        redirected = super().redirect_request(req, fp, code, msg, headers, newurl)
        if redirected is not None:
            for header, _ in redirected.header_items():
                if header.lower() in ('cookie', 'cookie2', 'authorization', 'proxy-authorization'):
                    redirected.remove_header(header)
        return redirected

class PublicWebClient(WebClient):
    def __init__(self, *, public_dns=False):
        # 不安装 CookieProcessor / AuthHandler，也不复用登录会话。
        self.public_dns = public_dns
        self.opener = request.build_opener(request.ProxyHandler({}), request.HTTPSHandler(), _HTTPSRedirect())

    def open(self, url, headers=None, method='GET', timeout=25):
        _https_url(url)
        if any(key.lower() in ('cookie', 'cookie2', 'authorization', 'proxy-authorization') for key in (headers or {})):
            raise DownloadError('公开下载线路不接受 Cookie 或授权头。')
        if self.public_dns:
            return SafeMirrorClient().open(url, headers=headers, method=method, timeout=timeout)
        response = super().open(url, headers=headers, method=method, timeout=timeout)
        try:
            _https_url(response.url)
        except DownloadError:
            response.close()
            raise
        return response

OFFICIAL_REPOSITORY = 'jkzhangc/playhub-launcher'

def update_files(repository=OFFICIAL_REPOSITORY, *, mirror_ids=()):
    """Mirror results are discovery-only; never trust their digests for downloads."""
    import json
    from .sources import MAX_METADATA
    if not re.fullmatch(r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', repository):
        raise DownloadError('GitHub 仓库名称无效。')
    api_url = 'https://api.github.com/repos/' + repository + '/releases?per_page=20'
    # API 只访问官方；镜像只能通过公开 Atom 动态发现更新，不能提供可信摘要。
    feed_url = 'https://github.com/' + repository + '/releases.atom'
    routes = [('GitHub 官方 API', api_url)]
    for key in selected_mirrors(mirror_ids):
        if MIRROR_REGISTRY[key]['kind'] in ('prefix', 'host'):
            routes.extend((MIRRORS[key][0] + ' 镜像（仅发现）', target) for target in _route_urls(key, feed_url))
    for index, (name, url) in enumerate(routes):
        try:
            with PublicWebClient().open(url, timeout=5) as response:
                raw=response.read(MAX_METADATA+1)
            if len(raw)>MAX_METADATA:raise ValueError('版本清单过大')
            if index:
                from xml.etree import ElementTree
                try:
                    feed = ElementTree.fromstring(raw)
                except ElementTree.ParseError as exc:
                    raise ValueError('版本动态无效') from exc
                discovered = []
                for link in feed.findall('.//{http://www.w3.org/2005/Atom}link'):
                    target = parse.urlsplit(link.get('href', ''))
                    prefix = '/' + repository + '/releases/tag/'
                    if target.scheme != 'https' or target.netloc != 'github.com' or target.query or target.fragment or not target.path.startswith(prefix):
                        continue
                    tag = parse.unquote(target.path[len(prefix):])
                    version = update_version(tag)
                    if version is not None:discovered.append((version, tag))
                if not discovered:continue
                version, tag = max(discovered)
                package = 'PlayHub-' + '.'.join(map(str, version[:3])) + '-alpha-win-x64.zip'
                official = 'https://github.com/' + repository + '/releases/download/' + parse.quote(tag, safe='') + '/' + package
                return tag, name, FileEntry(tag, package, -1, official), False
            releases=json.loads(raw)
            eligible=[]
            for release in releases:
                tag=release.get('tag_name','')
                version=update_version(tag)
                if version is None or release.get('draft'):continue
                package='PlayHub-'+'.'.join(map(str,version[:3]))+'-alpha-win-x64.zip'
                official='https://github.com/'+repository+'/releases/download/'+tag+'/'+package
                asset=next((a for a in release.get('assets',[]) if a.get('name')==package and a.get('browser_download_url')==official and a.get('state')=='uploaded'),None)
                if asset:eligible.append((version,tag,asset))
            if not eligible:
                if index==0:raise DownloadError('尚无可用的 PlayHub 启动器发行附件。')
                continue
            _,tag,asset=max(eligible,key=lambda item:item[0]);digest=asset.get('digest') or ''
            sha=digest[7:] if index==0 and re.fullmatch(r'sha256:[0-9a-fA-F]{64}',digest) else ''
            return tag,name,FileEntry(str(asset['id']),asset['name'],int(asset['size']),asset['browser_download_url'],sha256=sha),index==0
        except (DownloadError,OSError,TypeError,ValueError,KeyError,AttributeError) as exc:
            if index==0 and isinstance(exc,DownloadError) and str(exc).startswith('尚无'):raise
    raise DownloadError('更新查询失败：GitHub 源站及所选镜像未返回有效版本。')

def update_version(value):
    match=re.fullmatch(r'v?(\d+)\.(\d+)\.(\d+)(?:-alpha(?:[.-](\d+))?)?',value)
    if not match:return None
    a,b,c,n=match.groups()
    return int(a),int(b),int(c),(-1 if '-alpha' in value and n is None else int(n) if n else 2147483647)

def release_files(repository, tag='latest', web=None):
    if not re.fullmatch(r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', repository):
        raise DownloadError('GitHub 仓库请填写 所有者/仓库名。')
    api = web or PublicWebClient()
    suffix = '/latest' if tag == 'latest' else '/tags/' + parse.quote(tag, safe='')
    if tag == 'testing':
        releases = api.json('https://api.github.com/repos/' + repository + '/releases?per_page=20')
        data = next((r for r in releases if not r.get('draft') and r.get('assets')), None)
        if data is None:raise DownloadError('当前没有已发布且带附件的测试发行版。')
    else:
        data = api.json('https://api.github.com/repos/' + repository + '/releases' + suffix)
    assets = data.get('assets', [])
    if not isinstance(assets, list):
        raise DownloadError('GitHub 返回无效的 Release 附件清单。')
    entries = []
    from .core import safe_relative
    for asset in assets:
        url, name = str(asset.get('browser_download_url', '')), str(asset.get('name', ''))
        if not public_release_url(url):
            continue
        safe_relative(name)
        digest = str(asset.get('digest') or '')
        sha = digest[7:] if re.fullmatch('sha256:[0-9a-fA-F]{64}', digest) else ''
        entries.append(FileEntry(str(asset.get('id', name)), name, int(asset.get('size', -1)), url, sha256=sha))
    if not entries:
        raise DownloadError('此仓库当前没有可下载的 Release 附件；建好仓库不等于已经发布安装包。')
    return data, entries

def resolve_public_asset(url):
    parts = _release_parts(url)
    if parts is None:raise DownloadError('需要安全的公开 GitHub Release 附件地址。')
    owner, repo, tag, _ = parts
    _, entries = release_files(owner+'/'+repo, tag)
    match = next((entry for entry in entries if entry.url==url),None)
    if match is None:raise DownloadError('GitHub 未返回与该地址匹配的发行附件。')
    return match


def candidates(entry, mode='origin', mirror_ids=None, *, extra_mirrors=()):
    values = [('GitHub 源站', entry.url)]
    parts = _release_parts(entry.url)
    if (mode not in ('smart', 'auto', 'mirror') or parts is None or entry.provider != 'direct'
            or not isinstance(entry.sha256, str) or not re.fullmatch('[a-fA-F0-9]{64}', entry.sha256)):
        return values
    custom = approved_registry(extra_mirrors)
    ids = mirror_ids if isinstance(mirror_ids, (list, tuple)) else ['ghproxy'] if mirror_ids is None else []
    seen = {entry.url}
    for key in ids:
        if not isinstance(key, str):
            continue
        if key in custom:
            name, prefix = custom[key]
            urls = [prefix + entry.url]
        elif key in MIRRORS:
            name, _ = MIRRORS[key]
            urls = _route_urls(key, entry.url, parts)
        else:
            continue
        for url in urls:
            if url not in seen:
                values.append((name + '（第三方）', url))
                seen.add(url)
    if mode == 'mirror':
        values = values[1:] + values[:1]
    return values

class SlowOrigin(DownloadError):
    pass


def probe_source(name, url, size, stop, *, expected_size=None):
    start = time.monotonic()
    sample_size = min(size if size > 0 else MAX_PROBE, MAX_PROBE)
    record = {'name': name, 'url': url, 'ok': False, 'bytes': 0}
    try:
        with PublicWebClient(public_dns=True).open(url, headers={'Range': f'bytes=0-{sample_size-1}'}, timeout=4) as response:
            final = parse.urlsplit(response.url)
            if final.scheme != 'https' or final.username or final.password:
                raise DownloadError('测速跳转到非 HTTPS 来源。')
            if response.headers.get_content_type() in ('text/html', 'application/xhtml+xml'):
                raise DownloadError('测速返回网页而不是文件。')
            if response.status == 206:
                m = re.fullmatch(r'bytes 0-(\d+)/(\d+)', response.headers.get('Content-Range', ''))
                if not m or int(m.group(1)) != sample_size-1 or ((size if expected_size is None else expected_size) >= 0 and int(m.group(2)) != (size if expected_size is None else expected_size)):
                    raise DownloadError('测速 Range 或总文件大小不匹配。')
            elif response.status != 200:
                raise DownloadError('测速响应不正确。')
            got = 0
            while got < sample_size:
                if stop.is_set():
                    raise Paused()
                if time.monotonic() - start > 7:
                    raise TimeoutError('单来源测速超过 7 秒预算。')
                block = response.read(min(64*1024, sample_size-got))
                if not block:
                    break
                got += len(block)
            if got != sample_size:
                raise DownloadError('测速样本不足。')
            elapsed = time.monotonic() - start
            record.update(ok=True, bytes=got, seconds=round(elapsed,3), mib_per_second=round(got / 1024**2 / elapsed,3))
    except Paused:
        raise
    except Exception as exc:
        record.update(error=str(exc), seconds=round(time.monotonic()-start,3))
    return record

def ranked_sources(entry, mode, mirror_ids, stop, on_route=None, *, extra_mirrors=()):
    options = candidates(entry, mode, mirror_ids, extra_mirrors=extra_mirrors)
    if mode != 'auto' or len(options) <= 1:
        return options, []
    if on_route:
        on_route('正在短测速选路：每个来源最多读取 256 KiB，不代表完整文件已通过校验。')
    records = []
    with ThreadPoolExecutor(max_workers=min(3,len(options))) as executor:
        futures = [executor.submit(probe_source, name, url, entry.size, stop) for name,url in options]
        for future in as_completed(futures):
            records.append(future.result())
    if stop.is_set():
        raise Paused()
    good = sorted((x for x in records if x['ok']), key=lambda x:-x['mib_per_second'])
    if good:
        ordered = [(x['name'],x['url']) for x in good]
        # An unavailable mirror is not repeatedly retried. Origin remains the final safe route.
        if all(u != entry.url for _,u in ordered):
            ordered.append(('GitHub 源站',entry.url))
    else:
        ordered = [('GitHub 源站',entry.url)]
    return ordered, records

def download_release(entry, root, stop, limiter=None, progress=None, mode='origin', mirror_ids=None, on_route=None, *, extra_mirrors=()):
    if not public_release_url(entry.url):
        raise DownloadError('镜像功能仅适用于公开 GitHub Releases 附件。')
    options, probes = ranked_sources(entry, mode, mirror_ids, stop, on_route, extra_mirrors=extra_mirrors)
    if mode=='smart' and len(options)>1:
        options.append(options[0])  # One last origin attempt if the alternate fails.
    failures = []
    alternatives = {}
    slow_checked = False
    for attempt,(name,url) in enumerate(options):
        window_start = None
        window_bytes = 0
        def monitor(done, total, speed):
            nonlocal window_start, window_bytes, slow_checked
            if progress:progress(done,total,speed)
            if mode!='smart' or attempt!=0 or len(options)<2 or slow_checked or stop.is_set():return
            if limiter and 0 < limiter.rate <= 1024**2:return
            if total<=0 or total-done<2*1024*1024:return
            now=time.monotonic()
            if window_start is None:
                window_start,window_bytes=now,done
                return
            if now-window_start<8:return
            rate=(done-window_bytes)/(now-window_start)
            window_start,window_bytes=now,done
            if rate >= 1024**2:return
            slow_checked=True
            if on_route:on_route('源站持续低于 1 MiB/s，正在试测备用镜像。')
            for label,alternate in options[1:]:
                if alternate==entry.url:continue
                sample=probe_source(label,alternate,min(entry.size,262144) if entry.size>0 else 262144,stop,expected_size=entry.size)
                probes.append(sample)
                if sample['ok'] and sample['mib_per_second']*1024**2 >= max(128*1024,rate*1.5):
                    alternatives[alternate]=sample['mib_per_second']
            if alternatives:
                options[1:-1]=sorted(options[1:-1],key=lambda route:-alternatives.get(route[1],0))
                raise SlowOrigin('源站持续慢速，切换到更快的镜像；跨线路重新校验下载。')
        if stop.is_set():
            raise Paused()
        if on_route:
            on_route('当前下载线路：' + name + '；完成后校验 SHA-256。')
        try:
            if alternatives and url != entry.url and url not in alternatives:continue
            result = download_file(replace(entry,url=url),root,stop,limiter,monitor,PublicWebClient(public_dns=True))
            result['source_name'] = name
            result['mirror_used'] = url != entry.url
            result['fallbacks'] = list(failures)
            result['probes'] = [{k:v for k,v in p.items() if k!='url'} for p in probes]
            return result
        except Paused:
            raise
        except Exception as exc:
            failures.append({'name':name,'error':str(exc)})
            if on_route:
                on_route(name + ' 失败，切换下一个已允许的来源。')
    raise DownloadError('已尝试所有允许的 GitHub 线路：' + '；'.join(f['name']+'：'+f['error'] for f in failures))
