"""Akams 只读节点发现；用户批准的镜像始终只是非可信传输。"""
from __future__ import annotations
import http.client
import ipaddress
import json
import re
import socket
import ssl
from html.parser import HTMLParser
from urllib.parse import urljoin, urlsplit
from .core import DownloadError, USER_AGENT

AKAMS_URL = 'https://github.akams.cn/'
MAX_PAGE = 1024 * 1024
MAX_CHUNK = 3 * 1024 * 1024
MAX_CHUNKS = 12
MAX_NODES = 80
_DOMAIN = re.compile(r'(?=.{1,253}\Z)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?\Z', re.ASCII)
_CHUNK = re.compile(r'/_next/static/chunks/(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_.-]+\.js\Z')
_PROPERTY = re.compile(r'''(?:^|,)\s*["']?(label|value)["']?\s*:\s*("(?:\\.|[^"\\])*"|'[^'\\]*')\s*(?=,|$)''')


def valid_host(value, *, allow_github=False):
    if not isinstance(value, str) or not value.isascii():
        return False
    host = value.lower()
    if not _DOMAIN.fullmatch(host) or host.endswith(('.localhost', '.local', '.internal', '.home', '.lan', '.test', '.invalid', '.example', '.onion')):
        return False
    if not allow_github and host == 'github.com':
        return False
    return True


def node_record(host):
    if not valid_host(host):
        raise DownloadError('镜像必须是公开 ASCII 域名，不能含路径、端口、认证或 IP。')
    host = host.lower()
    return {'id': 'akams:' + host, 'name': 'Akams · ' + host, 'prefix': 'https://' + host + '/', 'source': 'akams'}


def approved_registry(records):
    """每次调用独立验证，不允许配置覆盖内置线路或污染全局注册表。"""
    result = {}
    if not isinstance(records, (list, tuple)):
        return result
    for item in records[:MAX_NODES]:
        if not isinstance(item, dict) or item.get('source') != 'akams':
            continue
        prefix = item.get('prefix')
        if not isinstance(prefix, str):
            continue
        try:
            parts = urlsplit(prefix)
            host = parts.hostname or ''
            record = node_record(host)
        except (ValueError, DownloadError):
            continue
        if prefix != record['prefix'] or item.get('id') != record['id']:
            continue
        result[record['id']] = (record['name'], record['prefix'])
    return result


def public_addresses(host, port=443):
    if not valid_host(host, allow_github=True):
        raise DownloadError('镜像或跳转域名无效。')
    try:
        addresses = list(dict.fromkeys(info[4][0] for info in socket.getaddrinfo(host, port, type=socket.SOCK_STREAM)))
        if not addresses or any(not ipaddress.ip_address(address).is_global for address in addresses):
            raise DownloadError('镜像域名解析到私网、本机或非公网地址，已阻止。')
    except (OSError, ValueError) as exc:
        raise DownloadError('无法安全解析镜像域名。') from exc
    return addresses


class _PinnedHTTPSConnection(http.client.HTTPSConnection):
    def connect(self):
        # 固定连接已校验的地址，避免校验后再次 DNS 解析产生重绑定。
        addresses = public_addresses(self.host, self.port)
        last = None
        for address in addresses:
            sock = None
            try:
                sock = socket.create_connection((address, self.port), self.timeout)
                self.sock = self._context.wrap_socket(sock, server_hostname=self.host)
                return
            except OSError as exc:
                last = exc
                if sock is not None:
                    sock.close()
        raise DownloadError('无法连接公开镜像地址。') from last


class _Response:
    def __init__(self, response, connection, url):
        self.response, self.connection, self.url = response, connection, url
        self.headers, self.status = response.headers, response.status

    def read(self, amount=-1):
        return self.response.read(amount)

    def close(self):
        self.response.close()
        self.connection.close()

    def __enter__(self):
        return self

    def __exit__(self, *args):
        self.close()


class SafeMirrorClient:
    """无 Cookie、无认证、无系统代理；每跳校验并固定公网 DNS 与 TLS。"""
    def open(self, url, headers=None, method='GET', timeout=8, *, same_host=None):
        if method not in ('GET', 'HEAD'):
            raise DownloadError('镜像只允许只读请求。')
        clean = {'User-Agent': USER_AGENT, 'Accept-Encoding': 'identity'}
        for key, value in (headers or {}).items():
            if key.lower() in ('range', 'if-range', 'accept'):
                clean[key] = value
        for _ in range(6):
            try:
                parts = urlsplit(url)
                host = parts.hostname or ''
                if (parts.scheme != 'https' or parts.username is not None or parts.password is not None
                        or parts.port not in (None, 443) or parts.fragment or not valid_host(host, allow_github=True)
                        or (same_host is not None and parts.netloc != same_host)):
                    raise DownloadError('镜像跳转必须保持 HTTPS 公网域名且不能含认证。')
            except ValueError as exc:
                raise DownloadError('镜像地址无效。') from exc
            connection = _PinnedHTTPSConnection(host, timeout=timeout, context=ssl.create_default_context())
            try:
                connection.request(method, (parts.path or '/') + ('?' + parts.query if parts.query else ''), headers=clean)
                response = connection.getresponse()
            except Exception:
                connection.close()
                raise
            if response.status in (301, 302, 303, 307, 308):
                target = response.getheader('Location', '')
                response.close()
                connection.close()
                if not target:
                    raise DownloadError('镜像跳转缺少目标地址。')
                url = urljoin(url, target)
                continue
            if response.status not in (200, 206):
                status = response.status
                response.close()
                connection.close()
                raise DownloadError('镜像返回 HTTP ' + str(status) + '。')
            return _Response(response, connection, url)
        raise DownloadError('镜像跳转次数超出限制。')


class _Scripts(HTMLParser):
    def __init__(self):
        super().__init__()
        self.urls = []

    def handle_starttag(self, tag, attrs):
        if tag != 'script' or len(self.urls) >= MAX_CHUNKS:
            return
        src = dict(attrs).get('src', '')
        try:
            url = urljoin(AKAMS_URL, src)
            parts = urlsplit(url)
            if (parts.scheme == 'https' and parts.netloc == 'github.akams.cn' and not parts.query
                    and not parts.fragment and _CHUNK.fullmatch(parts.path) and url not in self.urls):
                self.urls.append(url)
        except ValueError:
            return


def parse_nodes(text):
    nodes, seen = [], set()
    for match in re.finditer(r'\{[^{}]{0,2048}\}', text):
        properties = {}
        for prop in _PROPERTY.finditer(match.group()[1:-1]):
            key, raw = prop.groups()
            try:
                properties[key] = json.loads(raw) if raw.startswith('"') else raw[1:-1]
            except ValueError:
                continue
        host, name = properties.get('value'), properties.get('label')
        if not isinstance(name, str) or not name.strip() or not valid_host(host):
            continue
        host = host.lower()
        if host in seen:
            continue
        seen.add(host)
        # 名称只作纯文本预览，不进入下载地址或可信配置。
        name = ''.join(c for c in name if c.isprintable() and not (0x202a <= ord(c) <= 0x202e) and not (0x2066 <= ord(c) <= 0x2069))[:100]
        nodes.append({'name': name, 'host': host})
        if len(nodes) >= MAX_NODES:
            break
    return nodes


def _read_text(client, url, limit):
    with client.open(url, timeout=8, same_host='github.akams.cn') as response:
        if response.headers.get('Content-Encoding', 'identity').lower() != 'identity':
            raise DownloadError('节点列表返回了未允许的压缩编码。')
        length = response.headers.get('Content-Length', '')
        if length.isdigit() and int(length) > limit:
            raise DownloadError('节点列表或脚本超出读取上限。')
        data = response.read(limit + 1)
    if len(data) > limit:
        raise DownloadError('节点列表或脚本超出读取上限。')
    return data.decode('utf-8', errors='replace')


def import_akams_nodes():
    """仅请求固定首页及同站脚本，绝不接收或发送用户文件地址、令牌。"""
    client = SafeMirrorClient()
    scripts = _Scripts()
    scripts.feed(_read_text(client, AKAMS_URL, MAX_PAGE))
    nodes, seen = [], set()
    for url in scripts.urls:
        try:
            found = parse_nodes(_read_text(client, url, MAX_CHUNK))
        except (DownloadError, OSError, http.client.HTTPException):
            continue
        for node in found:
            if node['host'] not in seen:
                seen.add(node['host'])
                nodes.append(node)
                if len(nodes) >= MAX_NODES:
                    return nodes
    if not nodes:
        raise DownloadError('未从 Akams 同站静态脚本识别到有效节点；未新增或启用任何域名。')
    return nodes
